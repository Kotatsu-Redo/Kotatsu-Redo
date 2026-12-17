package org.koitharu.kotatsu.wrap.ui.common

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.util.ext.mangaExtra
import org.koitharu.kotatsu.core.util.ext.mangaSourceExtra
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.wrap.domain.RealWrapStatsSource
import kotlin.coroutines.cancellation.CancellationException

/**
 * Loads series covers for the Wrap through the app's own image loader, so they share its disk
 * cache, proxy setting and network checks. Software bitmaps, because the share card draws the #1
 * cover onto a plain Canvas. A failed load (offline, gone) gives null and the slide keeps its
 * initials placeholder.
 */
class WrapCovers(
	private val context: Context,
	private val imageLoader: ImageLoader,
) {

	suspend fun load(
		url: String,
		source: MangaSource? = null,
		fallbackUrl: String? = null,
		manga: Manga? = null,
	): Bitmap? {
		loadSingle(url, source, manga)?.let { return it }
		val fallback = fallbackUrl?.takeIf { it.isNotBlank() && it != url } ?: return null
		return loadSingle(fallback, source, manga)
	}

	private suspend fun loadSingle(
		url: String,
		source: MangaSource?,
		manga: Manga?,
	): Bitmap? {
		val builder = ImageRequest.Builder(context)
			.data(url)
			// One size for every slot, so the story and the share card hit the same memory cache entry.
			.size(COVER_WIDTH, COVER_HEIGHT)
			.allowHardware(false)
		if (manga != null) {
			builder.mangaExtra(manga)
		} else if (source != null) {
			builder.mangaSourceExtra(source)
		}
		val request = builder.build()
		val image = (imageLoader.execute(request) as? SuccessResult)?.image ?: return null
		// Off the main thread: an animated or vector cover is rasterised here. A cover that cannot
		// be turned into a bitmap leaves the placeholder rather than crashing the story.
		return withContext(Dispatchers.Default) {
			try {
				image.toBitmap()
			} catch (e: CancellationException) {
				throw e
			} catch (_: Throwable) {
				null
			}
		}
	}

	@EntryPoint
	@InstallIn(SingletonComponent::class)
	interface Dependencies {

		val imageLoader: ImageLoader
		val realWrapStatsSource: RealWrapStatsSource
	}

	companion object {

		const val COVER_WIDTH = 480
		const val COVER_HEIGHT = 720
	}
}

/** Null where no loader is provided (tests, previews): every cover then stays a placeholder. */
internal val LocalWrapCovers = staticCompositionLocalOf<WrapCovers?> { null }

/** The cover at [url] once it has loaded, null until then or if it cannot load. */
@Composable
internal fun rememberCover(
	url: String?,
	source: MangaSource? = null,
	fallbackUrl: String? = null,
	manga: Manga? = null,
): State<ImageBitmap?> {
	val covers = LocalWrapCovers.current
	return produceState<ImageBitmap?>(null, url, fallbackUrl, source, manga?.id, covers) {
		// produceState keeps its value across key changes: drop the previous title's cover first.
		value = null
		if (covers != null) {
			val primary = url?.takeIf { it.isNotBlank() }
			val fallback = fallbackUrl?.takeIf { it.isNotBlank() && it != primary }
			val target = primary ?: fallback
			if (target != null) {
				value = covers.load(
					url = target,
					source = source ?: manga?.source,
					fallbackUrl = if (primary != null) fallback else null,
					manga = manga,
				)?.asImageBitmap()
			}
		}
	}
}
