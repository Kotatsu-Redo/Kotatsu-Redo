package org.koitharu.kotatsu.scrobbling.common.domain

import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerManga
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pure, deterministic matcher that scores a local manga's title + alt titles against tracker
 * search candidates (or vice-versa when matching tracker entries to Kotatsu sources).
 */
object TrackerTitleMatcher {

	private val BRACKET_TAG_REGEX = Regex("\\s*[(\\[{【『「][^)\\]}】』」]{1,40}[)\\]}】』」]\\s*")
	private val APOSTROPHE_REGEX = Regex("['’`´]")
	private val AMPERSAND_REGEX = Regex("\\s*&\\s*")
	private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{Nd}]+")
	private val ALT_SPLIT_REGEX = Regex("[;|/\\n]+")
	private val LEADING_ARTICLE_REGEX = Regex("^(?:the|a|an)\\s+")
	private val TRAILING_EDITION_REGEX = Regex("\\s*[-–:]\\s*(?:official|colored|full color|remastered|s\\d+|season\\s*\\d+)\\s*$", RegexOption.IGNORE_CASE)

	private val JUNK_ALT_TITLES = setOf(
		"updating", "ongoing", "completed", "hiatus", "dropped", "cancelled", "canceled",
		"n/a", "na", "none", "tba", "tbd", "unknown", "null", "new",
	)

	/** High-signal foreign stopwords used to avoid picking Vietnamese/French/Spanish/Indonesian alts over English. */
	private val NON_ENGLISH_LATIN_WORDS = setOf(
		"el", "la", "los", "las", "del", "una", "con", "por", "para", "como", "mas", "más", "que",
		"le", "les", "des", "du", "une", "dans", "avec", "est", "sont", "sur", "aux", "qui",
		"da", "do", "das", "dos", "um", "uma", "com", "nao", "não", "mais",
		"der", "die", "das", "und", "ein", "eine", "mit", "von", "für", "nicht",
		"panduan", "kisah", "sang", "yang", "dan", "untuk", "dari", "dunia", "penyihir", "pendekar",
		"cua", "của", "va", "và", "mot", "một", "nguoi", "người", "trong", "khong", "không", "truyen", "truyện",
		"guia", "guía", "historia", "história", "reforma", "sobreviviente", "sobrevivente",
	)

	private const val STRICT_EXACT_THRESHOLD = 0.98f
	private const val CORROBORATE_THRESHOLD = 0.95f
	private const val FUZZY_AUTO_THRESHOLD = 0.89f
	private const val FUZZY_RUNNER_UP_MAX = 0.80f
	private const val FUZZY_MIN_MARGIN = 0.10f
	private const val CLOSE_RUNNER_UP_THRESHOLD = 0.92f
	private const val CANDIDATE_THRESHOLD = 0.40f
	private const val MAX_AMBIGUOUS_CANDIDATES = 8
	private const val WRONG_FORMAT_PENALTY = 0.25f

	data class ScoredCandidate(
		val manga: ScrobblerManga,
		val score: Float,
	)

	private data class DetailedScore(
		val manga: ScrobblerManga,
		val score: Float,
		val isStrictExact: Boolean,
		val matchedLocalCount: Int,
		val formatMatches: Boolean,
	)

	sealed interface MatchResult {
		/** High-confidence unique match — safe to auto-link without interrupting the user. */
		data class Exact(val match: ScrobblerManga, val score: Float) : MatchResult

		/** Multiple close matches or fuzzy similarity below auto-link confidence — ask the user. */
		data class Ambiguous(val candidates: List<ScrobblerManga>) : MatchResult

		/** No reasonable candidate found — offer manual search or skip. */
		data object NoMatch : MatchResult
	}

	/** Normalizes keeping bracketed edition tags intact (for strict exact disambiguation). */
	fun normalizeStrict(raw: String): String {
		val nfkc = Normalizer.normalize(raw, Normalizer.Form.NFKC)
		val noApos = APOSTROPHE_REGEX.replace(nfkc, "")
		val amp = AMPERSAND_REGEX.replace(noApos, " and ")
		return NON_ALNUM_REGEX.replace(amp, " ").trim().lowercase(Locale.ROOT)
	}

	/** Normalizes while stripping bracketed edition tags like `[Official]` or `(Color)`. */
	fun normalize(raw: String): String {
		val nfkc = Normalizer.normalize(raw, Normalizer.Form.NFKC)
		val withoutTags = BRACKET_TAG_REGEX.replace(nfkc, " ")
		val withoutEdition = TRAILING_EDITION_REGEX.replace(withoutTags, "")
		val noApos = APOSTROPHE_REGEX.replace(withoutEdition, "")
		val amp = AMPERSAND_REGEX.replace(noApos, " and ")
		val stripped = NON_ALNUM_REGEX.replace(amp, " ").trim().lowercase(Locale.ROOT)
		if (stripped.isNotEmpty()) return stripped
		return normalizeStrict(raw)
	}

	fun cleanSearchQuery(raw: String): String {
		val nfkc = Normalizer.normalize(raw, Normalizer.Form.NFKC)
		val withoutTags = BRACKET_TAG_REGEX.replace(nfkc, " ").trim()
		val withoutEdition = TRAILING_EDITION_REGEX.replace(withoutTags, "").trim()
		val beforeSubtitle = withoutEdition
			.substringBefore(" - ")
			.substringBefore(" – ")
			.substringBefore(": ")
			.substringBefore("：")
			.substringBefore(";")
			.trim()
		val chosen = if (beforeSubtitle.length >= 3) beforeSubtitle else withoutEdition
		return chosen.replace(Regex("\\s+"), " ").trim()
	}

	/** Splits packed alt-title strings (e.g. `"Title A ; Title B / Title C"`) into clean individual titles. */
	fun unpackTitles(title: String, altTitles: Collection<String>): List<String> {
		val out = LinkedHashSet<String>()
		fun acceptPart(rawPart: String) {
			val p = rawPart.trim().trimEnd(',', ';', '/', '|', '-')
			if (p.length < 2) return
			if (p.lowercase(Locale.ROOT) in JUNK_ALT_TITLES) return
			out.add(p)
		}
		fun addParts(raw: String, allowPackedSplit: Boolean) {
			val trimmed = raw.trim()
			if (trimmed.isEmpty()) return
			fun splitSecondary(segment: String) {
				val s = segment.trim()
				when {
					allowPackedSplit && looksLikeDashPackedAliases(s) -> s.split(" - ").forEach(::acceptPart)
					allowPackedSplit && looksLikeCommaPackedAliases(s) -> s.split(',').forEach(::acceptPart)
					else -> acceptPart(s)
				}
			}
			if (ALT_SPLIT_REGEX.containsMatchIn(trimmed)) {
				ALT_SPLIT_REGEX.split(trimmed).forEach(::splitSecondary)
			} else {
				splitSecondary(trimmed)
			}
		}
		addParts(title, allowPackedSplit = false)
		for (alt in altTitles) addParts(alt, allowPackedSplit = true)
		return out.toList()
	}

	/**
	 * Detects dash-packed alt-title lists (e.g. `"테러맨 - Террорист - 恐怖份子 - 极限拯救"`)
	 * without splitting normal subtitles that contain a single `" - "` (e.g. `"Frieren - Beyond Journey's End"`).
	 */
	private fun looksLikeDashPackedAliases(s: String): Boolean {
		return s.split(" - ").count { it.trim().length >= 2 } >= 3
	}

	/**
	 * Detects comma-packed alias lists (e.g. `"star fostered swordmaster, 별을 품은 소드마스터, fostered swordmaster"`)
	 * without splitting normal titles that happen to contain a single comma (e.g. `"Got Dropped into a Ghost Story, Still Gotta Work"`).
	 */
	private fun looksLikeCommaPackedAliases(s: String): Boolean {
		val commas = s.count { it == ',' }
		if (commas < 2) return false
		val parts = s.split(',').map { it.trim() }.filter { it.length >= 3 }
		return parts.size >= 3
	}

	/**
	 * Builds up to 4 prioritized search queries for a manga:
	 * 1. Primary title
	 * 2. Cleaned title without brackets/subtitle (if different)
	 * 3. Best pure-English alt title (skipping Vietnamese/French/Spanish/Indonesian translations!)
	 * 4. Best native Korean (Hangul) or Japanese (Kana/Kanji) alt title (globally unique on trackers!)
	 */
	fun buildSearchQueries(title: String, altTitles: Collection<String>): List<String> {
		val seenNorm = HashSet<String>()
		val out = ArrayList<String>(4)
		fun tryAdd(q: String) {
			val trimmed = q.trim()
			if (trimmed.length < 2) return
			val norm = normalizeStrict(trimmed)
			if (norm.isNotEmpty() && seenNorm.add(norm)) {
				out.add(trimmed)
			}
		}
		tryAdd(title)
		val cleaned = cleanSearchQuery(title)
		if (cleaned.length >= 3) tryAdd(cleaned)

		val unpackedAlts = unpackTitles("", altTitles)
			.filter { it.length in 2..85 }

		// 1. Best pure-English alt title (strictly avoiding accented/foreign Latin languages)
		val bestEnglishAlt = unpackedAlts
			.filter { it.length in 3..80 && isLikelyEnglishTitle(it) }
			.firstOrNull { normalizeStrict(it) !in seenNorm }
		if (bestEnglishAlt != null) {
			tryAdd(bestEnglishAlt)
		} else {
			// Fallback to any clean ASCII Latin alt title (e.g. Romaji)
			unpackedAlts
				.firstOrNull { it.length in 3..80 && isPureAsciiLatin(it) && normalizeStrict(it) !in seenNorm }
				?.let(::tryAdd)
		}

		// 2. Best native Korean (Hangul) or Japanese (Kana/Kanji) alt title — uniquely identifies the work
		val nativeAlt = unpackedAlts.firstOrNull { s ->
			s.length in 2..50 && containsHangulOrKana(s) && normalizeStrict(s) !in seenNorm
		} ?: unpackedAlts.firstOrNull { s ->
			s.length in 2..40 && containsCjkIdeograph(s) && normalizeStrict(s) !in seenNorm
		}
		if (nativeAlt != null) {
			tryAdd(nativeAlt)
		}

		return out.take(4)
	}

	private fun isPureAsciiLatin(s: String): Boolean {
		var hasLetter = false
		for (ch in s) {
			if (ch.code > 127 && ch != '’' && ch != '‘' && ch != '–' && ch != '—') return false
			if (ch in 'A'..'Z' || ch in 'a'..'z') hasLetter = true
		}
		return hasLetter
	}

	private fun isLikelyEnglishTitle(s: String): Boolean {
		if (!isPureAsciiLatin(s)) return false
		val words = NON_ALNUM_REGEX.split(s.lowercase(Locale.ROOT)).filter { it.isNotEmpty() }
		if (words.isEmpty()) return false
		val foreignHits = words.count { it in NON_ENGLISH_LATIN_WORDS }
		return foreignHits == 0 || (words.size >= 5 && foreignHits * 4 < words.size)
	}

	private fun containsHangulOrKana(s: String): Boolean {
		return s.any { ch ->
			val block = Character.UnicodeBlock.of(ch)
			block == Character.UnicodeBlock.HANGUL_SYLLABLES ||
				block == Character.UnicodeBlock.HIRAGANA ||
				block == Character.UnicodeBlock.KATAKANA
		}
	}

	private fun containsCjkIdeograph(s: String): Boolean {
		return s.any { ch ->
			Character.UnicodeBlock.of(ch) == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
		}
	}

	fun scoreTitlePair(aRaw: String, bRaw: String, expectNovel: Boolean = false): Float {
		val strictA = normalizeStrict(aRaw)
		val strictB = normalizeStrict(bRaw)
		if (strictA.isEmpty() || strictB.isEmpty()) return 0f
		if (strictA == strictB) return 1.0f

		val strictACompact = strictA.replace(" ", "")
		val strictBCompact = strictB.replace(" ", "")
		if (strictACompact == strictBCompact) return 0.99f

		val a = normalize(aRaw)
		val b = normalize(bRaw)
		if (a.isEmpty() || b.isEmpty()) return 0f

		val aHadBrackets = strictA != a
		val bHadBrackets = strictB != b

		// Exact match after stripping bracketed tags / edition suffixes:
		// If only the tracker candidate had a bracketed variant like "(Comic)" / "(Colored)", score 0.93
		// so a clean unbracketed candidate (1.00) strictly beats edition variants!
		if (a == b || a.replace(" ", "") == b.replace(" ", "")) {
			return when {
				bHadBrackets && !aHadBrackets -> 0.93f
				else -> 0.98f
			}
		}

		// Leading English article tolerance ("The Beginning After the End" vs "Beginning After the End")
		val aNoArt = LEADING_ARTICLE_REGEX.replace(a, "")
		val bNoArt = LEADING_ARTICLE_REGEX.replace(b, "")
		if (aNoArt.length >= 4 && aNoArt == bNoArt) {
			return if (bHadBrackets && !aHadBrackets) 0.91f else 0.97f
		}

		// For books/novels, exact match on the main title before a colon/dash subtitle
		// (e.g. "Atomic Habits" vs "Atomic Habits: An Easy & Proven Way to Build Good Habits")
		if (expectNovel) {
			val baseA = normalize(cleanSearchQuery(aRaw))
			val baseB = normalize(cleanSearchQuery(bRaw))
			if (baseA.length >= 6 && baseA == baseB) {
				return 0.96f
			}
		}

		val aCompact = a.replace(" ", "")
		val bCompact = b.replace(" ", "")

		val tokensA = a.split(' ').filter { it.isNotEmpty() }.toSet()
		val tokensB = b.split(' ').filter { it.isNotEmpty() }.toSet()
		val intersection = tokensA.intersect(tokensB).size
		val union = tokensA.union(tokensB).size
		val jaccard = if (union == 0) 0f else intersection.toFloat() / union.toFloat()

		val maxLen = max(aCompact.length, bCompact.length)
		val dist = levenshtein(aCompact, bCompact)
		val levSim = if (maxLen == 0) 0f else 1f - (dist.toFloat() / maxLen.toFloat())

		// 1-2 character typo / possessive / plural resilience on longer titles
		// (e.g. "Star Embracing Swordmaste" vs "Star-Embracing Swordmaster",
		//  "Noble Lady Reformation Guide" vs "Noble Lady's Reformation Guide").
		// Strictly disabled when either side differs in digits (protects "Title" vs "Title 2").
		val minLen = min(aCompact.length, bCompact.length)
		val digitsA = aCompact.filter { it.isDigit() }
		val digitsB = bCompact.filter { it.isDigit() }
		val typoBoost = if (
			digitsA == digitsB &&
			((minLen >= 10 && dist <= 2) || (minLen >= 7 && dist == 1)) &&
			abs(aCompact.length - bCompact.length) <= 2
		) {
			(levSim * 0.98f).coerceAtMost(0.95f)
		} else {
			0f
		}

		// Prefix / containment boost (e.g. subtitle added on one side), capped at 0.87 so a spin-off
		// ("Solo Leveling: Ragnarok") NEVER auto-links to the base series ("Solo Leveling").
		val containsBoost = if (minLen >= 4 && (aCompact.contains(bCompact) || bCompact.contains(aCompact))) {
			(0.70f * (minLen.toFloat() / maxLen.toFloat()) + 0.16f).coerceAtMost(0.87f)
		} else {
			0f
		}

		val blended = (0.58f * levSim + 0.42f * jaccard).coerceAtMost(0.95f)
		return max(max(blended, typoBoost), containsBoost).coerceIn(0f, 0.95f)
	}

	fun scoreCandidate(
		localTitles: Collection<String>,
		candidateName: String,
		candidateAltName: String?,
		isBestMatch: Boolean = false,
		extraTitles: Collection<String> = emptyList(),
		expectNovel: Boolean = false,
	): Float {
		return evaluateCandidate(localTitles, candidateName, candidateAltName, isBestMatch, extraTitles, expectNovel).score
	}

	private data class EvalResult(
		val score: Float,
		val isStrictExact: Boolean,
		val matchedLocalCount: Int,
	)

	private fun evaluateCandidate(
		localTitles: Collection<String>,
		candidateName: String,
		candidateAltName: String?,
		isBestMatch: Boolean,
		extraTitles: Collection<String>,
		expectNovel: Boolean,
	): EvalResult {
		val candidateTitles = buildList {
			if (candidateName.isNotBlank()) add(candidateName)
			if (!candidateAltName.isNullOrBlank()) {
				add(candidateAltName)
				ALT_SPLIT_REGEX.split(candidateAltName).forEach { part ->
					val trimmed = part.trim()
					if (trimmed.length >= 2) add(trimmed)
				}
				if (',' in candidateAltName) {
					candidateAltName.split(',').forEach { part ->
						val trimmed = part.trim()
						if (trimmed.length >= 3) add(trimmed)
					}
				}
			}
			for (extra in extraTitles) {
				if (extra.isNotBlank()) add(extra)
			}
		}
		var best = 0f
		var strictExact = false
		val corroboratedLocals = HashSet<String>()
		for (local in localTitles) {
			if (local.isBlank()) continue
			val strictLocal = normalizeStrict(local)
			var bestForLocal = 0f
			for (cand in candidateTitles) {
				val s = scoreTitlePair(local, cand, expectNovel)
				if (s > bestForLocal) bestForLocal = s
				if (s > best) best = s
				if (strictLocal.isNotEmpty() && strictLocal == normalizeStrict(cand)) {
					strictExact = true
				}
			}
			if (bestForLocal >= CORROBORATE_THRESHOLD && strictLocal.isNotEmpty()) {
				corroboratedLocals.add(strictLocal)
			}
		}
		if (isBestMatch && best >= 0.85f && best < 1.0f) {
			best = (best + 0.01f).coerceAtMost(0.99f)
		}
		return EvalResult(best, strictExact, corroboratedLocals.size)
	}

	fun rankCandidates(
		title: String,
		altTitles: Collection<String>,
		candidates: List<ScrobblerManga>,
		limit: Int = MAX_AMBIGUOUS_CANDIDATES,
		expectNovel: Boolean = false,
	): List<ScoredCandidate> {
		if (candidates.isEmpty()) return emptyList()
		val localTitles = unpackTitles(title, altTitles)
		if (localTitles.isEmpty()) {
			return candidates.distinctBy { it.id }.take(limit).map { ScoredCandidate(it, 0f) }
		}
		return candidates
			.distinctBy { it.id }
			.map { cand ->
				val eval = evaluateCandidate(localTitles, cand.name, cand.altName, cand.isBestMatch, cand.extraTitles, expectNovel)
				val formatPenalty = if (cand.isNovel != expectNovel) WRONG_FORMAT_PENALTY else 0f
				Triple(cand, (eval.score - formatPenalty).coerceAtLeast(0f), eval.matchedLocalCount)
			}
			.sortedWith(
				compareByDescending<Triple<ScrobblerManga, Float, Int>> { it.second }
					.thenByDescending { it.first.isNovel == expectNovel }
					.thenByDescending { it.third }
					.thenByDescending { it.first.popularity },
			)
			.take(limit)
			.map { ScoredCandidate(it.first, it.second) }
	}

	fun match(
		title: String,
		altTitles: Collection<String>,
		candidates: List<ScrobblerManga>,
		expectNovel: Boolean = false,
	): MatchResult {
		if (candidates.isEmpty()) return MatchResult.NoMatch
		val localTitles = unpackTitles(title, altTitles)
		if (localTitles.isEmpty()) return MatchResult.NoMatch

		val distinct = candidates.distinctBy { it.id }
		val matchingFormat = distinct.filter { it.isNovel == expectNovel }
		val poolForAuto = if (matchingFormat.isNotEmpty()) matchingFormat else distinct

		val scored = poolForAuto
			.map { cand ->
				val eval = evaluateCandidate(localTitles, cand.name, cand.altName, cand.isBestMatch, cand.extraTitles, expectNovel)
				val fmtOk = cand.isNovel == expectNovel
				val adjusted = if (fmtOk) eval.score else (eval.score - WRONG_FORMAT_PENALTY).coerceAtLeast(0f)
				DetailedScore(cand, adjusted, eval.isStrictExact, eval.matchedLocalCount, fmtOk)
			}
			.sortedWith(
				compareByDescending<DetailedScore> { it.score }
					.thenByDescending { it.matchedLocalCount }
					.thenByDescending { it.isStrictExact }
					.thenByDescending { it.manga.popularity },
			)

		val top = scored.first()
		val runnerUp = scored.getOrNull(1)
		val runnerUpScore = runnerUp?.score ?: 0f

		if (top.formatMatches) {
			val dominatesCorroboration = runnerUp != null &&
				top.matchedLocalCount >= 2 &&
				top.matchedLocalCount > runnerUp.matchedLocalCount
			val dominatesPopularity = runnerUp != null &&
				top.manga.popularity >= 10 &&
				top.manga.popularity >= runnerUp.manga.popularity.coerceAtLeast(1) * 5
			// Case A: Exact match wins over non-strict variants, stub duplicates, or when corroborated by 2+ local titles
			val strictBeatsRunnerUp = top.score >= STRICT_EXACT_THRESHOLD && (
				runnerUpScore < CLOSE_RUNNER_UP_THRESHOLD ||
					(top.isStrictExact && runnerUp?.isStrictExact == false) ||
					dominatesCorroboration ||
					dominatesPopularity
				)
			// Case B: High-confidence unique fuzzy match (e.g. 1-2 char typo, missing article, minor phrasing)
			val clearFuzzyWinner = top.score >= FUZZY_AUTO_THRESHOLD &&
				runnerUpScore < FUZZY_RUNNER_UP_MAX &&
				(top.score - runnerUpScore) >= FUZZY_MIN_MARGIN

			if (strictBeatsRunnerUp || clearFuzzyWinner) {
				return MatchResult.Exact(top.manga, top.score)
			}
		}

		val rankedAll = rankCandidates(title, altTitles, distinct, MAX_AMBIGUOUS_CANDIDATES, expectNovel)
		val plausible = rankedAll
			.filter { it.score >= CANDIDATE_THRESHOLD }
			.map { it.manga }

		return if (plausible.isNotEmpty()) {
			MatchResult.Ambiguous(plausible)
		} else {
			MatchResult.Ambiguous(rankedAll.map { it.manga })
		}
	}

	private fun levenshtein(a: String, b: String): Int {
		if (a == b) return 0
		if (a.isEmpty()) return b.length
		if (b.isEmpty()) return a.length
		val sa = if (a.length > 120) a.substring(0, 120) else a
		val sb = if (b.length > 120) b.substring(0, 120) else b
		var prev = IntArray(sb.length + 1) { it }
		var curr = IntArray(sb.length + 1)
		for (i in 1..sa.length) {
			curr[0] = i
			val ca = sa[i - 1]
			for (j in 1..sb.length) {
				val cost = if (ca == sb[j - 1]) 0 else 1
				curr[j] = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
			}
			val tmp = prev
			prev = curr
			curr = tmp
		}
		return prev[sb.length]
	}
}
