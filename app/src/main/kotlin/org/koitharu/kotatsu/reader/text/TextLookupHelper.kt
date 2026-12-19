package org.koitharu.kotatsu.reader.text

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.databinding.SheetTextLookupBinding
import org.koitharu.kotatsu.reader.ocr.OcrPostProcessor
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Material 3 bottom sheet for instant Dictionary ("Define") and Translation ("Translate") lookup
 * on selected text, with live mode toggle, phonetic pill, copy button, and `ACTION_PROCESS_TEXT` fallback.
 */
object TextLookupHelper {

	enum class Mode { DEFINE, TRANSLATE }

	private data class DictionaryEntry(
		val word: String,
		val phonetic: String?,
		val sections: List<MeaningSection>,
	)

	private data class MeaningSection(
		val partOfSpeech: String,
		val items: List<Pair<String, String?>>,
	)

	private data class TranslationEntry(
		val translated: String,
		val detectedLang: String?,
		val targetLang: String,
	)

	fun show(
		activity: AppCompatActivity,
		httpClient: OkHttpClient,
		mode: Mode,
		rawText: String,
		targetLanguage: String? = null,
		allowEdit: Boolean = false,
		onCaptureAnother: (() -> Unit)? = null,
		onTargetLanguageChanged: ((String) -> Unit)? = null,
	) {
		val initialQuery = rawText.trim().take(500)
		if (initialQuery.isEmpty()) return

		val binding = SheetTextLookupBinding.inflate(LayoutInflater.from(activity))
		val dialog = BottomSheetDialog(activity)
		dialog.setContentView(binding.root)

		var fullQuery = initialQuery
		var activeQuery = initialQuery
		var currentMode = mode
		var copyPayload = initialQuery
		var fetchJob: Job? = null
		var suppressToggleCallback = false
		var configuredTargetLang = targetLanguage.orEmpty()
		var resolvedTargetLang = resolveTargetLanguage(configuredTargetLang)

		binding.buttonEdit.isVisible = allowEdit
		binding.buttonCaptureAnother.isVisible = onCaptureAnother != null

		fun renderHeaderQuery() {
			val tokens = OcrPostProcessor.tokenizeWords(activeQuery)
			val wordCount = tokens.count { it.isWord }
			val isFocusedSubWord = activeQuery != fullQuery
			binding.buttonFullSentence.isVisible = isFocusedSubWord
			binding.textTapHint.isVisible = !isFocusedSubWord && wordCount > 1

			if (wordCount > 1) {
				val span = SpannableString(activeQuery)
				val linkColor = MaterialColors.getColor(
					binding.textWord,
					com.google.android.material.R.attr.colorOnSurface,
				)
				for (token in tokens) {
					if (!token.isWord) continue
					span.setSpan(
						object : ClickableSpan() {
							override fun onClick(widget: View) {
								activeQuery = token.text
								renderHeaderQuery()
								suppressToggleCallback = true
								binding.toggleMode.check(R.id.button_mode_define)
								suppressToggleCallback = false
								currentMode = Mode.DEFINE
								binding.textWord.tag?.let { (it as Runnable).run() }
							}

							override fun updateDrawState(ds: TextPaint) {
								ds.color = linkColor
								ds.isUnderlineText = true
							}
						},
						token.start,
						token.end,
						Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
					)
				}
				binding.textWord.setTextIsSelectable(false)
				binding.textWord.text = span
				binding.textWord.movementMethod = LinkMovementMethod.getInstance()
				binding.textWord.highlightColor = android.graphics.Color.TRANSPARENT
			} else {
				binding.textWord.movementMethod = null
				binding.textWord.text = activeQuery
				binding.textWord.setTextIsSelectable(true)
			}
		}

		fun runLookup(targetMode: Mode) {
			currentMode = targetMode
			fetchJob?.cancel()
			val query = activeQuery
			// Until this mode answers, Copy gives the words themselves, not the other mode's answer
			copyPayload = query
			binding.textPhonetic.isVisible = false
			binding.layoutLoading.isVisible = true
			binding.scrollResult.isVisible = false
			binding.textError.isVisible = false
			binding.containerResult.removeAllViews()

			fetchJob = activity.lifecycleScope.launch {
				try {
					when (targetMode) {
						Mode.DEFINE -> {
							val entry = withContext(Dispatchers.IO) { fetchStructuredDefinition(httpClient, query) }
							if (!dialog.isShowing || activity.isFinishing) return@launch
							binding.layoutLoading.isVisible = false
							if (entry != null) {
								if (!entry.phonetic.isNullOrBlank()) {
									binding.textPhonetic.text = entry.phonetic
									binding.textPhonetic.isVisible = true
								}
								renderDefinition(activity, binding.containerResult, entry)
								copyPayload = buildPlainDefinition(entry)
								binding.scrollResult.isVisible = true
							} else {
								binding.textError.text = activity.getString(R.string.text_reader_lookup_empty, query.take(40))
								binding.textError.isVisible = true
							}
						}

						Mode.TRANSLATE -> {
							val tr = withContext(Dispatchers.IO) {
								fetchStructuredTranslation(httpClient, query, resolvedTargetLang)
							}
							if (!dialog.isShowing || activity.isFinishing) return@launch
							binding.layoutLoading.isVisible = false
							if (tr != null) {
								renderTranslation(activity, binding.containerResult, tr) {
									showTargetLanguagePicker(activity, configuredTargetLang) { chosen ->
										configuredTargetLang = chosen
										resolvedTargetLang = resolveTargetLanguage(chosen)
										onTargetLanguageChanged?.invoke(chosen)
										binding.textWord.tag?.let { (it as Runnable).run() }
									}
								}
								copyPayload = tr.translated
								binding.scrollResult.isVisible = true
							} else {
								binding.textError.setText(R.string.text_reader_lookup_error)
								binding.textError.isVisible = true
							}
						}
					}
				} catch (e: CancellationException) {
					throw e
				} catch (_: Exception) {
					if (!dialog.isShowing || activity.isFinishing) return@launch
					binding.layoutLoading.isVisible = false
					binding.textError.setText(R.string.text_reader_lookup_error)
					binding.textError.isVisible = true
				}
			}
		}

		binding.textWord.tag = Runnable { runLookup(currentMode) }
		renderHeaderQuery()
		suppressToggleCallback = true
		binding.toggleMode.check(if (mode == Mode.DEFINE) R.id.button_mode_define else R.id.button_mode_translate)
		suppressToggleCallback = false

		binding.buttonFullSentence.setOnClickListener {
			activeQuery = fullQuery
			renderHeaderQuery()
			suppressToggleCallback = true
			binding.toggleMode.check(R.id.button_mode_translate)
			suppressToggleCallback = false
			runLookup(Mode.TRANSLATE)
		}

		binding.buttonEdit.setOnClickListener {
			val density = activity.resources.displayMetrics.density
			val padH = (20 * density).roundToInt()
			val padV = (8 * density).roundToInt()
			val input = EditText(activity).apply {
				setText(fullQuery)
				setSelection(text.length)
			}
			val wrapper = FrameLayout(activity).apply {
				setPadding(padH, padV, padH, 0)
				addView(input)
			}
			MaterialAlertDialogBuilder(activity)
				.setTitle(R.string.ocr_edit_text)
				.setView(wrapper)
				.setPositiveButton(android.R.string.ok) { _, _ ->
					val edited = input.text?.toString()?.trim()?.take(500).orEmpty()
					if (edited.isNotEmpty() && edited != fullQuery) {
						fullQuery = edited
						activeQuery = edited
						renderHeaderQuery()
						runLookup(currentMode)
					}
				}
				.setNegativeButton(android.R.string.cancel, null)
				.show()
		}

		binding.toggleMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
			if (!isChecked || suppressToggleCallback) return@addOnButtonCheckedListener
			val next = if (checkedId == R.id.button_mode_define) Mode.DEFINE else Mode.TRANSLATE
			if (next != currentMode) {
				runLookup(next)
			}
		}
		binding.buttonCopy.setOnClickListener {
			val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
			cm?.setPrimaryClip(ClipData.newPlainText(activeQuery, copyPayload))
			Toast.makeText(activity, R.string.text_reader_copied, Toast.LENGTH_SHORT).show()
		}
		binding.buttonCaptureAnother.setOnClickListener {
			dialog.dismiss()
			onCaptureAnother?.invoke()
		}
		binding.buttonExternal.setOnClickListener {
			dialog.dismiss()
			openExternalLookup(activity, activeQuery)
		}
		dialog.setOnDismissListener { fetchJob?.cancel() }
		dialog.show()
		runLookup(mode)
	}

	internal fun resolveTargetLanguage(configured: String?): String {
		val custom = configured?.trim().orEmpty()
		if (custom.isNotEmpty()) return custom
		return Locale.getDefault().language.ifBlank { "en" }
	}

	private fun renderDefinition(context: Context, container: LinearLayout, entry: DictionaryEntry) {
		val density = context.resources.displayMetrics.density
		val onSurface = MaterialColors.getColor(container, com.google.android.material.R.attr.colorOnSurface)
		val muted = MaterialColors.getColor(container, com.google.android.material.R.attr.colorOnSurfaceVariant)
		val onSec = MaterialColors.getColor(container, com.google.android.material.R.attr.colorOnSecondaryContainer)

		entry.sections.forEachIndexed { sIdx, section ->
			if (section.partOfSpeech.isNotBlank()) {
				val badge = TextView(context).apply {
					text = section.partOfSpeech
					setBackgroundResource(R.drawable.bg_text_pill)
					setTextColor(onSec)
					setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
					setTypeface(typeface, Typeface.BOLD)
					layoutParams = LinearLayout.LayoutParams(
						ViewGroup.LayoutParams.WRAP_CONTENT,
						ViewGroup.LayoutParams.WRAP_CONTENT,
					).apply {
						topMargin = if (sIdx == 0) 0 else (14 * density).roundToInt()
						bottomMargin = (6 * density).roundToInt()
					}
				}
				container.addView(badge)
			}
			section.items.forEachIndexed { dIdx, (defText, example) ->
				val defView = TextView(context).apply {
					text = "${dIdx + 1}. $defText"
					setTextColor(onSurface)
					setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
					setLineSpacing(0f, 1.25f)
					setTextIsSelectable(true)
					layoutParams = LinearLayout.LayoutParams(
						ViewGroup.LayoutParams.MATCH_PARENT,
						ViewGroup.LayoutParams.WRAP_CONTENT,
					).apply { topMargin = (4 * density).roundToInt() }
				}
				container.addView(defView)
				if (!example.isNullOrBlank()) {
					val exView = TextView(context).apply {
						text = "“$example”"
						setTextColor(muted)
						setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
						setTypeface(Typeface.SERIF, Typeface.ITALIC)
						setPadding((14 * density).roundToInt(), (2 * density).roundToInt(), 0, (4 * density).roundToInt())
						layoutParams = LinearLayout.LayoutParams(
							ViewGroup.LayoutParams.MATCH_PARENT,
							ViewGroup.LayoutParams.WRAP_CONTENT,
						)
					}
					container.addView(exView)
				}
			}
		}
	}

	private fun renderTranslation(
		context: Context,
		container: LinearLayout,
		tr: TranslationEntry,
		onChangeTargetLanguage: () -> Unit,
	) {
		val density = context.resources.displayMetrics.density
		val onSurface = MaterialColors.getColor(container, com.google.android.material.R.attr.colorOnSurface)
		val muted = MaterialColors.getColor(container, com.google.android.material.R.attr.colorOnSurfaceVariant)
		val onSec = MaterialColors.getColor(container, com.google.android.material.R.attr.colorOnSecondaryContainer)

		val sourceLabel = tr.detectedLang?.uppercase(Locale.ROOT) ?: "AUTO"
		val targetLabel = tr.targetLang.uppercase(Locale.ROOT)
		val badge = TextView(context).apply {
			text = context.getString(R.string.ocr_lang_pair_badge, sourceLabel, targetLabel)
			setBackgroundResource(R.drawable.bg_text_pill)
			setTextColor(onSec)
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
			setTypeface(typeface, Typeface.BOLD)
			isClickable = true
			isFocusable = true
			setOnClickListener { onChangeTargetLanguage() }
			layoutParams = LinearLayout.LayoutParams(
				ViewGroup.LayoutParams.WRAP_CONTENT,
				ViewGroup.LayoutParams.WRAP_CONTENT,
			).apply { bottomMargin = (10 * density).roundToInt() }
		}
		container.addView(badge)

		val sameLang = !tr.detectedLang.isNullOrBlank() &&
			tr.detectedLang.substringBefore('-').equals(tr.targetLang.substringBefore('-'), ignoreCase = true)
		if (sameLang) {
			val hint = TextView(context).apply {
				setText(R.string.ocr_same_language_hint)
				setTextColor(muted)
				setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
				isClickable = true
				setOnClickListener { onChangeTargetLanguage() }
				layoutParams = LinearLayout.LayoutParams(
					ViewGroup.LayoutParams.MATCH_PARENT,
					ViewGroup.LayoutParams.WRAP_CONTENT,
				).apply { bottomMargin = (8 * density).roundToInt() }
			}
			container.addView(hint)
		}

		val body = TextView(context).apply {
			text = tr.translated
			setTextColor(onSurface)
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
			setLineSpacing(0f, 1.3f)
			setTextIsSelectable(true)
			layoutParams = LinearLayout.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT,
				ViewGroup.LayoutParams.WRAP_CONTENT,
			)
		}
		container.addView(body)
	}

	private fun showTargetLanguagePicker(
		activity: AppCompatActivity,
		currentValue: String,
		onSelected: (String) -> Unit,
	) {
		val entries = activity.resources.getStringArray(R.array.ocr_target_language_entries)
		val values = activity.resources.getStringArray(R.array.ocr_target_language_values)
		val checkedIdx = values.indexOfFirst { it.equals(currentValue, ignoreCase = true) }.coerceAtLeast(0)
		MaterialAlertDialogBuilder(activity)
			.setTitle(R.string.ocr_target_language)
			.setSingleChoiceItems(entries, checkedIdx) { dialog, which ->
				val chosen = values.getOrNull(which).orEmpty()
				dialog.dismiss()
				onSelected(chosen)
			}
			.setNegativeButton(android.R.string.cancel, null)
			.show()
	}

	private fun buildPlainDefinition(entry: DictionaryEntry): String {
		val sb = StringBuilder()
		if (entry.word.isNotBlank()) {
			sb.append(entry.word)
			if (!entry.phonetic.isNullOrBlank()) sb.append("  ").append(entry.phonetic)
			sb.append("\n\n")
		}
		for (s in entry.sections) {
			if (s.partOfSpeech.isNotBlank()) sb.append("[").append(s.partOfSpeech).append("]\n")
			for ((def, ex) in s.items) {
				sb.append("• ").append(def).append('\n')
				if (!ex.isNullOrBlank()) sb.append("  \"").append(ex).append("\"\n")
			}
			sb.append('\n')
		}
		return sb.toString().trim()
	}

	/** Pure parser for Free Dictionary API JSON, exposed for JVM unit tests. */
	internal fun parseDictionaryJson(json: String): String? = parseStructuredDictionaryJson(json)?.let(::buildPlainDefinition)

	private fun parseStructuredDictionaryJson(json: String): DictionaryEntry? {
		val root = runCatching { JSONArray(json) }.getOrNull() ?: return null
		if (root.length() == 0) return null
		val entry = root.optJSONObject(0) ?: return null
		val word = entry.optString("word").trim()
		val phonetic = entry.optString("phonetic").trim().ifBlank {
			val phonetics = entry.optJSONArray("phonetics")
			var found: String? = null
			if (phonetics != null) {
				for (i in 0 until phonetics.length()) {
					val t = phonetics.optJSONObject(i)?.optString("text")?.trim().orEmpty()
					if (t.isNotEmpty()) {
						found = t
						break
					}
				}
			}
			found
		}
		val meanings = entry.optJSONArray("meanings") ?: return null
		val sections = ArrayList<MeaningSection>()
		var count = 0
		for (i in 0 until meanings.length()) {
			val meaning = meanings.optJSONObject(i) ?: continue
			val pos = meaning.optString("partOfSpeech").trim()
			val defs = meaning.optJSONArray("definitions") ?: continue
			val items = ArrayList<Pair<String, String?>>()
			for (j in 0 until minOf(defs.length(), 3)) {
				val defObj = defs.optJSONObject(j) ?: continue
				val defText = defObj.optString("definition").trim()
				if (defText.isEmpty()) continue
				val example = defObj.optString("example").trim().ifBlank { null }
				items += defText to example
				count++
			}
			if (items.isNotEmpty()) {
				sections += MeaningSection(pos, items)
			}
		}
		return if (count > 0) DictionaryEntry(word, phonetic, sections) else null
	}

	/** Pure parser for Google Translate `single` API JSON, exposed for JVM unit tests. */
	internal fun parseTranslateJson(json: String): String? {
		val target = Locale.getDefault().language.ifBlank { "en" }
		val tr = parseStructuredTranslateJson(json, target) ?: return null
		return if (!tr.detectedLang.isNullOrBlank()) {
			"${tr.translated}\n\n(${tr.detectedLang.uppercase(Locale.ROOT)} → ${tr.targetLang.uppercase(Locale.ROOT)})"
		} else {
			tr.translated
		}
	}

	private fun parseStructuredTranslateJson(json: String, targetLang: String): TranslationEntry? {
		val root = runCatching { JSONArray(json) }.getOrNull() ?: return null
		val sentences = root.optJSONArray(0) ?: return null
		val sb = StringBuilder()
		for (i in 0 until sentences.length()) {
			val part = sentences.optJSONArray(i)?.optString(0).orEmpty()
			sb.append(part)
		}
		val translated = sb.toString().trim()
		if (translated.isEmpty()) return null
		val detectedLang = root.optString(2).trim().ifBlank { null }
		return TranslationEntry(translated, detectedLang, targetLang)
	}

	private fun fetchStructuredDefinition(httpClient: OkHttpClient, query: String): DictionaryEntry? {
		val cleanWord = query.trim().trim { !it.isLetterOrDigit() && it != '-' && it != '\'' }
			.substringBefore(' ')
		if (cleanWord.isEmpty()) return null
		val encoded = URLEncoder.encode(cleanWord, "UTF-8")
		runCatching {
			val req = Request.Builder()
				.url("https://api.dictionaryapi.dev/api/v2/entries/en/$encoded")
				.build()
			httpClient.newCall(req).execute().use { resp ->
				if (resp.isSuccessful) {
					parseStructuredDictionaryJson(resp.body.string())?.let { return it }
				}
			}
		}
		runCatching {
			val req = Request.Builder()
				.url("https://en.wiktionary.org/api/rest_v1/page/summary/$encoded")
				.header("User-Agent", "KotatsuRedo/1.0")
				.build()
			httpClient.newCall(req).execute().use { resp ->
				if (resp.isSuccessful) {
					val obj = JSONObject(resp.body.string())
					val extract = obj.optString("extract").trim()
					if (extract.isNotEmpty()) {
						return DictionaryEntry(
							word = obj.optString("title").ifBlank { cleanWord },
							phonetic = null,
							sections = listOf(MeaningSection("Wiktionary", listOf(extract to null))),
						)
					}
				}
			}
		}
		return null
	}

	private fun fetchStructuredTranslation(httpClient: OkHttpClient, text: String, targetLang: String): TranslationEntry? {
		val encoded = URLEncoder.encode(text, "UTF-8")
		val lang = URLEncoder.encode(targetLang, "UTF-8")
		val url = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=$lang&dt=t&q=$encoded"
		return runCatching {
			val req = Request.Builder().url(url).build()
			httpClient.newCall(req).execute().use { resp ->
				if (!resp.isSuccessful) return null
				parseStructuredTranslateJson(resp.body.string(), targetLang)
			}
		}.getOrNull()
	}

	private fun openExternalLookup(context: Context, text: String) {
		val processIntent = Intent(Intent.ACTION_PROCESS_TEXT).apply {
			type = "text/plain"
			putExtra(Intent.EXTRA_PROCESS_TEXT, text)
			putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
		}
		val chooser = Intent.createChooser(processIntent, null)
		try {
			context.startActivity(chooser)
		} catch (_: Exception) {
			val share = Intent(Intent.ACTION_SEND).apply {
				type = "text/plain"
				putExtra(Intent.EXTRA_TEXT, text)
			}
			runCatching { context.startActivity(Intent.createChooser(share, null)) }
		}
	}
}
