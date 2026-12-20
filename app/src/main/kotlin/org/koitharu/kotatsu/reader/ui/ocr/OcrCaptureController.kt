package org.koitharu.kotatsu.reader.ui.ocr

import android.graphics.RectF
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.reader.ocr.AiTranslationConfig
import org.koitharu.kotatsu.reader.ocr.BatchTranslator
import org.koitharu.kotatsu.reader.ocr.BubbleStyleSampler
import org.koitharu.kotatsu.reader.ocr.OcrBubbleGrouper
import org.koitharu.kotatsu.reader.ocr.OcrDownloadState
import org.koitharu.kotatsu.reader.ocr.OcrEngine
import org.koitharu.kotatsu.reader.ocr.OcrLanguagePack
import org.koitharu.kotatsu.reader.ocr.OcrModelManager
import org.koitharu.kotatsu.reader.ocr.PageRegionCropper
import org.koitharu.kotatsu.reader.ocr.PageTranslationCache
import org.koitharu.kotatsu.reader.text.TextLookupHelper
import org.koitharu.kotatsu.reader.ui.erase.ErasePageTarget
import kotlin.math.roundToInt

/**
 * Coordinates both on-demand single-bubble OCR lookup ([OcrOverlayView] + [TextLookupHelper])
 * and full-page speech-bubble overlay translation ([PageTranslationOverlayView] + [BatchTranslator]).
 */
