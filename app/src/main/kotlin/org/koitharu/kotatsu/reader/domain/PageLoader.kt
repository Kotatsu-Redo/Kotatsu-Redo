package org.koitharu.kotatsu.reader.domain

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import androidx.annotation.AnyThread
import androidx.annotation.CheckResult
import androidx.collection.LongSparseArray
import androidx.collection.set
import androidx.core.net.toFile
import androidx.core.net.toUri
import coil3.BitmapImage
import coil3.Image
import coil3.ImageLoader
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.transformations
import coil3.toBitmap
import com.davemorrissey.labs.subscaleview.ImageSource
import dagger.hilt.android.ActivityRetainedLifecycle
import dagger.hilt.android.scopes.ActivityRetainedScoped
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.use
import org.jetbrains.annotations.Blocking
import org.koitharu.kotatsu.core.LocalizedAppContext
import org.koitharu.kotatsu.core.exceptions.resolve.CaptchaAutoResolveCoordinator
import org.koitharu.kotatsu.core.exceptions.TextPageNotSupportedException
import org.koitharu.kotatsu.core.image.BitmapDecoderCompat
import org.koitharu.kotatsu.core.model.isTextPageUrl
import org.koitharu.kotatsu.core.network.CommonHeaders
import org.koitharu.kotatsu.core.network.MangaHttpClient
import org.koitharu.kotatsu.core.network.imageproxy.ImageProxyInterceptor
import org.koitharu.kotatsu.core.parser.CachingMangaRepository
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.ui.image.TrimTransformation
import org.koitharu.kotatsu.core.util.FileSize
import org.koitharu.kotatsu.core.util.MimeTypes
import org.koitharu.kotatsu.core.util.ext.URI_SCHEME_ZIP
import org.koitharu.kotatsu.core.util.ext.cancelChildrenAndJoin
import org.koitharu.kotatsu.core.util.ext.compressToPNG
import org.koitharu.kotatsu.core.util.ext.ensureRamAtLeast
import org.koitharu.kotatsu.core.util.ext.ensureSuccess
import org.koitharu.kotatsu.core.util.ext.getCompletionResultOrNull
import org.koitharu.kotatsu.core.util.ext.isFileUri
import org.koitharu.kotatsu.core.util.ext.isNotEmpty
import org.koitharu.kotatsu.core.util.ext.isPowerSaveMode
import org.koitharu.kotatsu.core.util.ext.isZipUri
import org.koitharu.kotatsu.core.util.ext.lifecycleScope
import org.koitharu.kotatsu.core.util.ext.mangaSourceExtra
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.ramAvailable
import org.koitharu.kotatsu.core.util.ext.toMimeType
import org.koitharu.kotatsu.core.util.ext.use
import org.koitharu.kotatsu.core.util.ext.withProgress
import org.koitharu.kotatsu.core.util.progress.ProgressDeferred
import org.koitharu.kotatsu.core.zip.ZipFilePool
import org.koitharu.kotatsu.download.ui.worker.DownloadSlowdownDispatcher
import org.koitharu.kotatsu.local.data.LocalStorageCache
import org.koitharu.kotatsu.local.data.PageCache
import org.koitharu.kotatsu.local.data.input.pdf.PdfAddress
import org.koitharu.kotatsu.local.data.input.pdf.PdfPageRenderer
import org.koitharu.kotatsu.parsers.model.MangaPage
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.util.requireBody
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.reader.domain.erase.ImageHider
import org.koitharu.kotatsu.reader.ui.pager.ReaderPage
import java.io.File
import java.util.LinkedList
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

