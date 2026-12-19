package org.koitharu.kotatsu.reader.ocr

import android.content.Context
import android.os.Build
import android.os.Process
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

/**
 * Modular OCR language pack registry. Starts with Latin/English (PP-OCRv4 mobile) and can
 * plug in additional scripts (Japanese, Korean, Chinese) without changing the download or engine API.
 */
enum class OcrLanguagePack(
    val id: String,
    val approxDownloadMb: Int,
    internal val files: List<OcrModelFileSpec>,
) {
    LATIN(
        id = "ppocrv4-latin",
        approxDownloadMb = 12,
        files = listOf(
            OcrModelFileSpec(
                remotePath = "det/ch_PP-OCRv4_det/model.onnx",
                localName = OcrModelManager.FILE_DET_MODEL,
                expectedBytes = 4_745_517L,
                sha256 = "30a86f5731181461d08021402766601e4302a9b9b9666be8aff402696339cdff",
            ),
            OcrModelFileSpec(
                remotePath = "rec/en_PP-OCRv4_rec/model.onnx",
                localName = OcrModelManager.FILE_REC_MODEL,
                expectedBytes = 7_666_529L,
                sha256 = "870d81b658bb0ba59ae4a2aecf21f879e4921002be29d208cdcdb977af6e0959",
            ),
            OcrModelFileSpec(
                remotePath = "rec/en_PP-OCRv4_rec/dict.txt",
                localName = OcrModelManager.FILE_DICT,
                expectedBytes = 190L,
                sha256 = "5662df9d2d03f0e8ca0d3b0649d6acbab904b6a14b3d3521463c71c37c668ce3",
            ),
        ),
    );

    val totalExpectedBytes: Long
        get() = files.sumOf { it.expectedBytes }
}

internal data class OcrModelFileSpec(
    val remotePath: String,
    val localName: String,
    val expectedBytes: Long,
    val sha256: String,
)

sealed interface OcrDownloadState {
    data object Idle : OcrDownloadState
    data class Downloading(val bytesRead: Long, val totalBytes: Long) : OcrDownloadState
    data class Installed(val sizeBytes: Long) : OcrDownloadState
    data class Failed(val message: String) : OcrDownloadState
}

/**
 * Manages on-demand FOSS ONNX OCR model packs (~12 MB for Latin/English PP-OCRv4 mobile).
 *
 * Follows the exact same staging + atomic-swap + resumable download pattern as
 * [org.koitharu.kotatsu.reader.text.SupertonicModelManager], with SHA-256 verification and
 * zero APK size impact. 64-bit (`arm64-v8a`) only, matching `onnxruntime-android` packaging.
 */
object OcrModelManager {

    const val MODEL_BASE_URL = "https://huggingface.co/deepghs/paddleocr/resolve/main/"
    const val FILE_DET_MODEL = "det.onnx"
    const val FILE_REC_MODEL = "rec.onnx"
    const val FILE_DICT = "dict.txt"

    private const val DIR_NAME = "ocr-models"

    private val downloadMutex = Mutex()
    private val _state = MutableStateFlow<OcrDownloadState>(OcrDownloadState.Idle)
    val state: StateFlow<OcrDownloadState> = _state.asStateFlow()

    fun is64BitProcess(): Boolean = Process.is64Bit()

