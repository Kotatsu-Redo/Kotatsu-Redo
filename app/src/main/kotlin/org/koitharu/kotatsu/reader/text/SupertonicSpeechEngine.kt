package org.koitharu.kotatsu.reader.text

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.text.Normalizer
import java.util.Random
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Direct pure-Kotlin Supertonic 3 ONNX inference + streaming [AudioTrack] playback engine using
 * `com.microsoft.onnxruntime:onnxruntime-android` (zero `sherpa-onnx` wrapper bloat).
 *
 * Supports:
 * - All 31 languages + `"na"` auto-detect at 44.1 kHz
 * - Zero-latency per-sentence speaker switching (`F1..F5`, `M1..M5`) for multi-voice dialogue casting
 * - Per-sentence speed modulation & inline expression tags (`<sigh>`, `<laugh>`, `<breath>`)
 * - 1-sentence lookahead synthesis channel for gapless playback with instant cancellation
 */
internal class SupertonicSpeechEngine(
	private val context: Context,
) {

	interface Listener {
		fun onUtteranceStarted(queueIndex: Int)
		fun onQueueFinished()
		fun onEngineError(error: Throwable)
	}

	internal data class ModelConfig(
		val sampleRate: Int,
		val baseChunkSize: Int,
		val chunkCompressFactor: Int,
		val latentDim: Int,
	)

	internal class VoiceBank(
		val numSpeakers: Int,
		val ttlDim1: Int,
		val ttlDim2: Int,
		val dpDim1: Int,
		val dpDim2: Int,
		private val ttlData: FloatArray,
		private val dpData: FloatArray,
	) {
		val ttlShape: LongArray = longArrayOf(1L, ttlDim1.toLong(), ttlDim2.toLong())
		val dpShape: LongArray = longArrayOf(1L, dpDim1.toLong(), dpDim2.toLong())

		fun ttlSlice(sid: Int): FloatArray {
			val safe = sid.coerceIn(0, (numSpeakers - 1).coerceAtLeast(0))
			val size = ttlDim1 * ttlDim2
			val start = safe * size
			return ttlData.copyOfRange(start, start + size)
		}

		fun dpSlice(sid: Int): FloatArray {
			val safe = sid.coerceIn(0, (numSpeakers - 1).coerceAtLeast(0))
			val size = dpDim1 * dpDim2
			val start = safe * size
			return dpData.copyOfRange(start, start + size)
		}
	}

	private class LoadedModel(
		val env: OrtEnvironment,
		val config: ModelConfig,
		val indexer: IntArray,
		val voices: VoiceBank,
		val dpSession: OrtSession,
		val textEncSession: OrtSession,
		val vectorEstSession: OrtSession,
		val vocoderSession: OrtSession,
	) {
		fun close() {
			runCatching { dpSession.close() }
			runCatching { textEncSession.close() }
			runCatching { vectorEstSession.close() }
			runCatching { vocoderSession.close() }
		}
	}

	private class SynthesizedSentence(
		val queueIndex: Int,
		val samples: FloatArray,
		val sampleRate: Int,
	)

	private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

	@Volatile
	private var activeTrack: AudioTrack? = null

	private var playJob: Job? = null

	@Volatile
	private var currentRunCancelled: AtomicBoolean? = null

	private val enginePaused = AtomicBoolean(false)
	private val pauseMonitor = Object()

	fun hasActiveRun(): Boolean = playJob?.isActive == true && currentRunCancelled?.get() == false

	fun pausePlayback() {
		enginePaused.set(true)
		activeTrack?.let { t ->
			runCatching {
				if (t.playState == AudioTrack.PLAYSTATE_PLAYING) {
					t.pause()
				}
			}
		}
	}

	fun resumePlayback(): Boolean {
		if (!hasActiveRun()) return false
		enginePaused.set(false)
		activeTrack?.let { t ->
			runCatching {
				if (t.state == AudioTrack.STATE_INITIALIZED && t.playState != AudioTrack.PLAYSTATE_PLAYING) {
					t.play()
				}
			}
		}
		synchronized(pauseMonitor) {
			pauseMonitor.notifyAll()
		}
		return true
	}

	fun startQueue(
		items: List<EnrichedUtterance>,
		startIndex: Int,
		baseSpeed: Float,
		languageTag: String?,
		listener: Listener,
	) {
		stopPlayback()
		if (startIndex !in items.indices) return
		val lang = SupertonicVoices.resolveLanguage(languageTag)
		val runCancelled = AtomicBoolean(false)
		enginePaused.set(false)
		currentRunCancelled = runCancelled

		playJob = scope.launch {
			try {
				val model = ensureModel(context)
				val channel = Channel<SynthesizedSentence>(capacity = LOOKAHEAD_SENTENCES)

				val producer = launch(Dispatchers.Default) {
					val rng = Random()
					try {
						for (pos in startIndex until items.size) {
							if (!isActive || runCancelled.get()) break
							val item = items[pos]
							if (item.spokenText.isBlank()) continue
							val effectiveSpeed = (baseSpeed * item.speedMultiplier).coerceIn(0.55f, 2.0f)
							val samples = synthesizeUtterance(
								model = model,
								text = item.spokenText,
								lang = lang,
								sid = item.speakerId,
								speed = effectiveSpeed,
								silenceSeconds = item.silenceSeconds,
								gain = item.gain,
								totalStep = DEFAULT_NUM_STEPS,
								rng = rng,
								runCancelled = runCancelled,
							) ?: break
							if (runCancelled.get()) break
							if (samples.isNotEmpty()) {
								channel.send(SynthesizedSentence(item.queueIndex, samples, model.config.sampleRate))
							}
						}
					} catch (e: CancellationException) {
						throw e
					} catch (e: Throwable) {
						if (!runCancelled.get()) {
							listener.onEngineError(e)
						}
					} finally {
						channel.close()
					}
				}

				var track: AudioTrack? = null
				var trackSampleRate = 0
				try {
					for (item in channel) {
						if (!isActive || runCancelled.get()) break
						waitWhilePaused(runCancelled)
						if (!isActive || runCancelled.get()) break
						if (track == null || trackSampleRate != item.sampleRate) {
							releaseTrack(track)
							track = createAudioTrack(item.sampleRate)
							trackSampleRate = item.sampleRate
							activeTrack = track
							if (!enginePaused.get()) {
								track.play()
							}
						}
						listener.onUtteranceStarted(item.queueIndex)
						writeSamples(track, item.samples, runCancelled)
					}
					if (isActive && !runCancelled.get()) {
						track?.let { t ->
							val tail = FloatArray((trackSampleRate * 0.12f).toInt().coerceAtLeast(1))
							writeSamples(t, tail, runCancelled)
						}
						if (isActive && !runCancelled.get()) {
							listener.onQueueFinished()
						}
					}
				} finally {
					runCancelled.set(true)
					producer.cancel()
					releaseTrack(track)
					if (activeTrack === track) {
						activeTrack = null
					}
				}
			} catch (e: CancellationException) {
				throw e
			} catch (e: Throwable) {
				if (!runCancelled.get()) {
					listener.onEngineError(e)
				}
			}
		}
	}

	fun stopPlayback() {
		currentRunCancelled?.set(true)
		currentRunCancelled = null
		enginePaused.set(false)
		synchronized(pauseMonitor) {
			pauseMonitor.notifyAll()
		}
		playJob?.cancel()
		playJob = null
		activeTrack?.let { t ->
			runCatching {
				if (t.playState == AudioTrack.PLAYSTATE_PLAYING) {
					t.pause()
				}
				t.flush()
			}
		}
	}

	fun release(releaseModel: Boolean = false) {
		stopPlayback()
		scope.cancel()
		if (releaseModel) {
			releaseSharedModel()
		}
	}

	private suspend fun synthesizeUtterance(
		model: LoadedModel,
		text: String,
		lang: String,
		sid: Int,
		speed: Float,
		silenceSeconds: Float,
		gain: Float,
		totalStep: Int,
		rng: Random,
		runCancelled: AtomicBoolean,
	): FloatArray? {
		val maxLen = if (lang == "ko" || lang == "ja") 120 else 300
		val chunks = chunkText(text, maxLen)
		if (chunks.isEmpty()) return FloatArray(0)
		val parts = ArrayList<FloatArray>(chunks.size + 1)
		val silenceSamples = (model.config.sampleRate * silenceSeconds).toInt().coerceAtLeast(0)
		for ((i, chunk) in chunks.withIndex()) {
			if (runCancelled.get()) return null
			val wav = modelMutex.withLock {
				if (runCancelled.get()) return@withLock null
				inferSingleChunk(model, chunk, lang, sid, speed, totalStep, rng, runCancelled)
			} ?: return null
			if (wav.isNotEmpty()) {
				if (gain != 1.0f) {
					for (idx in wav.indices) {
						wav[idx] = (wav[idx] * gain).coerceIn(-0.98f, 0.98f)
					}
				}
				if (parts.isNotEmpty() && silenceSamples > 0) {
					parts += FloatArray(silenceSamples)
				}
				parts += wav
			}
			if (i == chunks.lastIndex) break
		}
		if (parts.isEmpty()) return FloatArray(0)
		// Mood-aware trailing breath pause after the sentence (slower for sad/whisper, tighter for tense)
		if (silenceSamples > 0) {
			parts += FloatArray((silenceSamples * 0.7f).toInt().coerceAtLeast(1))
		}
		if (parts.size == 1) return parts[0]
		val total = parts.sumOf { it.size }
		val out = FloatArray(total)
		var off = 0
		for (p in parts) {
			System.arraycopy(p, 0, out, off, p.size)
			off += p.size
		}
		return out
	}

	private fun inferSingleChunk(
		model: LoadedModel,
		rawChunk: String,
		lang: String,
		sid: Int,
		speed: Float,
		totalStep: Int,
		rng: Random,
		runCancelled: AtomicBoolean,
	): FloatArray? {
		val preprocessed = preprocessForSupertonic(rawChunk, lang)
		val textIds = encodeTextIds(preprocessed, model.indexer)
		if (textIds.isEmpty()) return FloatArray(0)
		val seqLen = textIds.size
		val env = model.env
		val cfg = model.config

		val textIdsTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(textIds), longArrayOf(1L, seqLen.toLong()))
		val textMaskArr = FloatArray(seqLen) { 1.0f }
		val textMaskTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(textMaskArr), longArrayOf(1L, 1L, seqLen.toLong()))
		val styleTtlTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(model.voices.ttlSlice(sid)), model.voices.ttlShape)
		val styleDpTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(model.voices.dpSlice(sid)), model.voices.dpShape)
		val totalStepTensor = OnnxTensor.createTensor(env, floatArrayOf(totalStep.toFloat()))

		var dpResult: OrtSession.Result? = null
		var textEncResult: OrtSession.Result? = null
		var latentMaskTensor: OnnxTensor? = null
		var finalLatentTensor: OnnxTensor? = null
		var vocoderResult: OrtSession.Result? = null

		try {
			// 1. Duration predictor
			dpResult = model.dpSession.run(
				mapOf(
					"text_ids" to textIdsTensor,
					"style_dp" to styleDpTensor,
					"text_mask" to textMaskTensor,
				),
			)
			val rawDur = when (val v = dpResult[0].value) {
				is Array<*> -> (v[0] as FloatArray)[0]
				is FloatArray -> v[0]
				else -> 0.5f
			}
			val duration = (rawDur / speed).coerceIn(0.08f, 30.0f)
			if (runCancelled.get()) return null

			// 2. Text encoder
			textEncResult = model.textEncSession.run(
				mapOf(
					"text_ids" to textIdsTensor,
					"style_ttl" to styleTtlTensor,
					"text_mask" to textMaskTensor,
				),
			)
			val textEmbTensor = textEncResult[0] as OnnxTensor
			if (runCancelled.get()) return null

			// 3. Sample initial Gaussian latent via Box-Muller
			val chunkSize = cfg.baseChunkSize * cfg.chunkCompressFactor
			val wavLen = (duration * cfg.sampleRate).toLong().coerceAtLeast(chunkSize.toLong())
			val latentLen = ((wavLen + chunkSize - 1L) / chunkSize).toInt().coerceAtLeast(1)
			val latentDim = cfg.latentDim * cfg.chunkCompressFactor
			val latentSize = latentDim * latentLen
			val latentShape = longArrayOf(1L, latentDim.toLong(), latentLen.toLong())

			var xt = FloatArray(latentSize)
			for (i in 0 until latentSize) {
				val u1 = rng.nextDouble().coerceAtLeast(1e-10)
				val u2 = rng.nextDouble()
				xt[i] = (sqrt(-2.0 * ln(u1)) * cos(2.0 * PI * u2)).toFloat()
			}
			val latentMaskArr = FloatArray(latentLen) { 1.0f }
			latentMaskTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(latentMaskArr), longArrayOf(1L, 1L, latentLen.toLong()))

			// 4. Flow-matching Euler denoising steps
			for (step in 0 until totalStep) {
				if (runCancelled.get()) return null
				val currentStepTensor = OnnxTensor.createTensor(env, floatArrayOf(step.toFloat()))
				val noisyLatentTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(xt), latentShape)
				var stepResult: OrtSession.Result? = null
				try {
					stepResult = model.vectorEstSession.run(
						mapOf(
							"noisy_latent" to noisyLatentTensor,
							"text_emb" to textEmbTensor,
							"style_ttl" to styleTtlTensor,
							"latent_mask" to latentMaskTensor,
							"text_mask" to textMaskTensor,
							"current_step" to currentStepTensor,
							"total_step" to totalStepTensor,
						),
					)
					@Suppress("UNCHECKED_CAST")
					val denoised = stepResult[0].value as Array<Array<FloatArray>>
					val nextXt = FloatArray(latentSize)
					var k = 0
					val dArr = denoised[0]
					for (d in 0 until dArr.size) {
						val row = dArr[d]
						System.arraycopy(row, 0, nextXt, k, row.size)
						k += row.size
					}
					xt = nextXt
				} finally {
					runCatching { stepResult?.close() }
					runCatching { currentStepTensor.close() }
					runCatching { noisyLatentTensor.close() }
				}
			}

			if (runCancelled.get()) return null

			// 5. Vocoder: latent -> 44.1 kHz PCM float waveform
			finalLatentTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(xt), latentShape)
			vocoderResult = model.vocoderSession.run(mapOf("latent" to finalLatentTensor))
			@Suppress("UNCHECKED_CAST")
			val wavBatch = vocoderResult[0].value as Array<FloatArray>
			val rawWav = wavBatch[0]
			val targetSamples = wavLen.toInt().coerceIn(0, rawWav.size)
			return if (targetSamples == rawWav.size) rawWav else rawWav.copyOf(targetSamples)
		} finally {
			runCatching { vocoderResult?.close() }
			runCatching { finalLatentTensor?.close() }
			runCatching { latentMaskTensor?.close() }
			runCatching { textEncResult?.close() }
			runCatching { dpResult?.close() }
			runCatching { totalStepTensor.close() }
			runCatching { styleDpTensor.close() }
			runCatching { styleTtlTensor.close() }
			runCatching { textMaskTensor.close() }
			runCatching { textIdsTensor.close() }
		}
	}

	private fun createAudioTrack(sampleRate: Int): AudioTrack {
		val minBuf = AudioTrack.getMinBufferSize(
			sampleRate,
			AudioFormat.CHANNEL_OUT_MONO,
			AudioFormat.ENCODING_PCM_FLOAT,
		).coerceAtLeast(16 * 1024)
		val attrs = AudioAttributes.Builder()
			.setUsage(AudioAttributes.USAGE_MEDIA)
			.setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
			.build()
		val format = AudioFormat.Builder()
			.setSampleRate(sampleRate)
			.setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
			.setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
			.build()
		return AudioTrack.Builder()
			.setAudioAttributes(attrs)
			.setAudioFormat(format)
			.setBufferSizeInBytes(minBuf * 2)
			.setTransferMode(AudioTrack.MODE_STREAM)
			.build()
	}

	private fun waitWhilePaused(runCancelled: AtomicBoolean) {
		while (enginePaused.get() && !runCancelled.get()) {
			synchronized(pauseMonitor) {
				if (enginePaused.get() && !runCancelled.get()) {
					runCatching { pauseMonitor.wait(50L) }
				}
			}
		}
	}

	private fun writeSamples(track: AudioTrack, samples: FloatArray, runCancelled: AtomicBoolean) {
		var offset = 0
		val chunkSize = 4096
		while (offset < samples.size && !runCancelled.get()) {
			if (enginePaused.get()) {
				waitWhilePaused(runCancelled)
				if (runCancelled.get()) break
				runCatching {
					if (track.state == AudioTrack.STATE_INITIALIZED && track.playState != AudioTrack.PLAYSTATE_PLAYING) {
						track.play()
					}
				}
			}
			val count = minOf(chunkSize, samples.size - offset)
			val written = track.write(samples, offset, count, AudioTrack.WRITE_BLOCKING)
			if (written <= 0) break
			offset += written
		}
	}

	private fun releaseTrack(track: AudioTrack?) {
		if (track == null) return
		runCatching {
			if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
				track.pause()
			}
			track.flush()
			track.stop()
			track.release()
		}
	}

	companion object {
		private const val DEFAULT_NUM_STEPS = 5
		private const val LOOKAHEAD_SENTENCES = 3

		private val sharedScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
		private val modelMutex = Mutex()

		@Volatile
		private var loaded: LoadedModel? = null

		/** Pre-loads the 4 ONNX sessions on a background thread (e.g. when opening the TTS menu in standby). */
		fun prewarm(context: Context) {
			val appCtx = context.applicationContext
			if (loaded != null || !SupertonicModelManager.isInstalled(appCtx)) return
			sharedScope.launch {
				runCatching { ensureModel(appCtx) }
			}
		}

		fun releaseSharedModel() {
			val existing = loaded
			loaded = null
			if (existing != null) {
				sharedScope.launch {
					modelMutex.withLock {
						existing.close()
					}
				}
			}
		}

		private suspend fun ensureModel(context: Context): LoadedModel = modelMutex.withLock {
			loaded?.let { return@withLock it }
			val dir = SupertonicModelManager.modelDir(context.applicationContext)
			check(SupertonicModelManager.isValidModelDir(dir)) { "Supertonic 3 model is not installed" }

			val env = OrtEnvironment.getEnvironment()
			val config = parseConfig(File(dir, SupertonicModelManager.FILE_TTS_JSON))
			val indexer = parseUnicodeIndexer(File(dir, SupertonicModelManager.FILE_UNICODE_INDEXER))
			val voices = parseVoiceBank(File(dir, SupertonicModelManager.FILE_VOICE_STYLE))

			val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)
			val opts = OrtSession.SessionOptions().apply {
				setIntraOpNumThreads(threads)
				setInterOpNumThreads(1)
				setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
			}
			try {
				val dpSession = env.createSession(File(dir, SupertonicModelManager.FILE_DURATION_PREDICTOR).absolutePath, opts)
				val textEncSession = env.createSession(File(dir, SupertonicModelManager.FILE_TEXT_ENCODER).absolutePath, opts)
				val vectorEstSession = env.createSession(File(dir, SupertonicModelManager.FILE_VECTOR_ESTIMATOR).absolutePath, opts)
				val vocoderSession = env.createSession(File(dir, SupertonicModelManager.FILE_VOCODER).absolutePath, opts)
				LoadedModel(
					env = env,
					config = config,
					indexer = indexer,
					voices = voices,
					dpSession = dpSession,
					textEncSession = textEncSession,
					vectorEstSession = vectorEstSession,
					vocoderSession = vocoderSession,
				).also { loaded = it }
			} finally {
				runCatching { opts.close() }
			}
		}

		private val TRAILING_PUNCT_CHARS = setOf(
			'.', '!', '?', ';', ':', ',', '\'', '"',
			'\u201C', '\u201D', '\u2018', '\u2019', ')', ']', '}',
			'…', '。', '」', '』', '】', '〉', '》', '›', '»',
		)
		private val SPACE_BEFORE_PUNCT = Regex("""\s+([,.!?;:'])""")
		private val MULTI_SPACE = Regex("""\s+""")

		internal fun parseConfig(ttsJsonFile: File): ModelConfig {
			val root = JSONObject(ttsJsonFile.readText(Charsets.UTF_8))
			val ae = root.getJSONObject("ae")
			val ttl = root.getJSONObject("ttl")
			return ModelConfig(
				sampleRate = ae.getInt("sample_rate"),
				baseChunkSize = ae.getInt("base_chunk_size"),
				chunkCompressFactor = ttl.getInt("chunk_compress_factor"),
				latentDim = ttl.getInt("latent_dim"),
			)
		}

		internal fun parseUnicodeIndexer(binFile: File): IntArray {
			val bytes = binFile.readBytes()
			val count = bytes.size / 4
			val intBuf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer()
			return IntArray(count).also { intBuf.get(it) }
		}

		internal fun parseVoiceBank(binFile: File): VoiceBank {
			val bytes = binFile.readBytes()
			require(bytes.size >= 48) { "voice.bin too small" }
			val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
			val ttlN = bb.long.toInt()
			val ttlD1 = bb.long.toInt()
			val ttlD2 = bb.long.toInt()
			val dpN = bb.long.toInt()
			val dpD1 = bb.long.toInt()
			val dpD2 = bb.long.toInt()
			require(ttlN > 0 && ttlN == dpN) { "Invalid voice.bin header: ttlN=$ttlN dpN=$dpN" }
			val ttlCount = ttlN * ttlD1 * ttlD2
			val dpCount = dpN * dpD1 * dpD2
			val floatBuf = bb.asFloatBuffer()
			val ttlData = FloatArray(ttlCount)
			val dpData = FloatArray(dpCount)
			floatBuf.get(ttlData)
			floatBuf.get(dpData)
			return VoiceBank(ttlN, ttlD1, ttlD2, dpD1, dpD2, ttlData, dpData)
		}

		internal fun preprocessForSupertonic(raw: String, lang: String): String {
			var text = Normalizer.normalize(raw, Normalizer.Form.NFKD)
			text = removeEmojis(text)
			text = text
				.replace("–", "-")
				.replace("‑", "-")
				.replace("—", "-")
				.replace("_", " ")
				.replace("\u201C", "\"")
				.replace("\u201D", "\"")
				.replace("\u2018", "'")
				.replace("\u2019", "'")
				.replace("´", "'")
				.replace("`", "'")
				.replace("[", " ")
				.replace("]", " ")
				.replace("|", " ")
				.replace("/", " ")
				.replace("#", " ")
				.replace("→", " ")
				.replace("←", " ")
				.replace("@", " at ")
				.replace("e.g.,", "for example, ")
				.replace("i.e.,", "that is, ")
			text = SPACE_BEFORE_PUNCT.replace(text, "$1")
			text = MULTI_SPACE.replace(text, " ").trim()
			if (text.isNotEmpty() && text.last() !in TRAILING_PUNCT_CHARS) {
				text += "."
			}
			val safeLang = if (lang == "na" || lang in SupertonicVoices.SUPPORTED_LANGS) lang else "na"
			return "<$safeLang>$text</$safeLang>"
		}

		internal fun encodeTextIds(preprocessed: String, indexer: IntArray): LongArray {
			val ids = ArrayList<Long>(preprocessed.length)
			var i = 0
			while (i < preprocessed.length) {
				val cp = preprocessed.codePointAt(i)
				i += Character.charCount(cp)
				if (cp in indexer.indices) {
					val mapped = indexer[cp]
					if (mapped >= 0) {
						ids += mapped.toLong()
					}
				}
			}
			return LongArray(ids.size) { ids[it] }
		}

		internal fun chunkText(text: String, maxLen: Int): List<String> {
			val trimmed = text.trim()
			if (trimmed.isEmpty()) return emptyList()
			if (trimmed.length <= maxLen) return listOf(trimmed)
			val result = ArrayList<String>()
			var start = 0
			while (start < trimmed.length) {
				val endMax = minOf(trimmed.length, start + maxLen)
				val cut = if (endMax < trimmed.length) {
					val comma = trimmed.lastIndexOf(',', endMax - 1)
					val space = trimmed.lastIndexOf(' ', endMax - 1)
					when {
						comma > start + maxLen / 2 -> comma + 1
						space > start -> space
						else -> endMax
					}
				} else {
					endMax
				}
				val part = trimmed.substring(start, cut).trim()
				if (part.isNotEmpty()) result += part
				start = cut
				while (start < trimmed.length && trimmed[start].isWhitespace()) start++
			}
			return result
		}

		private fun removeEmojis(text: String): String {
			val sb = StringBuilder(text.length)
			var i = 0
			while (i < text.length) {
				val cp = text.codePointAt(i)
				i += Character.charCount(cp)
				val isEmoji = (cp in 0x1F600..0x1F64F) ||
					(cp in 0x1F300..0x1F5FF) ||
					(cp in 0x1F680..0x1F6FF) ||
					(cp in 0x1F700..0x1F77F) ||
					(cp in 0x1F780..0x1F7FF) ||
					(cp in 0x1F800..0x1F8FF) ||
					(cp in 0x1F900..0x1F9FF) ||
					(cp in 0x1FA00..0x1FA6F) ||
					(cp in 0x1FA70..0x1FAFF) ||
					(cp in 0x2600..0x26FF) ||
					(cp in 0x2700..0x27BF) ||
					(cp in 0x1F1E6..0x1F1FF)
				if (!isEmoji) {
					sb.appendCodePoint(cp)
				}
			}
			return sb.toString()
		}
	}
}
