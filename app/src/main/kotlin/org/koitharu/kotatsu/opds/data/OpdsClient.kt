package org.koitharu.kotatsu.opds.data

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.local.data.LocalStorageChanges
import org.koitharu.kotatsu.local.data.LocalStorageManager
import org.koitharu.kotatsu.local.data.input.LocalMangaParser
import org.koitharu.kotatsu.local.data.isEpubBook
import org.koitharu.kotatsu.local.domain.model.LocalManga
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

@Singleton
class OpdsClient @Inject constructor(
	@ApplicationContext private val context: Context,
	@BaseHttpClient private val clientProvider: Provider<OkHttpClient>,
	private val storageManager: LocalStorageManager,
	@LocalStorageChanges private val localStorageChanges: MutableSharedFlow<LocalManga?>,
) {

	suspend fun loadFeed(catalogue: OpdsCatalogue, url: String): OpdsFeed {
		val text = fetchText(catalogue, url)
		return when (val result = OpdsFeedParser.parseFeed(text, url)) {
			is OpdsParseResult.Success -> result.feed
			is OpdsParseResult.Failure -> throw OpdsException(OpdsException.Kind.NOT_A_FEED)
		}
	}

	/** The URL of a search for [terms] in the catalogue that served [feed]. */
	suspend fun buildSearchUrl(catalogue: OpdsCatalogue, feed: OpdsFeed, terms: String): String {
		val link = feed.searchUrl ?: throw OpdsException(OpdsException.Kind.NOT_A_FEED)
		val template = if (feed.isSearchTemplate) {
			link
		} else {
			OpdsFeedParser.parseOpenSearchTemplate(fetchText(catalogue, link), link)
		} ?: throw OpdsException(OpdsException.Kind.NOT_A_FEED)
		return OpdsFeedParser.buildSearchUrl(template, terms)
	}

	/**
	 * Downloads [acquisition] into the default local directory and adds it to the library.
	 * [onProgress] gets bytes so far and the total, or -1 when the server did not say.
	 */
	suspend fun download(
		catalogue: OpdsCatalogue,
		acquisition: OpdsAcquisition,
		title: String,
		authors: List<String>,
		onProgress: (Long, Long) -> Unit,
	): LocalManga = withContext(Dispatchers.IO) {
		val format = acquisition.format
		require(format.isSupported) { "Unsupported format $format" }
		val temp = File.createTempFile("opds_", ".part", context.cacheDir)
		var dest: File? = null
		try {
			val request = request(catalogue, acquisition.url)
			val call = client(catalogue, withCallTimeout = false).newCall(request)
			withCall(call) {
				call.execute().use { response ->
					checkStatus(response)
					val body = response.body
					val total = body.contentLength().takeIf { it > 0 } ?: acquisition.length ?: -1L
					if (total > OPDS_MAX_DOWNLOAD_BYTES) throw OpdsException(OpdsException.Kind.TOO_LARGE)
					val context = currentCoroutineContext()
					var done = 0L
					body.byteStream().use { input ->
						temp.outputStream().buffered().use { output ->
							val buffer = ByteArray(BUFFER_SIZE)
							while (true) {
								context.ensureActive()
								val n = input.read(buffer)
								if (n < 0) break
								done += n
								if (done > OPDS_MAX_DOWNLOAD_BYTES) throw OpdsException(OpdsException.Kind.TOO_LARGE)
								output.write(buffer, 0, n)
								onProgress(done, total)
							}
						}
					}
				}
			}
			if (!isValidDownload(temp, format)) throw OpdsException(OpdsException.Kind.INVALID_FILE)
			val dir = storageManager.getDefaultWriteableDir() ?: throw IOException("External files dir unavailable")
			val target = uniqueFile(dir, bookFileBaseName(title, authors), format.extension)
			dest = target
			if (!temp.renameTo(target)) {
				// The cache and the library can be on different volumes
				temp.copyTo(target, overwrite = true)
			}
			if (format == OpdsFormat.EPUB && !target.isEpubBook) throw OpdsException(OpdsException.Kind.INVALID_FILE)
			val manga = try {
				LocalMangaParser(target).getManga(withDetails = false)
			} catch (e: Exception) {
				if (e is kotlinx.coroutines.CancellationException) throw e
				throw OpdsException(OpdsException.Kind.INVALID_FILE)
			}
			localStorageChanges.emit(manga)
			dest = null
			manga
		} finally {
			temp.delete()
			// A file that was moved in but not accepted must not stay in the library folder
			dest?.delete()
		}
	}

	private suspend fun fetchText(catalogue: OpdsCatalogue, url: String): String = withContext(Dispatchers.IO) {
		val call = client(catalogue, withCallTimeout = true).newCall(request(catalogue, url))
		withCall(call) {
			call.execute().use { response ->
				checkStatus(response)
				val body = response.body
				if (body.contentLength() > MAX_FEED_BYTES) throw OpdsException(OpdsException.Kind.NOT_A_FEED)
				body.string()
			}
		}
	}

	private fun request(catalogue: OpdsCatalogue, url: String): Request {
		return Request.Builder()
			.url(url)
			.header("Accept", "application/atom+xml, application/xml;q=0.9, */*;q=0.5")
			.apply { catalogue.authHeaderFor(url)?.let { header("Authorization", it) } }
			.build()
	}

	/**
	 * OkHttp already drops `Authorization` when a redirect leaves the host, but the rule here is the catalogue's own
	 * host, so every hop is checked as well.
	 */
	private fun client(catalogue: OpdsCatalogue, withCallTimeout: Boolean): OkHttpClient {
		return clientProvider.get().newBuilder()
			.cache(null)
			.connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
			.readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
			.writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
			.apply { if (withCallTimeout) callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS) }
			.addNetworkInterceptor { chain ->
				val request = chain.request()
				if (request.header("Authorization") != null && !catalogue.isSameHost(request.url.toString())) {
					chain.proceed(request.newBuilder().removeHeader("Authorization").build())
				} else {
					chain.proceed(request)
				}
			}
			.build()
	}

	private fun checkStatus(response: Response) {
		if (response.isSuccessful) return
		throw when (response.code) {
			401, 403 -> OpdsException(OpdsException.Kind.AUTH, response.code)
			404, 410 -> OpdsException(OpdsException.Kind.NOT_FOUND, response.code)
			else -> OpdsException(OpdsException.Kind.HTTP, response.code)
		}
	}

	/** Runs a blocking call and aborts the network request as soon as the coroutine is cancelled. */
	private suspend fun <T> withCall(call: Call, block: suspend () -> T): T = coroutineScope {
		val watcher = launch(Dispatchers.IO) {
			try {
				awaitCancellation()
			} finally {
				call.cancel()
			}
		}
		try {
			block()
		} finally {
			watcher.cancel()
		}
	}

	private companion object {

		const val TIMEOUT_SECONDS = 30L
		const val BUFFER_SIZE = 16 * 1024
		const val MAX_FEED_BYTES = 10L * 1024 * 1024
	}
}
