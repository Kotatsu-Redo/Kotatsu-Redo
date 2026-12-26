package org.koitharu.kotatsu.settings

import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.ZoomMode
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.ReaderAnimation
import org.koitharu.kotatsu.core.prefs.ReaderBackground
import org.koitharu.kotatsu.core.prefs.ReaderControl
import org.koitharu.kotatsu.core.prefs.ReaderMode
import org.koitharu.kotatsu.core.ui.BasePreferenceFragment
import org.koitharu.kotatsu.core.util.ext.setDefaultValueCompat
import org.koitharu.kotatsu.core.util.ext.viewLifecycleScope
import org.koitharu.kotatsu.parsers.util.mapToSet
import org.koitharu.kotatsu.parsers.util.names
import org.koitharu.kotatsu.reader.ocr.OcrDownloadState
import org.koitharu.kotatsu.reader.ocr.OcrEngine
import org.koitharu.kotatsu.reader.ocr.OcrLanguagePack
import org.koitharu.kotatsu.reader.ocr.OcrModelManager
import org.koitharu.kotatsu.reader.ocr.PageTranslationCache
import org.koitharu.kotatsu.settings.utils.MultiSummaryProvider
import org.koitharu.kotatsu.settings.utils.PercentSummaryProvider
import org.koitharu.kotatsu.settings.utils.SliderPreference
import javax.inject.Inject
import kotlin.math.roundToInt

