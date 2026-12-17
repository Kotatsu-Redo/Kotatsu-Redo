package org.koitharu.kotatsu.core.model

import android.content.Context
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.parsers.model.ContentRating
import org.koitharu.kotatsu.parsers.model.ContentType
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaState
import org.koitharu.kotatsu.parsers.model.ParserMangaSource
import java.text.Normalizer
import java.util.Calendar
import java.util.EnumSet
import java.util.Locale
import java.util.concurrent.TimeUnit

enum class LibraryFilterFlag {
	UNREAD,
	READING,
	READ_COMPLETED,
	NEW_CHAPTERS,
	DOWNLOADED,
	PINNED,
	BOOKMARKED,
	HIGHLIGHTED,
	FAVOURITE,
	NOT_FAVOURITE,
	NSFW,
	SAFE,
	SUGGESTIVE,
	TODAY,
	THIS_WEEK,
	THIS_MONTH,
}

data class ParsedLibraryQuery(
	val includeTerms: List<String>,
	val excludeTerms: List<String>,
) {
	val isEmpty: Boolean
		get() = includeTerms.isEmpty() && excludeTerms.isEmpty()
}

data class ActiveQueryToken(
	val prefix: String,
	val rawToken: String,
	val isNegated: Boolean,
) {
	fun compose(replacement: String): String {
		val clean = replacement.trim()
		val formatted = if (isNegated) "-$clean" else clean
		return if (prefix.isEmpty()) formatted else "$prefix$formatted"
	}
}

/**
 * Matches free-text library filter queries (History & Favourites search bar) against statuses
 * ([MangaState]), content types ([ContentType]), reading/storage/rating/recency flags
 * ([LibraryFilterFlag]), and source languages, supporting multi-token AND queries and `-term`
 * exclusions with accent-insensitive matching.
 */
object LibraryQueryMatcher {

	private const val MIN_PREFIX_LENGTH = 3
	private val COMBINING_DIACRITICS = Regex("\\p{Mn}+")
	private val WHITESPACE = Regex("\\s+")
	private val AUTHOR_SEPARATORS = Regex("[,;/\\n\\r\\t]+")

	/** Known multi-word filter phrases kept together when tokenizing `AND` queries. */
	private val MULTI_WORD_PHRASES: Set<String> = setOf(
		"en cours",
		"en pause",
		"en lecture",
		"non lu",
		"pas lu",
		"not read",
		"not started",
		"a venir",
		"in progress",
		"on hold",
		"new chapters",
		"new chapter",
		"nouveaux chapitres",
		"mis a jour",
		"on device",
		"sur l'appareil",
		"sur lappareil",
		"marque page",
		"not favourite",
		"not favorite",
		"not in favorites",
		"not in favourites",
		"non favori",
		"pas favori",
		"hors favoris",
		"all ages",
		"tout public",
		"this week",
		"cette semaine",
		"this month",
		"ce mois",
		"light novel",
		"light novels",
		"web novel",
		"web novels",
		"one shot",
		"bande dessinee",
		"image set",
		"artist cg",
		"game cg",
	)

	private val STATE_SYNONYMS: Map<MangaState, List<String>> = mapOf(
		MangaState.ONGOING to listOf("ongoing", "publishing", "airing", "in progress", "en cours"),
		MangaState.FINISHED to listOf("finished", "completed", "complete", "ended", "termine", "terminee", "fini"),
		MangaState.PAUSED to listOf("paused", "hiatus", "on hold", "en pause"),
		MangaState.ABANDONED to listOf("abandoned", "dropped", "cancelled", "canceled", "discontinued", "abandonne"),
		MangaState.UPCOMING to listOf("upcoming", "announced", "a venir"),
		MangaState.RESTRICTED to listOf("restricted", "unavailable", "restreint"),
	)

