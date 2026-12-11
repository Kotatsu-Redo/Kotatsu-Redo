package org.koitharu.kotatsu.reader.text

import android.content.Context
import android.os.Build
import android.os.Process
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale

data class SupertonicVoice(
	val sid: Int,
	val code: String,
	val displayName: String,
) {
	val savedId: String get() = SupertonicVoices.voiceId(sid)
}

/**
 * Pure voice & language mapping for Supertonic 3 (31 languages + language-agnostic `"na"`, 10 voices `F1..F5`, `M1..M5`).
 * Matches `sherpa-onnx` v2.0.4 `kSupertonicAvailableLangs` and `generate_voices_bin.py` sorted ordering.
 */
object SupertonicVoices {

	const val VOICE_PREFIX = "supertonic:"
	/** Default to Daniel (M5) — Supertone's official warm audiobook storytelling voice. */
	const val DEFAULT_SID = 9

	// Sorted alphabetically matching voice.bin (F1..F5 = 0..4, M1..M5 = 5..9) with official Supertone names & traits.
	val ALL: List<SupertonicVoice> = listOf(
		SupertonicVoice(0, "F1", "Sarah (F1) · Calm, steady"),
		SupertonicVoice(1, "F2", "Lily (F2) · Bright, cheerful"),
		SupertonicVoice(2, "F3", "Jessica (F3) · Clear announcer"),
		SupertonicVoice(3, "F4", "Olivia (F4) · Crisp, expressive"),
		SupertonicVoice(4, "F5", "Emily (F5) · Gentle audiobook"),
		SupertonicVoice(5, "M1", "Alex (M1) · Lively, upbeat"),
		SupertonicVoice(6, "M2", "James (M2) · Deep, serious"),
		SupertonicVoice(7, "M3", "Robert (M3) · Authoritative"),
		SupertonicVoice(8, "M4", "Sam (M4) · Soft, youthful"),
		SupertonicVoice(9, "M5", "Daniel (M5) · Warm storyteller"),
	)

	val SUPPORTED_LANGS: Set<String> = setOf(
		"en", "ko", "ja", "ar", "bg", "cs", "da", "de", "el", "es", "et",
		"fi", "fr", "hi", "hr", "hu", "id", "it", "lt", "lv", "nl", "pl",
		"pt", "ro", "ru", "sk", "sl", "sv", "tr", "uk", "vi",
	)

	fun voiceId(sid: Int): String = "$VOICE_PREFIX${sid.coerceIn(0, ALL.lastIndex)}"

	fun isSupertonicVoiceId(saved: String?): Boolean = saved != null && saved.startsWith(VOICE_PREFIX)

	fun parseSpeakerId(saved: String?): Int? {
		if (saved == null || !saved.startsWith(VOICE_PREFIX)) return null
		return saved.removePrefix(VOICE_PREFIX).toIntOrNull()?.takeIf { it in ALL.indices }
	}

	/**
	 * Maps any BCP-47 tag (e.g. `en-US`, `fr_FR`, `ja-JP`, `zh-CN`, `""`) to a valid Supertonic 3 `lang` tag.
	 * Uses `"na"` (language-agnostic auto-detect) when the tag is missing or outside the 31 explicit codes.
	 */
	fun resolveLanguage(tag: String?): String {
		val primary = TextLanguages.primary(tag)?.lowercase(Locale.ROOT)
		return if (primary != null && primary in SUPPORTED_LANGS) primary else "na"
	}
}

sealed interface SupertonicDownloadState {
	data object Idle : SupertonicDownloadState
	data class Downloading(val bytesRead: Long, val totalBytes: Long) : SupertonicDownloadState
	data class Extracting(val currentFile: String) : SupertonicDownloadState
	data class Installed(val sizeBytes: Long) : SupertonicDownloadState
	data class Failed(val message: String) : SupertonicDownloadState
}

/**
 * Manages the on-demand ~139 MB Supertonic 3 INT8 neural TTS model pack (`sherpa-onnx` official release).
 * Downloads the 7 model files directly from HuggingFace (zero `.tar.bz2` decompression wait) into a staging
 * directory and atomically swaps into place once all 7 required files verify.
 */
object SupertonicModelManager {

	const val MODEL_BASE_URL =
		"https://huggingface.co/csukuangfj2/sherpa-onnx-supertonic-3-tts-int8-2026-05-11/resolve/main/"
	const val APPROX_DOWNLOAD_MB = 139

	const val FILE_DURATION_PREDICTOR = "duration_predictor.int8.onnx"
	const val FILE_TEXT_ENCODER = "text_encoder.int8.onnx"
	const val FILE_VECTOR_ESTIMATOR = "vector_estimator.int8.onnx"
	const val FILE_VOCODER = "vocoder.int8.onnx"
	const val FILE_TTS_JSON = "tts.json"
	const val FILE_UNICODE_INDEXER = "unicode_indexer.bin"
	const val FILE_VOICE_STYLE = "voice.bin"

	private data class ModelFileSpec(val name: String, val expectedBytes: Long)

	private val MODEL_FILES: List<ModelFileSpec> = listOf(
		ModelFileSpec(FILE_TTS_JSON, 8_253L),
		ModelFileSpec(FILE_UNICODE_INDEXER, 262_144L),
		ModelFileSpec(FILE_VOICE_STYLE, 517_168L),
		ModelFileSpec(FILE_DURATION_PREDICTOR, 3_700_147L),
		ModelFileSpec(FILE_VOCODER, 25_991_073L),
		ModelFileSpec(FILE_TEXT_ENCODER, 36_416_150L),
		ModelFileSpec(FILE_VECTOR_ESTIMATOR, 78_400_833L),
	)

