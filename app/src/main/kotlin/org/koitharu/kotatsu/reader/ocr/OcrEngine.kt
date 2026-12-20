package org.koitharu.kotatsu.reader.ocr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

data class OcrResult(
    val text: String,
    val rawText: String,
    val lines: List<String>,
    val confidence: Float,
    val elapsedMs: Long,
)

/**
 * Pure-Kotlin ONNX Runtime OCR engine running PP-OCRv4 mobile (DBNet text detection + CTC recognition)
 * directly on-device via `com.microsoft.onnxruntime:onnxruntime-android`.
 *
 * Sessions are loaded lazily on first capture and kept warm until [release] is called.
 */
object OcrEngine {

    private val DET_MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val DET_STD = floatArrayOf(0.229f, 0.224f, 0.225f)

    private class LoadedPack(
        val pack: OcrLanguagePack,
        val env: OrtEnvironment,
        val detSession: OrtSession,
        val recSession: OrtSession,
        val detInputName: String,
        val recInputName: String,
        val alphabet: List<String>,
    ) {
        fun close() {
            runCatching { detSession.close() }
            runCatching { recSession.close() }
        }
    }

    private val mutex = Mutex()
    private var loaded: LoadedPack? = null

    suspend fun recognize(
        context: Context,
        bitmap: Bitmap,
        pack: OcrLanguagePack = OcrLanguagePack.LATIN,
    ): OcrResult = withContext(Dispatchers.Default) {
        val startMs = System.currentTimeMillis()
        val regions = recognizeRegionsInternal(
            context = context,
            bitmap = bitmap,
            pack = pack,
            maxSide = OcrPostProcessor.DET_DEFAULT_MAX_SIDE,
            allowWholeImageFallback = true,
        )
        val recognizedLines = regions.map { it.text }
        val rawText = OcrPostProcessor.joinBubbleLines(recognizedLines)
        val normalized = OcrPostProcessor.normalizeMangaCase(rawText)
        val avgConf = if (regions.isNotEmpty()) {
            regions.map { it.confidence }.average().toFloat()
        } else {
            0f
        }
        OcrResult(
            text = normalized,
            rawText = rawText,
            lines = recognizedLines,
            confidence = avgConf,
            elapsedMs = System.currentTimeMillis() - startMs,
        )
    }

    /**
     * Detects and recognizes all text lines on a full page or viewport crop, returning exact
     * line coordinates in [bitmap] space for speech-bubble grouping and overlay typesetting.
     */
    suspend fun recognizeRegions(
        context: Context,
        bitmap: Bitmap,
        pack: OcrLanguagePack = OcrLanguagePack.LATIN,
        maxSide: Int = FULL_PAGE_DET_MAX_SIDE,
    ): List<OcrBubbleGrouper.RecognizedLineBox> = withContext(Dispatchers.Default) {
        recognizeRegionsInternal(
            context = context,
            bitmap = bitmap,
            pack = pack,
            maxSide = maxSide,
            allowWholeImageFallback = false,
        )
    }

    private suspend fun recognizeRegionsInternal(
        context: Context,
        bitmap: Bitmap,
        pack: OcrLanguagePack,
        maxSide: Int,
        allowWholeImageFallback: Boolean,
    ): List<OcrBubbleGrouper.RecognizedLineBox> = mutex.withLock {
        val model = ensureLoadedLocked(context.applicationContext, pack)
        val argb = if (bitmap.config == Bitmap.Config.ARGB_8888) {
            bitmap
        } else {
            bitmap.copy(Bitmap.Config.ARGB_8888, false)
                ?: throw IOException("Unable to convert bitmap to ARGB_8888")
        }
        val shouldRecycleArgb = argb !== bitmap
        try {
            val detected = detectTextBoxes(model, argb, maxSide)
            val boxes = if (detected.isEmpty() && allowWholeImageFallback) {
                // Tight single-word crop fallback: pass the whole selection directly to recognition
                listOf(OcrPostProcessor.TextBox(0, 0, argb.width, argb.height, 1f))
            } else {
                detected
            }
            val recognized = ArrayList<OcrBubbleGrouper.RecognizedLineBox>(boxes.size)
            for (box in boxes) {
                currentCoroutineContext().ensureActive()
                val decoded = recognizeBox(model, argb, box)
                if (decoded.text.isNotEmpty() && decoded.confidence >= MIN_LINE_CONFIDENCE) {
                    recognized.add(
                        OcrBubbleGrouper.RecognizedLineBox(
                            left = box.left,
                            top = box.top,
                            right = box.right,
                            bottom = box.bottom,
                            text = decoded.text,
                            confidence = decoded.confidence,
                            centerX = box.centerX,
                            centerY = box.centerY,
                            rotWidth = box.rotWidth,
                            rotHeight = box.rotHeight,
                            angleDeg = box.angleDeg,
                        ),
                    )
                }
            }
            recognized
        } finally {
            if (shouldRecycleArgb) {
                argb.recycle()
            }
        }
    }

