package org.koitharu.kotatsu.suggestions.domain

import org.koitharu.kotatsu.discover.domain.DiscoverRanking
import org.koitharu.kotatsu.sourcescore.data.SimilarWorkDto
import java.time.Duration
import java.time.Instant
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/** A work the server suggested, with the score it has on this device so far. */
internal data class RankedWork(
	val dto: SimilarWorkDto,
	val score: Double,
	val hits: Int = 1,
	val topSeedId: Long = 0L,
)

/** Something the reader has read, as a place to start suggesting from. */
internal class SeedCandidate<T>(val item: T, val tags: Set<String>, val weight: Double)

/**
 * The ranking decisions made on the device, kept free of Android and network code so each one can be
 * tested on its own.
 */
internal object SuggestionRanking {

	/** How much a full genre overlap with an earlier pick costs: half its score at most. */
	const val DIVERSITY = 0.5

	/** Re-ranking looks this many times deeper than it returns, so variety has something to pick. */
	const val DIVERSITY_POOL = 3

	/** Per dropped manga a candidate is like: two of them make it a quarter as likely. */
	const val DROPPED_PENALTY = 0.5

	/** Soft cross-seed caps inside the top slots of the global "For You" list. */
	const val TOP_CAP_WINDOW = 15
	const val MAX_PER_CREATOR_TOP = 2
	const val MAX_RELATIONS_TOP = 2

	/** Half-star ratings at or below this (<= 2.5 stars) are treated as dropped/disliked. */
	const val LOW_RATING_MAX = 5

	/** Under a tenth read... */
	const val DROPPED_MAX_PERCENT = 0.1f

	/** ...and untouched this long counts as left, not merely paused. */
	val DROPPED_AFTER: Duration = Duration.ofDays(21)

	/**
	 * The best [count] of [candidates], re-ranked so the list is not twenty variations of one thing.
	 *
	 * Greedy maximal marginal relevance: each pick's score is discounted by how much its genres
	 * overlap the closest pick already made, so a slightly weaker match with something new beats a
	 * near-copy of what is already listed. When [enforceTopCaps] is true (global "For You" list),
	 * also enforces soft cross-seed caps of at most [MAX_PER_CREATOR_TOP] works per creator hash
	 * and [MAX_RELATIONS_TOP] works with non-null `relation` inside the first [TOP_CAP_WINDOW]
	 * slots, deferring extras lower rather than dropping them.
	 */
	fun diversify(
		candidates: Collection<RankedWork>,
		count: Int,
		enforceTopCaps: Boolean = true,
	): List<RankedWork> {
		val pool = candidates.sortedByDescending { it.score }.take(count * DIVERSITY_POOL).toMutableList()
		val picked = ArrayList<RankedWork>(minOf(count, pool.size))
		val creatorCounts = HashMap<String, Int>()
		var relationCount = 0
		var lastScore = Double.POSITIVE_INFINITY

		fun isCapped(candidate: RankedWork): Boolean {
			if (!enforceTopCaps || picked.size >= TOP_CAP_WINDOW) return false
			if (candidate.dto.relation != null && relationCount >= MAX_RELATIONS_TOP) return true
			return candidate.dto.creators.any { (creatorCounts[it] ?: 0) >= MAX_PER_CREATOR_TOP }
		}

		while (pool.isNotEmpty() && picked.size < count) {
			var bestIndex = -1
			var bestScore = Double.NEGATIVE_INFINITY
			var fallbackIndex = 0
			var fallbackScore = Double.NEGATIVE_INFINITY
			pool.forEachIndexed { index, candidate ->
				val overlap = picked.maxOfOrNull { genreOverlap(it.dto, candidate.dto) } ?: 0.0
				val score = candidate.score * (1.0 - DIVERSITY * overlap)
				if (score > fallbackScore) {
					fallbackScore = score
					fallbackIndex = index
				}
				if (!isCapped(candidate) && score > bestScore) {
					bestScore = score
					bestIndex = index
				}
			}
			val chosenIndex = if (bestIndex >= 0) bestIndex else fallbackIndex
			val chosenScore = (if (bestIndex >= 0) bestScore else fallbackScore).coerceAtMost(lastScore)
			val chosen = pool.removeAt(chosenIndex).copy(score = chosenScore)
			lastScore = chosenScore
			chosen.dto.creators.forEach { creatorCounts.merge(it, 1, Int::plus) }
			if (chosen.dto.relation != null) relationCount++
			picked += chosen
		}
		return picked
	}

