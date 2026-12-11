package org.koitharu.kotatsu.reader.text

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import java.util.Locale

data class SpeechServiceState(
	val isRunning: Boolean = false,
	val isPaused: Boolean = false,
	val isLoading: Boolean = false,
	val bookTitle: String = "",
	val chapterTitle: String = "",
	val languageTag: String? = null,
	val block: Int = -1,
	val startOffset: Int = 0,
	val endOffset: Int = -1,
	val index: Int = 0,
	val queueSize: Int = 0,
) {
	val speakingRange: IntRange?
		get() = if (block >= 0 && endOffset >= startOffset) startOffset..endOffset else null
}

/**
 * Foreground MediaPlayback service hosting the on-device Supertonic 3 neural TTS engine
 * + platform [MediaSession] so Read Aloud keeps playing when the screen is locked or backgrounded,
 * with lock-screen and Bluetooth earbud Play / Pause / Prev / Next / Stop controls.
 * Never uses the device's built-in Android system TTS.
 */
class TextSpeechService : Service() {

	interface Callback {
		fun onChapterSpoken()
		fun onSpeechError(unavailable: Boolean)
	}

	private class EnrichedCache(
		val queue: List<Utterance>,
		val sid: Int,
		val mood: SpeechMood?,
		val items: List<EnrichedUtterance>,
	)

	private val mainHandler = Handler(Looper.getMainLooper())
	private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
	private var prepareJob: Job? = null
	private var enrichedCache: EnrichedCache? = null
	private var supertonicEngine: SupertonicSpeechEngine? = null
	private var supertonicSid = SupertonicVoices.DEFAULT_SID
	/** The tone the reader picked; kept by the companion, so that it can be picked before speech starts. */
	internal val moodOverride: SpeechMood?
		get() = preferredMood
	private var mediaSession: MediaSession? = null
	private var audioManager: AudioManager? = null
	private var focusRequest: AudioFocusRequest? = null

	private var queue: List<Utterance> = emptyList()
	private var rawBlocks: List<String> = emptyList()
	private var windowEndBlock = 0
	private var index = 0
	private var paused = false
	private var loading = false
	private var resynthesizeOnResume = false
	private var token = 0
	private var rate = 1.0f
	private var bookTitle = ""
	private var chapterTitle = ""
	private var languageTag: String? = null

	override fun onBind(intent: Intent?): IBinder? = null

	override fun onCreate() {
		super.onCreate()
		instance = this
		audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
		createNotificationChannel()
		initMediaSession()
	}