	val REQUIRED_FILES: Set<String> = MODEL_FILES.mapTo(LinkedHashSet()) { it.name }
	private val TOTAL_EXPECTED_BYTES: Long = MODEL_FILES.sumOf { it.expectedBytes }

	private val _state = MutableStateFlow<SupertonicDownloadState>(SupertonicDownloadState.Idle)
	val state: StateFlow<SupertonicDownloadState> = _state.asStateFlow()

	fun is64BitProcess(): Boolean = Process.is64Bit()

	fun isSupportedOnDevice(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && is64BitProcess()

	fun modelDir(context: Context): File = File(context.filesDir, "tts-models/supertonic-3")

	fun isInstalled(context: Context): Boolean = isSupportedOnDevice() && isValidModelDir(modelDir(context))

	fun isValidModelDir(dir: File): Boolean {
		if (!dir.isDirectory) return false
		return REQUIRED_FILES.all { name ->
			val f = File(dir, name)
			f.isFile && f.length() > 0L
		}
	}

	fun installedSizeBytes(context: Context): Long {
		val dir = modelDir(context)
		if (!isValidModelDir(dir)) return 0L
		return dir.listFiles()?.sumOf { it.length() } ?: 0L
	}

	fun deleteModel(context: Context) {
		val base = File(context.filesDir, "tts-models")
		File(base, "supertonic-3").deleteRecursively()
		File(base, "supertonic-3.staging").deleteRecursively()
		File(base, "supertonic-3.tar.bz2.part").delete()
		_state.value = SupertonicDownloadState.Idle
	}

	suspend fun downloadAndInstall(context: Context, httpClient: OkHttpClient): Boolean = withContext(Dispatchers.IO) {
		if (!isSupportedOnDevice()) {
			return@withContext false
		}
		if (isInstalled(context)) {
			_state.value = SupertonicDownloadState.Installed(installedSizeBytes(context))
			return@withContext true
		}
		val base = File(context.filesDir, "tts-models").apply { mkdirs() }
		// Remove any legacy .tar.bz2.part left behind by earlier builds
		File(base, "supertonic-3.tar.bz2.part").delete()
		val stagingDir = File(base, "supertonic-3.staging").apply { mkdirs() }
		val targetDir = modelDir(context)

		try {
			var completedBytes = 0L
			// Count any already-complete files in staging so a retry picks up where it left off
			for (spec in MODEL_FILES) {
				val existing = File(stagingDir, spec.name)
				if (existing.isFile && existing.length() == spec.expectedBytes) {
					completedBytes += existing.length()
				}
			}
			_state.value = SupertonicDownloadState.Downloading(completedBytes, TOTAL_EXPECTED_BYTES)

			val buf = ByteArray(64 * 1024)
			var lastEmit = 0L

			for (spec in MODEL_FILES) {
				val destFile = File(stagingDir, spec.name)
				if (destFile.isFile && destFile.length() == spec.expectedBytes) {
					continue
				}
				val partFile = File(stagingDir, "${spec.name}.part")
				partFile.delete()
				val request = Request.Builder()
					.url(MODEL_BASE_URL + spec.name)
					.header("User-Agent", "Kotatsu-Redo")
					.build()
				httpClient.newCall(request).execute().use { response ->
					if (!response.isSuccessful) {
						throw IOException("HTTP ${response.code} (${spec.name})")
					}
					val body = response.body ?: throw IOException("Empty response (${spec.name})")
					var fileRead = 0L
					body.byteStream().use { input ->
						FileOutputStream(partFile).use { output ->
							while (true) {
								val n = input.read(buf)
								if (n <= 0) break
								output.write(buf, 0, n)
								fileRead += n
								val now = System.currentTimeMillis()
								if (now - lastEmit >= 100L) {
									lastEmit = now
									_state.value = SupertonicDownloadState.Downloading(
										bytesRead = (completedBytes + fileRead).coerceAtMost(TOTAL_EXPECTED_BYTES),
										totalBytes = TOTAL_EXPECTED_BYTES,
									)
								}
							}
						}
					}
					if (fileRead <= 0L) {
						throw IOException("Empty file (${spec.name})")
					}
					destFile.delete()
					if (!partFile.renameTo(destFile)) {
						partFile.copyTo(destFile, overwrite = true)
						partFile.delete()
					}
					completedBytes += fileRead
					_state.value = SupertonicDownloadState.Downloading(
						bytesRead = completedBytes.coerceAtMost(TOTAL_EXPECTED_BYTES),
						totalBytes = TOTAL_EXPECTED_BYTES,
					)
				}
			}

			if (!isValidModelDir(stagingDir)) {
				throw IOException("Incomplete model download")
			}

			targetDir.deleteRecursively()
			if (!stagingDir.renameTo(targetDir)) {
				stagingDir.copyRecursively(targetDir, overwrite = true)
				stagingDir.deleteRecursively()
			}
			val size = installedSizeBytes(context)
			_state.value = SupertonicDownloadState.Installed(size)
			true
		} catch (e: CancellationException) {
			_state.value = SupertonicDownloadState.Idle
			throw e
		} catch (e: Exception) {
			_state.value = SupertonicDownloadState.Failed(e.message ?: "Download failed")
			false
		}
	}
}
