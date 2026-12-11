package org.koitharu.kotatsu.reader.text

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.color.MaterialColors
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
	) {
		val query = rawText.trim().take(500)
		if (query.isEmpty()) return

		val binding = SheetTextLookupBinding.inflate(LayoutInflater.from(activity))
		val dialog = BottomSheetDialog(activity)
		dialog.setContentView(binding.root)

		var currentMode = mode
		var copyPayload = query
		var fetchJob: Job? = null

		binding.textWord.text = query
		binding.toggleMode.check(if (mode == Mode.DEFINE) R.id.button_mode_define else R.id.button_mode_translate)

		fun runLookup(targetMode: Mode) {
			currentMode = targetMode
			fetchJob?.cancel()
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
							val targetLang = Locale.getDefault().language.ifBlank { "en" }
							val tr = withContext(Dispatchers.IO) { fetchStructuredTranslation(httpClient, query, targetLang) }
							if (!dialog.isShowing || activity.isFinishing) return@launch
							binding.layoutLoading.isVisible = false
							if (tr != null) {
								renderTranslation(activity, binding.containerResult, tr)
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

		binding.toggleMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
			if (!isChecked) return@addOnButtonCheckedListener
			val next = if (checkedId == R.id.button_mode_define) Mode.DEFINE else Mode.TRANSLATE
			if (next != currentMode) {
				runLookup(next)
			}
		}
		binding.buttonCopy.setOnClickListener {
			val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
			cm?.setPrimaryClip(ClipData.newPlainText(query, copyPayload))
			Toast.makeText(activity, R.string.text_reader_copied, Toast.LENGTH_SHORT).show()
		}
		binding.buttonExternal.setOnClickListener {
			dialog.dismiss()
			openExternalLookup(activity, query)
		}
		dialog.setOnDismissListener { fetchJob?.cancel() }
		dialog.show()
		runLookup(mode)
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

	private fun renderTranslation(context: Context, container: LinearLayout, tr: TranslationEntry) {
		val density = context.resources.displayMetrics.density
		val onSurface = MaterialColors.getColor(container, com.google.android.material.R.attr.colorOnSurface)
		val onSec = MaterialColors.getColor(container, com.google.android.material.R.attr.colorOnSecondaryContainer)

		if (!tr.detectedLang.isNullOrBlank()) {
			val badge = TextView(context).apply {
				text = "${tr.detectedLang.uppercase(Locale.ROOT)} → ${tr.targetLang.uppercase(Locale.ROOT)}"
				setBackgroundResource(R.drawable.bg_text_pill)
				setTextColor(onSec)
				setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
				setTypeface(typeface, Typeface.BOLD)
				layoutParams = LinearLayout.LayoutParams(
					ViewGroup.LayoutParams.WRAP_CONTENT,
					ViewGroup.LayoutParams.WRAP_CONTENT,
				).apply { bottomMargin = (10 * density).roundToInt() }
			}
			container.addView(badge)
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