	/** Jaccard overlap of two works' genres; nothing in common when either has none. */
	fun genreOverlap(a: SimilarWorkDto, b: SimilarWorkDto): Double {
		if (a.genres.isEmpty() || b.genres.isEmpty()) {
			return 0.0
		}
		val shared = a.genres.count { it in b.genres }
		return shared.toDouble() / (a.genres.size + b.genres.size - shared)
	}

	/**
	 * [score] for a work like [droppedHits] of the manga the reader dropped: ranked down rather than
	 * out, because leaving one title says little about a whole genre.
	 */
	fun penalizeDropped(score: Double, droppedHits: Int): Double =
		if (droppedHits <= 0) score else score * DROPPED_PENALTY.pow(droppedHits)

	/**
	 * Opened, barely read and left for weeks. [percent] is the reading progress from history, which
	 * is negative when unknown - and unknown is not evidence of anything. [chapters] is 0 when unknown;
	 * see [ReadingExtent].
	 */
	fun isDropped(percent: Float, updatedAt: Instant, now: Instant, chapters: Int = 0): Boolean =
		ReadingExtent.isDropped(percent, chapters, updatedAt, now)

	/** How fast reading something longer ago stops saying what they want now: half as much 10 titles back. */
	private const val SEED_RECENCY_SPAN = 10.0
	private const val SEED_FINISHED_BONUS = 1.5
	private const val SEED_FAVOURITE_BONUS = 1.3

	/** Pages read for a title to count twice as much as one merely opened. */
	private const val ENGAGEMENT_PAGES = 200.0
	private const val ENGAGEMENT_MAX = 3.0

	/** Roughly, and only used to compare titles with each other. */
	private const val PAGES_PER_CHAPTER = 25

	/** How long until something read says half as much about what they want now, and how little it can come to. */
	private const val FADE_HALF_LIFE_DAYS = 180.0
	private const val FADE_FLOOR = 0.25

	/**
	 * How much time spent on a title says, beyond having opened it. Percent read cannot say this: a third of a
	 * thousand chapters is far more of someone's time than all of a short one. Grows slowly and stops, so that
	 * the one enormous series somebody has been on for years does not become all there is to them.
	 */
	fun engagement(pagesRead: Int): Double =
		(1.0 + ln(1.0 + pagesRead.coerceAtLeast(0) / ENGAGEMENT_PAGES) / ln(2.0)).coerceAtMost(ENGAGEMENT_MAX)

	/**
	 * Pages read of a title, as well as can be told. Reading statistics are off unless turned on, so for most
	 * people the only record is how far through how many chapters they are. Never less than either says.
	 */
	fun pagesRead(recorded: Int, percent: Float?, chapters: Int?): Int {
		val estimated = if (percent != null && chapters != null && chapters > 0) {
			(percent.coerceIn(0f, 1f) * chapters * PAGES_PER_CHAPTER).toInt()
		} else {
			0
		}
		return maxOf(recorded, estimated)
	}

	/** What they read long ago still says something about them, only less than what they are reading now. */
	fun fade(age: Duration): Double =
		0.5.pow(age.toHours().coerceAtLeast(0) / 24.0 / FADE_HALF_LIFE_DAYS).coerceAtLeast(FADE_FLOOR)

