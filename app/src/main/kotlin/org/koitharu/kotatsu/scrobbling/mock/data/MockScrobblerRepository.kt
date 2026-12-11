package org.koitharu.kotatsu.scrobbling.mock.data

import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblerRepository
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblingEntity
import org.koitharu.kotatsu.scrobbling.common.data.TrackingPendingStore
import org.koitharu.kotatsu.scrobbling.common.domain.TrackerTitleMatcher
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerLibraryEntry
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerManga
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerMangaInfo
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerUser
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblingStatus
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * In-memory mock tracker repository for hands-on testing of Auto-Track, Deferred Ambiguous Match
 * Popup, Library Backfill, Non-Downgrade Sync, and Tracker Import without real tracker accounts.
 */
@Singleton
class MockScrobblerRepository @Inject constructor(
	private val settings: AppSettings,
	private val db: MangaDatabase,
	private val pendingStore: TrackingPendingStore,
) : ScrobblerRepository {

	private data class RemoteRate(
		val rateId: Int,
		val targetId: Long,
		val title: String,
		val altTitle: String?,
		val coverUrl: String?,
		var status: String,
		var chapter: Int,
		var rating: Float,
		var comment: String?,
	)

	private val remoteCatalog = ConcurrentHashMap<Long, ScrobblerMangaInfo>()
	private val remoteRates = ConcurrentHashMap<Long, RemoteRate>()

	init {
		seedCatalog()
	}

	override val oauthUrl: String = "kotatsu://mock-tracker-auth"

	override val isAuthorized: Boolean
		get() = false

	override val cachedUser: ScrobblerUser?
		get() = if (isAuthorized) MOCK_USER else null

	override suspend fun authorize(code: String?) {
		settings.isTrackerTestMode = true
	}

	override suspend fun loadUser(): ScrobblerUser = MOCK_USER

	override fun logout() {
		settings.isTrackerTestMode = false
	}

	suspend fun disableAndCleanUp() {
		settings.isTrackerTestMode = false
		db.getScrobblingDao().deleteTestModeRates()
		pendingStore.clearAll()
	}

	suspend fun resetTestState() {
		db.getScrobblingDao().deleteTestModeRates()
		pendingStore.clearAll()
		remoteCatalog.clear()
		remoteRates.clear()
		seedCatalog()
		settings.isBackfillPrompted = false
	}

	override suspend fun unregister(mangaId: Long) {
		db.getScrobblingDao().delete(ScrobblerService.MOCK.id, mangaId)
	}

	override suspend fun findManga(query: String, offset: Int): List<ScrobblerManga> {
		if (offset > 0) return emptyList()
		val trimmed = query.trim()
		if (trimmed.isEmpty()) return emptyList()

		val scenario = settings.trackerTestScenario
		if (scenario == AppSettings.TRACKER_TEST_SCENARIO_NO_MATCH) {
			return emptyList()
		}

		// Check built-in catalog hits first
		val normQuery = TrackerTitleMatcher.normalize(trimmed)
		val catalogHits = SEEDED_ENTRIES.filter { entry ->
			entry.allTitles.any { title ->
				val norm = TrackerTitleMatcher.normalize(title)
				norm.contains(normQuery) || normQuery.contains(norm)
			}
		}.map { entry ->
			registerCatalogEntry(entry.targetId, entry.title, entry.coverUrl, entry.externalUrl)
			ScrobblerManga(
				id = entry.targetId,
				name = entry.title,
				altName = entry.altTitles.firstOrNull(),
				cover = entry.coverUrl,
				url = entry.externalUrl,
				isBestMatch = TrackerTitleMatcher.normalize(entry.title) == normQuery,
			)
		}

		val forceAmbiguous = scenario == AppSettings.TRACKER_TEST_SCENARIO_AMBIGUOUS ||
			(scenario == AppSettings.TRACKER_TEST_SCENARIO_MIXED && isMixedAmbiguous(normQuery))

		if (forceAmbiguous) {
			val baseId = syntheticTargetId(normQuery)
			val baseTitle = catalogHits.firstOrNull()?.name ?: trimmed
			val cover = catalogHits.firstOrNull()?.cover
			val c1 = ScrobblerManga(
				id = baseId,
				name = "$baseTitle (Manga)",
				altName = "$baseTitle Original",
				cover = cover,
				url = "https://mock.tracker.local/manga/$baseId",
				isBestMatch = false,
			)
			val c2 = ScrobblerManga(
				id = baseId + 1,
				name = "$baseTitle: Side Story",
				altName = "$baseTitle Spin-off",
				cover = cover,
				url = "https://mock.tracker.local/manga/${baseId + 1}",
				isBestMatch = false,
			)
			val c3 = ScrobblerManga(
				id = baseId + 2,
				name = "$baseTitle (Official Colored)",
				altName = "$baseTitle Webtoon",
				cover = cover,
				url = "https://mock.tracker.local/manga/${baseId + 2}",
				isBestMatch = false,
			)
			listOf(c1, c2, c3).forEach {
				registerCatalogEntry(it.id, it.name, it.cover, it.url)
			}
			// Notice c1 and c3 both normalize to exact baseTitle -> TrackerTitleMatcher sees 2 tied
			// exact candidates and returns Ambiguous so you can always test the selector UI!
			return listOf(c1, c3, c2)
		}

		if (catalogHits.isNotEmpty()) {
			return catalogHits
		}

		// Dynamic exact match for any title in user's local library (great for testing auto-track & backfill!)
		val targetId = syntheticTargetId(normQuery)
		val url = "https://mock.tracker.local/manga/$targetId"
		registerCatalogEntry(targetId, trimmed, null, url)
		// Every 5th dynamic title simulates pre-existing higher progress (Ch. 42) to demonstrate non-downgrade sync
		if (abs(normQuery.hashCode()) % 5 == 0 && !remoteRates.containsKey(targetId)) {
			remoteRates[targetId] = RemoteRate(
				rateId = targetId.toInt(),
				targetId = targetId,
				title = trimmed,
				altTitle = null,
				coverUrl = null,
				status = "CURRENT",
				chapter = 42,
				rating = 0.85f,
				comment = "Pre-existing remote progress (Test Mode)",
			)
		}
		return listOf(
			ScrobblerManga(
				id = targetId,
				name = trimmed,
				altName = null,
				cover = null,
				url = url,
				isBestMatch = true,
			),
		)
	}

	override suspend fun getMangaInfo(id: Long): ScrobblerMangaInfo {
		return remoteCatalog[id] ?: ScrobblerMangaInfo(
			id = id,
			name = remoteRates[id]?.title ?: "Mock Series #$id",
			cover = remoteRates[id]?.coverUrl.orEmpty(),
			url = "https://mock.tracker.local/manga/$id",
			descriptionHtml = "Tracked via Kotatsu-Redo Tracker Test Mode.",
		)
	}

	override suspend fun createRate(mangaId: Long, scrobblerMangaId: Long) {
		val info = getMangaInfo(scrobblerMangaId)
		val rate = remoteRates.getOrPut(scrobblerMangaId) {
			RemoteRate(
				rateId = (scrobblerMangaId and 0x7FFFFFFFL).toInt().coerceAtLeast(1),
				targetId = scrobblerMangaId,
				title = info.name,
				altTitle = null,
				coverUrl = info.cover.takeIf { it.isNotBlank() },
				status = "CURRENT",
				chapter = 0,
				rating = 0f,
				comment = null,
			)
		}
		saveLocalEntity(rate, mangaId)
	}

	override suspend fun updateRate(rateId: Int, mangaId: Long, chapter: Int) {
		val existing = db.getScrobblingDao().find(ScrobblerService.MOCK.id, mangaId)
		val targetId = existing?.targetId ?: rateId.toLong()
		val rate = remoteRates.getOrPut(targetId) {
			RemoteRate(
				rateId = rateId,
				targetId = targetId,
				title = remoteCatalog[targetId]?.name ?: "Mock Series #$targetId",
				altTitle = null,
				coverUrl = remoteCatalog[targetId]?.cover,
				status = existing?.status ?: "CURRENT",
				chapter = chapter,
				rating = existing?.rating ?: 0f,
				comment = existing?.comment,
			)
		}
		rate.chapter = chapter
		saveLocalEntity(rate, mangaId)
	}

	override suspend fun updateRate(
		rateId: Int,
		mangaId: Long,
		rating: Float,
		status: String?,
		comment: String?,
	) {
		val existing = db.getScrobblingDao().find(ScrobblerService.MOCK.id, mangaId)
		val targetId = existing?.targetId ?: rateId.toLong()
		val rate = remoteRates.getOrPut(targetId) {
			RemoteRate(
				rateId = rateId,
				targetId = targetId,
				title = remoteCatalog[targetId]?.name ?: "Mock Series #$targetId",
				altTitle = null,
				coverUrl = remoteCatalog[targetId]?.cover,
				status = status ?: "CURRENT",
				chapter = existing?.chapter ?: 0,
				rating = rating,
				comment = comment,
			)
		}
		if (status != null) rate.status = status
		rate.rating = rating.coerceIn(0f, 1f)
		rate.comment = comment
		saveLocalEntity(rate, mangaId)
	}

	override suspend fun fetchUserList(): List<ScrobblerLibraryEntry> {
		return SEEDED_ENTRIES.map { seed ->
			val live = remoteRates[seed.targetId]
			if (live != null) {
				seed.copy(
					chaptersRead = live.chapter,
					rating = live.rating,
					status = parseStatus(live.status) ?: seed.status,
				)
			} else {
				seed
			}
		}
	}

	private suspend fun saveLocalEntity(rate: RemoteRate, mangaId: Long) {
		db.getScrobblingDao().upsert(
			ScrobblingEntity(
				scrobbler = ScrobblerService.MOCK.id,
				id = rate.rateId,
				mangaId = mangaId,
				targetId = rate.targetId,
				status = rate.status,
				chapter = rate.chapter,
				comment = rate.comment,
				rating = rate.rating.coerceIn(0f, 1f),
			),
		)
	}

	private fun registerCatalogEntry(id: Long, name: String, cover: String?, url: String) {
		remoteCatalog.putIfAbsent(
			id,
			ScrobblerMangaInfo(
				id = id,
				name = name,
				cover = cover.orEmpty(),
				url = url,
				descriptionHtml = "Mock tracker entry for $name (Test Mode).",
			),
		)
	}

	private fun seedCatalog() {
		for (entry in SEEDED_ENTRIES) {
			registerCatalogEntry(entry.targetId, entry.title, entry.coverUrl, entry.externalUrl)
			remoteRates[entry.targetId] = RemoteRate(
				rateId = entry.rateId,
				targetId = entry.targetId,
				title = entry.title,
				altTitle = entry.altTitles.firstOrNull(),
				coverUrl = entry.coverUrl,
				status = encodeStatus(entry.status),
				chapter = entry.chaptersRead,
				rating = entry.rating,
				comment = null,
			)
		}
	}

	private fun isMixedAmbiguous(normQuery: String): Boolean {
		if (normQuery.contains("ambig") || normQuery.contains("solo") || normQuery.contains("berserk")) {
			return true
		}
		return abs(normQuery.hashCode()) % 3 == 0
	}

	private fun syntheticTargetId(normQuery: String): Long =
		900_000L + (abs(normQuery.hashCode().toLong()) % 90_000L)

	private fun encodeStatus(status: ScrobblingStatus?): String = when (status) {
		ScrobblingStatus.PLANNED -> "PLANNING"
		ScrobblingStatus.READING -> "CURRENT"
		ScrobblingStatus.RE_READING -> "REPEATING"
		ScrobblingStatus.COMPLETED -> "COMPLETED"
		ScrobblingStatus.ON_HOLD -> "PAUSED"
		ScrobblingStatus.DROPPED -> "DROPPED"
		null -> "CURRENT"
	}

	private fun parseStatus(raw: String?): ScrobblingStatus? = when (raw) {
		"PLANNING" -> ScrobblingStatus.PLANNED
		"CURRENT" -> ScrobblingStatus.READING
		"REPEATING" -> ScrobblingStatus.RE_READING
		"COMPLETED" -> ScrobblingStatus.COMPLETED
		"PAUSED" -> ScrobblingStatus.ON_HOLD
		"DROPPED" -> ScrobblingStatus.DROPPED
		else -> null
	}

	companion object {
		val MOCK_USER = ScrobblerUser(
			id = 999999L,
			nickname = "Test Reader (Mock)",
			avatar = null,
			service = ScrobblerService.MOCK,
		)

		val SEEDED_ENTRIES: List<ScrobblerLibraryEntry> = listOf(
			ScrobblerLibraryEntry(
				service = ScrobblerService.MOCK,
				rateId = 9001,
				targetId = 118586L,
				title = "Frieren: Beyond Journey's End",
				altTitles = listOf("Sousou no Frieren"),
				coverUrl = "https://s4.anilist.co/file/anilistcdn/media/manga/cover/large/bx118586-F0Lp86XQV7du.jpg",
				status = ScrobblingStatus.READING,
				chaptersRead = 118,
				rating = 0.95f,
				externalUrl = "https://mock.tracker.local/manga/118586",
			),
			ScrobblerLibraryEntry(
				service = ScrobblerService.MOCK,
				rateId = 9002,
				targetId = 30656L,
				title = "Vagabond",
				altTitles = listOf("バガボンド"),
				coverUrl = "https://s4.anilist.co/file/anilistcdn/media/manga/cover/large/bx30656-dNNIEyEbjnrT.jpg",
				status = ScrobblingStatus.ON_HOLD,
				chaptersRead = 327,
				rating = 1.0f,
				externalUrl = "https://mock.tracker.local/manga/30656",
			),
			ScrobblerLibraryEntry(
				service = ScrobblerService.MOCK,
				rateId = 9003,
				targetId = 119257L,
				title = "Omniscient Reader's Viewpoint",
				altTitles = listOf("Omniscient Reader", "Jeonjijeok Dokja Sijeom"),
				coverUrl = "https://s4.anilist.co/file/anilistcdn/media/manga/cover/large/bx119257-KTu7bmR42423.jpg",
				status = ScrobblingStatus.READING,
				chaptersRead = 195,
				rating = 0.9f,
				externalUrl = "https://mock.tracker.local/manga/119257",
			),
			ScrobblerLibraryEntry(
				service = ScrobblerService.MOCK,
				rateId = 9004,
				targetId = 132029L,
				title = "Dandadan",
				altTitles = listOf("ダンダダン"),
				coverUrl = "https://s4.anilist.co/file/anilistcdn/media/manga/cover/large/bx132029-8582647.jpg",
				status = ScrobblingStatus.READING,
				chaptersRead = 142,
				rating = 0.88f,
				externalUrl = "https://mock.tracker.local/manga/132029",
			),
			ScrobblerLibraryEntry(
				service = ScrobblerService.MOCK,
				rateId = 9005,
				targetId = 30013L,
				title = "One Piece",
				altTitles = listOf("ワンピース"),
				coverUrl = "https://s4.anilist.co/file/anilistcdn/media/manga/cover/large/bx30013-tCo7g0z0Z3J2.jpg",
				status = ScrobblingStatus.READING,
				chaptersRead = 1110,
				rating = 0.96f,
				externalUrl = "https://mock.tracker.local/manga/30013",
			),
			ScrobblerLibraryEntry(
				service = ScrobblerService.MOCK,
				rateId = 9006,
				targetId = 30002L,
				title = "Berserk",
				altTitles = listOf("ベルセルク"),
				coverUrl = "https://s4.anilist.co/file/anilistcdn/media/manga/cover/large/bx30002-7EzO7o21jzeF.jpg",
				status = ScrobblingStatus.ON_HOLD,
				chaptersRead = 375,
				rating = 0.98f,
				externalUrl = "https://mock.tracker.local/manga/30002",
			),
			ScrobblerLibraryEntry(
				service = ScrobblerService.MOCK,
				rateId = 9007,
				targetId = 105778L,
				title = "Chainsaw Man",
				altTitles = listOf("チェンソーマン"),
				coverUrl = "https://s4.anilist.co/file/anilistcdn/media/manga/cover/large/bx105778-74YTQilemUBd.png",
				status = ScrobblingStatus.READING,
				chaptersRead = 160,
				rating = 0.85f,
				externalUrl = "https://mock.tracker.local/manga/105778",
			),
			ScrobblerLibraryEntry(
				service = ScrobblerService.MOCK,
				rateId = 9008,
				targetId = 105398L,
				title = "Solo Leveling",
				altTitles = listOf("Na Honjaman Level Up"),
				coverUrl = "https://s4.anilist.co/file/anilistcdn/media/manga/cover/large/bx105398-b673Vt5ZSuz3.jpg",
				status = ScrobblingStatus.COMPLETED,
				chaptersRead = 200,
				rating = 0.84f,
				externalUrl = "https://mock.tracker.local/manga/105398",
			),
			ScrobblerLibraryEntry(
				service = ScrobblerService.MOCK,
				rateId = 9009,
				targetId = 125828L,
				title = "Sakamoto Days",
				altTitles = listOf("SAKAMOTO DAYS"),
				coverUrl = "https://s4.anilist.co/file/anilistcdn/media/manga/cover/large/bx125828-4382524.jpg",
				status = ScrobblingStatus.PLANNED,
				chaptersRead = 0,
				rating = 0f,
				externalUrl = "https://mock.tracker.local/manga/125828",
			),
			ScrobblerLibraryEntry(
				service = ScrobblerService.MOCK,
				rateId = 9010,
				targetId = 169355L,
				title = "Kagurabachi",
				altTitles = listOf("カグラバチ"),
				coverUrl = "https://s4.anilist.co/file/anilistcdn/media/manga/cover/large/bx169355-3988424.jpg",
				status = ScrobblingStatus.READING,
				chaptersRead = 48,
				rating = 0.87f,
				externalUrl = "https://mock.tracker.local/manga/169355",
			),
		)
	}
}
