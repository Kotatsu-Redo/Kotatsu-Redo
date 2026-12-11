package org.koitharu.kotatsu.reader.text

import java.util.Locale

/** What the reader needs to know of a book beyond its text: the language it is written in, and how its pages run. */
data class TextBookInfo(
	/** A language tag as the book or the source gives it (`ja`, `en-US`, `zh_CN`), or null when nothing says. */
	val language: String?,
	/** The package file's `page-progression-direction="rtl"`: the book is turned from the right. */
	val pageProgressionRtl: Boolean = false,
)

/** Languages by their tags. Pure, so that it can be tested on the JVM. */
object TextLanguages {

	private val CJK = setOf("zh", "ja", "ko", "zho", "chi", "jpn", "kor", "yue", "cmn", "wuu")
	private val UNDETERMINED = setOf("und", "zxx", "mul", "mis", "na")

	private val STOPWORDS: Map<String, Set<String>> = mapOf(
		"en" to setOf("the", "and", "that", "with", "was", "for", "his", "her", "said", "they", "from", "have", "not", "you", "she", "him", "this", "were", "their", "would", "there", "been", "into", "could", "what"),
		"fr" to setOf("les", "des", "une", "est", "dans", "pour", "pas", "qui", "sur", "avec", "mais", "vous", "nous", "elle", "tout", "sont", "plus", "comme", "cette", "leur", "était", "aux", "fait", "aussi", "sans"),
		"es" to setOf("los", "las", "una", "que", "por", "con", "para", "del", "pero", "como", "más", "está", "sus", "todo", "esta", "cuando", "entre", "había", "ella", "ellos", "donde", "sobre", "muy", "también"),
		"de" to setOf("der", "die", "das", "und", "nicht", "ich", "ein", "eine", "mit", "sich", "auf", "für", "ist", "war", "dem", "den", "des", "von", "sie", "auch", "noch", "nach", "aber", "aus", "wie"),
		"pt" to setOf("não", "uma", "com", "por", "para", "mais", "como", "mas", "dos", "das", "ele", "ela", "isso", "está", "seu", "sua", "pelo", "pela", "estava", "muito", "também", "quando", "entre", "depois"),
		"it" to setOf("che", "non", "una", "per", "con", "sono", "della", "delle", "gli", "più", "come", "anche", "era", "suo", "sua", "nella", "dalla", "questo", "questa", "tutto", "aveva", "dopo", "però"),
		"nl" to setOf("het", "een", "van", "dat", "niet", "met", "voor", "zijn", "maar", "ook", "naar", "hij", "zij", "aan", "werd", "nog", "uit", "had", "door", "over", "haar", "toen", "alleen"),
		"pl" to setOf("nie", "się", "jest", "ale", "jak", "tylko", "przez", "jego", "jej", "były", "który", "która", "oraz", "tego", "tym", "było", "była", "wszystko", "przed", "bardzo", "kiedy"),
		"tr" to setOf("bir", "için", "olarak", "değil", "ama", "daha", "gibi", "kadar", "çok", "sonra", "olan", "olan", "ben", "sen", "onun", "bunu", "şimdi", "ancak", "bile", "her"),
		"id" to setOf("yang", "dan", "dengan", "untuk", "tidak", "dari", "ini", "itu", "pada", "adalah", "dalam", "akan", "juga", "oleh", "sudah", "mereka", "tetapi", "karena", "atau", "saat"),
	)

	/** The language part of a tag, lower case: `en` for `en-US` and `EN_us`; null for a tag that says nothing. */
	fun primary(tag: String?): String? {
		val clean = tag?.trim().orEmpty().replace('_', '-')
		val primary = clean.substringBefore('-').lowercase(Locale.ROOT)
		return primary.takeIf { it.isNotEmpty() && it.all { c -> c in 'a'..'z' } }
	}

	/** Like [primary], but also drops placeholder tags like `und` / `zxx` / `mul` / `na`. */
	fun validLanguage(tag: String?): String? = primary(tag)?.takeUnless { it in UNDETERMINED }

