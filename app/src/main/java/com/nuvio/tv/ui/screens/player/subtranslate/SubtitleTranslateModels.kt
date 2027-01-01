package com.nuvio.tv.ui.screens.player.subtranslate

import androidx.compose.runtime.Immutable
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class TranslateEngineKind {
    GEMINI,
    ML_KIT,
}

internal sealed interface MlKitModelState {
    data object NotDownloaded : MlKitModelState
    data object Downloading : MlKitModelState
    data object Ready : MlKitModelState
    data class Error(val message: String) : MlKitModelState
}

internal data class SubtitleTranslateCue(
    val index: Int,
    val startMs: Long,
    val text: String,
)

internal sealed interface BatchTranslateResult {
    data class Success(
        val translations: Map<Int, String>,
        val engine: TranslateEngineKind,
    ) : BatchTranslateResult

    data class RateLimited(
        val retryAfterMs: Long = 60_000L,
        val detail: String,
    ) : BatchTranslateResult

    data class InvalidApiKey(val detail: String) : BatchTranslateResult
    data class TransientError(val detail: String) : BatchTranslateResult
    data class UnsupportedLanguage(val detail: String) : BatchTranslateResult
}

internal interface SubtitleBatchTranslator {
    val engineKind: TranslateEngineKind
    suspend fun translateBatch(
        sourceLanguage: String?,
        items: List<Pair<Int, String>>,
    ): BatchTranslateResult
}

internal sealed interface SubtitleTranslateState {
    data object Idle : SubtitleTranslateState
    data object DownloadingModel : SubtitleTranslateState
    data class Translating(
        val engine: TranslateEngineKind,
        val progressPct: Int,
    ) : SubtitleTranslateState

    data class Active(
        val engine: TranslateEngineKind,
        val translatedCount: Int,
        val totalCount: Int,
    ) : SubtitleTranslateState

    data class ActiveLive(
        val engine: TranslateEngineKind,
        val translatedLines: Int,
    ) : SubtitleTranslateState

    data class FallbackToMlKit(val reason: String) : SubtitleTranslateState
    data class Unavailable(val reason: String) : SubtitleTranslateState
}

/** Immutable UI status snapshot for the active subtitle translation session. Never stores keys. */
@Immutable
internal data class SubtitleTranslateUiSnapshot(
    val subtitleKey: String,
    val enabled: Boolean,
    val state: SubtitleTranslateState,
)

internal object SubtitleTranslateStatus {
    private val _uiSnapshot = MutableStateFlow<SubtitleTranslateUiSnapshot?>(null)
    val uiSnapshot: StateFlow<SubtitleTranslateUiSnapshot?> = _uiSnapshot.asStateFlow()

    fun publish(snapshot: SubtitleTranslateUiSnapshot?) {
        _uiSnapshot.value = snapshot
    }

    fun clear() {
        _uiSnapshot.value = null
    }

    fun clearIfDifferent(subtitleKey: String) {
        val current = _uiSnapshot.value
        if (current != null && current.subtitleKey != subtitleKey) {
            _uiSnapshot.value = null
        }
    }
}

internal object SubtitleTranslatePolicy {
    private val indonesianExact = setOf("id", "ind", "in", "indonesian", "bahasa indonesia", "indonesia")

    fun normalizeSourceText(text: String): String =
        text.replace("\r\n", "\n")
            .replace('\r', '\n')
            .trim()

    fun isIndonesianLanguage(lang: String?): Boolean {
        val normalized = lang?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (normalized.isEmpty()) return false
        if (normalized in indonesianExact) return true
        val base = normalized.substringBefore('-').substringBefore('_')
        return base == "id" || base == "ind" || base == "in"
    }

    fun isImageSubtitleCodec(codec: String?): Boolean {
        val lower = codec?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return lower.contains("pgs") ||
            lower.contains("vobsub") ||
            lower.contains("dvb") ||
            lower.contains("hdmv")
    }

    fun shouldAutoTranslate(
        autoTranslateSettingOn: Boolean,
        resolvedUserPreferredLang: String?,
        activeTrackLang: String?,
        isImageSubtitle: Boolean,
    ): Boolean {
        if (!autoTranslateSettingOn) return false
        if (isImageSubtitle) return false
        if (activeTrackLang.isNullOrBlank()) return false
        if (isIndonesianLanguage(activeTrackLang)) return false
        return isIndonesianLanguage(resolvedUserPreferredLang)
    }
}

/**
 * Replaces ASS override tags (`{\...}`) and HTML tags (`<i>...</i>`) with numbered placeholders
 * before machine translation, then restores them cleanly afterward.
 */
internal object SubtitleMarkupPreserver {
    private val markupRegex = Regex("""\{\\[^}]*\}|</?[a-zA-Z][^>]*>""")
    private val placeholderRegex = Regex("""\[\s*\[\s*T\s*(\d+)\s*]\s*]""", RegexOption.IGNORE_CASE)

    data class ProtectedText(
        val plainText: String,
        val tokens: List<String>,
    )

    fun protect(raw: String): ProtectedText {
        val tokens = ArrayList<String>()
        val replaced = markupRegex.replace(raw) { match ->
            val idx = tokens.size
            tokens += match.value
            "[[T$idx]]"
        }
        return ProtectedText(plainText = replaced, tokens = tokens)
    }

    fun restore(translated: String, tokens: List<String>): String {
        if (tokens.isEmpty()) return translated
        return placeholderRegex.replace(translated) { match ->
            val idx = match.groupValues[1].toIntOrNull()
            if (idx != null && idx in tokens.indices) tokens[idx] else match.value
        }
    }
}