	/**
	 * Weight multiplier for a user's own half-star rating (`1..10`), or `1.0` when unrated.
	 * Ratings <= 2.5 stars (`<= 5`) zero out the title as a positive seed/taste contributor.
	 */
	fun ratingMultiplier(userRating: Int?): Double = when {
		userRating == null -> 1.0
		userRating <= LOW_RATING_MAX -> 0.0
		userRating <= 7 -> 0.75
		userRating == 8 -> 1.2
		else -> 1.45
	}

	/**
	 * How much one title has to say as a place to start.
	 *
	 * @param recency how many others they have read since
	 * @param percent how far they got, negative if not known
	 * @param pagesRead how many pages of it they have read, 0 if not known
	 * @param chapters how many chapters it has, 0 if not known
	 * @param userRating user's half-star rating (1..10), or null if unrated
	 */
	fun seedWeight(
		recency: Int,
		percent: Float,
		isFavourite: Boolean,
		pagesRead: Int = 0,
		chapters: Int = 0,
		userRating: Int? = null,
	): Double {
		val ratingFactor = ratingMultiplier(userRating)
		if (ratingFactor <= 0.0) return 0.0
		var weight = 1.0 / (1.0 + recency / SEED_RECENCY_SPAN)
		if (ReadingExtent.isRead(percent, chapters)) weight *= SEED_FINISHED_BONUS
		if (isFavourite) weight *= SEED_FAVOURITE_BONUS
		return weight * engagement(pagesRead) * ratingFactor
	}

	/**
	 * The best places to start from, best first, and not all alike. Only so many can be asked about, and eight
	 * villainess titles in a row would be asking the same question eight times, while they also read action.
	 */
	fun <T> pickSeeds(candidates: List<SeedCandidate<T>>, limit: Int): List<T> =
		pickSeedCandidates(candidates, limit).map { it.item }

	/** [pickSeeds], keeping each pick's weight, for whoever asks the picks and has to say how much each answer counts. */
	fun <T> pickSeedCandidates(candidates: List<SeedCandidate<T>>, limit: Int): List<SeedCandidate<T>> {
		val pool = candidates.toMutableList()
		val picked = ArrayList<SeedCandidate<T>>(minOf(limit, pool.size))
		while (pool.isNotEmpty() && picked.size < limit) {
			var bestIndex = 0
			var bestScore = Double.NEGATIVE_INFINITY
			pool.forEachIndexed { index, candidate ->
				val overlap = picked.maxOfOrNull { tagOverlap(it.tags, candidate.tags) } ?: 0.0
				val score = candidate.weight * (1.0 - DIVERSITY * overlap)
				if (score > bestScore) {
					bestScore = score
					bestIndex = index
				}
			}
			picked += pool.removeAt(bestIndex)
		}
		return picked
	}

	private fun tagOverlap(a: Set<String>, b: Set<String>): Double {
		if (a.isEmpty() || b.isEmpty()) {
			return 0.0
		}
		val shared = a.count { it in b }
		return shared.toDouble() / (a.size + b.size - shared)
	}

	/** How strongly being widely read counts against a work - see [dampPopularity]. */
	const val POPULARITY_DAMPING = 0.1

	/** Half-saturation constant for per-seed score confidence in [combineAnswers]. */
	const val SEED_CONFIDENCE_HALF = 1.0

	/** Gentle multi-seed consensus boost (`1 + CONSENSUS_LIFT * ln(hits)`). */
	const val CONSENSUS_LIFT = 0.15

	/** Tag titles compared across sources: `Action`, ` action ` and `ACTION` are one tag. */
	fun normalizeTag(title: String): String = title.trim().lowercase()