@ActivityRetainedScoped
class PageLoader @Inject constructor(
	@LocalizedAppContext private val context: Context,
	lifecycle: ActivityRetainedLifecycle,
	@MangaHttpClient private val okHttp: OkHttpClient,
	@PageCache private val cache: LocalStorageCache,
	private val coil: ImageLoader,
	private val settings: AppSettings,
	private val mangaRepositoryFactory: MangaRepository.Factory,
	private val imageProxyInterceptor: ImageProxyInterceptor,
	private val downloadSlowdownDispatcher: DownloadSlowdownDispatcher,
	private val captchaAutoResolveCoordinator: CaptchaAutoResolveCoordinator,
	val imageHider: ImageHider,
	private val preloader: PagePreloader,
	val animatedPages: AnimatedPages,
	private val pdfRenderer: PdfPageRenderer,
) {

	val loaderScope = lifecycle.lifecycleScope + InternalErrorHandler() + Dispatchers.Default

	private val tasks = LongSparseArray<ProgressDeferred<Uri, Float>>()
	private val slots = DownloadSlots()

	/** How many views each page is in. A download only stops when nothing wants it any more. */
	private val boundPages = LongSparseArray<Int>()

	/** What was started ahead of time, and is no use once it is no longer ahead. */
	private val prefetching = HashSet<Long>()
	private val oniSagaSemaphore = Semaphore(ONISAGA_PREFETCH_LIMIT + 1)
	private val oniSagaPrefetchSemaphore = Semaphore(ONISAGA_PREFETCH_LIMIT)
	private val convertLock = Mutex()
	private val prefetchLock = Mutex()

	@Volatile
	private var repository: MangaRepository? = null
	private val prefetchQueue = LinkedList<MangaPage>()
	private val counter = AtomicInteger(0)
	private var prefetchQueueLimit = PREFETCH_LIMIT_DEFAULT // TODO adaptive
	private val edgeDetector = EdgeDetector(context)
	private var predecodeJob: Job? = null

	init {
		lifecycle.addOnClearedListener {
			DecodedPageCache.clear()
		}
	}

	fun isPrefetchApplicable(): Boolean {
		return repository is CachingMangaRepository
			&& settings.isPagesPreloadEnabled
			&& !context.isPowerSaveMode()
			&& !isLowRam()
	}

	/** The page on screen goes first for everything: its download, then its check. */
	fun setOnScreen(pageId: Long, isOnScreen: Boolean) {
		slots.setOnScreen(pageId, isOnScreen)
		imageHider.setOnScreen(pageId, isOnScreen)
	}

	fun onPageBound(pageId: Long) {
		synchronized(tasks) {
			boundPages[pageId] = (boundPages[pageId] ?: 0) + 1
		}
	}

	/**
	 * Nothing shows this page now. Still on its way, it is holding up pages someone is on their way to, and the bytes are for
	 * nothing unless they come back, when it starts again. What has already arrived is kept on disk either way.
	 */
	fun onPageUnbound(pageId: Long) {
		synchronized(tasks) {
			val count = (boundPages[pageId] ?: 0) - 1
			if (count > 0) {
				boundPages[pageId] = count
			} else {
				boundPages.remove(pageId)
				cancelIfUnfinished(pageId)
			}
		}
	}

	private fun cancelIfUnfinished(pageId: Long) {
		val task = tasks[pageId] ?: return
		if (!task.isCompleted) {
			task.cancel()
			tasks.remove(pageId)
		}
	}

	@AnyThread
	fun prefetch(pages: List<ReaderPage>) = loaderScope.launch {
		prefetchLock.withLock {
			// Only what is ahead from here: whoever jumps somewhere else has no use for what was ahead of where they were
			val wanted = pages.mapTo(HashSet()) { it.id }
			prefetchQueue.removeAll { it.id !in wanted }
			synchronized(tasks) {
				val iterator = prefetching.iterator()
				while (iterator.hasNext()) {
					val id = iterator.next()
					val task = tasks[id]
					if (task == null || task.isCompleted) {
						iterator.remove()
					} else if (id !in wanted && boundPages[id] == null) {
						iterator.remove()
						cancelIfUnfinished(id)
					}
				}
			}
			for (page in pages.asReversed()) {
				val isLoading = synchronized(tasks) {
					tasks[page.id]?.takeIf { it.isValid() }?.isCancelled == false
				}
				if (isLoading || prefetchQueue.any { it.id == page.id }) {
					continue
				}
				prefetchQueue.offerFirst(page.toMangaPage())
				val queueLimit = if (page.source.isOniSaga()) {
					ONISAGA_PREFETCH_LIMIT
				} else {
					prefetchQueueLimit
				}
				while (prefetchQueue.size > queueLimit) {
					prefetchQueue.pollLast()
				}
			}
		}
		if (counter.get() == 0) {
			onIdle()
		}
	}

	suspend fun loadPreview(page: MangaPage): ImageSource? {
		val preview = page.preview
		if (preview.isNullOrEmpty()) {
			return null
		}
		val request = ImageRequest.Builder(context)
			.data(preview)
			.mangaSourceExtra(page.source)
			.transformations(TrimTransformation())
			.build()
		return coil.execute(request).image?.toImageSource()
	}

	fun peekPreviewSource(preview: String?): ImageSource? {
		if (preview.isNullOrEmpty()) {
			return null
		}
		coil.memoryCache?.let { cache ->
			val key = MemoryCache.Key(preview)
			cache[key]?.image?.let {
				return if (it is BitmapImage) {
					ImageSource.cachedBitmap(it.toBitmap())
				} else {
					ImageSource.bitmap(it.toBitmap())
				}
			}
		}
		coil.diskCache?.let { cache ->
			cache.openSnapshot(preview)?.use { snapshot ->
				return ImageSource.file(snapshot.data.toFile())
			}
		}
		return null
	}

	fun loadPageAsync(page: MangaPage, force: Boolean): ProgressDeferred<Uri, Float> = synchronized(tasks) {
		val task = tasks[page.id]?.takeIf { it.isValid() }
		if (force) {
			task?.cancel()
		} else if (task?.isCancelled == false) {
			return@synchronized task
		}
		loadPageAsyncImpl(page, skipCache = force, isPrefetch = false).also {
			tasks[page.id] = it
		}
	}

	suspend fun loadPage(page: MangaPage, force: Boolean): Uri {
		var isForced = force
		while (true) {
			try {
				return loadPageAsync(page, isForced).await()
			} catch (e: CancellationException) {
				// It was the download that was given up on, by a view of it going away, and not this
				currentCoroutineContext().ensureActive()
				isForced = false
			}
		}
	}

	@CheckResult
	suspend fun convertBimap(uri: Uri): Uri = convertLock.withLock {
		if (uri.isZipUri()) {
			decodeWhole(uri).use { image ->
				cache.set(uri.toString(), image).toUri()
			}
		} else {
			decodeWhole(uri).use { image ->
				image.compressToPNG(uri.toFile())
			}
			uri
		}
	}

	/**
	 * The first frame of a page that moves, in a file of its own beside the page, for the view to show when it
	 * cannot open the page itself, as it cannot a GIF. The frames are then played over it. Converting the page
	 * where it is, as is done for any other one the view cannot open, would leave nothing to play.
	 *
	 * Costs what that conversion costs, and is only asked for where that was already being paid.
	 */
	@CheckResult
	suspend fun getStillOf(uri: Uri): Uri = convertLock.withLock {
		val key = STILL_KEY_PREFIX + uri
		cache.get(key)?.let { return@withLock it.toUri() }
		decodeWhole(uri).use { image ->
			cache.set(key, image).toUri()
		}
	}

	/** What [getStillOf] made before, if it is still kept. Nothing is decoded to find out. */
	suspend fun findStillOf(uri: Uri): Uri? = cache.get(STILL_KEY_PREFIX + uri)?.toUri()

	private suspend fun decodeWhole(uri: Uri): Bitmap = runInterruptible(Dispatchers.IO) {
		if (uri.isZipUri()) {
			ZipFilePool.withZip(requireNotNull(uri.schemeSpecificPart)) { zip ->
				val entry = zip.getEntry(uri.fragment)
				context.ensureRamAtLeast(entry.size * 2)
				zip.getInputStream(entry).use {
					BitmapDecoderCompat.decode(it, MimeTypes.getMimeTypeFromExtension(entry.name))
				}
			}
		} else {
			val file = uri.toFile()
			context.ensureRamAtLeast(BitmapDecoderCompat.estimateDecodedSize(file))
			BitmapDecoderCompat.decode(file)
		}
	}

	suspend fun getTrimmedBounds(uri: Uri): Rect? = runCatchingCancellable {
		edgeDetector.getBounds(ImageSource.uri(uri))
	}.onFailure { error ->
		error.printStackTraceDebug()
	}.getOrNull()

	suspend fun getPageUrl(page: MangaPage): String {
		return getRepository(page.source).getPageUrl(page)
	}

	/**
	 * Pre-decodes the next 1–2 already-available pages (local CBZ/files or disk-cached online pages)
	 * into [DecodedPageCache] so swiping forward renders immediately with zero decode stutter.
	 * Never initiates network downloads.
	 */
	@AnyThread
	fun predecodeAhead(pages: List<ReaderPage>, config: Bitmap.Config) {
		predecodeJob?.cancel()
		if (pages.isEmpty() || context.isPowerSaveMode() || isLowRam()) {
			return
		}
		val count = if (context.ramAvailable >= FileSize.MEGABYTES.convert(PREDECODE_TWO_PAGES_MIN_RAM_MB, FileSize.BYTES)) {
			2
		} else {
			1
		}
		// Skip pages already bound in ViewHolders: SSIV is already eagerly decoding them, so
		// pre-decoding them here would race and waste CPU decoding the same full-res page twice.
		val targets = synchronized(tasks) {
			pages.filter { (boundPages[it.id] ?: 0) == 0 }
		}.take(count)
		if (targets.isEmpty()) {
			return
		}
		predecodeJob = loaderScope.launch(Dispatchers.IO) {
			for (readerPage in targets) {
				val isStillUnbound = synchronized(tasks) { (boundPages[readerPage.id] ?: 0) == 0 }
				if (!isStillUnbound) continue
				val mangaPage = readerPage.toMangaPage()
				val uri = resolveLocalOrCachedUri(mangaPage) ?: continue
				DecodedPageCache.predecode(context, uri, config)
			}
		}
	}

	private suspend fun resolveLocalOrCachedUri(page: MangaPage): Uri? {
		synchronized(tasks) {
			tasks[page.id]?.takeIf { it.isValid() }?.getCompletionResultOrNull()?.getOrNull()
		}?.let { return it }
		val url = page.url.takeIf { it.isNotBlank() } ?: return null
		if (isTextPageUrl(url) || PdfAddress.isPdfAddress(url)) return null
		cache.get(url)?.let { return it.toUri() }
		val uri = url.toUri()
		return when {
			uri.isZipUri() -> if (uri.scheme == URI_SCHEME_ZIP) uri else uri.buildUpon().scheme(URI_SCHEME_ZIP).build()
			uri.isFileUri() -> uri
			else -> null
		}
	}

	suspend fun invalidate(clearCache: Boolean) {
		predecodeJob?.cancel()
		predecodeJob = null
		DecodedPageCache.clear()
		synchronized(tasks) {
			tasks.clear()
		}
		loaderScope.cancelChildrenAndJoin()
		if (clearCache) {
			cache.clear()
		}
	}

	private fun onIdle() = loaderScope.launch {
		prefetchLock.withLock {
			while (prefetchQueue.isNotEmpty()) {
				val page = prefetchQueue.pollFirst() ?: return@launch
				synchronized(tasks) {
					val task = tasks[page.id]?.takeIf { it.isValid() }
					if (task?.isCancelled != false) {
						tasks[page.id] = loadPageAsyncImpl(page, skipCache = false, isPrefetch = true)
						prefetching += page.id
					}
				}
			}
		}
	}

	private fun loadPageAsyncImpl(
		page: MangaPage,
		skipCache: Boolean,
		isPrefetch: Boolean,
	): ProgressDeferred<Uri, Float> {
		val progress = MutableStateFlow(PROGRESS_UNDEFINED)
		val deferred = loaderScope.async(
			start = if (isPrefetch) CoroutineStart.UNDISPATCHED else CoroutineStart.DEFAULT,
		) {
			counter.incrementAndGet()
			try {
				loadPageImpl(
					page = page,
					progress = progress,
					isPrefetch = isPrefetch,
					skipCache = skipCache,
				)
			} finally {
				if (counter.decrementAndGet() == 0) {
					onIdle()
				}
			}
		}
		return ProgressDeferred(deferred, progress)
	}

	@Synchronized
	private fun getRepository(source: MangaSource): MangaRepository {
		val result = repository
		return if (result != null && result.source == source) {
			result
		} else {
			mangaRepositoryFactory.create(source).also { repository = it }
		}
	}

	private suspend fun loadPageImpl(
		page: MangaPage,
		progress: MutableStateFlow<Float>,
		isPrefetch: Boolean,
		skipCache: Boolean,
	): Uri {
		if (isPrefetch) {
			val uri = if (page.source.isOniSaga()) {
				oniSagaPrefetchSemaphore.withPermit { loadPageWithPermit(page, progress, isPrefetch = true, skipCache) }
			} else {
				loadPageWithPermit(page, progress, isPrefetch = true, skipCache)
			}
			// Not part of this task: the reader waits on this task when it reaches the page, and looking pages over
			// ahead of time goes one at a time. A page already downloaded would sit blank behind all of the others.
			loaderScope.launch { imageHider.checkAhead(page, uri) }
			return uri
		}
		return loadPageWithPermit(page, progress, isPrefetch = false, skipCache)
	}

	private suspend fun loadPageWithPermit(
		page: MangaPage,
		progress: MutableStateFlow<Float>,
		isPrefetch: Boolean,
		skipCache: Boolean,
	): Uri {
		val load: suspend () -> Uri = {
			captchaAutoResolveCoordinator.runWithVerification(
				source = page.source,
				mayStartVerification = !isPrefetch,
			) {
				loadPageAttempt(page, progress, isPrefetch, skipCache)
			}
		}
		return if (page.source.isOniSaga()) {
			oniSagaSemaphore.withPermit { load() }
		} else {
			slots.withSlot(page.id, load)
		}
	}

	private suspend fun loadPageAttempt(
		page: MangaPage,
		progress: MutableStateFlow<Float>,
		isPrefetch: Boolean,
		skipCache: Boolean,
	): Uri {
		val pageUrl = getPageUrl(page)
		check(pageUrl.isNotBlank()) { "Cannot obtain full image url for $page" }
		// Before the cache and the download: the text must not end up in the image cache or be decoded as an image
		if (isTextPageUrl(pageUrl)) {
			throw TextPageNotSupportedException("Text pages need the text reader, not the image reader: $pageUrl")
		}
		if (PdfAddress.isPdfAddress(pageUrl)) {
			return loadPdfPage(pageUrl, skipCache)
		}
		if (!skipCache) {
			preloader.awaitDownload(pageUrl)
			cache.get(pageUrl)?.let { return decodeIfAvif(it.toUri()) }
		}
		val uri = pageUrl.toUri()
		return when {
			uri.isZipUri() -> if (uri.scheme == URI_SCHEME_ZIP) {
				uri
			} else { // legacy uri
				uri.buildUpon().scheme(URI_SCHEME_ZIP).build()
			}

			uri.isFileUri() -> uri
			else -> {
				if (isPrefetch) {
					downloadSlowdownDispatcher.delay(page.source)
				}
				val request = createPageRequest(pageUrl, page.source)
				val file = imageProxyInterceptor.interceptPageRequest(request, okHttp).ensureSuccess().use { response ->
					response.requireBody().withProgress(progress).use {
						cache.set(pageUrl, it.source(), it.contentType()?.toMimeType())
					}
				}
				decodeIfAvif(file.toUri())
			}
		}
	}

	/**
	 * A page of a PDF is drawn here, once, and kept in the page cache as a PNG: lossless, so that small text stays
	 * sharp when zoomed, and the cache already keeps images in that format. Cheaper formats would blur the text of
	 * exactly the pages (scans, documents) where a PDF is wanted.
	 */
	private suspend fun loadPdfPage(pageUrl: String, skipCache: Boolean): Uri {
		val (file, index) = requireNotNull(PdfAddress.parse(pageUrl)) { "Bad PDF page address $pageUrl" }
		// The address only names the file: another document saved under the same name must not show the old pages
		val key = "$pageUrl@${file.lastModified()}:${file.length()}"
		if (!skipCache) {
			cache.get(key)?.let { return it.toUri() }
		}
		return pdfRenderer.render(file, index).use { bitmap ->
			cache.set(key, bitmap).toUri()
		}
	}

	/**
	 * Decodes an AVIF too large for the platform with libavif straight away, and keeps the result in its place. Any
	 * other image goes on to the view as it is, which is far quicker. Only for the page cache, since this replaces the
	 * file. A page that fails here still has the reader's own fallback.
	 */
	private suspend fun decodeIfAvif(uri: Uri): Uri {
		if (!runInterruptible(Dispatchers.IO) { BitmapDecoderCompat.isAvifTooLargeForPlatform(uri.toFile()) }) {
			return uri
		}
		return runCatchingCancellable { convertBimap(uri) }
			.onFailure { it.printStackTraceDebug() }
			.getOrDefault(uri)
	}

	private fun isLowRam(): Boolean {
		return context.ramAvailable <= FileSize.MEGABYTES.convert(PREFETCH_MIN_RAM_MB, FileSize.BYTES)
	}

	private fun MangaSource.isOniSaga(): Boolean = name == "ONISAGA" || name.startsWith("ONISAGA_")

	private fun Image.toImageSource(): ImageSource = if (this is BitmapImage) {
		ImageSource.cachedBitmap(toBitmap())
	} else {
		ImageSource.bitmap(toBitmap())
	}

	private fun Deferred<Uri>.isValid(): Boolean {
		return getCompletionResultOrNull()?.map { uri ->
			uri.isValidTarget()
		}?.getOrDefault(false) != false
	}

	private class InternalErrorHandler : AbstractCoroutineContextElement(CoroutineExceptionHandler),
		CoroutineExceptionHandler {

		override fun handleException(context: CoroutineContext, exception: Throwable) {
			exception.printStackTraceDebug()
		}
	}

	companion object {

		private const val PROGRESS_UNDEFINED = -1f
		private const val PREFETCH_LIMIT_DEFAULT = 6
		private const val ONISAGA_PREFETCH_LIMIT = 5
		private const val PREFETCH_MIN_RAM_MB = 80L
		private const val PREDECODE_TWO_PAGES_MIN_RAM_MB = 512L

		/** No address starts like this, so the first frame of a page is never taken for the page. */
		private const val STILL_KEY_PREFIX = "still:"

		fun createPageRequest(pageUrl: String, mangaSource: MangaSource) = Request.Builder()
			.url(pageUrl)
			.get()
			.header(CommonHeaders.ACCEPT, "image/webp,image/png;q=0.9,image/jpeg,*/*;q=0.8")
			.cacheControl(CommonHeaders.CACHE_CONTROL_NO_STORE)
			.tag(MangaSource::class.java, mangaSource)
			.build()


		@Blocking
		private fun Uri.isValidTarget(): Boolean = when {
			isFileUri() -> {
				val file = toFile()
				file.exists() && file.isNotEmpty()
			}
			isZipUri() -> {
				val path = schemeSpecificPart ?: return false
				val entry = fragment ?: return false
				ZipFilePool.entrySize(path, entry) > 0L
			}

			else -> false
		}
	}
}
