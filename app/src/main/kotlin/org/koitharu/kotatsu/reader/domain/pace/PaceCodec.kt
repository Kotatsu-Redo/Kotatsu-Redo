package org.koitharu.kotatsu.reader.domain.pace

import java.util.Locale

/**
 * The text form of what [PaceEstimator] keeps, as stored in the settings: `v1;0.81@12,0.77@12,...` for
 * webtoon windows (rate, chapter) and `v1;4.2,3.9,...` for paged stays. Text, because the settings backup
 * turns stored floats into ints. Anything that does not read back exactly is taken as empty.
 */
object PaceCodec {

	private const val PREFIX = "v1;"

	fun encodeWebtoon(windows: List<WebtoonWindow>): String =
		PREFIX + windows.takeLast(PaceEstimator.MAX_WINDOWS).joinToString(",") {
			String.format(Locale.ROOT, "%.5f@%d", it.rate, it.chapterId)
		}

	fun decodeWebtoon(text: String?): List<WebtoonWindow> {
		val items = items(text) ?: return emptyList()
		val result = ArrayList<WebtoonWindow>(items.size)
		for (item in items) {
			val parts = item.split('@')
			if (parts.size != 2) return emptyList()
			val rate = parts[0].toFloatOrNull() ?: return emptyList()
			val chapter = parts[1].toLongOrNull() ?: return emptyList()
			if (!rate.isFinite() || rate <= 0f) return emptyList()
			result += WebtoonWindow(rate, chapter)
		}
		return result.takeLast(PaceEstimator.MAX_WINDOWS)
	}

	fun encodePaged(stays: List<Float>): String =
		PREFIX + stays.takeLast(PaceEstimator.MAX_STAYS).joinToString(",") {
			String.format(Locale.ROOT, "%.3f", it)
		}

	fun decodePaged(text: String?): List<Float> {
		val items = items(text) ?: return emptyList()
		val result = ArrayList<Float>(items.size)
		for (item in items) {
			val value = item.toFloatOrNull() ?: return emptyList()
			if (!value.isFinite() || value <= 0f) return emptyList()
			result += value
		}
		return result.takeLast(PaceEstimator.MAX_STAYS)
	}

	private fun items(text: String?): List<String>? {
		if (text == null || !text.startsWith(PREFIX)) {
			return null
		}
		val body = text.substring(PREFIX.length)
		return if (body.isEmpty()) emptyList() else body.split(',')
	}
}
