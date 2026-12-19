package org.koitharu.kotatsu.reader.ui.ocr

import android.graphics.RectF
import android.view.Gravity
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
import org.koitharu.kotatsu.reader.ocr.OcrDownloadState
import org.koitharu.kotatsu.reader.ocr.OcrEngine
import org.koitharu.kotatsu.reader.ocr.OcrLanguagePack
import org.koitharu.kotatsu.reader.ocr.OcrModelManager
import org.koitharu.kotatsu.reader.ocr.PageRegionCropper
import org.koitharu.kotatsu.reader.text.TextLookupHelper
import org.koitharu.kotatsu.reader.ui.erase.ErasePageTarget
import kotlin.math.roundToInt

/**
 * Coordinates on-demand speech-bubble OCR in [org.koitharu.kotatsu.reader.ui.ReaderActivity]:
 * checks/downloads the FOSS ONNX model pack when needed, captures the selected screen region,
 * crops the underlying page image via [PageRegionCropper], runs [OcrEngine], and hands the
 * recognized text to [TextLookupHelper].
 */
class OcrCaptureController(
    private val activity: AppCompatActivity,
    private val overlay: OcrOverlayView,
    private val httpClient: OkHttpClient,
    private val settings: AppSettings,
    private val host: Host,
) : OcrOverlayView.Listener {

    interface Host {
        fun findPageTarget(rawX: Float, rawY: Float): ErasePageTarget?
        fun onCaptureStarted()
        fun showOcrMessage(@StringRes messageRes: Int)
        fun showOcrMessage(message: CharSequence)
    }

    private var ocrJob: Job? = null
    private var downloadJob: Job? = null

    init {
        overlay.listener = this
    }

    val isActive: Boolean
        get() = overlay.isActive

    fun startCapture() {
        if (!OcrModelManager.isSupportedOnDevice()) {
            host.showOcrMessage(R.string.ocr_model_unsupported)
            return
        }
        val pack = OcrLanguagePack.LATIN
        if (!OcrModelManager.isInstalled(activity, pack)) {
            promptModelDownload(pack)
            return
        }
        host.onCaptureStarted()
        overlay.startCapture()
    }

    fun onBackPressed() {
        ocrJob?.cancel()
        overlay.cancelCapture()
    }

    fun cancelAll() {
        ocrJob?.cancel()
        downloadJob?.cancel()
        overlay.dismiss()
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

    override fun onCaptureCancelled() {
        ocrJob?.cancel()
    }

    private fun findTargetForRect(rect: RectF): ErasePageTarget? {
        return host.findPageTarget(rect.centerX(), rect.centerY())
            ?: host.findPageTarget(rect.left + rect.width() * 0.25f, rect.top + rect.height() * 0.25f)
            ?: host.findPageTarget(rect.right - rect.width() * 0.25f, rect.bottom - rect.height() * 0.25f)
    }

    private fun promptModelDownload(pack: OcrLanguagePack) {
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.ocr_model_download_title)
            .setMessage(activity.getString(R.string.ocr_model_download_message, pack.approxDownloadMb))
            .setPositiveButton(R.string.download) { _, _ ->
                startModelDownload(pack)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun startModelDownload(pack: OcrLanguagePack) {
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
                    host.onCaptureStarted()
                    overlay.startCapture()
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
}
