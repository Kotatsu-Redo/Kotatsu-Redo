package org.koitharu.kotatsu.reader.ocr

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

data class AiTranslationConfig(
    val enabled: Boolean,
    val baseUrl: String,
    val apiKey: String,
    val model: String,
) {
    val isConfigured: Boolean
        get() = enabled && baseUrl.isNotBlank() && model.isNotBlank()

    fun cacheSignature(): String = if (isConfigured) {
        "ai:${baseUrl.trim()}:${model.trim()}"
    } else {
        "free"
    }
}

data class BatchTranslationResult(
    val translations: List<String>,
    val usedAi: Boolean,
    val anySucceeded: Boolean = true,
)

/**
 * Translates all speech bubbles on a manga page in a single batched request.
 *
 * Defaults to the built-in free Google Translate endpoint (matching [org.koitharu.kotatsu.reader.text.TextLookupHelper]),
 * and optionally routes through any user-configured OpenAI-compatible chat completions endpoint
 * (Gemini, OpenAI, Groq, OpenRouter, Ollama / llama.cpp) for context-aware manga translation,
 * falling back cleanly to Google Translate on failure.
 */
object BatchTranslator {

    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private val MARKER_REGEX = Regex("\\[\\s*\\[\\s*\\[\\s*(\\d+)\\s*]\\s*]\\s*]")
    private const val MAX_BATCH_CHARS = 1800
    private const val MAX_CONCURRENT_FALLBACK = 4

    suspend fun translateAll(
        httpClient: OkHttpClient,
        texts: List<String>,
        targetLang: String,
        aiConfig: AiTranslationConfig? = null,
    ): BatchTranslationResult = withContext(Dispatchers.IO) {
        if (texts.isEmpty()) {
            return@withContext BatchTranslationResult(emptyList(), usedAi = false)
        }
        val cleanTarget = targetLang.trim().ifEmpty { "en" }

        if (aiConfig != null && aiConfig.isConfigured) {
            val aiResult = runCatching {
                translateWithOpenAiCompatible(httpClient, texts, cleanTarget, aiConfig)
            }.getOrNull()
            if (aiResult != null && aiResult.size == texts.size) {
                return@withContext BatchTranslationResult(aiResult, usedAi = true, anySucceeded = true)
            }
        }

        val (freeResult, anyOk) = translateWithGoogleBatch(httpClient, texts, cleanTarget)
        BatchTranslationResult(freeResult, usedAi = false, anySucceeded = anyOk)
    }

    internal fun buildChatCompletionsUrl(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        return if (trimmed.endsWith("/chat/completions", ignoreCase = true)) {
            trimmed
        } else {
            "$trimmed/chat/completions"
        }
    }

    internal fun parseAiBatchResponse(content: String, expectedSize: Int): List<String>? {
        val stripped = content.trim()
            .removePrefix("```json")
            .removePrefix("```JSON")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val start = stripped.indexOf('[')
        val end = stripped.lastIndexOf(']')
        if (start < 0 || end <= start) return null
        val jsonSlice = stripped.substring(start, end + 1)
        val array = runCatching { JSONArray(jsonSlice) }.getOrNull() ?: return null
        if (array.length() != expectedSize) return null
        val out = ArrayList<String>(expectedSize)
        for (i in 0 until expectedSize) {
            val item = array.optString(i, "").trim()
            if (item.isEmpty()) return null
            out.add(item)
        }
        return out
    }

    internal fun buildMarkedBatch(texts: List<String>): String {
        val sb = StringBuilder()
        for (i in texts.indices) {
            if (i > 0) sb.append("\n\n")
            sb.append("[[[").append(i).append("]]]\n")
            sb.append(texts[i])
        }
        return sb.toString()
    }

    internal fun parseMarkedBatch(translated: String, expectedSize: Int): List<String>? {
        val matches = MARKER_REGEX.findAll(translated).toList()
        if (matches.size != expectedSize) return null
        val result = arrayOfNulls<String>(expectedSize)
        for (i in matches.indices) {
            val idx = matches[i].groupValues[1].toIntOrNull() ?: return null
            if (idx !in 0 until expectedSize || result[idx] != null) return null
            val contentStart = matches[i].range.last + 1
            val contentEnd = if (i + 1 < matches.size) matches[i + 1].range.first else translated.length
            result[idx] = translated.substring(contentStart, contentEnd).trim()
        }
        if (result.any { it.isNullOrBlank() }) return null
        return result.map { it!! }
    }

