package org.koitharu.kotatsu.sourcescore.ui

import android.util.Log
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.sourcescore.data.CommunityApi
import org.koitharu.kotatsu.sourcescore.data.CommunityApiException
import org.koitharu.kotatsu.sourcescore.data.CommunityDatabase
import org.koitharu.kotatsu.sourcescore.data.CommunitySettings
import org.koitharu.kotatsu.sourcescore.data.ApiErrorDto
import org.koitharu.kotatsu.sourcescore.data.UserRatingEntity
import org.koitharu.kotatsu.sourcescore.domain.CommunityWorkResolver
import org.koitharu.kotatsu.sourcescore.data.RatingResponse
import javax.inject.Inject
import kotlin.math.roundToInt

private const val TAG = "CommunityRating"

/**
 * Drives the rating row on the details screen.
 *
 * A delegate rather than state on `DetailsViewModel`: that file is upstream Kotatsu's and this fork
 * has to keep rebasing onto it, so the community feature stays in its own package and touches the
 * screen at exactly one point.
 */
class CommunityRatingDelegate @Inject constructor(
	private val settings: CommunitySettings,
	private val api: CommunityApi,
	private val resolver: CommunityWorkResolver,
	private val database: CommunityDatabase,
) {

	val isAvailable: Boolean get() = settings.isEnabled

	/**
	 * Resolves the manga to a work and loads its rating.
	 *
	 * The work id is cached permanently, so this costs a network round trip once per manga per device
	 * and an indexed local read every time after (PLAN.md §5).
	 */
	suspend fun load(manga: Manga): RatingResponse? = withContext(Dispatchers.IO) {
		if (!settings.isEnabled) return@withContext null
		val workId = resolver.workIdFor(manga) ?: return@withContext null
		val (effectiveWorkId, response) = runCatchingCancellable { retryAfterMove(workId, api::fetchRating) }
			.onFailure { Log.w(TAG, "Rating fetch failed for work $workId", it) }
			.getOrNull() ?: return@withContext null
		syncLocalRating(effectiveWorkId, response.mine?.let { (it * 2.0).roundToInt().coerceIn(1, 10) })
		response
	}

	/**
	 * The community's id for this manga, for the comment sheet.
	 *
	 * Exposed here rather than injecting the resolver separately, so the details screen keeps exactly
	 * one community collaborator and the fork has one line to re-apply after an upstream rebase.
	 */
	suspend fun workId(manga: Manga): String? = withContext(Dispatchers.IO) {
		resolver.workIdFor(manga)
	}

	/**
	 * The key a chapter's comment thread is scoped to - the chapter *number*, not the local id.
	 *
	 * Kotatsu's chapter id is a hash of the source's own url: different on every source, and
	 * different again on another device. Scoping a thread to it would give every reader their own
	 * private chapter thread and call it a community.
	 */
	fun chapterKey(chapterNumber: Float): Long? = resolver.chapterKey(chapterNumber)

	/** @param stars 0.5..5.0, sent as half-star steps. Zero clears the rating. */
	suspend fun rate(manga: Manga, stars: Float): RatingResponse? = withContext(Dispatchers.IO) {
		if (!settings.isEnabled) return@withContext null
		val workId = resolver.workIdFor(manga) ?: return@withContext null
		val value = (stars * 2).roundToInt().coerceIn(0, 10)
		val (effectiveWorkId, response) = runCatchingCancellable {
			retryAfterMove(workId) { id ->
				if (value == 0) api.clearRating(id) else api.setRating(id, value)
			}
		}.onFailure { Log.w(TAG, "Rating update failed for work $workId", it) }.getOrNull() ?: return@withContext null
		syncLocalRating(effectiveWorkId, value.takeIf { it > 0 })
		response
	}

	private suspend fun syncLocalRating(workId: String, value: Int?) {
		runCatchingCancellable {
			val dao = database.getUserRatingDao()
			if (value != null && value > 0) {
				dao.upsert(UserRatingEntity(workId = workId, value = value, updatedAt = System.currentTimeMillis()))
			} else {
				dao.delete(workId)
			}
		}.onFailure { Log.w(TAG, "Local rating mirror failed for work $workId", it) }
	}

	private suspend fun <T> retryAfterMove(workId: String, request: suspend (String) -> T): Pair<String, T> =
		try {
			workId to request(workId)
		} catch (error: CommunityApiException) {
			val movedTo = error.error.movedTo
			if (error.error.error != ApiErrorDto.WORK_MOVED || movedTo.isNullOrBlank()) throw error
			resolver.repoint(workId, movedTo)
			database.getUserRatingDao().repoint(workId, movedTo)
			movedTo to request(movedTo)
		}

}

/**
 * Binds a row of star buttons to the rating.
 *
 * Only user taps are reported: a value arriving from the server sets the icons directly, because a
 * listener that fired on every programmatic change would re-submit the rating every time the screen
 * opened.
 *
 * Tapping the star you already have clears the rating, which is the only way to undo one - there is
 * no zeroth star to press.
 */
class StarRowBinder(
	private val stars: List<MaterialButton>,
	private val scope: CoroutineScope,
	/** Returns false when the rating did not go ahead, and the stars go back to what they showed. */
	private val onRate: suspend (Float) -> Boolean,
) {

	private var current = 0

	init {
		stars.forEachIndexed { index, button ->
			button.setOnClickListener {
				val previous = current
				val value = if (current == index + 1) 0 else index + 1
				render(value)
				scope.launch {
					if (!onRate(value.toFloat())) render(previous)
				}
			}
		}
	}

	/** @param value whole stars, 0 for unrated. Fractions round to the nearest star. */
	fun setRating(value: Float) = render(Math.round(value).coerceIn(0, stars.size))

	/** Stars are enabled only once there is a work to rate. */
	fun setEnabled(enabled: Boolean) {
		stars.forEach { it.isEnabled = enabled }
	}

	private fun render(value: Int) {
		current = value
		stars.forEachIndexed { index, button ->
			button.setIconResource(
				if (index < value) R.drawable.ic_star_rate else R.drawable.ic_star_rate_outline,
			)
		}
	}
}