	/**
	 * The reader's most telling tags, most telling first: frequent in what they read and rare in
	 * everything else - TF-IDF, with [rarity] as the inverse document frequency.
	 *
	 * Ranking by frequency alone always crowns `action` or `fantasy`, and searching a source for those
	 * returns its most popular titles rather than anything close to this reader. A tag on only one of
	 * the reader's manga comes after every recurring one however rare it is: one title's odd tag is
	 * not a taste.
	 *
	 * @param seedTags the tag titles of every manga read, one entry per manga carrying it
	 * @return original titles, as the sources spell them
	 */
	fun distinctiveTags(seedTags: List<String>, rarity: (String) -> Double, limit: Int): List<String> {
		val counts = LinkedHashMap<String, Pair<String, Int>>()
		seedTags.forEach { title ->
			// `martial-arts`, `martial arts` and `Martial_Arts` are one taste, and a tag that says nothing is none
			val key = DiscoverRanking.canonicalTag(title) ?: return@forEach
			val existing = counts[key]
			counts[key] = (existing?.first ?: title) to ((existing?.second ?: 0) + 1)
		}
		val (recurring, once) = counts.values.partition { it.second >= 2 }
		fun rank(tags: List<Pair<String, Int>>) = tags
			.sortedByDescending { (title, count) -> count * rarity(title) }
			.map { it.first }
		return (rank(recurring) + rank(once)).take(limit)
	}

	/**
	 * Overlap of two tag sets with each tag weighted by its [rarity]: sharing `villainess` counts for
	 * far more than sharing `action`, and a manga carrying thirty tags does not win by sheer number.
	 */
	fun weightedOverlap(a: Set<String>, b: Set<String>, rarity: (String) -> Double): Double {
		if (a.isEmpty() || b.isEmpty()) {
			return 0.0
		}
		val shared = a.sumOf { if (it in b) rarity(it) else 0.0 }
		val union = a.sumOf(rarity) + b.sumOf { if (it in a) 0.0 else rarity(it) }
		return if (union > 0.0) shared / union else 0.0
	}

	/**
	 * [score] discounted by how widely read the work is, [readers] being the accounts the server has
	 * seen it with. Mild and logarithmic: a close match that is also popular still shows, but
	 * popularity alone no longer lifts a looser match above a closer, less known one.
	 */
	/**
	 * Scores brought into the 0..1 a suggestion is stored with, without losing their order.
	 *
	 * Moving a score towards the reader's taste can take it past 1, and it used to be cut off there: most of a
	 * list then sat at exactly 1 and came out in whatever order the sources had answered. Dividing all of them by
	 * the highest keeps who is ahead of whom. Scores already within 1 are left as they are, and one that is not a
	 * number counts as nothing.
	 */
	fun rescale(scores: List<Double>): List<Float> {
		val clean = scores.map { if (it.isNaN() || it < 0.0) 0.0 else it }
		val highest = clean.maxOrNull()?.takeIf { it > 1.0 } ?: 1.0
		return clean.map { (it / highest).toFloat().coerceIn(0f, 1f) }
	}

	fun dampPopularity(score: Double, readers: Int): Double =
		score / (1.0 + POPULARITY_DAMPING * ln(1.0 + readers.coerceAtLeast(0)))

	/** The server's rarity weight, or the shared-genre count when talking to an older server. */
	fun rawWeight(work: SimilarWorkDto): Double = if (work.score > 0.0) work.score else work.sharedGenres.toDouble()

	/**
	 * What the server answered about one seed, and how much that seed counts.
	 *
	 * @param seedWeight what [seedWeight] made of the seed, or anything in the same scale
	 * @param seedId manga id of the seed (optional, used to record [RankedWork.topSeedId])
	 */
	class SeedAnswer(val seedWeight: Double, val similar: List<SimilarWorkDto>, val seedId: Long = 0L)

