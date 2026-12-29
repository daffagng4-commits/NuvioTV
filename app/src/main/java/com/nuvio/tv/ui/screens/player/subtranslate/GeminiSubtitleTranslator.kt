package com.nuvio.tv.ui.screens.player.subtranslate

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * REST client for Google Gemini Flash subtitle batch translation (`gemini-2.5-flash-lite` with
 * quick fallback to `gemini-2.5-flash` on HTTP 404).
 *
 * Security: API key is ALWAYS sent via `x-goog-api-key` header, NEVER in URL query parameters,
 * and NEVER written to logs or error messages.
 */
internal class GeminiSubtitleTranslator(
    private val apiKeyProvider: () -> String?,
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val primaryModel: String = PRIMARY_MODEL,
    private val fallbackModel: String = FALLBACK_MODEL,
) : SubtitleBatchTranslator {
    override val engineKind: TranslateEngineKind = TranslateEngineKind.GEMINI

    private val gson = Gson()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val trimmedBaseUrl = baseUrl.trimEnd('/')

    override suspend fun translateBatch(
        sourceLanguage: String?,
        items: List<Pair<Int, String>>,
    ): BatchTranslateResult = withContext(Dispatchers.IO) {
        if (items.isEmpty()) {
            return@withContext BatchTranslateResult.Success(emptyMap(), engineKind)
        }
        val apiKey = apiKeyProvider()?.trim()?.takeIf { it.isNotEmpty() }
            ?: return@withContext BatchTranslateResult.InvalidApiKey("API Key Gemini belum diatur")

        val requestJson = buildRequestBody(sourceLanguage, items)
        val firstAttempt = executeRequest(primaryModel, apiKey, requestJson, items)
        if (firstAttempt is AttemptOutcome.ModelNotFound) {
            return@withContext when (val fallbackAttempt = executeRequest(fallbackModel, apiKey, requestJson, items)) {
                AttemptOutcome.ModelNotFound -> BatchTranslateResult.TransientError("Model Gemini tidak tersedia")
                is AttemptOutcome.Completed -> fallbackAttempt.result
            }
        }
        (firstAttempt as AttemptOutcome.Completed).result
    }

    private sealed interface AttemptOutcome {
        data object ModelNotFound : AttemptOutcome
        data class Completed(val result: BatchTranslateResult) : AttemptOutcome
    }

    private fun executeRequest(
        model: String,
        apiKey: String,
        requestJson: String,
        items: List<Pair<Int, String>>,
    ): AttemptOutcome {
        val url = "$trimmedBaseUrl/v1beta/models/$model:generateContent"
        val request = Request.Builder()
            .url(url)
            .header("x-goog-api-key", apiKey)
            .header("Content-Type", "application/json")
            .post(requestJson.toRequestBody(jsonMediaType))
            .build()

        return try {
            httpClient.newCall(request).execute().use { response ->
                val code = response.code
                val body = response.body?.string().orEmpty()
                when {
                    code == 404 -> AttemptOutcome.ModelNotFound
                    code == 401 || code == 403 -> AttemptOutcome.Completed(
                        BatchTranslateResult.InvalidApiKey("API Key Gemini tidak valid ($code)"),
                    )
                    code == 429 -> {
                        val retrySec = response.header("Retry-After")?.trim()?.toLongOrNull()
                        val retryMs = if (retrySec != null && retrySec in 1L..600L) {
                            retrySec * 1_000L
                        } else {
                            DEFAULT_RATE_LIMIT_COOLDOWN_MS
                        }
                        AttemptOutcome.Completed(
                            BatchTranslateResult.RateLimited(
                                retryAfterMs = retryMs,
                                detail = "Kuota Gemini sementara penuh (429)",
                            ),
                        )
                    }
                    code !in 200..299 -> AttemptOutcome.Completed(
                        BatchTranslateResult.TransientError("Gemini HTTP $code"),
                    )
                    else -> AttemptOutcome.Completed(parseGeminiResponse(body, items))
                }
            }
        } catch (e: IOException) {
            AttemptOutcome.Completed(BatchTranslateResult.TransientError("Koneksi Gemini gagal: ${e.javaClass.simpleName}"))
        } catch (e: Exception) {
            AttemptOutcome.Completed(BatchTranslateResult.TransientError("Error Gemini: ${e.javaClass.simpleName}"))
        }
    }

    private fun buildRequestBody(
        sourceLanguage: String?,
        items: List<Pair<Int, String>>,
    ): String {
        val langHint = sourceLanguage?.takeIf { it.isNotBlank() } ?: "auto"
        val inputArray = JsonArray()
        for ((index, text) in items) {
            inputArray.add(
                JsonObject().apply {
                    addProperty("i", index)
                    addProperty("t", text)
                },
            )
        }
        val prompt = buildString {
            append("Terjemahkan daftar dialog subtitle film/anime berikut dari bahasa '")
            append(langHint)
            append("' ke Bahasa Indonesia yang natural, singkat, dan cocok untuk dibaca di layar TV.\n")
            append("Aturan wajib:\n")
            append("1. Kembalikan HANYA array JSON valid dengan format [{\"i\": <id>, \"t\": \"<terjemahan>\"}].\n")
            append("2. Wajib strict 1-to-1: jumlah item dan setiap indeks 'i' HARUS persis sama dengan input.\n")
            append("3. Pertahankan baris baru (\\n) serta tag formatting seperti <i>, </i>, atau {\\an8} persis di tempatnya.\n")
            append("4. Jangan menambahkan komentar, penjelasan, atau markdown di luar JSON.\n\n")
            append("Input JSON:\n")
            append(gson.toJson(inputArray))
        }

        val root = JsonObject().apply {
            add(
                "contents",
                JsonArray().apply {
                    add(
                        JsonObject().apply {
                            add(
                                "parts",
                                JsonArray().apply {
                                    add(
                                        JsonObject().apply {
                                            addProperty("text", prompt)
                                        },
                                    )
                                },
                            )
                        },
                    )
                },
            )
            add(
                "generationConfig",
                JsonObject().apply {
                    addProperty("temperature", 0.2)
                    addProperty("responseMimeType", "application/json")
                },
            )
        }
        return gson.toJson(root)
    }

    private fun parseGeminiResponse(
        body: String,
        items: List<Pair<Int, String>>,
    ): BatchTranslateResult {
        if (body.isBlank()) {
            return BatchTranslateResult.TransientError("Respons Gemini kosong")
        }
        return try {
            val root = JsonParser.parseString(body).asJsonObject
            val text = root
                .getAsJsonArray("candidates")
                ?.firstOrNull()?.asJsonObject
                ?.getAsJsonObject("content")
                ?.getAsJsonArray("parts")
                ?.firstOrNull()?.asJsonObject
                ?.get("text")?.asString
                ?: return BatchTranslateResult.TransientError("Teks respons Gemini tidak ditemukan")

            val cleaned = stripMarkdownCodeFence(text)
            val parsedArray = JsonParser.parseString(cleaned)
            if (!parsedArray.isJsonArray) {
                return BatchTranslateResult.TransientError("Respons Gemini bukan array JSON")
            }

            val expectedIds = items.map { it.first }.toSet()
            val mapped = HashMap<Int, String>(expectedIds.size)
            for (el in parsedArray.asJsonArray) {
                if (!el.isJsonObject) continue
                val obj = el.asJsonObject
                val id = runCatching { obj.get("i")?.asInt }.getOrNull() ?: continue
                val translated = runCatching { obj.get("t")?.asString }.getOrNull() ?: continue
                if (id in expectedIds && translated.isNotBlank()) {
                    mapped[id] = translated
                }
            }

            if (mapped.size != expectedIds.size) {
                return BatchTranslateResult.TransientError(
                    "Respons Gemini tidak lengkap (${mapped.size}/${expectedIds.size})",
                )
            }
            BatchTranslateResult.Success(translations = mapped, engine = engineKind)
        } catch (_: Exception) {
            BatchTranslateResult.TransientError("Format JSON Gemini tidak valid")
        }
    }

    private fun stripMarkdownCodeFence(raw: String): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("```")) return trimmed
        val firstNewline = trimmed.indexOf('\n')
        if (firstNewline < 0) return trimmed
        val withoutStart = trimmed.substring(firstNewline + 1)
        val lastFence = withoutStart.lastIndexOf("```")
        return if (lastFence >= 0) withoutStart.substring(0, lastFence).trim() else withoutStart.trim()
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com"
        const val PRIMARY_MODEL = "gemini-2.5-flash-lite"
        const val FALLBACK_MODEL = "gemini-2.5-flash"
        const val DEFAULT_RATE_LIMIT_COOLDOWN_MS = 60_000L

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}