	private val CONTENT_TYPE_SYNONYMS: Map<ContentType, List<String>> = buildMap {
		put(ContentType.MANGA, listOf("manga", "mangas"))
		put(ContentType.MANHWA, listOf("manhwa", "manhwas", "webtoon", "webtoons"))
		put(ContentType.MANHUA, listOf("manhua", "manhuas"))
		put(ContentType.COMICS, listOf("comic", "comics", "bande dessinee"))
		put(
			ContentType.NOVEL,
			buildList {
				addAll(
					listOf(
						"novel",
						"novels",
						"light novel",
						"light novels",
						"lightnovel",
						"lightnovels",
						"web novel",
						"web novels",
						"webnovel",
						"webnovels",
						"roman",
						"romans",
					),
				)
				if (BOOK_CONTENT_TYPE == null) {
					addAll(listOf("book", "books", "ebook", "ebooks", "e-book", "e-books", "epub", "livre", "livres"))
				}
			},
		)
		BOOK_CONTENT_TYPE?.let { book ->
			put(
				book,
				listOf(
					"book",
					"books",
					"ebook",
					"ebooks",
					"e-book",
					"e-books",
					"epub",
					"pdf",
					"fb2",
					"literature",
					"livre",
					"livres",
				),
			)
		}
		put(ContentType.ONE_SHOT, listOf("one shot", "one-shot", "oneshot", "oneshots"))
		put(ContentType.DOUJINSHI, listOf("doujin", "doujinshi"))
		put(ContentType.HENTAI, listOf("hentai", "hentais"))
		put(ContentType.IMAGE_SET, listOf("image set", "imageset"))
		put(ContentType.ARTIST_CG, listOf("artist cg", "artistcg"))
		put(ContentType.GAME_CG, listOf("game cg", "gamecg"))
	}

	private val FLAG_PREFIX_SYNONYMS: Map<LibraryFilterFlag, List<String>> = mapOf(
		LibraryFilterFlag.UNREAD to listOf("unread", "not read", "not started", "non lu", "pas lu"),
		LibraryFilterFlag.READING to listOf("reading", "en lecture"),
		LibraryFilterFlag.READ_COMPLETED to listOf("completed", "termine", "terminee"),
		LibraryFilterFlag.NEW_CHAPTERS to listOf("new chapters", "new chapter", "updates", "updated", "nouveaux chapitres", "mis a jour"),
		LibraryFilterFlag.DOWNLOADED to listOf("downloaded", "download", "local", "offline", "on device", "sur l'appareil", "telecharge", "telecharges"),
		LibraryFilterFlag.PINNED to listOf("pinned", "epingle", "epingles"),
		LibraryFilterFlag.BOOKMARKED to listOf("bookmarked", "bookmark", "bookmarks", "marque-page", "marque page", "marques-pages"),
		LibraryFilterFlag.HIGHLIGHTED to listOf("highlighted", "highlight", "highlights", "notes", "surligne", "surlignes"),
		LibraryFilterFlag.FAVOURITE to listOf("favourite", "favourites", "favorite", "favorites", "favori", "favoris"),
		LibraryFilterFlag.NOT_FAVOURITE to listOf("not favourite", "not favorite", "not in favorites", "not in favourites", "unfavourited", "unfavorited", "non favori", "pas favori", "hors favoris"),
		LibraryFilterFlag.NSFW to listOf("nsfw", "adult", "adulte", "mature"),
		LibraryFilterFlag.SAFE to listOf("safe", "all ages", "tout public"),
		LibraryFilterFlag.SUGGESTIVE to listOf("suggestive", "ecchi", "suggestif"),
		LibraryFilterFlag.TODAY to listOf("today", "aujourd'hui", "aujourdhui"),
		LibraryFilterFlag.THIS_WEEK to listOf("this week", "week", "cette semaine", "semaine"),
		LibraryFilterFlag.THIS_MONTH to listOf("this month", "month", "ce mois"),
	)

	/** Short or ambiguous keywords that only trigger on exact match to avoid false positives. */
	private val FLAG_EXACT_SYNONYMS: Map<LibraryFilterFlag, Set<String>> = mapOf(
		LibraryFilterFlag.READ_COMPLETED to setOf("read", "lu", "fini"),
		LibraryFilterFlag.PINNED to setOf("pin"),
		LibraryFilterFlag.HIGHLIGHTED to setOf("note"),
		LibraryFilterFlag.NSFW to setOf("18+"),
		LibraryFilterFlag.SAFE to setOf("sfw"),
		LibraryFilterFlag.THIS_MONTH to setOf("mois"),
	)

