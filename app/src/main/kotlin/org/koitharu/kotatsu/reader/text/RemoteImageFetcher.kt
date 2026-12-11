package org.koitharu.kotatsu.reader.text

import android.webkit.WebResourceResponse
import okhttp3.OkHttpClient
import org.koitharu.kotatsu.core.model.unwrap
import org.koitharu.kotatsu.core.network.MangaHttpClient
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.reader.domain.PageLoader
import java.io.ByteArrayInputStream
import javax.inject.Inject

/**
 * Fetches and caches the pictures of a remote book/novel chapter for the WebView, with the app's
 * own client so that the source's headers, cookies and Cloudflare clearance apply. Cached images
 * share the book/novel storage-% LRU cache with chapter text so reopening chapters does not reload.
 */
class RemoteImageFetcher @Inject constructor(
	@MangaHttpClient private val okHttp: OkHttpClient,
	private val cache: RemoteChapterCache,
) {

	/**
	 * Fetches a chapter image using the app's HTTP client and storage-% LRU disk cache.
	 * Safe to call from any IO thread; returns null on error or non-image content.
	 */
	fun fetchImage(url: String, source: MangaSource): CachedRemoteImage? {
		val unwrappedSource = source.unwrap()
		val cacheKey = RemoteText.cacheKey(unwrappedSource.name, url)
		cache.getImage(cacheKey)?.let { return it }
		val request = try {
			PageLoader.createPageRequest(url, unwrappedSource)
		} catch (e: IllegalArgumentException) {
			return null
		}
		val response = try {
			okHttp.newCall(request).execute()
		} catch (e: Exception) {
			return null
		}
		val body = response.body
		val mime = response.header("Content-Type")
		if (!response.isSuccessful || !RemoteText.isImageContentType(mime)) {
			response.close()
			return null
		}
		val type = mime?.substringBefore(';')?.trim().orEmpty()
		val contentLength = body.contentLength()
		if (contentLength > OfflineChapterHtml.MAX_IMAGE_BYTES) {
			response.close()
			return null
		}
		return try {
			response.use {
				val bodySource = body.source()
				if (bodySource.request(OfflineChapterHtml.MAX_IMAGE_BYTES + 1) &&
					bodySource.buffer.size > OfflineChapterHtml.MAX_IMAGE_BYTES
				) {
					return null
				}
				val bytes = bodySource.readByteArray()
				if (bytes.isEmpty()) {
					return null
				}
				cache.putImage(cacheKey, type, bytes)
				CachedRemoteImage(mimeType = type, bytes = bytes)
			}
		} catch (e: Exception) {
			null
		}
	}

	/**
	 * Blocking: the WebView calls this on its own network thread.
	 *
	 * @return the picture, or null when the response is not one (an error status, or any other kind of file)
	 */
	fun fetch(url: String, source: MangaSource): WebResourceResponse? {
		val image = fetchImage(url, source) ?: return null
		return WebResourceResponse(image.mimeType, null, ByteArrayInputStream(image.bytes))
	}
}