class OcrCaptureController(
    private val activity: AppCompatActivity,
    private val overlay: OcrOverlayView,
    private val pageOverlay: PageTranslationOverlayView,
    private val httpClient: OkHttpClient,
    private val settings: AppSettings,
    private val host: Host,
) : OcrOverlayView.Listener, PageTranslationOverlayView.Listener {

    interface Host {
        fun findPageTarget(rawX: Float, rawY: Float): ErasePageTarget?
        fun canHandleBubbleTap(rawX: Int, rawY: Int): Boolean
        fun cancelTouchFor(event: MotionEvent)
        fun onCaptureStarted()
        fun showOcrMessage(@StringRes messageRes: Int)
        fun showOcrMessage(message: CharSequence)
    }

    private enum class PendingAction { SINGLE_BUBBLE, FULL_PAGE }

    private var ocrJob: Job? = null
    private var downloadJob: Job? = null
    private var lastViewportSignature: String = ""
    private val screenOffset = IntArray(2)
    private val touchSlop = ViewConfiguration.get(activity).scaledTouchSlop.toFloat()
    private var tapCandidate = false
    private var tapDownX = 0f
    private var tapDownY = 0f
    private var tapDownTime = 0L

    init {
        overlay.listener = this
        pageOverlay.listener = this
    }

    val isActive: Boolean
        get() = overlay.isActive

    val isPageOverlayActive: Boolean
        get() = pageOverlay.isOverlayActive

    /**
     * Observes reader touches while the translated page overlay is active.
     * Scrolling and zooming pass straight through to the reader; a clean short tap directly on a
     * translated speech bubble opens word-by-word dictionary + phrase lookup for that bubble.
     *
     * @return true if the event was consumed as a bubble tap.
     */
    fun onPageOverlayTouchEvent(event: MotionEvent): Boolean {
        if (!pageOverlay.isOverlayActive || pageOverlay.isShowingOriginal) {
            tapCandidate = false
            return false
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (pageOverlay.isPointInControlPill(event.rawX, event.rawY) ||
                    !host.canHandleBubbleTap(event.rawX.toInt(), event.rawY.toInt())
                ) {
                    tapCandidate = false
                } else {
                    tapCandidate = true
                    tapDownX = event.rawX
                    tapDownY = event.rawY
                    tapDownTime = event.eventTime
                }
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                tapCandidate = false
            }

            MotionEvent.ACTION_MOVE -> {
                if (tapCandidate) {
                    val dx = kotlin.math.abs(event.rawX - tapDownX)
                    val dy = kotlin.math.abs(event.rawY - tapDownY)
                    if (dx > touchSlop || dy > touchSlop) {
                        tapCandidate = false
                    }
                }
            }

            MotionEvent.ACTION_UP -> {
                if (tapCandidate && event.eventTime - tapDownTime <= MAX_BUBBLE_TAP_MS) {
                    tapCandidate = false
                    val bubble = pageOverlay.findBubbleAt(event.rawX, event.rawY)
                    if (bubble != null) {
                        host.cancelTouchFor(event)
                        onBubbleTapped(bubble)
                        return true
                    }
                }
                tapCandidate = false
            }

            MotionEvent.ACTION_CANCEL -> {
                tapCandidate = false
            }
        }
        return false
    }

    fun startCapture() {
        if (!ensureReady(PendingAction.SINGLE_BUBBLE)) return
        host.onCaptureStarted()
        overlay.startCapture()
    }

    fun translateCurrentPage() {
        if (!ensureReady(PendingAction.FULL_PAGE)) return
        overlay.dismiss()
        host.onCaptureStarted()
        runFullPageTranslation(silentIfEmpty = false)
    }

    fun onBackPressed() {
        ocrJob?.cancel()
        if (overlay.isActive) {
            overlay.cancelCapture()
        } else if (pageOverlay.isOverlayActive) {
            pageOverlay.closeOverlay()
        }
    }

    fun onChapterOrModeChanged() {
        lastViewportSignature = ""
        if (pageOverlay.isOverlayActive) {
            ocrJob?.cancel()
            pageOverlay.showTranslations(emptyList())
        }
    }

    fun cancelAll() {
        ocrJob?.cancel()
        downloadJob?.cancel()
        overlay.dismiss()
        pageOverlay.dismiss()
    }

    override fun onRegionSelected(rawScreenRect: RectF) {
        ocrJob?.cancel()
        ocrJob = activity.lifecycleScope.launch {
            try {
                val target = findTargetForRect(rawScreenRect)
                if (target == null) {
                    overlay.dismiss()
                    host.showOcrMessage(R.string.ocr_failed)
                    return@launch
                }
                val bitmap = PageRegionCropper.crop(activity.applicationContext, target, rawScreenRect)
                if (bitmap == null) {
                    overlay.dismiss()
                    host.showOcrMessage(R.string.ocr_no_text_found)
                    return@launch
                }
                val result = try {
                    OcrEngine.recognize(activity.applicationContext, bitmap, OcrLanguagePack.LATIN)
                } finally {
                    bitmap.recycle()
                }
                if (activity.isFinishing) return@launch
                overlay.dismiss()
                if (result.text.isBlank()) {
                    host.showOcrMessage(R.string.ocr_no_text_found)
                    return@launch
                }
                TextLookupHelper.show(
                    activity = activity,
                    httpClient = httpClient,
                    mode = TextLookupHelper.Mode.TRANSLATE,
                    rawText = result.text,
                    targetLanguage = settings.lookupTargetLanguage,
                    allowEdit = true,
                    onCaptureAnother = { startCapture() },
                    onTargetLanguageChanged = { settings.lookupTargetLanguage = it },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                e.printStackTraceDebug()
                if (!activity.isFinishing) {
                    overlay.dismiss()
                    host.showOcrMessage(R.string.ocr_failed)
                }
            }
        }
    }

    override fun onTranslateFullPageRequested() {
        translateCurrentPage()
    }

    override fun onCaptureCancelled() {
        ocrJob?.cancel()
    }

    override fun onRetranslateViewport() {
        lastViewportSignature = ""
        runFullPageTranslation(silentIfEmpty = false)
    }

    override fun onViewportScrolledIdle() {
        if (ocrJob?.isActive == true || !pageOverlay.isOverlayActive || pageOverlay.isShowingOriginal) return
        val viewport = computeViewportScreenRect()
        val targets = collectVisibleTargets(viewport)
        if (targets.isEmpty()) return
        val sig = buildViewportSignature(targets, viewport)
        if (sig == lastViewportSignature) return
        runFullPageTranslation(silentIfEmpty = true)
    }

    override fun onSingleBubbleLookup() {
        pageOverlay.dismiss()
        startCapture()
    }

    override fun onBubbleTapped(bubble: PageTranslationCache.TranslatedBubble) {
        TextLookupHelper.show(
            activity = activity,
            httpClient = httpClient,
            mode = TextLookupHelper.Mode.TRANSLATE,
            rawText = bubble.originalText,
            targetLanguage = settings.lookupTargetLanguage,
            allowEdit = true,
            onCaptureAnother = { startCapture() },
            onTargetLanguageChanged = { chosen ->
                settings.lookupTargetLanguage = chosen
                if (pageOverlay.isOverlayActive) {
                    lastViewportSignature = ""
                    runFullPageTranslation(silentIfEmpty = true)
                }
            },
        )
    }

    override fun onOverlayClosed() {
        lastViewportSignature = ""
        ocrJob?.cancel()
    }

    private fun runFullPageTranslation(silentIfEmpty: Boolean = false) {
        ocrJob?.cancel()
        pageOverlay.showLoading()
        ocrJob = activity.lifecycleScope.launch {
            try {
                val viewport = computeViewportScreenRect()
                val targets = collectVisibleTargets(viewport)
                if (targets.isEmpty()) {
                    pageOverlay.stopLoadingKeepExisting(dismissIfEmpty = !silentIfEmpty)
                    if (!silentIfEmpty) {
                        host.showOcrMessage(R.string.ocr_failed)
                    }
                    return@launch
                }
                lastViewportSignature = buildViewportSignature(targets, viewport)

                val targetLang = TextLookupHelper.resolveTargetLanguage(settings.lookupTargetLanguage)
                val aiConfig = currentAiConfig()
                val providerSig = aiConfig.cacheSignature()

                data class PendingBubble(
                    val pageIndex: Int,
                    val sourceLeft: Float,
                    val sourceTop: Float,
                    val sourceRight: Float,
                    val sourceBottom: Float,
                    val sourceCenterX: Float,
                    val sourceCenterY: Float,
                    val sourceRotWidth: Float,
                    val sourceRotHeight: Float,
                    val angleDeg: Float,
                    val originalText: String,
                    val style: BubbleStyleSampler.BubbleStyle,
                )

                val cachedEntries = HashMap<Int, List<PageTranslationCache.TranslatedBubble>>()
                val cacheKeys = HashMap<Int, PageTranslationCache.Key>()
                val pendingBubbles = ArrayList<PendingBubble>()

                for ((idx, target) in targets.withIndex()) {
                    val cropped = PageRegionCropper.cropWithOrigin(activity.applicationContext, target, viewport)
                        ?: continue
                    val cacheKey = PageTranslationCache.Key(
                        pageId = target.page.id,
                        regionBucketTop = cropped.sourceTop / CACHE_BUCKET_PX,
                        targetLang = targetLang,
                        providerSignature = providerSig,
                    )
                    cacheKeys[idx] = cacheKey
                    val cached = PageTranslationCache.get(cacheKey)
                    if (cached != null) {
                        cropped.bitmap.recycle()
                        cachedEntries[idx] = cached
                        continue
                    }
                    try {
                        val lines = OcrEngine.recognizeRegions(
                            context = activity.applicationContext,
                            bitmap = cropped.bitmap,
                            pack = OcrLanguagePack.LATIN,
                        )
                        val grouped = OcrBubbleGrouper.groupIntoBubbles(lines)
                        for (bubble in grouped) {
                            val style = BubbleStyleSampler.sample(
                                cropped.bitmap,
                                bubble.left,
                                bubble.top,
                                bubble.right,
                                bubble.bottom,
                            )
                            val scale = cropped.sampleSize.toFloat()
                            pendingBubbles.add(
                                PendingBubble(
                                    pageIndex = idx,
                                    sourceLeft = cropped.sourceLeft + bubble.left * scale,
                                    sourceTop = cropped.sourceTop + bubble.top * scale,
                                    sourceRight = cropped.sourceLeft + bubble.right * scale,
                                    sourceBottom = cropped.sourceTop + bubble.bottom * scale,
                                    sourceCenterX = cropped.sourceLeft + bubble.centerX * scale,
                                    sourceCenterY = cropped.sourceTop + bubble.centerY * scale,
                                    sourceRotWidth = bubble.rotWidth * scale,
                                    sourceRotHeight = bubble.rotHeight * scale,
                                    angleDeg = bubble.angleDeg,
                                    originalText = bubble.text,
                                    style = style,
                                ),
                            )
                        }
                    } finally {
                        cropped.bitmap.recycle()
                    }
                }

                if (pendingBubbles.isNotEmpty()) {
                    val batchResult = BatchTranslator.translateAll(
                        httpClient = httpClient,
                        texts = pendingBubbles.map { it.originalText },
                        targetLang = targetLang,
                        aiConfig = aiConfig,
                    )
                    if (!batchResult.anySucceeded) {
                        if (!activity.isFinishing) {
                            pageOverlay.stopLoadingKeepExisting(dismissIfEmpty = !silentIfEmpty)
                            host.showOcrMessage(R.string.text_reader_lookup_error)
                        }
                        return@launch
                    }
                    val newlyBuilt = HashMap<Int, MutableList<PageTranslationCache.TranslatedBubble>>()
                    for (i in pendingBubbles.indices) {
                        val pb = pendingBubbles[i]
                        val translated = batchResult.translations.getOrElse(i) { pb.originalText }
                        if (isRedundantTranslation(pb.originalText, translated)) continue
                        newlyBuilt.getOrPut(pb.pageIndex) { ArrayList() }.add(
                            PageTranslationCache.TranslatedBubble(
                                sourceLeft = pb.sourceLeft,
                                sourceTop = pb.sourceTop,
                                sourceRight = pb.sourceRight,
                                sourceBottom = pb.sourceBottom,
                                originalText = pb.originalText,
                                translatedText = translated,
                                backgroundColor = pb.style.backgroundColor,
                                textColor = pb.style.textColor,
                                borderColor = pb.style.borderColor,
                                sourceCenterX = pb.sourceCenterX,
                                sourceCenterY = pb.sourceCenterY,
                                sourceRotWidth = pb.sourceRotWidth,
                                sourceRotHeight = pb.sourceRotHeight,
                                angleDeg = pb.angleDeg,
                            ),
                        )
                    }
                    for ((idx, list) in newlyBuilt) {
                        cachedEntries[idx] = list
                        cacheKeys[idx]?.let { PageTranslationCache.put(it, list) }
                    }
                }

                if (activity.isFinishing) return@launch
                val finalEntries = targets.mapIndexedNotNull { idx, target ->
                    val list = cachedEntries[idx]
                    if (list.isNullOrEmpty()) null else PageTranslationOverlayView.PageEntry(target, list)
                }
                if (finalEntries.isEmpty()) {
                    if (silentIfEmpty) {
                        // Keep pill active over dialogue-free action panels so scrolling to the next bubble auto-translates
                        pageOverlay.showTranslations(emptyList())
                    } else {
                        pageOverlay.stopLoadingKeepExisting(dismissIfEmpty = true)
                        host.showOcrMessage(R.string.ocr_page_no_bubbles)
                    }
                } else {
                    pageOverlay.showTranslations(finalEntries)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                e.printStackTraceDebug()
                if (!activity.isFinishing) {
                    pageOverlay.stopLoadingKeepExisting(dismissIfEmpty = !silentIfEmpty)
                    if (!silentIfEmpty) {
                        host.showOcrMessage(R.string.ocr_failed)
                    }
                }
            }
        }
    }

    private fun isRedundantTranslation(original: String, translated: String): Boolean {
        val a = original.filter { it.isLetterOrDigit() }.lowercase()
        val b = translated.filter { it.isLetterOrDigit() }.lowercase()
        return b.isEmpty() || a == b
    }

    private fun buildViewportSignature(targets: List<ErasePageTarget>, viewport: RectF): String {
        val sb = StringBuilder()
        val cy = viewport.centerY()
        val cx = viewport.centerX()
        for (target in targets) {
            val pt = target.screenToSource(cx, cy)
            val bucketY = ((pt?.y ?: 0f).toInt()) / CACHE_BUCKET_PX
            sb.append(target.page.id).append(':').append(bucketY).append(';')
        }
        return sb.toString()
    }

    private fun computeViewportScreenRect(): RectF {
        val anchor = pageOverlay
        anchor.getLocationOnScreen(screenOffset)
        val left = screenOffset[0].toFloat()
        val top = screenOffset[1].toFloat()
        val w = anchor.width.takeIf { it > 0 } ?: activity.resources.displayMetrics.widthPixels
        val h = anchor.height.takeIf { it > 0 } ?: activity.resources.displayMetrics.heightPixels
        return RectF(left, top, left + w, top + h)
    }

    private fun collectVisibleTargets(viewport: RectF): List<ErasePageTarget> {
        val seen = LinkedHashMap<Long, ErasePageTarget>()
        val sampleXs = floatArrayOf(0.5f, 0.25f, 0.75f)
        val sampleYs = floatArrayOf(0.22f, 0.50f, 0.78f)
        for (fy in sampleYs) {
            for (fx in sampleXs) {
                val x = viewport.left + viewport.width() * fx
                val y = viewport.top + viewport.height() * fy
                val target = host.findPageTarget(x, y) ?: continue
                seen.putIfAbsent(target.page.id, target)
            }
        }
        return seen.values.toList()
    }

    private fun currentAiConfig(): AiTranslationConfig = AiTranslationConfig(
        enabled = settings.isOcrAiEnabled,
        baseUrl = settings.ocrAiBaseUrl,
        apiKey = settings.ocrAiApiKey,
        model = settings.ocrAiModel,
    )

    private fun ensureReady(action: PendingAction): Boolean {
        if (!OcrModelManager.isSupportedOnDevice()) {
            host.showOcrMessage(R.string.ocr_model_unsupported)
            return false
        }
        val pack = OcrLanguagePack.LATIN
        if (!OcrModelManager.isInstalled(activity, pack)) {
            promptModelDownload(pack, action)
            return false
        }
        return true
    }

    private fun findTargetForRect(rect: RectF): ErasePageTarget? {
        return host.findPageTarget(rect.centerX(), rect.centerY())
            ?: host.findPageTarget(rect.left + rect.width() * 0.25f, rect.top + rect.height() * 0.25f)
            ?: host.findPageTarget(rect.right - rect.width() * 0.25f, rect.bottom - rect.height() * 0.25f)
    }

    private fun promptModelDownload(pack: OcrLanguagePack, nextAction: PendingAction) {
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.ocr_model_download_title)
            .setMessage(activity.getString(R.string.ocr_model_download_message, pack.approxDownloadMb))
            .setPositiveButton(R.string.download) { _, _ ->
                startModelDownload(pack, nextAction)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun startModelDownload(pack: OcrLanguagePack, nextAction: PendingAction) {
        downloadJob?.cancel()
        val density = activity.resources.displayMetrics.density
        val pad = (24 * density).roundToInt()
        val statusText = TextView(activity).apply {
            text = activity.getString(R.string.ocr_model_downloading, 0f, pack.approxDownloadMb.toFloat())
        }
        val progressBar = LinearProgressIndicator(activity).apply {
            isIndeterminate = false
            max = 100
            progress = 0
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = (12 * density).roundToInt()
            }
        }
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, (16 * density).roundToInt(), pad, (8 * density).roundToInt())
            addView(statusText)
            addView(progressBar)
        }

        val dialog: AlertDialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.ocr_model_title)
            .setView(container)
            .setCancelable(false)
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                downloadJob?.cancel()
            }
            .show()

        val progressObserver = activity.lifecycleScope.launch {
            OcrModelManager.state.collectLatest { state ->
                if (!dialog.isShowing) return@collectLatest
                when (state) {
                    is OcrDownloadState.Downloading -> {
                        val readMb = state.bytesRead / (1024f * 1024f)
                        val totalMb = (state.totalBytes / (1024f * 1024f)).coerceAtLeast(0.1f)
                        statusText.text = activity.getString(R.string.ocr_model_downloading, readMb, totalMb)
                        progressBar.progress = ((state.bytesRead * 100L) / state.totalBytes.coerceAtLeast(1L)).toInt()
                    }
                    else -> Unit
                }
            }
        }

        downloadJob = activity.lifecycleScope.launch {
            try {
                val ok = OcrModelManager.downloadAndInstall(activity.applicationContext, httpClient, pack)
                progressObserver.cancel()
                if (dialog.isShowing) dialog.dismiss()
                if (activity.isFinishing) return@launch
                if (ok) {
                    host.showOcrMessage(R.string.ocr_model_installed_toast)
                    when (nextAction) {
                        PendingAction.SINGLE_BUBBLE -> {
                            host.onCaptureStarted()
                            overlay.startCapture()
                        }
                        PendingAction.FULL_PAGE -> {
                            host.onCaptureStarted()
                            runFullPageTranslation()
                        }
                    }
                } else {
                    val reason = (OcrModelManager.state.value as? OcrDownloadState.Failed)
                        ?.message?.ifBlank { "unknown error" } ?: "unknown error"
                    host.showOcrMessage(activity.getString(R.string.ocr_model_download_failed, reason))
                }
            } catch (e: CancellationException) {
                progressObserver.cancel()
                if (dialog.isShowing) dialog.dismiss()
                throw e
            }
        }
    }

    private companion object {
        const val CACHE_BUCKET_PX = 200
        const val MAX_BUBBLE_TAP_MS = 350L
    }
}