    suspend fun release() {
        mutex.withLock {
            loaded?.close()
            loaded = null
        }
    }

    private fun ensureLoadedLocked(context: Context, pack: OcrLanguagePack): LoadedPack {
        val existing = loaded
        if (existing != null && existing.pack == pack) {
            return existing
        }
        existing?.close()
        loaded = null

        val dir = OcrModelManager.modelDir(context, pack)
        if (!OcrModelManager.isValidModelDir(dir, pack)) {
            throw IOException("OCR model pack ${pack.id} is not installed")
        }
        val detFile = File(dir, OcrModelManager.FILE_DET_MODEL)
        val recFile = File(dir, OcrModelManager.FILE_REC_MODEL)
        val dictFile = File(dir, OcrModelManager.FILE_DICT)

        val dictLines = dictFile.readLines(Charsets.UTF_8)
        val alphabet = OcrPostProcessor.buildAlphabet(dictLines)

        val env = OrtEnvironment.getEnvironment()
        val threads = min(4, Runtime.getRuntime().availableProcessors().coerceAtLeast(1))
        val detSession = OrtSession.SessionOptions().use { opts ->
            opts.setIntraOpNumThreads(threads)
            opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            env.createSession(detFile.absolutePath, opts)
        }
        val recSession = try {
            OrtSession.SessionOptions().use { opts ->
                opts.setIntraOpNumThreads(threads)
                opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                env.createSession(recFile.absolutePath, opts)
            }
        } catch (e: Throwable) {
            runCatching { detSession.close() }
            throw e
        }

        val detInputName = detSession.inputNames.firstOrNull() ?: "x"
        val recInputName = recSession.inputNames.firstOrNull() ?: "x"
        return LoadedPack(
            pack = pack,
            env = env,
            detSession = detSession,
            recSession = recSession,
            detInputName = detInputName,
            recInputName = recInputName,
            alphabet = alphabet,
        ).also { loaded = it }
    }

    private fun detectTextBoxes(
        model: LoadedPack,
        bitmap: Bitmap,
        maxSide: Int = OcrPostProcessor.DET_DEFAULT_MAX_SIDE,
    ): List<OcrPostProcessor.TextBox> {
        val (detW, detH) = OcrPostProcessor.computeDetSize(bitmap.width, bitmap.height, maxSide)
        val scaled = if (bitmap.width == detW && bitmap.height == detH) {
            bitmap
        } else {
            bitmap.scale(detW, detH)
        }
        val shouldRecycleScaled = scaled !== bitmap
        try {
            val planeSize = detW * detH
            val pixels = IntArray(planeSize)
            scaled.getPixels(pixels, 0, detW, 0, 0, detW, detH)

            val inputArray = FloatArray(3 * planeSize)
            val inv255 = 1f / 255f
            val m0 = DET_MEAN[0]
            val m1 = DET_MEAN[1]
            val m2 = DET_MEAN[2]
            val s0 = DET_STD[0]
            val s1 = DET_STD[1]
            val s2 = DET_STD[2]
            val ch1Offset = planeSize
            val ch2Offset = planeSize * 2

            // PaddleOCR DBNet expects BGR NCHW normalized with ImageNet mean/std
            for (i in 0 until planeSize) {
                val px = pixels[i]
                val r = ((px shr 16) and 0xFF) * inv255
                val g = ((px shr 8) and 0xFF) * inv255
                val b = (px and 0xFF) * inv255
                inputArray[i] = (b - m0) / s0
                inputArray[ch1Offset + i] = (g - m1) / s1
                inputArray[ch2Offset + i] = (r - m2) / s2
            }

            val shape = longArrayOf(1L, 3L, detH.toLong(), detW.toLong())
            OnnxTensor.createTensor(model.env, FloatBuffer.wrap(inputArray), shape).use { tensor ->
                model.detSession.run(mapOf(model.detInputName to tensor)).use { result ->
                    val outTensor = result[0] as OnnxTensor
                    val outShape = outTensor.info.shape
                    val mapH = outShape.getOrNull(2)?.toInt() ?: detH
                    val mapW = outShape.getOrNull(3)?.toInt() ?: detW
                    val fb = outTensor.floatBuffer
                    val probMap = FloatArray(fb.remaining())
                    fb.get(probMap)
                    return OcrPostProcessor.extractTextBoxes(
                        probMap = probMap,
                        mapW = mapW,
                        mapH = mapH,
                        origW = bitmap.width,
                        origH = bitmap.height,
                    )
                }
            }
        } finally {
            if (shouldRecycleScaled) {
                scaled.recycle()
            }
        }
    }