	private val LOCALE_SYNONYMS: Map<String, List<String>> = mapOf(
		"en" to listOf("english", "anglais"),
		"fr" to listOf("french", "francais", "francaise"),
		"ja" to listOf("japanese", "japonais", "japonaise", "nihongo"),
		"ko" to listOf("korean", "coreen", "coreenne"),
		"zh" to listOf("chinese", "chinois", "chinoise"),
		"es" to listOf("spanish", "espagnol", "espanol"),
		"pt" to listOf("portuguese", "portugais", "portugues"),
		"de" to listOf("german", "allemand", "deutsch"),
		"it" to listOf("italian", "italien", "italiano"),
		"ru" to listOf("russian", "russe"),
		"id" to listOf("indonesian", "indonesien"),
		"vi" to listOf("vietnamese", "vietnamien"),
		"ar" to listOf("arabic", "arabe"),
		"tr" to listOf("turkish", "turc"),
		"pl" to listOf("polish", "polonais"),
		"th" to listOf("thai", "thailandais"),
		"uk" to listOf("ukrainian", "ukrainien"),
	)

	private fun buildMultiWordPhrases(context: Context?): Set<String> {
		if (context == null) return MULTI_WORD_PHRASES
		val result = HashSet<String>(MULTI_WORD_PHRASES.size + 24)
		result.addAll(MULTI_WORD_PHRASES)
		for (state in MangaState.entries) {
			val norm = normalize(context.getString(state.titleResId))
			if (' ' in norm) result.add(norm)
		}
		for (type in ContentType.entries) {
			val norm = normalize(context.getString(type.titleResId))
			if (' ' in norm) result.add(norm)
		}
		for (flag in LibraryFilterFlag.entries) {
			val label = flagLabel(flag, context) ?: continue
			val norm = normalize(label)
			if (' ' in norm) result.add(norm)
		}
		return result
	}

	fun parseQuery(rawQuery: String, context: Context? = null): ParsedLibraryQuery {
		val trimmed = rawQuery.trim()
		if (trimmed.isEmpty()) {
			return ParsedLibraryQuery(emptyList(), emptyList())
		}
		val phrases = buildMultiWordPhrases(context)
		val rawTokens = tokenize(trimmed)
		val include = ArrayList<String>()
		val exclude = ArrayList<String>()

		var i = 0
		while (i < rawTokens.size) {
			val token = rawTokens[i]
			val isNegated = token.startsWith("-") && token.length > 1
			val body = if (isNegated) token.substring(1) else token
			var matchedLen = 1
			var selected = body
			val maxWindow = minOf(4, rawTokens.size - i)
			for (len in maxWindow downTo 2) {
				val tail = rawTokens.subList(i + 1, i + len)
				if (tail.any { it.startsWith("-") }) continue
				val candidate = buildString {
					append(body)
					for (part in tail) {
						append(' ')
						append(part)
					}
				}
				if (normalize(candidate) in phrases) {
					matchedLen = len
					selected = candidate
					break
				}
			}
			i += matchedLen
			if (selected.isNotBlank()) {
				if (isNegated) {
					exclude.add(selected)
				} else {
					include.add(selected)
				}
			}
		}
		return ParsedLibraryQuery(includeTerms = include, excludeTerms = exclude)
	}

	/**
	 * Extracts the trailing token currently being typed so multi-term queries like `"ongoing ac"` or
	 * `"book -com"` can offer suggestions for the last word without wiping earlier filter terms.
	 */
	fun extractActiveToken(rawQuery: String, context: Context? = null): ActiveQueryToken? {
		if (rawQuery.isBlank() || rawQuery.last().isWhitespace()) {
			return null
		}
		val phrases = buildMultiWordPhrases(context)
		val trimmedStart = rawQuery.trimStart()
		// Keep a multi-word phrase intact if the trailing words start a known localized/synonym phrase
		val spaceIndices = ArrayList<Int>()
		for (idx in trimmedStart.indices) {
			if (trimmedStart[idx] == ' ') spaceIndices.add(idx)
		}
		val maxBack = minOf(3, spaceIndices.size)
		for (wordsBack in maxBack downTo 1) {
			val startIdx = if (spaceIndices.size - 1 - wordsBack >= 0) {
				spaceIndices[spaceIndices.size - 1 - wordsBack] + 1
			} else {
				0
			}
			val segment = trimmedStart.substring(startIdx)
			val neg = segment.startsWith("-") && segment.length > 1
			val body = if (neg) segment.substring(1) else segment
			val norm = normalize(body)
			if (norm.length >= MIN_PREFIX_LENGTH && phrases.any { it.startsWith(norm) }) {
				return ActiveQueryToken(
					prefix = trimmedStart.substring(0, startIdx),
					rawToken = body,
					isNegated = neg,
				)
			}
		}
		val lastSpace = spaceIndices.lastOrNull() ?: -1
		val tokenStart = if (lastSpace >= 0) lastSpace + 1 else 0
		val tail = trimmedStart.substring(tokenStart)
		val isNegated = tail.startsWith("-")
		val body = if (isNegated) tail.substring(1) else tail
		if (body.isEmpty()) {
			return null
		}
		return ActiveQueryToken(
			prefix = trimmedStart.substring(0, tokenStart),
			rawToken = body,
			isNegated = isNegated,
		)
	}