    private fun translateWithOpenAiCompatible(
        httpClient: OkHttpClient,
        texts: List<String>,
        targetLang: String,
        config: AiTranslationConfig,
    ): List<String>? {
        val inputArray = JSONArray()
        for (t in texts) inputArray.put(t)

        val systemPrompt = buildString {
            append("You are an expert manga and comic translator. ")
            append("Translate every speech bubble in the JSON array naturally into language code '")
            append(targetLang)
            append("', preserving slang, emotion, and dialogue flow across bubbles on the same page. ")
            append("Return ONLY a valid JSON array of ")
            append(texts.size)
            append(" translated strings in the exact same order, with no extra commentary.")
        }

        val messages = JSONArray().apply {
            put(JSONObject().put("role", "system").put("content", systemPrompt))
            put(JSONObject().put("role", "user").put("content", inputArray.toString()))
        }
        val bodyJson = JSONObject().apply {
            put("model", config.model.trim())
            put("temperature", 0.2)
            put("messages", messages)
        }

        val reqBuilder = Request.Builder()
            .url(buildChatCompletionsUrl(config.baseUrl))
            .post(bodyJson.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json")
        val key = config.apiKey.trim()
        if (key.isNotEmpty()) {
            reqBuilder.header("Authorization", "Bearer $key")
        }

        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val root = runCatching { JSONObject(resp.body.string()) }.getOrNull() ?: return null
            val content = root.optJSONArray("choices")
                ?.optJSONObject(0)
                ?.optJSONObject("message")
                ?.optString("content")
                ?.trim()
                .orEmpty()
            if (content.isEmpty()) return null
            return parseAiBatchResponse(content, texts.size)
        }
    }

    private suspend fun translateWithGoogleBatch(
        httpClient: OkHttpClient,
        texts: List<String>,
        targetLang: String,
    ): Pair<List<String>, Boolean> {
        if (texts.size == 1) {
            val single = fetchGoogleSingle(httpClient, texts[0], targetLang)
            return if (single != null) {
                listOf(single) to true
            } else {
                listOf(texts[0]) to false
            }
        }

        val combined = buildMarkedBatch(texts)
        if (combined.length <= MAX_BATCH_CHARS) {
            val translatedCombined = fetchGoogleSingle(httpClient, combined, targetLang)
            if (translatedCombined != null) {
                parseMarkedBatch(translatedCombined, texts.size)?.let { return it to true }
            }
        }

        // Safe bounded-concurrency fallback if markers were altered or batch was too large
        val gate = Semaphore(MAX_CONCURRENT_FALLBACK)
        val pairs = coroutineScope {
            texts.map { text ->
                async(Dispatchers.IO) {
                    gate.withPermit {
                        val tr = fetchGoogleSingle(httpClient, text, targetLang)
                        (tr ?: text) to (tr != null)
                    }
                }
            }.awaitAll()
        }
        return pairs.map { it.first } to pairs.any { it.second }
    }

    private fun fetchGoogleSingle(
        httpClient: OkHttpClient,
        text: String,
        targetLang: String,
    ): String? {
        val encoded = URLEncoder.encode(text, "UTF-8")
        val lang = URLEncoder.encode(targetLang, "UTF-8")
        val url = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=$lang&dt=t&q=$encoded"
        return runCatching {
            val req = Request.Builder().url(url).build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                parseGoogleSingleJson(resp.body.string())
            }
        }.getOrNull()
    }

    internal fun parseGoogleSingleJson(json: String): String? {
        val root = runCatching { JSONArray(json) }.getOrNull() ?: return null
        val sentences = root.optJSONArray(0) ?: return null
        val sb = StringBuilder()
        for (i in 0 until sentences.length()) {
            sb.append(sentences.optJSONArray(i)?.optString(0).orEmpty())
        }
        return sb.toString().trim().ifEmpty { null }
    }
}

/**
 * Small in-memory LRU cache of translated page bubbles so toggling Original/Translated or
 * stepping back a page is instantaneous with zero network or OCR work.
 */
object PageTranslationCache {

    data class Key(
        val pageId: Long,
        val regionBucketTop: Int,
        val targetLang: String,
        val providerSignature: String,
    )

    data class TranslatedBubble(
        val sourceLeft: Float,
        val sourceTop: Float,
        val sourceRight: Float,
        val sourceBottom: Float,
        val originalText: String,
        val translatedText: String,
        val backgroundColor: Int,
        val textColor: Int,
        val borderColor: Int,
        val sourceCenterX: Float = (sourceLeft + sourceRight) * 0.5f,
        val sourceCenterY: Float = (sourceTop + sourceBottom) * 0.5f,
        val sourceRotWidth: Float = (sourceRight - sourceLeft),
        val sourceRotHeight: Float = (sourceBottom - sourceTop),
        val angleDeg: Float = 0f,
    )

    private const val MAX_ENTRIES = 24
    private val map = object : LinkedHashMap<Key, List<TranslatedBubble>>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, List<TranslatedBubble>>?): Boolean {
            return size > MAX_ENTRIES
        }
    }

    @Synchronized
    fun get(key: Key): List<TranslatedBubble>? = map[key]

    @Synchronized
    fun put(key: Key, bubbles: List<TranslatedBubble>) {
        map[key] = bubbles
    }

    @Synchronized
    fun clear() {
        map.clear()
    }
}