    private fun recognizeBox(
        model: LoadedPack,
        source: Bitmap,
        box: OcrPostProcessor.TextBox,
    ): OcrPostProcessor.DecodedLine {
        val cropped = if (abs(box.angleDeg) > 4f && box.rotWidth >= 4f && box.rotHeight >= 4f) {
            cropRotatedLine(source, box)
        } else {
            val left = (box.left - CROP_PAD_PX).coerceIn(0, source.width - 1)
            val top = (box.top - CROP_PAD_PX).coerceIn(0, source.height - 1)
            val right = (box.right + CROP_PAD_PX).coerceIn(left + 1, source.width)
            val bottom = (box.bottom + CROP_PAD_PX).coerceIn(top + 1, source.height)
            val cropW = right - left
            val cropH = bottom - top
            if (cropW < 2 || cropH < 2) null else Bitmap.createBitmap(source, left, top, cropW, cropH)
        } ?: return OcrPostProcessor.DecodedLine("", 0f)

        val targetH = OcrPostProcessor.REC_IMAGE_HEIGHT
        val targetW = OcrPostProcessor.computeRecWidth(cropped.width, cropped.height)
        val resized = try {
            cropped.scale(targetW, targetH)
        } finally {
            if (cropped !== source) {
                cropped.recycle()
            }
        }

        try {
            val planeSize = targetW * targetH
            val pixels = IntArray(planeSize)
            resized.getPixels(pixels, 0, targetW, 0, 0, targetW, targetH)

            val inputArray = FloatArray(3 * planeSize)
            val scale = 1f / 127.5f
            val ch1Offset = planeSize
            val ch2Offset = planeSize * 2

            // PP-OCRv4 recognition expects BGR NCHW in [-1, 1]
            for (i in 0 until planeSize) {
                val px = pixels[i]
                val r = ((px shr 16) and 0xFF) * scale - 1f
                val g = ((px shr 8) and 0xFF) * scale - 1f
                val b = (px and 0xFF) * scale - 1f
                inputArray[i] = b
                inputArray[ch1Offset + i] = g
                inputArray[ch2Offset + i] = r
            }

            val shape = longArrayOf(1L, 3L, targetH.toLong(), targetW.toLong())
            OnnxTensor.createTensor(model.env, FloatBuffer.wrap(inputArray), shape).use { tensor ->
                model.recSession.run(mapOf(model.recInputName to tensor)).use { result ->
                    val outTensor = result[0] as OnnxTensor
                    val outShape = outTensor.info.shape
                    if (outShape.size < 3) {
                        return OcrPostProcessor.DecodedLine("", 0f)
                    }
                    val timeSteps = outShape[1].toInt()
                    val numClasses = outShape[2].toInt()
                    val fb = outTensor.floatBuffer
                    val probs = FloatArray(fb.remaining())
                    fb.get(probs)
                    return OcrPostProcessor.decodeCtc(
                        probs = probs,
                        timeSteps = timeSteps,
                        numClasses = numClasses,
                        alphabet = model.alphabet,
                    )
                }
            }
        } finally {
            resized.recycle()
        }
    }

    private fun cropRotatedLine(source: Bitmap, box: OcrPostProcessor.TextBox): Bitmap? {
        val w = (box.rotWidth + CROP_PAD_PX * 2).roundToInt().coerceIn(4, source.width.coerceAtLeast(4))
        val h = (box.rotHeight + CROP_PAD_PX * 2).roundToInt().coerceIn(4, source.height.coerceAtLeast(4))
        val out = createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val matrix = Matrix().apply {
            postTranslate(-box.centerX, -box.centerY)
            postRotate(-box.angleDeg)
            postTranslate(w * 0.5f, h * 0.5f)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(source, matrix, paint)
        return out
    }

    private const val CROP_PAD_PX = 2
    private const val MIN_LINE_CONFIDENCE = 0.25f
    private const val FULL_PAGE_DET_MAX_SIDE = 960
}