	fun matchStates(
		query: String,
		context: Context? = null,
	): Set<MangaState> {
		val normalized = normalize(query)
		if (normalized.length < MIN_PREFIX_LENGTH) {
			return emptySet()
		}
		val localizedNames = if (context != null) {
			MangaState.entries.associateWith { normalize(context.getString(it.titleResId)) }
		} else {
			emptyMap()
		}
		return matchStatesNormalized(normalized, localizedNames)
	}

	internal fun matchStatesNormalized(
		normalizedQuery: String,
		localizedNames: Map<MangaState, String> = emptyMap(),
	): Set<MangaState> {
		if (normalizedQuery.length < MIN_PREFIX_LENGTH) {
			return emptySet()
		}
		val result = EnumSet.noneOf(MangaState::class.java)
		for (state in MangaState.entries) {
			val localized = localizedNames[state]
			val matchesLocalized = localized != null && matchesKeyword(normalizedQuery, localized)
			val matchesSynonym = STATE_SYNONYMS[state]?.any { matchesKeyword(normalizedQuery, it) } == true
			if (matchesLocalized || matchesSynonym) {
				result.add(state)
			}
		}
		return result
	}

	fun matchContentTypes(
		query: String,
		context: Context? = null,
		skipNsfw: Boolean = false,
	): Set<ContentType> {
		val normalized = normalize(query)
		if (normalized.length < MIN_PREFIX_LENGTH) {
			return emptySet()
		}
		val localizedNames = if (context != null) {
			ContentType.entries.associateWith { normalize(context.getString(it.titleResId)) }
		} else {
			emptyMap()
		}
		return matchContentTypesNormalized(normalized, localizedNames, skipNsfw)
	}

	internal fun matchContentTypesNormalized(
		normalizedQuery: String,
		localizedNames: Map<ContentType, String> = emptyMap(),
		skipNsfw: Boolean = false,
	): Set<ContentType> {
		if (normalizedQuery.length < MIN_PREFIX_LENGTH) {
			return emptySet()
		}
		val result = EnumSet.noneOf(ContentType::class.java)
		for (type in ContentType.entries) {
			if (skipNsfw && type == ContentType.HENTAI) continue
			val localized = localizedNames[type]
			val matchesLocalized = localized != null && matchesKeyword(normalizedQuery, localized)
			val matchesSynonym = CONTENT_TYPE_SYNONYMS[type]?.any { matchesKeyword(normalizedQuery, it) } == true
			if (matchesLocalized || matchesSynonym) {
				result.add(type)
			}
		}
		return result
	}

	fun matchFlags(
		query: String,
		context: Context? = null,
		skipNsfw: Boolean = false,
	): Set<LibraryFilterFlag> {
		val normalized = normalize(query)
		if (normalized.length < 2) {
			return emptySet()
		}
		val localizedNames = if (context != null) {
			LibraryFilterFlag.entries.mapNotNull { flag ->
				flagLabel(flag, context)?.let { flag to normalize(it) }
			}.toMap()
		} else {
			emptyMap()
		}
		return matchFlagsNormalized(normalized, localizedNames, skipNsfw)
	}

	internal fun matchFlagsNormalized(
		normalizedQuery: String,
		localizedNames: Map<LibraryFilterFlag, String> = emptyMap(),
		skipNsfw: Boolean = false,
	): Set<LibraryFilterFlag> {
		if (normalizedQuery.length < 2) {
			return emptySet()
		}
		val result = EnumSet.noneOf(LibraryFilterFlag::class.java)
		for (flag in LibraryFilterFlag.entries) {
			if (skipNsfw && flag == LibraryFilterFlag.NSFW) continue
			val exactHit = FLAG_EXACT_SYNONYMS[flag]?.contains(normalizedQuery) == true
			val prefixHit = normalizedQuery.length >= MIN_PREFIX_LENGTH && (
				FLAG_PREFIX_SYNONYMS[flag]?.any { matchesKeyword(normalizedQuery, it) } == true ||
					localizedNames[flag]?.let { matchesKeyword(normalizedQuery, it) } == true
				)
			if (exactHit || prefixHit) {
				result.add(flag)
			}
		}
		return result
	}

