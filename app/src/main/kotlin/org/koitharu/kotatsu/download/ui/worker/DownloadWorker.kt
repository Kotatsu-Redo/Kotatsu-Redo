package org.koitharu.kotatsu.download.ui.worker

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import dagger.Reusable
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.internal.closeQuietly
import okio.IOException
import okio.buffer
import okio.sink
import okio.use
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.image.BitmapDecoderCompat
import org.koitharu.kotatsu.core.model.ids
import org.koitharu.kotatsu.core.exceptions.NotTextChapterException
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.model.isTextContent
import org.koitharu.kotatsu.core.network.MangaHttpClient
import org.koitharu.kotatsu.core.network.imageproxy.ImageProxyInterceptor
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.MimeTypes
import org.koitharu.kotatsu.core.util.Throttler
import org.koitharu.kotatsu.core.util.ext.MimeType
import org.koitharu.kotatsu.core.util.ext.awaitFinishedWorkInfosByTag
import org.koitharu.kotatsu.core.util.ext.awaitUpdateWork
import org.koitharu.kotatsu.core.util.ext.awaitWorkInfosByTag
import org.koitharu.kotatsu.core.util.ext.deleteAwait
import org.koitharu.kotatsu.core.util.ext.deleteWork
import org.koitharu.kotatsu.core.util.ext.deleteWorks
import org.koitharu.kotatsu.core.util.ext.ensureSuccess
import org.koitharu.kotatsu.core.util.ext.getDisplayMessage
import org.koitharu.kotatsu.core.util.ext.getWorkInputData
import org.koitharu.kotatsu.core.util.ext.getWorkSpec
import org.koitharu.kotatsu.core.util.ext.openSource
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.toFileOrNull
import org.koitharu.kotatsu.core.util.ext.toMimeType
import org.koitharu.kotatsu.core.util.ext.toMimeTypeOrNull
import org.koitharu.kotatsu.core.util.ext.withTicker
import org.koitharu.kotatsu.core.util.ext.writeAllCancellable
import org.koitharu.kotatsu.core.util.progress.RealtimeEtaEstimator
import org.koitharu.kotatsu.download.domain.DownloadProgress
import org.koitharu.kotatsu.download.domain.DownloadState
import org.koitharu.kotatsu.local.data.LocalMangaRepository
import org.koitharu.kotatsu.local.data.LocalStorageCache
import org.koitharu.kotatsu.local.data.LocalStorageChanges
import org.koitharu.kotatsu.local.data.PageCache
import org.koitharu.kotatsu.local.data.TempFileFilter
import org.koitharu.kotatsu.local.data.input.LocalMangaParser
import org.koitharu.kotatsu.local.data.output.DownloadIntegrity
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput
import org.koitharu.kotatsu.local.domain.MangaLock
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.parsers.exception.TooManyRequestExceptions
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.util.ifNullOrEmpty
import org.koitharu.kotatsu.parsers.util.mapToSet
import org.koitharu.kotatsu.parsers.util.requireBody
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.reader.domain.PageLoader
import org.koitharu.kotatsu.reader.text.ChapterAddress
import org.koitharu.kotatsu.reader.text.OfflineChapterHtml
import org.koitharu.kotatsu.reader.text.RemoteText
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject

