package org.koitharu.kotatsu.download.ui.worker

import android.os.SystemClock
import androidx.collection.MutableObjectLongMap
import kotlinx.coroutines.delay
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.parser.ParserMangaRepository
import org.koitharu.kotatsu.parsers.model.MangaSource
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DownloadSlowdownDispatcher @Inject constructor(
	private val mangaRepositoryFactory: MangaRepository.Factory,
) {
	private val timeMap = MutableObjectLongMap<MangaSource>()
	private val defaultDelay = 1_600L

	suspend fun delay(source: MangaSource) {
		val repo = mangaRepositoryFactory.create(source) as? ParserMangaRepository ?: return
		if (!repo.isSlowdownEnabled()) {
			return
		}
		val waitMs = synchronized(timeMap) {
			val now = SystemClock.elapsedRealtime()
			val lastSlot = timeMap.getOrDefault(source, 0L)
			val nextSlot = if (lastSlot == 0L) now else maxOf(now, lastSlot + defaultDelay)
			timeMap[source] = nextSlot
			nextSlot - now
		}
		if (waitMs > 0L) {
			delay(waitMs)
		}
	}
}