	override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
		when (intent?.action) {
			ACTION_TOGGLE -> if (paused) resume() else pause()
			ACTION_PREV -> skipBy(-1)
			ACTION_NEXT -> skipBy(1)
			ACTION_STOP -> stopPlayback()
		}
		return START_NOT_STICKY
	}

	override fun onDestroy() {
		prepareJob?.cancel()
		prepareJob = null
		serviceScope.cancel()
		enrichedCache = null
		abandonAudioFocus()
		supertonicEngine?.release()
		supertonicEngine = null
		mediaSession?.isActive = false
		mediaSession?.release()
		mediaSession = null
		if (instance === this) {
			instance = null
		}
		_state.value = SpeechServiceState()
		super.onDestroy()
	}

	internal fun playChapter(
		bookTitle: String,
		chapterTitle: String,
		texts: List<String>,
		startBlock: Int,
		startOffset: Int = 0,
		language: String,
		speechRate: Float,
		savedVoice: (String) -> String?,
	) {
		if (!SupertonicModelManager.isInstalled(applicationContext)) {
			callback?.onSpeechError(unavailable = true)
			stopPlayback()
			return
		}
		this.bookTitle = bookTitle
		this.chapterTitle = chapterTitle
		this.rate = speechRate
		this.rawBlocks = texts

		val normalizedLang = language.trim().takeIf { it.isNotEmpty() }?.replace('_', '-')
			?: "na"
		val langKey = SpeechVoices.languageKey(normalizedLang)
		val savedName = savedVoice(langKey)
		languageTag = normalizedLang
		supertonicSid = SupertonicVoices.parseSpeakerId(savedName) ?: SupertonicVoices.DEFAULT_SID

		requestAudioFocus()
		promoteToForeground()
		loadWindowAndSpeak(startBlock.coerceAtLeast(0), startOffset)
	}

	private fun loadWindowAndSpeak(windowStart: Int, startOffset: Int) {
		token++
		val myToken = token
		prepareJob?.cancel()
		supertonicEngine?.stopPlayback()
		queue = emptyList()
		enrichedCache = null
		index = 0
		paused = false
		loading = true
		resynthesizeOnResume = false
		publishState(running = true)
		updateMediaAndNotification()

		val texts = rawBlocks
		val sid = supertonicSid
		val mood = moodOverride
		prepareJob = serviceScope.launch {
			val result = withContext(Dispatchers.Default) {
				var curStart = windowStart.coerceAtLeast(0)
				var built: List<Utterance> = emptyList()
				var curEnd = curStart
				// Advance through empty/non-speakable windows until we find speakable text or reach the chapter end
				while (curStart < texts.size && built.isEmpty()) {
					curEnd = (curStart + WINDOW_BLOCKS).coerceAtMost(texts.size)
					built = SpeechQueue.buildBySentence(texts, curStart, SpeechQueue.DEFAULT_MAX_LENGTH, curEnd)
					if (built.isEmpty()) {
						curStart = curEnd
					}
				}
				if (built.isEmpty()) {
					Triple(built, curEnd, Pair(0, emptyList<EnrichedUtterance>()))
				} else {
					val idx = if (startOffset > 0) {
						built.indexOfFirst { u ->
							u.block == windowStart && startOffset <= u.endOffset
						}.takeIf { it >= 0 } ?: 0
					} else {
						0
					}
					val items = SpeechProsodyEnricher.enrich(built, texts, sid, mood)
					Triple(built, curEnd, Pair(idx, items))
				}
			}
			if (myToken != token) return@launch
			val builtQueue = result.first
			windowEndBlock = result.second
			val startQueueIdx = result.third.first
			val enriched = result.third.second
			queue = builtQueue
			if (builtQueue.isEmpty()) {
				loading = false
				publishState(running = true)
				callback?.onChapterSpoken()
				return@launch
			}
			enrichedCache = EnrichedCache(builtQueue, sid, mood, enriched)
			index = startQueueIdx
			if (paused) {
				loading = false
				resynthesizeOnResume = true
				publishState(running = true)
				updateMediaAndNotification()
				return@launch
			}
			publishState(running = true)
			updateMediaAndNotification()
			startEngine(enriched, startQueueIdx, myToken)
		}
	}

	internal fun setSpeechRate(newRate: Float, restartCurrent: Boolean) {
		rate = newRate
		if (paused) {
			resynthesizeOnResume = true
		} else if (restartCurrent && queue.isNotEmpty()) {
			speakFrom(index)
		}
	}

	internal fun pause() {
		if (paused) return
		paused = true
		loading = false
		supertonicEngine?.pausePlayback()
		abandonAudioFocus()
		publishState(running = true)
		updateMediaAndNotification()
	}

	internal fun resume() {
		if (queue.isEmpty()) return
		requestAudioFocus()
		if (!resynthesizeOnResume && supertonicEngine?.resumePlayback() == true) {
			paused = false
			publishState(running = true)
			updateMediaAndNotification()
			return
		}
		resynthesizeOnResume = false
		speakFrom(index)
	}

	internal fun skipBy(delta: Int) {
		if (queue.isEmpty()) return
		val next = (index + delta).coerceIn(0, queue.lastIndex)
		speakFrom(next)
	}

	internal fun stopPlayback() {
		token++
		prepareJob?.cancel()
		prepareJob = null
		enrichedCache = null
		paused = false
		loading = false
		resynthesizeOnResume = false
		queue = emptyList()
		rawBlocks = emptyList()
		windowEndBlock = 0
		supertonicEngine?.stopPlayback()
		abandonAudioFocus()
		_state.value = SpeechServiceState()
		stopForeground(STOP_FOREGROUND_REMOVE)
		stopSelf()
	}

	internal fun setMoodOverride(mood: SpeechMood?) {
		preferredMood = mood
		if (paused) {
			resynthesizeOnResume = true
		} else if (queue.isNotEmpty()) {
			speakFrom(index)
		}
	}

	internal fun setSupertonicVoice(sid: Int, tag: String) {
		if (!SupertonicModelManager.isInstalled(applicationContext)) return
		supertonicSid = sid.coerceIn(0, SupertonicVoices.ALL.lastIndex)
		languageTag = tag
		if (paused) {
			resynthesizeOnResume = true
		} else if (queue.isNotEmpty()) {
			speakFrom(index)
		}
	}

	internal fun onSupertonicDeleted() {
		supertonicEngine?.release(releaseModel = true)
		supertonicEngine = null
		SupertonicSpeechEngine.releaseSharedModel()
		stopPlayback()
	}

	private fun ensureSupertonicEngine(): SupertonicSpeechEngine {
		return supertonicEngine ?: SupertonicSpeechEngine(applicationContext).also { supertonicEngine = it }
	}

	private fun speakFrom(targetIndex: Int) {
		if (targetIndex !in queue.indices) return
		if (!SupertonicModelManager.isInstalled(applicationContext)) {
			stopPlayback()
			return
		}
		token++
		val myToken = token
		prepareJob?.cancel()
		index = targetIndex
		paused = false
		loading = true
		resynthesizeOnResume = false
		publishState(running = true)
		updateMediaAndNotification()

		val currentQueue = queue
		val sid = supertonicSid
		val mood = moodOverride
		val cached = enrichedCache
		if (cached != null && cached.queue === currentQueue && cached.sid == sid && cached.mood == mood) {
			startEngine(cached.items, targetIndex, myToken)
			return
		}
		val blocks = rawBlocks
		supertonicEngine?.stopPlayback()
		prepareJob = serviceScope.launch {
			val enriched = withContext(Dispatchers.Default) {
				SpeechProsodyEnricher.enrich(currentQueue, blocks, sid, mood)
			}
			if (myToken != token || paused) return@launch
			enrichedCache = EnrichedCache(currentQueue, sid, mood, enriched)
			startEngine(enriched, targetIndex, myToken)
		}
	}

	private fun startEngine(enriched: List<EnrichedUtterance>, targetIndex: Int, myToken: Int) {
		ensureSupertonicEngine().startQueue(
			items = enriched,
			startIndex = targetIndex,
			baseSpeed = rate,
			languageTag = languageTag,
			listener = object : SupertonicSpeechEngine.Listener {
				override fun onUtteranceStarted(queueIndex: Int) {
					mainHandler.post {
						if (myToken == token && !paused && queueIndex in queue.indices) {
							loading = false
							index = queueIndex
							publishState(running = true)
							updateMediaAndNotification()
						}
					}
				}

				override fun onQueueFinished() {
					mainHandler.post {
						if (myToken == token && !paused) {
							if (windowEndBlock < rawBlocks.size) {
								loadWindowAndSpeak(windowEndBlock, 0)
							} else {
								loading = false
								publishState(running = true)
								callback?.onChapterSpoken()
							}
						}
					}
				}

				override fun onEngineError(error: Throwable) {
					mainHandler.post {
						if (myToken == token) {
							loading = false
							callback?.onSpeechError(unavailable = true)
							stopPlayback()
						}
					}
				}
			},
		)
	}

	private fun publishState(running: Boolean) {
		val u = queue.getOrNull(index)
		_state.value = SpeechServiceState(
			isRunning = running,
			isPaused = paused,
			isLoading = loading,
			bookTitle = bookTitle,
			chapterTitle = chapterTitle,
			languageTag = languageTag,
			block = u?.block ?: -1,
			startOffset = u?.startOffset ?: 0,
			endOffset = u?.endOffset ?: -1,
			index = index,
			queueSize = queue.size,
		)
	}

	private fun initMediaSession() {
		mediaSession = MediaSession(this, "KotatsuTextSpeech").apply {
			setCallback(object : MediaSession.Callback() {
				override fun onPlay() = resume()
				override fun onPause() = pause()
				override fun onSkipToPrevious() = skipBy(-1)
				override fun onSkipToNext() = skipBy(1)
				override fun onStop() = stopPlayback()
			})
			isActive = true
		}
	}

	private fun updateMediaAndNotification() {
		mediaSession?.let { session ->
			session.setMetadata(
				MediaMetadata.Builder()
					.putString(MediaMetadata.METADATA_KEY_TITLE, chapterTitle.ifBlank { bookTitle })
					.putString(MediaMetadata.METADATA_KEY_ARTIST, bookTitle)
					.build(),
			)
			val stateCode = if (paused) PlaybackState.STATE_PAUSED else PlaybackState.STATE_PLAYING
			val actions = PlaybackState.ACTION_PLAY or
				PlaybackState.ACTION_PAUSE or
				PlaybackState.ACTION_PLAY_PAUSE or
				PlaybackState.ACTION_SKIP_TO_PREVIOUS or
				PlaybackState.ACTION_SKIP_TO_NEXT or
				PlaybackState.ACTION_STOP
			session.setPlaybackState(
				PlaybackState.Builder()
					.setActions(actions)
					.setState(stateCode, index.toLong(), if (paused) 0f else rate)
					.build(),
			)
		}
		val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
		nm.notify(NOTIFICATION_ID, buildNotification())
	}

	private fun promoteToForeground() {
		val notification = buildNotification()
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
			startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
		} else {
			startForeground(NOTIFICATION_ID, notification)
		}
	}

	private fun buildNotification(): Notification {
		val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
		fun actionIntent(action: String, code: Int): PendingIntent = PendingIntent.getService(
			this,
			code,
			Intent(this, TextSpeechService::class.java).setAction(action),
			flags,
		)
		val openIntent = PendingIntent.getActivity(
			this,
			0,
			Intent(this, TextReaderActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
			flags,
		)
		val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
			Notification.Builder(this, CHANNEL_ID)
		} else {
			@Suppress("DEPRECATION")
			Notification.Builder(this)
		}
		val toggleIcon = if (paused) R.drawable.ic_play else R.drawable.ic_text_pause
		val toggleLabel = if (paused) getString(R.string.resume) else getString(R.string.text_reader_speech_paused)
		builder
			.setSmallIcon(R.drawable.ic_voice_input)
			.setContentTitle(bookTitle.ifBlank { getString(R.string.text_reader_read_aloud) })
			.setContentText(chapterTitle.ifBlank { if (paused) getString(R.string.text_reader_speech_paused) else "" })
			.setContentIntent(openIntent)
			.setOngoing(!paused)
			.setVisibility(Notification.VISIBILITY_PUBLIC)
			.addAction(
				Notification.Action.Builder(R.drawable.ic_prev, getString(R.string.prev_chapter), actionIntent(ACTION_PREV, 1)).build(),
			)
			.addAction(
				Notification.Action.Builder(toggleIcon, toggleLabel, actionIntent(ACTION_TOGGLE, 2)).build(),
			)
			.addAction(
				Notification.Action.Builder(R.drawable.ic_next, getString(R.string.next_chapter), actionIntent(ACTION_NEXT, 3)).build(),
			)
			.addAction(
				Notification.Action.Builder(R.drawable.ic_text_stop, getString(android.R.string.cancel), actionIntent(ACTION_STOP, 4)).build(),
			)
			.setStyle(
				Notification.MediaStyle()
					.setMediaSession(mediaSession?.sessionToken)
					.setShowActionsInCompactView(0, 1, 2),
			)
		return builder.build()
	}

	private fun createNotificationChannel() {
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
			val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
			val channel = NotificationChannel(
				CHANNEL_ID,
				getString(R.string.text_reader_speech_channel),
				NotificationManager.IMPORTANCE_LOW,
			).apply {
				setShowBadge(false)
			}
			nm.createNotificationChannel(channel)
		}
	}

	private fun requestAudioFocus() {
		val am = audioManager ?: return
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
			if (focusRequest != null) return
			lateinit var req: AudioFocusRequest
			req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
				.setAudioAttributes(
					AudioAttributes.Builder()
						.setUsage(AudioAttributes.USAGE_MEDIA)
						.setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
						.build(),
				)
				.setOnAudioFocusChangeListener { change ->
					if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
						mainHandler.post {
							if (focusRequest === req) {
								pause()
							}
						}
					}
				}
				.build()
			focusRequest = req
			am.requestAudioFocus(req)
		}
	}

	private fun abandonAudioFocus() {
		val am = audioManager ?: return
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
			focusRequest?.let { am.abandonAudioFocusRequest(it) }
			focusRequest = null
		}
	}

	companion object {
		private const val WINDOW_BLOCKS = 80
		private const val CHANNEL_ID = "text_reader_speech"
		private const val NOTIFICATION_ID = 4120
		private const val ACTION_TOGGLE = "org.koitharu.kotatsu.textspeech.TOGGLE"
		private const val ACTION_PREV = "org.koitharu.kotatsu.textspeech.PREV"
		private const val ACTION_NEXT = "org.koitharu.kotatsu.textspeech.NEXT"
		private const val ACTION_STOP = "org.koitharu.kotatsu.textspeech.STOP"

		private val _state = MutableStateFlow(SpeechServiceState())
		val state: StateFlow<SpeechServiceState> = _state.asStateFlow()

		@Volatile
		internal var instance: TextSpeechService? = null

		@Volatile
		internal var callback: Callback? = null

		/**
		 * The reading tone, null for following the mood of the story. It outlives one session of reading aloud (for as
		 * long as the app is running), so that it can be picked before speech starts and stays as picked.
		 */
		@Volatile
		internal var preferredMood: SpeechMood? = null
			private set

		/** Sets the reading tone; speech that is playing restarts its sentence in the new tone. */
		internal fun setMood(mood: SpeechMood?) {
			val svc = instance
			if (svc != null) svc.setMoodOverride(mood) else preferredMood = mood
		}

		@Volatile
		private var startRequestId: Int = 0

		fun startAndPlay(
			context: Context,
			bookTitle: String,
			chapterTitle: String,
			texts: List<String>,
			startBlock: Int,
			startOffset: Int = 0,
			language: String,
			speechRate: Float,
			savedVoice: (String) -> String?,
		) {
			if (!SupertonicModelManager.is64BitProcess()) {
				Handler(Looper.getMainLooper()).post {
					android.widget.Toast.makeText(
						context.applicationContext,
						R.string.text_reader_supertonic_unsupported_32bit,
						android.widget.Toast.LENGTH_LONG,
					).show()
				}
				return
			}
			if (!SupertonicModelManager.isInstalled(context.applicationContext)) {
				return
			}
			val reqId = ++startRequestId
			val existing = instance
			if (existing != null) {
				existing.playChapter(bookTitle, chapterTitle, texts, startBlock, startOffset, language, speechRate, savedVoice)
				return
			}
			_state.value = SpeechServiceState(
				isRunning = true,
				isPaused = false,
				isLoading = true,
				bookTitle = bookTitle,
				chapterTitle = chapterTitle,
				languageTag = language.trim().takeIf { it.isNotEmpty() }?.replace('_', '-') ?: "na",
			)
			val appCtx = context.applicationContext
			val intent = Intent(appCtx, TextSpeechService::class.java)
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
				appCtx.startForegroundService(intent)
			} else {
				appCtx.startService(intent)
			}
			Handler(Looper.getMainLooper()).post(object : Runnable {
				var attempts = 0
				override fun run() {
					if (reqId != startRequestId) return
					val svc = instance
					if (svc != null) {
						svc.playChapter(bookTitle, chapterTitle, texts, startBlock, startOffset, language, speechRate, savedVoice)
					} else if (++attempts < 40) {
						Handler(Looper.getMainLooper()).postDelayed(this, 50)
					}
				}
			})
		}

		fun stop(context: Context) {
			startRequestId++
			val svc = instance
			if (svc != null) {
				svc.stopPlayback()
			} else {
				_state.value = SpeechServiceState()
				context.applicationContext.stopService(
					Intent(context.applicationContext, TextSpeechService::class.java),
				)
			}
		}
	}
}