@HiltWorker
class DownloadWorker @AssistedInject constructor(
	@Assisted appContext: Context,
	@Assisted params: WorkerParameters,
	@MangaHttpClient private val okHttp: OkHttpClient,
	@PageCache private val cache: LocalStorageCache,
	private val localMangaRepository: LocalMangaRepository,
	private val mangaLock: MangaLock,
	private val mangaDataRepository: MangaDataRepository,
	private val mangaRepositoryFactory: MangaRepository.Factory,
	private val settings: AppSettings,
	@LocalStorageChanges private val localStorageChanges: MutableSharedFlow<LocalManga?>,
	private val slowdownDispatcher: DownloadSlowdownDispatcher,
	private val imageProxyInterceptor: ImageProxyInterceptor,
	notificationFactoryFactory: DownloadNotificationFactory.Factory,
) : CoroutineWorker(appContext, params) {

	private val task = DownloadTask(params.inputData)
	private val notificationFactory = notificationFactoryFactory.create(uuid = params.id, isSilent = task.isSilent)
	private val notificationManager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

	@Volatile
	private var lastPublishedState: DownloadState? = null
	private val currentState: DownloadState
		get() = checkNotNull(lastPublishedState)

	private val etaEstimator = RealtimeEtaEstimator()
	private val notificationThrottler = Throttler(400)

	override suspend fun doWork(): Result {
		setForeground(getForegroundInfo())
		val manga = mangaDataRepository.findMangaById(task.mangaId, withChapters = true) ?: return Result.failure()
		publishState(DownloadState(manga = manga, isIndeterminate = true).also { lastPublishedState = it })
		return try {
			val pausingHandle = PausingHandle()
			if (task.isPaused) {
				pausingHandle.pause()
			}
			withContext(pausingHandle) {
				downloadMangaImpl(manga, task)
			}
			Result.success(currentState.toWorkData())
		} catch (_: CancellationException) {
			withContext(NonCancellable) {
				val notification = notificationFactory.create(currentState.copy(isStopped = true))
				notificationManager.notify(id.hashCode(), notification)
			}
			Result.failure(
				currentState.copy(eta = -1L, isStuck = false).toWorkData(),
			)
		} catch (e: Exception) {
			e.printStackTraceDebug()
			Result.failure(
				currentState.copy(
					error = e,
					errorMessage = e.getDisplayMessage(applicationContext.resources),
					eta = -1L,
					isStuck = false,
				).toWorkData(),
			)
		} finally {
			notificationManager.cancel(id.hashCode())
		}
	}

	override suspend fun getForegroundInfo() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
		ForegroundInfo(
			id.hashCode(),
			notificationFactory.create(lastPublishedState),
			ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
		)
	} else {
		ForegroundInfo(
			id.hashCode(),
			notificationFactory.create(lastPublishedState),
		)
	}

	private suspend fun downloadMangaImpl(
		subject: Manga,
		task: DownloadTask,
	) {
		var manga = subject
		val pausingReceiver = PausingReceiver(id, PausingHandle.current())
		mangaLock.withLock(manga) {
			val chaptersToSkip = getDoneChapters(manga).toMutableSet()
			ContextCompat.registerReceiver(
				applicationContext,
				pausingReceiver,
				PausingReceiver.createIntentFilter(id),
				ContextCompat.RECEIVER_NOT_EXPORTED,
			)
			val destination = localMangaRepository.getOutputDir(manga, task.destination)
			checkNotNull(destination) { applicationContext.getString(R.string.cannot_find_available_storage) }
			val tempFiles = ConcurrentLinkedQueue<File>()
			var output: LocalMangaOutput? = null
			try {
				if (manga.isLocal) {
					manga = localMangaRepository.getRemoteManga(manga)
						?: error("Cannot obtain remote manga instance")
				}
				val repo = mangaRepositoryFactory.create(manga.source)
				val mangaDetails = if (manga.chapters.isNullOrEmpty() || manga.description.isNullOrEmpty()) repo.getDetails(manga) else manga
				output = LocalMangaOutput.getOrCreate(
					root = destination,
					manga = mangaDetails,
					format = task.format ?: settings.preferredDownloadFormat,
				)
				val coverUrl = mangaDetails.largeCoverUrl.ifNullOrEmpty { mangaDetails.coverUrl }
				if (!coverUrl.isNullOrEmpty()) {
					runCatchingCancellable {
						runFailsafe {
							downloadFile(coverUrl, destination, repo.source, tempFiles).let { file ->
								try {
									output.addCover(file, getMediaType(coverUrl, file))
								} finally {
									tempFiles.remove(file)
									file.deleteAwait()
								}
							}
						}
					}.onFailure(Throwable::printStackTraceDebug)
				}
				val chapters = getChapters(mangaDetails, task)
				// Novels and books are stored as one HTML document per chapter instead of pages of images
				val isText = manga.isTextContent()
				for ((chapterIndex, chapter) in chapters.withIndex()) {
					checkIsPaused()
					if (chaptersToSkip.remove(chapter.value.id)) {
						publishState(currentState.copy(downloadedChapters = currentState.downloadedChapters + 1))
						continue
					}
					if (isText) {
						if (!downloadTextChapter(repo, mangaDetails, chapter, output, destination, tempFiles, chapters.size, chapterIndex)) {
							output.discardChapter(chapter.value)
							continue
						}
					} else {
						val pages = runFailsafe {
							repo.getPages(chapter.value).also {
								if (it.isEmpty()) {
									throw IOException("Chapter ${chapter.value.id} has no pages")
								}
							}
						} ?: continue
						val pageCounter = AtomicInteger(0)
						val stagedPages = arrayOfNulls<StagedPage>(pages.size)
						try {
							channelFlow {
								val semaphore = Semaphore(MAX_PAGES_PARALLELISM)
								for ((pageIndex, page) in pages.withIndex()) {
									checkIsPaused()
									launch {
										semaphore.withPermit {
											val staged = runFailsafe {
												val url = repo.getPageUrl(page)
												val cached = cache[url]?.takeIf { candidate ->
													runCatching {
														withContext(Dispatchers.IO) {
															DownloadIntegrity.verifyImageFile(candidate)
														}
													}.isSuccess
												}
												val file = cached ?: downloadFile(url, destination, repo.source, tempFiles)
												StagedPage(
													file = file,
													type = getMediaType(url, file),
													isTemp = cached == null,
												)
											}
											if (staged != null) {
												stagedPages[pageIndex] = staged
											}
											send(pageIndex)
										}
									}
								}
							}.map {
								DownloadProgress(
									totalChapters = chapters.size,
									currentChapter = chapterIndex,
									totalPages = pages.size,
									currentPage = pageCounter.getAndIncrement(),
								)
							}.withTicker(2L, TimeUnit.SECONDS).collect { progress ->
								publishState(
									currentState.copy(
										totalChapters = progress.totalChapters,
										currentChapter = progress.currentChapter,
										totalPages = progress.totalPages,
										currentPage = progress.currentPage,
										isIndeterminate = false,
										eta = etaEstimator.getEta(),
										isStuck = etaEstimator.isStuck(),
									),
								)
							}
							// Never save or index an incomplete chapter if any page was skipped or failed
							if (stagedPages.any { it == null }) {
								output.discardChapter(chapter.value)
								continue
							}
							for (pageIndex in stagedPages.indices) {
								val staged = checkNotNull(stagedPages[pageIndex])
								output.addPage(
									chapter = chapter,
									file = staged.file,
									pageNumber = pageIndex,
									type = staged.type,
								)
							}
						} finally {
							withContext(NonCancellable) {
								for (staged in stagedPages) {
									if (staged != null && staged.isTemp) {
										tempFiles.remove(staged.file)
										staged.file.deleteAwait()
									}
								}
							}
						}
					}
					if (output.flushChapter(chapter.value)) {
						runCatchingCancellable {
							localStorageChanges.emit(LocalMangaParser(output.rootFile).getManga(withDetails = false))
						}.onFailure(Throwable::printStackTraceDebug)
					}
					publishState(currentState.copy(downloadedChapters = currentState.downloadedChapters + 1))
				}
				publishState(currentState.copy(isIndeterminate = true, eta = -1L, isStuck = false))
				output.mergeWithExisting()
				output.finish()
				val localManga = LocalMangaParser(output.rootFile).getManga(withDetails = false)
				localStorageChanges.emit(localManga)
				publishState(currentState.copy(localManga = localManga, eta = -1L, isStuck = false))
			} catch (e: Exception) {
				if (e !is CancellationException) {
					publishState(
						currentState.copy(
							error = e,
							errorMessage = e.getDisplayMessage(applicationContext.resources),
						),
					)
				}
				throw e
			} finally {
				withContext(NonCancellable) {
					applicationContext.unregisterReceiver(pausingReceiver)
					output?.closeQuietly()
					output?.cleanup()
					tempFiles.forEach { it.deleteAwait() }
				}
			}
		}
	}

	/**
	 * Stores a chapter of a novel or book as one HTML page, with its pictures inside. A network error is handled by
	 * [runFailsafe] for the whole chapter, so that a chapter is never kept with some of its pictures missing for that
	 * reason.
	 *
	 * @return false if the chapter was skipped
	 */
	private suspend fun downloadTextChapter(
		repo: MangaRepository,
		manga: Manga,
		chapter: IndexedValue<MangaChapter>,
		output: LocalMangaOutput,
		destination: File,
		tempFiles: MutableCollection<File>,
		totalChapters: Int,
		chapterIndex: Int,
	): Boolean {
		runFailsafe {
			val page = repo.getPages(chapter.value).firstOrNull()
				?: throw NotTextChapterException("Chapter ${chapter.value.url} has no pages")
			val address = repo.getPageUrl(page)
			val raw = RemoteText.decodeDataUrl(address)
				?: throw NotTextChapterException("Chapter ${chapter.value.url} is not text: ${address.take(80)}")
			val publicUrl = ChapterAddress.publicUrl(manga, repo, page, chapter.value)
			val html = OfflineChapterHtml.build(raw, publicUrl) { url -> fetchChapterImage(url, repo.source) }
			val file = destination.createTempFile("html")
			tempFiles += file
			withContext(Dispatchers.IO) {
				file.writeText(html, Charsets.UTF_8)
			}
			output.addPage(
				chapter = chapter,
				file = file,
				pageNumber = 0,
				type = MimeTypes.HTML,
			)
			file.deleteAwait()
		} ?: return false
		publishState(
			currentState.copy(
				totalChapters = totalChapters,
				currentChapter = chapterIndex,
				totalPages = 1,
				currentPage = 0,
				isIndeterminate = false,
				eta = etaEstimator.getEta(),
				isStuck = etaEstimator.isStuck(),
			),
		)
		return true
	}

	/**
	 * A picture of a chapter, or null when the site has none to give (an error status, a file that is not a picture or
	 * is too large). A network failure is thrown.
	 */
	private suspend fun fetchChapterImage(url: String, source: MangaSource): OfflineChapterHtml.Image? {
		val request = try {
			PageLoader.createPageRequest(url, source)
		} catch (e: IllegalArgumentException) {
			return null
		}
		// The chapter's text came through just before, so the network is up: a picture that keeps failing is that
		// picture's own problem (a dead image host, or an error status the image proxy throws), and the chapter is
		// kept without it rather than held back, which would leave skipping the whole chapter as the only way on
		for (attempt in 1..MAX_IMAGE_ATTEMPTS) {
			try {
				return fetchChapterImageOnce(request, source)
			} catch (e: IOException) {
				e.printStackTraceDebug()
				if (attempt < MAX_IMAGE_ATTEMPTS) {
					delay(DOWNLOAD_ERROR_DELAY)
				}
			}
		}
		return null
	}

	private suspend fun fetchChapterImageOnce(request: Request, source: MangaSource): OfflineChapterHtml.Image? {
		slowdownDispatcher.delay(source)
		return imageProxyInterceptor.interceptPageRequest(request, okHttp).use { response ->
			val body = response.body
			val type = response.header("Content-Type")
			if (!response.isSuccessful || body == null || !RemoteText.isImageContentType(type)) {
				return@use null
			}
			if (body.contentLength() > OfflineChapterHtml.MAX_IMAGE_BYTES) {
				return@use null
			}
			// Without a length the body is read only as far as the limit, and one byte more says it is too large
			val bytes = withContext(Dispatchers.IO) {
				val bodySource = body.source()
				bodySource.request(OfflineChapterHtml.MAX_IMAGE_BYTES + 1)
				if (bodySource.buffer.size > OfflineChapterHtml.MAX_IMAGE_BYTES) null else bodySource.readByteArray()
			}
			bytes?.let { OfflineChapterHtml.Image(type, it) }
		}
	}

	private suspend fun <R> runFailsafe(
		block: suspend () -> R,
	): R? {
		checkIsPaused()
		var attempt = 0
		failsafe@ while (true) {
			try {
				return block()
			} catch (e: IOException) {
				val retryDelay = if (e is TooManyRequestExceptions) {
					e.getRetryDelay()
				} else {
					retryDelayMs(attempt)
				}
				if (attempt >= MAX_FAILSAFE_ATTEMPTS || retryDelay < 0 || retryDelay > MAX_RETRY_DELAY) {
					val pausingHandle = PausingHandle.current()
					if (pausingHandle.skipAllErrors()) {
						return null
					}
					publishState(
						currentState.copy(
							isPaused = true,
							error = e,
							errorMessage = e.getDisplayMessage(applicationContext.resources),
							eta = -1L,
							isStuck = false,
						),
					)
					attempt = 0
					pausingHandle.pause()
					try {
						pausingHandle.awaitResumed()
						if (pausingHandle.skipCurrentError()) {
							return null
						}
					} finally {
						publishState(currentState.copy(isPaused = false, error = null, errorMessage = null))
					}
				} else {
					attempt++
					delay(retryDelay)
				}
			}
		}
	}

	private suspend fun checkIsPaused() {
		val pausingHandle = PausingHandle.current()
		if (pausingHandle.isPaused) {
			publishState(currentState.copy(isPaused = true, eta = -1L, isStuck = false))
			try {
				pausingHandle.awaitResumed()
			} finally {
				publishState(currentState.copy(isPaused = false))
			}
		}
	}

	private suspend fun getMediaType(url: String, file: File): MimeType? = runInterruptible(Dispatchers.IO) {
		BitmapDecoderCompat.probeMimeType(file)?.let {
			return@runInterruptible it
		}
		MimeTypes.getMimeTypeFromUrl(url)
	}

	private suspend fun downloadFile(
		url: String,
		destination: File,
		source: MangaSource,
		tempFiles: MutableCollection<File>,
	): File {
		if (url.startsWith("content:", ignoreCase = true) || url.startsWith("file:", ignoreCase = true)) {
			val uri = url.toUri()
			val cr = applicationContext.contentResolver
			val ext = uri.toFileOrNull()?.let {
				MimeTypes.getNormalizedExtension(it.name)
			} ?: cr.getType(uri)?.toMimeTypeOrNull()?.let { MimeTypes.getExtension(it) }
			val file = destination.createTempFile(ext)
			tempFiles += file
			try {
				cr.openSource(uri).use { input ->
					file.sink(append = false).buffer().use {
						it.writeAllCancellable(input)
					}
				}
				withContext(Dispatchers.IO) {
					DownloadIntegrity.verifyImageFile(file)
				}
			} catch (e: Exception) {
				tempFiles.remove(file)
				file.delete()
				throw e
			}
			return file
		}
		val request = PageLoader.createPageRequest(url, source)
		slowdownDispatcher.delay(source)
		return imageProxyInterceptor.interceptPageRequest(request, okHttp)
			.ensureSuccess()
			.use { response ->
				var file: File? = null
				try {
					response.requireBody().use { body ->
						val expectedLength = body.contentLength()
						val tmp = destination.createTempFile(
							ext = MimeTypes.getExtension(body.contentType()?.toMimeType())
						).also {
							file = it
							tempFiles += it
						}
						val written = tmp.sink(append = false).buffer().use {
							it.writeAllCancellable(body.source())
						}
						withContext(Dispatchers.IO) {
							if (expectedLength >= 0L && written != expectedLength) {
								throw IOException(
									"Incomplete download: expected $expectedLength bytes, got $written",
								)
							}
							DownloadIntegrity.verifyImageFile(tmp, expectedLength)
						}
					}
				} catch (e: Exception) {
					file?.let {
						tempFiles.remove(it)
						it.delete()
					}
					throw e
				}
				checkNotNull(file)
			}
	}

	private fun File.createTempFile(ext: String?) = File(
		this,
		buildString {
			append(UUID.randomUUID().toString())
			if (!ext.isNullOrEmpty()) {
				append('.')
				append(ext)
			}
			append(".tmp")
		},
	)

	private suspend fun publishState(state: DownloadState) {
		val previousState = currentState
		lastPublishedState = state
		if (previousState.isParticularProgress && state.isParticularProgress) {
			etaEstimator.onProgressChanged(state.progress, state.max)
		} else {
			etaEstimator.reset()
			notificationThrottler.reset()
		}
		val notification = notificationFactory.create(state)
		if (state.isFinalState) {
			if (!notificationFactory.isSilent) {
				notificationManager.notify(id.toString(), id.hashCode(), notification)
			}
		} else if (notificationThrottler.throttle()) {
			notificationManager.notify(id.hashCode(), notification)
		} else {
			return
		}
		setProgress(state.toWorkData())
	}

	private suspend fun getDoneChapters(manga: Manga) = runCatchingCancellable {
		localMangaRepository.getDetails(manga).chapters?.ids()
	}.getOrNull().orEmpty()

	private fun getChapters(
		manga: Manga,
		task: DownloadTask,
	): List<IndexedValue<MangaChapter>> {
		val chapters = checkNotNull(manga.chapters) { "Chapters list must not be null" }
		val chaptersIdsSet = task.chaptersIds?.toMutableSet()
		val result = ArrayList<IndexedValue<MangaChapter>>((chaptersIdsSet ?: chapters).size)
		val counters = HashMap<String?, Int>()
		for (chapter in chapters) {
			val index = counters[chapter.branch] ?: 0
			counters[chapter.branch] = index + 1
			if (chaptersIdsSet != null && !chaptersIdsSet.remove(chapter.id)) {
				continue
			}
			result.add(IndexedValue(index, chapter))
		}
		if (chaptersIdsSet != null) {
			check(chaptersIdsSet.isEmpty()) {
				"${chaptersIdsSet.size} of ${task.chaptersIds.size} requested chapters not found in manga"
			}
		}
		check(result.isNotEmpty()) { "Chapters list must not be empty" }
		return result
	}

	@Reusable
	class Scheduler @Inject constructor(
		@ApplicationContext private val context: Context,
		private val mangaDataRepository: MangaDataRepository,
		private val workManager: WorkManager,
	) {

		fun observeWorks(): Flow<List<WorkInfo>> = workManager
			.getWorkInfosByTagFlow(TAG)

		@SuppressLint("RestrictedApi")
		suspend fun getInputData(id: UUID): Data? {
			val spec = workManager.getWorkSpec(id) ?: return null
			return Data.Builder()
				.putAll(spec.input)
				.putLong(DownloadState.DATA_TIMESTAMP, spec.scheduleRequestedAt)
				.build()
		}

		suspend fun getTask(workId: UUID): DownloadTask? {
			return workManager.getWorkInputData(workId)?.let { DownloadTask(it) }
		}

		suspend fun cancel(id: UUID) {
			workManager.cancelWorkById(id).await()
		}

		suspend fun cancelAll() {
			workManager.cancelAllWorkByTag(TAG).await()
		}

		fun pause(id: UUID) = context.sendBroadcast(
			PausingReceiver.getPauseIntent(context, id),
		)

		fun resume(id: UUID) = context.sendBroadcast(
			PausingReceiver.getResumeIntent(context, id),
		)

		fun skip(id: UUID) = context.sendBroadcast(
			PausingReceiver.getSkipIntent(context, id),
		)

		fun skipAll(id: UUID) = context.sendBroadcast(
			PausingReceiver.getSkipAllIntent(context, id),
		)

		suspend fun delete(id: UUID) {
			workManager.deleteWork(id)
		}

		suspend fun delete(ids: Collection<UUID>) {
			val wm = workManager
			ids.forEach { id -> wm.cancelWorkById(id).await() }
			workManager.deleteWorks(ids)
		}

		suspend fun removeCompleted() {
			val finishedWorks = workManager.awaitFinishedWorkInfosByTag(TAG)
			workManager.deleteWorks(finishedWorks.mapToSet { it.id })
		}

		suspend fun updateConstraints(allowMeteredNetwork: Boolean) {
			val constraints = createConstraints(allowMeteredNetwork)
			val works = workManager.awaitWorkInfosByTag(TAG)
			for (work in works) {
				if (work.state.isFinished) {
					continue
				}
				val request = OneTimeWorkRequestBuilder<DownloadWorker>()
					.setConstraints(constraints)
					.addTag(TAG)
					.setId(work.id)
					.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
					.build()
				workManager.awaitUpdateWork(request)
			}
		}

		suspend fun schedule(tasks: Collection<Pair<Manga, DownloadTask>>) {
			if (tasks.isEmpty()) {
				return
			}
			val requests = tasks.map { (manga, task) ->
				mangaDataRepository.storeManga(manga, replaceExisting = true)
				OneTimeWorkRequestBuilder<DownloadWorker>()
					.setConstraints(createConstraints(task.allowMeteredNetwork))
					.addTag(TAG)
					.keepResultsForAtLeast(30, TimeUnit.DAYS)
					.setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
					.setInputData(task.toData())
					.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
					.build()
			}
			workManager.enqueue(requests).await()
		}

		private fun createConstraints(allowMeteredNetwork: Boolean) = Constraints.Builder()
			.setRequiredNetworkType(if (allowMeteredNetwork) NetworkType.CONNECTED else NetworkType.UNMETERED)
			.build()
	}

	private data class StagedPage(
		val file: File,
		val type: MimeType?,
		val isTemp: Boolean,
	)

	internal companion object {

		const val MAX_FAILSAFE_ATTEMPTS = 5
		const val MAX_IMAGE_ATTEMPTS = 3
		const val MAX_PAGES_PARALLELISM = 4
		const val DOWNLOAD_ERROR_DELAY = 1_500L
		const val MAX_BACKOFF_DELAY = 30_000L
		const val MAX_RETRY_DELAY = 7_200_000L // 2 hours
		const val TAG = "download"

		internal fun retryDelayMs(attempt: Int): Long =
			(DOWNLOAD_ERROR_DELAY * (1L shl attempt.coerceIn(0, 4))).coerceAtMost(MAX_BACKOFF_DELAY)
	}
}