@AndroidEntryPoint
class ReaderSettingsFragment :
	BasePreferenceFragment(R.string.reader_settings),
	SharedPreferences.OnSharedPreferenceChangeListener {

	@Inject
	@BaseHttpClient
	lateinit var httpClient: OkHttpClient

	private var ocrDownloadJob: Job? = null

	override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
		addPreferencesFromResource(R.xml.pref_reader)
		findPreference<ListPreference>(AppSettings.KEY_READER_MODE)?.run {
			entryValues = ReaderMode.entries.names()
			setDefaultValueCompat(ReaderMode.STANDARD.name)
		}
		findPreference<ListPreference>(AppSettings.KEY_READER_ORIENTATION)?.run {
			entryValues = arrayOf(
				ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED.toString(),
				ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR.toString(),
				ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT.toString(),
				ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE.toString(),
			)
			setDefaultValueCompat(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED.toString())
		}
		findPreference<MultiSelectListPreference>(AppSettings.KEY_READER_CONTROLS)?.run {
			entryValues = ReaderControl.entries.names()
			setDefaultValueCompat(ReaderControl.DEFAULT.mapToSet { it.name })
			summaryProvider = MultiSummaryProvider(R.string.none)
		}
		findPreference<ListPreference>(AppSettings.KEY_READER_BACKGROUND)?.run {
			entryValues = ReaderBackground.entries.names()
			setDefaultValueCompat(ReaderBackground.DEFAULT.name)
		}
		findPreference<ListPreference>(AppSettings.KEY_READER_ANIMATION)?.run {
			entryValues = ReaderAnimation.entries.names()
			setDefaultValueCompat(ReaderAnimation.DEFAULT.name)
		}
		findPreference<ListPreference>(AppSettings.KEY_ZOOM_MODE)?.run {
			entryValues = ZoomMode.entries.names()
			setDefaultValueCompat(ZoomMode.FIT_CENTER.name)
		}
		findPreference<MultiSelectListPreference>(AppSettings.KEY_READER_CROP)?.run {
			summaryProvider = MultiSummaryProvider(R.string.disabled)
		}
		findPreference<SliderPreference>(AppSettings.KEY_WEBTOON_ZOOM_OUT)?.summaryProvider = PercentSummaryProvider()
		updateReaderModeDependency()
		updateOcrModelPreference()
		updateOcrAiPreference()
	}

	override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
		super.onViewCreated(view, savedInstanceState)
		settings.subscribe(this)
		viewLifecycleScope.launch {
			OcrModelManager.state.collectLatest { state ->
				updateOcrModelPreference(state)
			}
		}
	}

	override fun onDestroyView() {
		settings.unsubscribe(this)
		super.onDestroyView()
	}

	override fun onPreferenceTreeClick(preference: Preference): Boolean {
		return when (preference.key) {
			AppSettings.KEY_READER_TAP_ACTIONS -> {
				router.openReaderTapGridSettings()
				true
			}

			AppSettings.KEY_ERASE_TUTORIAL -> {
				settings.reopenTip(AppSettings.TIP_ERASE_TUTORIAL)
				Snackbar.make(listView, R.string.erase_tutorial_again_done, Snackbar.LENGTH_SHORT).show()
				true
			}

			AppSettings.KEY_OCR_MODEL_PACK -> {
				onOcrModelPreferenceClick()
				true
			}

			AppSettings.KEY_OCR_AI_CONFIG -> {
				showOcrAiConfigDialog()
				true
			}

			else -> super.onPreferenceTreeClick(preference)
		}
	}

	override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
		when (key) {
			AppSettings.KEY_READER_MODE -> updateReaderModeDependency()
			AppSettings.KEY_OCR_AI_BASE_URL,
			AppSettings.KEY_OCR_AI_MODEL,
			AppSettings.KEY_OCR_AI_API_KEY,
			AppSettings.KEY_OCR_AI_ENABLED -> {
				PageTranslationCache.clear()
				updateOcrAiPreference()
			}
		}
	}

	private fun updateReaderModeDependency() {
		findPreference<Preference>(AppSettings.KEY_READER_MODE_DETECT)?.run {
			isEnabled = settings.defaultReaderMode != ReaderMode.WEBTOON
		}
	}

	private fun updateOcrModelPreference(state: OcrDownloadState = OcrModelManager.state.value) {
		val pref = findPreference<Preference>(AppSettings.KEY_OCR_MODEL_PACK) ?: return
		val ctx = context ?: return
		val pack = OcrLanguagePack.LATIN
		if (!OcrModelManager.isSupportedOnDevice()) {
			pref.isEnabled = false
			pref.setSummary(R.string.ocr_model_unsupported)
			return
		}
		pref.isEnabled = true
		pref.summary = when {
			state is OcrDownloadState.Downloading -> {
				val readMb = state.bytesRead / (1024f * 1024f)
				val totalMb = (state.totalBytes / (1024f * 1024f)).coerceAtLeast(0.1f)
				getString(R.string.ocr_model_downloading, readMb, totalMb)
			}

			OcrModelManager.isInstalled(ctx, pack) -> {
				val sizeMb = OcrModelManager.installedSizeBytes(ctx, pack) / (1024f * 1024f)
				getString(R.string.ocr_model_summary_installed, sizeMb)
			}

			else -> getString(R.string.ocr_model_summary_not_installed, pack.approxDownloadMb)
		}
	}

	private fun onOcrModelPreferenceClick() {
		val ctx = context ?: return
		val pack = OcrLanguagePack.LATIN
		if (!OcrModelManager.isSupportedOnDevice()) {
			Snackbar.make(listView, R.string.ocr_model_unsupported, Snackbar.LENGTH_SHORT).show()
			return
		}
		if (ocrDownloadJob?.isActive == true) {
			return
		}
		if (OcrModelManager.isInstalled(ctx, pack)) {
			val sizeMb = OcrModelManager.installedSizeBytes(ctx, pack) / (1024f * 1024f)
			MaterialAlertDialogBuilder(ctx)
				.setTitle(R.string.ocr_model_title)
				.setMessage(getString(R.string.ocr_model_delete_confirm, sizeMb))
				.setPositiveButton(R.string.remove) { _, _ ->
					viewLifecycleScope.launch {
						OcrEngine.release()
						OcrModelManager.deleteModel(ctx.applicationContext, pack)
						updateOcrModelPreference()
						Snackbar.make(listView, R.string.ocr_model_deleted, Snackbar.LENGTH_SHORT).show()
					}
				}
				.setNegativeButton(android.R.string.cancel, null)
				.show()
		} else {
			ocrDownloadJob = viewLifecycleScope.launch {
				val ok = OcrModelManager.downloadAndInstall(ctx.applicationContext, httpClient, pack)
				if (!isAdded) return@launch
				updateOcrModelPreference()
				if (ok) {
					Snackbar.make(listView, R.string.ocr_model_installed_toast, Snackbar.LENGTH_SHORT).show()
				} else {
					val reason = (OcrModelManager.state.value as? OcrDownloadState.Failed)?.message.orEmpty()
					Snackbar.make(
						listView,
						getString(R.string.ocr_model_download_failed, reason),
						Snackbar.LENGTH_LONG,
					).show()
				}
			}
		}
	}

	private fun updateOcrAiPreference() {
		val pref = findPreference<Preference>(AppSettings.KEY_OCR_AI_CONFIG) ?: return
		val model = settings.ocrAiModel.trim()
		val url = settings.ocrAiBaseUrl.trim()
		pref.summary = if (model.isNotEmpty() && url.isNotEmpty()) {
			val host = url.substringAfter("://").substringBefore('/')
			getString(R.string.ocr_ai_config_summary_set, model, host)
		} else {
			getString(R.string.ocr_ai_config_summary_empty)
		}
	}

	private fun showOcrAiConfigDialog() {
		val ctx = context ?: return
		val density = ctx.resources.displayMetrics.density
		val padH = (20 * density).roundToInt()
		val padV = (8 * density).roundToInt()

		val urlInput = EditText(ctx).apply {
			setHint(R.string.ocr_ai_base_url_hint)
			inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
			setText(settings.ocrAiBaseUrl)
		}
		val modelInput = EditText(ctx).apply {
			setHint(R.string.ocr_ai_model_hint)
			inputType = InputType.TYPE_CLASS_TEXT
			setText(settings.ocrAiModel)
		}
		val keyInput = EditText(ctx).apply {
			setHint(R.string.ocr_ai_api_key_hint)
			inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
			setText(settings.ocrAiApiKey)
		}

		val presetRow = LinearLayout(ctx).apply {
			orientation = LinearLayout.HORIZONTAL
			layoutParams = LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.MATCH_PARENT,
				LinearLayout.LayoutParams.WRAP_CONTENT,
			).apply { bottomMargin = (8 * density).roundToInt() }
		}
		val presets = listOf(
			Triple("Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-2.5-flash"),
			Triple("OpenAI", "https://api.openai.com/v1", "gpt-4o-mini"),
			Triple("Groq", "https://api.groq.com/openai/v1", "llama-3.3-70b-versatile"),
			Triple("Ollama", "http://127.0.0.1:11434/v1", "qwen2.5:7b"),
		)
		for ((label, presetUrl, presetModel) in presets) {
			val btn = MaterialButton(
				ctx,
				null,
				com.google.android.material.R.attr.materialButtonOutlinedStyle,
			).apply {
				text = label
				minWidth = 0
				minimumWidth = 0
				setPadding((8 * density).roundToInt(), 0, (8 * density).roundToInt(), 0)
				setOnClickListener {
					urlInput.setText(presetUrl)
					modelInput.setText(presetModel)
				}
				layoutParams = LinearLayout.LayoutParams(
					0,
					LinearLayout.LayoutParams.WRAP_CONTENT,
					1f,
				).apply { marginEnd = (4 * density).roundToInt() }
			}
			presetRow.addView(btn)
		}

		val container = LinearLayout(ctx).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(padH, padV, padH, 0)
			addView(presetRow)
			addView(urlInput)
			addView(modelInput)
			addView(keyInput)
		}

		MaterialAlertDialogBuilder(ctx)
			.setTitle(R.string.ocr_ai_config_title)
			.setView(container)
			.setPositiveButton(android.R.string.ok) { _, _ ->
				settings.ocrAiBaseUrl = urlInput.text?.toString()?.trim().orEmpty()
				settings.ocrAiModel = modelInput.text?.toString()?.trim().orEmpty()
				settings.ocrAiApiKey = keyInput.text?.toString()?.trim().orEmpty()
				PageTranslationCache.clear()
				updateOcrAiPreference()
				Snackbar.make(listView, R.string.ocr_ai_saved, Snackbar.LENGTH_SHORT).show()
			}
			.setNegativeButton(android.R.string.cancel, null)
			.show()
	}
}