	/** Chinese, Japanese and Korean are counted in characters, not words, and are the ones set vertically. */
	fun isCjk(tag: String?): Boolean = primary(tag) in CJK

	/**
	 * Lightweight script + stopword detector for book text so Read Aloud speaks in the language
	 * of the book itself rather than the user's app UI locale. Returns null when text is too short
	 * or ambiguous.
	 */
	fun detectFromText(sample: CharSequence?): String? {
		if (sample.isNullOrBlank()) return null
		val limit = sample.length.coerceAtMost(2400)
		var kana = 0
		var hangul = 0
		var arabic = 0
		var greek = 0
		var devanagari = 0
		var cyrillic = 0
		var ukrainianMarks = 0
		var vietnameseMarks = 0
		for (i in 0 until limit) {
			val ch = sample[i]
			when {
				ch in '\u3040'..'\u30FF' -> kana++
				ch in '\uAC00'..'\uD7AF' || ch in '\u1100'..'\u11FF' -> hangul++
				ch in '\u0600'..'\u06FF' -> arabic++
				ch in '\u0370'..'\u03FF' -> greek++
				ch in '\u0900'..'\u097F' -> devanagari++
				ch in '\u0400'..'\u04FF' -> {
					cyrillic++
					if (ch in "іїєґІЇЄҐ") ukrainianMarks++
				}
				ch in '\u1EA0'..'\u1EF9' || ch in "ăâđêôơưĂÂĐÊÔƠƯ" -> vietnameseMarks++
			}
		}
		if (kana >= 3) return "ja"
		if (hangul >= 3) return "ko"
		if (arabic >= 5) return "ar"
		if (greek >= 5) return "el"
		if (devanagari >= 5) return "hi"
		if (cyrillic >= 5) return if (ukrainianMarks >= 2) "uk" else "ru"
		if (vietnameseMarks >= 4) return "vi"

		val scores = HashMap<String, Int>(STOPWORDS.size)
		val word = StringBuilder(16)
		fun flushWord() {
			if (word.length >= 2) {
				val w = word.toString().lowercase(Locale.ROOT)
				for ((lang, set) in STOPWORDS) {
					if (w in set) {
						scores[lang] = (scores[lang] ?: 0) + 1
					}
				}
			}
			word.setLength(0)
		}
		for (i in 0 until limit) {
			val ch = sample[i]
			if (ch.isLetter()) {
				word.append(ch)
			} else {
				flushWord()
			}
		}
		flushWord()

		var bestLang: String? = null
		var bestScore = 0
		var secondScore = 0
		for ((lang, score) in scores) {
			if (score > bestScore) {
				secondScore = bestScore
				bestScore = score
				bestLang = lang
			} else if (score > secondScore) {
				secondScore = score
			}
		}
		if (bestLang == null || bestScore < 3) return null
		if (secondScore > 0 && bestScore * 2 < secondScore * 3 && bestScore - secondScore < 3) return null
		return bestLang
	}

	/**
	 * Resolves the speech language for a book/chapter without ever falling back to the app UI locale.
	 * Prefers clear detection from the book's actual chapter text, then book/chapter/source metadata,
	 * and finally `"na"` (Supertonic 3 language-agnostic mode).
	 */
	fun resolveForSpeech(
		bookLanguage: String?,
		chapterLanguage: String?,
		sourceLanguage: String?,
		chapterTextSample: CharSequence?,
	): String = detectFromText(chapterTextSample)
		?: validLanguage(bookLanguage)
		?: validLanguage(chapterLanguage)
		?: validLanguage(sourceLanguage)
		?: "na"
}

object TextDirections {

	/**
	 * Whether the package of the book asks for vertical text: it is turned from the right and written in a language
	 * that is set vertically. A book that turns from the right in Arabic or Hebrew is still horizontal.
	 */
	fun bookAsksVertical(info: TextBookInfo?): Boolean = info != null && info.pageProgressionRtl && TextLanguages.isCjk(info.language)
}