	fun flagLabel(flag: LibraryFilterFlag, context: Context): String? = when (flag) {
		LibraryFilterFlag.UNREAD -> context.getString(R.string.unread)
		LibraryFilterFlag.READING -> context.getString(R.string.status_reading)
		LibraryFilterFlag.READ_COMPLETED -> context.getString(R.string.status_completed)
		LibraryFilterFlag.NEW_CHAPTERS -> context.getString(R.string.new_chapters)
		LibraryFilterFlag.DOWNLOADED -> context.getString(R.string.on_device)
		LibraryFilterFlag.PINNED -> context.getString(R.string.manga_pinned)
		LibraryFilterFlag.BOOKMARKED -> context.getString(R.string.bookmarks)
		LibraryFilterFlag.HIGHLIGHTED -> context.getString(R.string.text_reader_highlight)
		LibraryFilterFlag.FAVOURITE -> context.getString(R.string.favourites)
		LibraryFilterFlag.NOT_FAVOURITE -> context.getString(R.string.not_in_favorites)
		LibraryFilterFlag.NSFW -> context.getString(R.string.nsfw)
		LibraryFilterFlag.SAFE -> context.getString(R.string.rating_safe)
		LibraryFilterFlag.SUGGESTIVE -> context.getString(R.string.rating_suggestive)
		LibraryFilterFlag.TODAY -> context.getString(R.string.today)
		LibraryFilterFlag.THIS_WEEK -> context.getString(R.string.top_this_week)
		LibraryFilterFlag.THIS_MONTH -> context.getString(R.string.this_month)
	}.takeIf { it.isNotBlank() }

	fun matchLocales(
		query: String,
		availableLocales: Collection<String> = LOCALE_SYNONYMS.keys,
	): Set<String> {
		val normalized = normalize(query)
		if (normalized.length < MIN_PREFIX_LENGTH) {
			return emptySet()
		}
		val result = LinkedHashSet<String>()
		val deviceLocale = Locale.getDefault()
		for (rawCode in availableLocales) {
			val code = rawCode.trim().lowercase(Locale.ROOT)
			if (code.isEmpty()) continue
			val baseCode = code.substringBefore('-').substringBefore('_')
			val synonyms = LOCALE_SYNONYMS[baseCode]
			val matchesSynonym = synonyms?.any { matchesKeyword(normalized, it) } == true
			val matchesDisplay = if (!matchesSynonym) {
				val loc = Locale.forLanguageTag(code)
				val names = listOf(
					loc.getDisplayLanguage(deviceLocale),
					loc.getDisplayLanguage(Locale.ENGLISH),
					loc.getDisplayLanguage(loc),
				)
				names.any { name ->
					val normName = normalize(name)
					normName.length >= MIN_PREFIX_LENGTH && matchesKeyword(normalized, normName)
				}
			} else {
				false
			}
			if (matchesSynonym || matchesDisplay) {
				result.add(code)
			}
		}
		return result
	}

	/**
	 * Splits raw scraped author fields (which may contain multiple comma/slash/tab-separated names
	 * and excessive whitespace) into clean individual author names.
	 */
	fun cleanAuthors(rawAuthor: String): List<String> {
		if (rawAuthor.isBlank()) return emptyList()
		val seen = HashSet<String>()
		val result = ArrayList<String>()
		for (part in AUTHOR_SEPARATORS.split(rawAuthor)) {
			val clean = WHITESPACE.replace(part, " ").trim()
			if (clean.length >= 2 && seen.add(clean.lowercase(Locale.ROOT))) {
				result.add(clean)
			}
		}
		return result
	}

	fun startOfTodayMillis(nowMillis: Long = System.currentTimeMillis()): Long {
		val cal = Calendar.getInstance()
		cal.timeInMillis = nowMillis
		cal.set(Calendar.HOUR_OF_DAY, 0)
		cal.set(Calendar.MINUTE, 0)
		cal.set(Calendar.SECOND, 0)
		cal.set(Calendar.MILLISECOND, 0)
		return cal.timeInMillis
	}