	/**
	 * The answers about every seed, merged into one score for each work.
	 *
	 * Each seed's answer is normalized by its top candidate and scaled by a smooth confidence
	 * factor (`top / (top + SEED_CONFIDENCE_HALF)`) so strong multi-signal seeds stay ahead of
	 * weak cold-start genre-overlap seeds without letting one outlier hijack the list. Candidates
	 * recommended by multiple seeds also receive a gentle consensus lift (`1 + 0.15 * ln(hits)`).
	 *
	 * @param seeds works that were asked about, which are never their own suggestions
	 */
	internal fun combineAnswers(answers: List<SeedAnswer>, seeds: Set<String>, excludeNsfw: Boolean): Map<String, RankedWork> {
		val heaviest = answers.maxOfOrNull { it.seedWeight }?.takeIf { it > 0.0 && it.isFinite() }
		class Accumulator(
			val dto: SimilarWorkDto,
			var baseScore: Double,
			var hits: Int,
			var topSeedId: Long,
			var bestContribution: Double,
		)
		val accumulators = LinkedHashMap<String, Accumulator>()
		answers.forEach { answer ->
			val eligible = answer.similar.filter { dto ->
				dto.workId !in seeds && !(excludeNsfw && dto.nsfw) && dto.sources.isNotEmpty()
			}
			val top = eligible.maxOfOrNull { rawWeight(it) }?.takeIf { it > 0.0 && it.isFinite() } ?: return@forEach
			val seedShare = if (heaviest == null || answer.seedWeight <= 0.0) 1.0 else (answer.seedWeight / heaviest).coerceAtMost(1.0)
			val seedConfidence = top / (top + SEED_CONFIDENCE_HALF)
			eligible.forEach { dto ->
				val raw = rawWeight(dto).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
				val contribution = (raw / top) * seedConfidence * seedShare
				val existing = accumulators[dto.workId]
				if (existing == null) {
					accumulators[dto.workId] = Accumulator(
						dto = dto,
						baseScore = contribution,
						hits = 1,
						topSeedId = answer.seedId,
						bestContribution = contribution,
					)
				} else {
					existing.baseScore += contribution
					existing.hits += 1
					if (contribution > existing.bestContribution) {
						existing.bestContribution = contribution
						existing.topSeedId = answer.seedId
					}
				}
			}
		}
		val candidates = LinkedHashMap<String, RankedWork>(accumulators.size)
		accumulators.forEach { (workId, acc) ->
			val consensus = 1.0 + CONSENSUS_LIFT * ln(acc.hits.toDouble())
			candidates[workId] = RankedWork(
				dto = acc.dto,
				score = acc.baseScore * consensus,
				hits = acc.hits,
				topSeedId = acc.topSeedId,
			)
		}
		return candidates
	}

	/**
	 * How well a title's tags echo what the reader searched for, with no ceiling: the sum, over the title's
	 * tags that are among the searched ones, of how high up that search it was, divided by the root of how
	 * many tags the title has. Without the division a title wins by carrying thirty tags, and the root
	 * rather than the count keeps a long list of tags from being punished for being long.
	 *
	 * @param indexOf the place of a tag among the searched tags, negative if it is not one
	 * @return 0 for a title with no tags or none that match; the search is rescaled later, so no top is needed
	 */
	fun tagRelevance(titleTags: Collection<String>, searchSize: Int, indexOf: (String) -> Int): Double {
		if (titleTags.isEmpty() || searchSize <= 0) {
			return 0.0
		}
		val sum = titleTags.sumOf { tag ->
			val index = indexOf(tag)
			if (index < 0 || index >= searchSize) 0.0 else (searchSize - index).toDouble() / searchSize
		}
		return sum / sqrt(titleTags.size.toDouble())
	}

	/**
	 * The searched tags starting somewhere else for each source, so that the sources together are asked
	 * about more of the reader's tastes instead of all about the same first two.
	 *
	 * @param step how many tags each source moves on by: the size of the group it is searched with
	 */
	fun <T> rotated(tags: List<T>, sourceIndex: Int, step: Int = 2): List<T> {
		if (tags.size < 2) {
			return tags
		}
		val shift = Math.floorMod(sourceIndex.toLong() * step, tags.size.toLong()).toInt()
		return tags.drop(shift) + tags.take(shift)
	}
}