    fun isSupportedOnDevice(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && is64BitProcess()

    fun modelDir(context: Context, pack: OcrLanguagePack = OcrLanguagePack.LATIN): File =
        File(File(context.filesDir, DIR_NAME), pack.id)

    fun isInstalled(context: Context, pack: OcrLanguagePack = OcrLanguagePack.LATIN): Boolean =
        isSupportedOnDevice() && isValidModelDir(modelDir(context, pack), pack)

    internal fun isValidModelDir(dir: File, pack: OcrLanguagePack = OcrLanguagePack.LATIN): Boolean {
        if (!dir.isDirectory) return false
        return pack.files.all { spec ->
            val file = File(dir, spec.localName)
            file.isFile && file.length() == spec.expectedBytes
        }
    }

    fun installedSizeBytes(context: Context, pack: OcrLanguagePack = OcrLanguagePack.LATIN): Long {
        val dir = modelDir(context, pack)
        if (!isValidModelDir(dir, pack)) return 0L
        return pack.files.sumOf { File(dir, it.localName).length() }
    }

    fun deleteModel(context: Context, pack: OcrLanguagePack = OcrLanguagePack.LATIN) {
        val base = File(context.filesDir, DIR_NAME)
        File(base, pack.id).deleteRecursively()
        File(base, "${pack.id}.staging").deleteRecursively()
        _state.value = OcrDownloadState.Idle
    }

    suspend fun downloadAndInstall(
        context: Context,
        httpClient: OkHttpClient,
        pack: OcrLanguagePack = OcrLanguagePack.LATIN,
    ): Boolean = downloadMutex.withLock {
        withContext(Dispatchers.IO) {
            if (!isSupportedOnDevice()) {
                return@withContext false
            }
            if (isInstalled(context, pack)) {
                _state.value = OcrDownloadState.Installed(installedSizeBytes(context, pack))
                return@withContext true
            }
            val base = File(context.filesDir, DIR_NAME).apply { mkdirs() }
            val stagingDir = File(base, "${pack.id}.staging").apply { mkdirs() }
            val targetDir = modelDir(context, pack)
            val totalExpected = pack.totalExpectedBytes

            try {
                var completedBytes = 0L
                for (spec in pack.files) {
                    val existing = File(stagingDir, spec.localName)
                    if (isVerifiedFile(existing, spec)) {
                        completedBytes += existing.length()
                    }
                }
                _state.value = OcrDownloadState.Downloading(completedBytes, totalExpected)

                val buf = ByteArray(64 * 1024)
                var lastEmit = 0L

                for (spec in pack.files) {
                    val destFile = File(stagingDir, spec.localName)
                    if (isVerifiedFile(destFile, spec)) {
                        continue
                    }
                    destFile.delete()
                    val partFile = File(stagingDir, "${spec.localName}.part")
                    partFile.delete()
                    val request = Request.Builder()
                        .url(MODEL_BASE_URL + spec.remotePath)
                        .header("User-Agent", "Kotatsu-Redo")
                        .build()
                    httpClient.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) {
                            throw IOException("HTTP ${response.code} (${spec.localName})")
                        }
                        val body = response.body ?: throw IOException("Empty response (${spec.localName})")
                        val digest = MessageDigest.getInstance("SHA-256")
                        var fileRead = 0L
                        body.byteStream().use { input ->
                            FileOutputStream(partFile).use { output ->
                                while (true) {
                                    val n = input.read(buf)
                                    if (n <= 0) break
                                    output.write(buf, 0, n)
                                    digest.update(buf, 0, n)
                                    fileRead += n
                                    val now = System.currentTimeMillis()
                                    if (now - lastEmit >= 100L) {
                                        lastEmit = now
                                        _state.value = OcrDownloadState.Downloading(
                                            bytesRead = (completedBytes + fileRead).coerceAtMost(totalExpected),
                                            totalBytes = totalExpected,
                                        )
                                    }
                                }
                            }
                        }
                        if (fileRead != spec.expectedBytes) {
                            partFile.delete()
                            throw IOException("Size mismatch for ${spec.localName}: expected ${spec.expectedBytes}, got $fileRead")
                        }
                        val actualHash = digest.digest().toHexStringLower()
                        if (!actualHash.equals(spec.sha256, ignoreCase = true)) {
                            partFile.delete()
                            throw IOException("Checksum mismatch for ${spec.localName}")
                        }
                        if (!partFile.renameTo(destFile)) {
                            partFile.copyTo(destFile, overwrite = true)
                            partFile.delete()
                        }
                        completedBytes += fileRead
                        _state.value = OcrDownloadState.Downloading(
                            bytesRead = completedBytes.coerceAtMost(totalExpected),
                            totalBytes = totalExpected,
                        )
                    }
                }

                if (!isValidModelDir(stagingDir, pack)) {
                    throw IOException("Incomplete OCR model download")
                }

                targetDir.deleteRecursively()
                if (!stagingDir.renameTo(targetDir)) {
                    stagingDir.copyRecursively(targetDir, overwrite = true)
                    stagingDir.deleteRecursively()
                }
                val size = installedSizeBytes(context, pack)
                _state.value = OcrDownloadState.Installed(size)
                true
            } catch (e: CancellationException) {
                _state.value = OcrDownloadState.Idle
                throw e
            } catch (e: Exception) {
                _state.value = OcrDownloadState.Failed(e.message ?: "Download failed")
                false
            }
        }
    }

    internal fun isVerifiedFile(file: File, spec: OcrModelFileSpec): Boolean {
        if (!file.isFile || file.length() != spec.expectedBytes) return false
        return computeSha256(file).equals(spec.sha256, ignoreCase = true)
    }

    internal fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(16 * 1024)
        FileInputStream(file).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().toHexStringLower()
    }

    private fun ByteArray.toHexStringLower(): String {
        val chars = CharArray(size * 2)
        val hex = "0123456789abcdef"
        for (i in indices) {
            val v = this[i].toInt() and 0xFF
            chars[i * 2] = hex[v ushr 4]
            chars[i * 2 + 1] = hex[v and 0x0F]
        }
        return String(chars)
    }
}