	fun weekAgoMillis(nowMillis: Long = System.currentTimeMillis()): Long =
		nowMillis - TimeUnit.DAYS.toMillis(7)

	fun monthAgoMillis(nowMillis: Long = System.currentTimeMillis()): Long =
		nowMillis - TimeUnit.DAYS.toMillis(30)

	/**
	 * In-memory equivalent of the SQL library filter (used for the on-device Downloaded observer):
	 * supports multi-term AND queries, `-term` exclusions, title, authors, genres/tags, source,
	 * status, content type, language, and content rating/downloaded flags.
	 */
	fun matchesManga(
		manga: Manga,
		query: String,
		context: Context? = null,
	): Boolean {
		val parsed = parseQuery(query, context)
		if (parsed.isEmpty) return true
		val includeOk = parsed.includeTerms.all { matchesSingleTermInMemory(manga, it, context) }
		if (!includeOk) return false
		val excludeOk = parsed.excludeTerms.none { matchesSingleTermInMemory(manga, it, context) }
		return excludeOk
	}

	private fun matchesSingleTermInMemory(
		manga: Manga,
		term: String,
		context: Context?,
	): Boolean {
		val q = term.trim()
		if (q.isEmpty()) return true
		if (manga.title.contains(q, ignoreCase = true)) return true
		if (manga.altTitles.any { it.contains(q, ignoreCase = true) }) return true
		if (manga.authors.any { it.contains(q, ignoreCase = true) }) return true
		if (manga.tags.any { it.title.contains(q, ignoreCase = true) }) return true
		val sourceTitle = if (context != null) manga.source.getTitle(context) else manga.source.name
		if (sourceTitle.contains(q, ignoreCase = true) || manga.source.name.contains(q, ignoreCase = true)) return true
		val matchedStates = matchStates(q, context)
		if (manga.state != null && manga.state in matchedStates) return true
		val parserSource = manga.source.unwrap() as? ParserMangaSource
		val matchedTypes = matchContentTypes(q, context)
		if (matchedTypes.isNotEmpty()) {
			if (parserSource?.contentType != null && parserSource.contentType in matchedTypes) return true
			if (BOOK_CONTENT_TYPE != null && BOOK_CONTENT_TYPE in matchedTypes && manga.isSingleFileBook()) return true
		}
		if (parserSource != null && parserSource.locale.isNotEmpty()) {
			val matchedLocales = matchLocales(q, listOf(parserSource.locale))
			if (parserSource.locale.lowercase(Locale.ROOT) in matchedLocales) return true
		}
		val flags = matchFlags(q, context)
		for (flag in flags) {
			val hit = when (flag) {
				LibraryFilterFlag.DOWNLOADED -> true // in-memory path is used by the Downloaded observer
				LibraryFilterFlag.NSFW -> manga.isNsfw()
				LibraryFilterFlag.SAFE -> !manga.isNsfw() && (manga.contentRating == null || manga.contentRating == ContentRating.SAFE)
				LibraryFilterFlag.SUGGESTIVE -> manga.contentRating == ContentRating.SUGGESTIVE
				else -> false
			}
			if (hit) return true
		}
		return false
	}

	internal fun normalize(value: String): String {
		val decomposed = Normalizer.normalize(value.trim().lowercase(Locale.ROOT), Normalizer.Form.NFD)
		return COMBINING_DIACRITICS.replace(decomposed, "")
	}

	private fun tokenize(input: String): List<String> {
		val tokens = ArrayList<String>()
		val current = StringBuilder()
		var inQuotes = false
		var i = 0
		while (i < input.length) {
			val c = input[i]
			when {
				c == '"' -> inQuotes = !inQuotes
				c.isWhitespace() && !inQuotes -> {
					if (current.isNotEmpty()) {
						tokens.add(current.toString())
						current.clear()
					}
				}
				else -> current.append(c)
			}
			i++
		}
		if (current.isNotEmpty()) {
			tokens.add(current.toString())
		}
		return tokens
	}

	private fun matchesKeyword(query: String, keyword: String): Boolean {
		if (keyword.isEmpty()) return false
		return keyword == query || keyword.startsWith(query)
	}
}
