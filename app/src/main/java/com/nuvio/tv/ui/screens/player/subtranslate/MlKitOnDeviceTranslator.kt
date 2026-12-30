package com.nuvio.tv.ui.screens.player.subtranslate

import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * On-device offline fallback translator powered by Google ML Kit (`* -> id`).
 * Model (~30 MB) is downloaded dynamically on first use and cached by Google Play Services / ML Kit.
 */
internal class MlKitOnDeviceTranslator(
    private val onModelDownloadStarted: () -> Unit = {},
    private val onModelDownloadCompleted: () -> Unit = {},
) : SubtitleBatchTranslator {
    override val engineKind: TranslateEngineKind = TranslateEngineKind.ML_KIT

    private val translators = ConcurrentHashMap<String, Translator>()
    private val readyModels = ConcurrentHashMap.newKeySet<String>()

    fun isModelReady(sourceLanguage: String?): Boolean {
        val mlKitSource = resolveMlKitSourceLanguage(sourceLanguage) ?: return false
        return mlKitSource == TranslateLanguage.INDONESIAN || mlKitSource in readyModels
    }

    fun probeModelDownloadedAsync(scope: CoroutineScope, sourceLanguage: String?) {
        val mlKitSource = resolveMlKitSourceLanguage(sourceLanguage) ?: return
        if (mlKitSource == TranslateLanguage.INDONESIAN || mlKitSource in readyModels) return
        scope.launch(Dispatchers.IO) {
            val bothDownloaded = runCatching {
                val manager = RemoteModelManager.getInstance()
                val srcOk = manager.isModelDownloaded(TranslateRemoteModel.Builder(mlKitSource).build()).awaitResult()
                val idOk = manager.isModelDownloaded(TranslateRemoteModel.Builder(TranslateLanguage.INDONESIAN).build()).awaitResult()
                srcOk && idOk
            }.getOrDefault(false)
            if (bothDownloaded) {
                readyModels.add(mlKitSource)
                SubtitleTranslateSettings.updateMlKitModelState(MlKitModelState.Ready)
            }
        }
    }

    override suspend fun translateBatch(
        sourceLanguage: String?,
        items: List<Pair<Int, String>>,
    ): BatchTranslateResult {
        if (items.isEmpty()) {
            return BatchTranslateResult.Success(emptyMap(), engineKind)
        }
        val mlKitSource = resolveMlKitSourceLanguage(sourceLanguage)
            ?: return BatchTranslateResult.UnsupportedLanguage(
                "Bahasa sumber tidak didukung ML Kit: ${sourceLanguage ?: "unknown"}",
            )
        if (mlKitSource == TranslateLanguage.INDONESIAN) {
            return BatchTranslateResult.Success(items.toMap(), engineKind)
        }

        val translator = translators.getOrPut(mlKitSource) {
            val options = TranslatorOptions.Builder()
                .setSourceLanguage(mlKitSource)
                .setTargetLanguage(TranslateLanguage.INDONESIAN)
                .build()
            Translation.getClient(options)
        }

        if (mlKitSource !in readyModels) {
            val alreadyDownloaded = runCatching {
                val manager = RemoteModelManager.getInstance()
                val srcOk = manager.isModelDownloaded(TranslateRemoteModel.Builder(mlKitSource).build()).awaitResult()
                val idOk = manager.isModelDownloaded(TranslateRemoteModel.Builder(TranslateLanguage.INDONESIAN).build()).awaitResult()
                srcOk && idOk
            }.getOrDefault(false)
            if (!alreadyDownloaded) {
                SubtitleTranslateSettings.updateMlKitModelState(MlKitModelState.Downloading)
                onModelDownloadStarted()
            }
            try {
                if (!alreadyDownloaded) {
                    translator.downloadModelIfNeeded(DownloadConditions.Builder().build()).awaitResult()
                    onModelDownloadCompleted()
                }
                readyModels.add(mlKitSource)
                SubtitleTranslateSettings.updateMlKitModelState(MlKitModelState.Ready)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                val msg = e.message ?: "Gagal mengunduh model bahasa Indonesia"
                SubtitleTranslateSettings.updateMlKitModelState(MlKitModelState.Error(msg))
                return BatchTranslateResult.TransientError(msg)
            }
        }

        return try {
            val out = HashMap<Int, String>(items.size)
            for ((index, rawText) in items) {
                val translatedLines = rawText.split('\n').map { line ->
                    if (line.isBlank()) {
                        line
                    } else {
                        val protected = SubtitleMarkupPreserver.protect(line)
                        if (protected.plainText.isBlank()) {
                            line
                        } else {
                            val rawTranslated = translator.translate(protected.plainText).awaitResult()
                            SubtitleMarkupPreserver.restore(rawTranslated, protected.tokens)
                        }
                    }
                }
                out[index] = translatedLines.joinToString("\n")
            }
            BatchTranslateResult.Success(translations = out, engine = engineKind)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (e: Exception) {
            BatchTranslateResult.TransientError("ML Kit gagal: ${e.javaClass.simpleName}")
        }
    }

    fun close() {
        translators.values.forEach { translator ->
            runCatching { translator.close() }
        }
        translators.clear()
        readyModels.clear()
    }

    private fun resolveMlKitSourceLanguage(rawLang: String?): String? {
        if (rawLang.isNullOrBlank()) return TranslateLanguage.ENGLISH
        val normalized = rawLang.trim().lowercase(Locale.ROOT)
        val base = normalized.substringBefore('-').substringBefore('_')
        return when (base) {
            "en", "eng", "english" -> TranslateLanguage.ENGLISH
            "ja", "jpn", "japanese" -> TranslateLanguage.JAPANESE
            "ko", "kor", "korean" -> TranslateLanguage.KOREAN
            "zh", "chi", "zho", "chinese" -> TranslateLanguage.CHINESE
            "es", "spa", "spanish" -> TranslateLanguage.SPANISH
            "fr", "fra", "fre", "french" -> TranslateLanguage.FRENCH
            "de", "deu", "ger", "german" -> TranslateLanguage.GERMAN
            "it", "ita", "italian" -> TranslateLanguage.ITALIAN
            "pt", "por", "portuguese" -> TranslateLanguage.PORTUGUESE
            "ru", "rus", "russian" -> TranslateLanguage.RUSSIAN
            "ar", "ara", "arabic" -> TranslateLanguage.ARABIC
            "th", "tha", "thai" -> TranslateLanguage.THAI
            "vi", "vie", "vietnamese" -> TranslateLanguage.VIETNAMESE
            "hi", "hin", "hindi" -> TranslateLanguage.HINDI
            "tr", "tur", "turkish" -> TranslateLanguage.TURKISH
            "nl", "nld", "dut", "dutch" -> TranslateLanguage.DUTCH
            "ms", "msa", "may", "malay" -> TranslateLanguage.MALAY
            "id", "ind", "in", "indonesian" -> TranslateLanguage.INDONESIAN
            else -> TranslateLanguage.fromLanguageTag(base)
        }
    }

    private suspend fun <T> Task<T>.awaitResult(): T =
        suspendCancellableCoroutine { cont ->
            addOnSuccessListener { result ->
                if (cont.isActive) cont.resume(result)
            }
            addOnFailureListener { error ->
                if (cont.isActive) cont.resumeWithException(error)
            }
            addOnCanceledListener {
                if (cont.isActive) cont.cancel()
            }
        }
}
