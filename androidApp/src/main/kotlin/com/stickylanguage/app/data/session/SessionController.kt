package com.stickylanguage.app.data.session

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import com.stickylanguage.app.data.settings.AppSettings
import com.stickylanguage.app.data.settings.SettingsRepository
import com.stickylanguage.app.llm.local.LocalEnginePhase
import com.stickylanguage.app.llm.local.LocalLlmBackend
import com.stickylanguage.app.llm.local.MlKitTranslator
import com.stickylanguage.app.ocr.OcrService
import com.stickylanguage.shared.llm.LlmBackend
import com.stickylanguage.shared.llm.LlmException
import com.stickylanguage.shared.llm.LlmProvider
import com.stickylanguage.shared.llm.WordSegmenter
import com.stickylanguage.shared.model.BreakdownResult
import com.stickylanguage.shared.model.TranslationResult
import com.stickylanguage.shared.model.WordDetails
import com.stickylanguage.shared.model.WordQuery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * State of the current reading session, shared by Scan / Reader / Grammar screens.
 */
data class SessionState(
    val sourceText: String = "",
    val ocrInProgress: Boolean = false,
    val ocrError: String? = null,

    val translation: TranslationResult? = null,
    /** Source text the [translation] was produced for; used to detect stale results after edits. */
    val translatedSource: String? = null,
    val translating: Boolean = false,
    val translateError: String? = null,
    val localPhase: LocalEnginePhase = LocalEnginePhase.Idle,
    /** ML Kit is fetching a language model, which happens once per language. */
    val mlKitDownloading: Boolean = false,

    /** Index in `translation.tokens` of the word whose details are loading. */
    val lookingUpWord: Int? = null,
    val wordLookupError: String? = null,
    /**
     * On-device only: the fields of [lookingUpWord] that have arrived so far. Kept apart from the
     * tokens so a cancelled lookup never leaves a half-filled word behind.
     */
    val wordPreview: WordPreview? = null,

    val breakdown: BreakdownResult? = null,
    val breakdownSource: String? = null,
    val breakingDown: Boolean = false,
    val breakdownError: String? = null,
) {
    val translationIsStale: Boolean get() = translation != null && translatedSource != sourceText
    val breakdownIsStale: Boolean get() = breakdown != null && breakdownSource != sourceText
    val canTranslate: Boolean get() = sourceText.isNotBlank() && !translating && !ocrInProgress
}

/** Partial details for the token at [tokenIndex] of the translation made for [translatedSource]. */
data class WordPreview(
    val tokenIndex: Int,
    val translatedSource: String?,
    val details: WordDetails,
)

/**
 * Owns the session and the explicit LLM triggers. Nothing here runs on text edits;
 * every network / local inference call corresponds to a user action.
 */
@Singleton
class SessionController @Inject constructor(
    private val ocr: OcrService,
    private val llm: LlmBackend,
    private val local: LocalLlmBackend,
    private val mlKit: MlKitTranslator,
    private val settings: SettingsRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(SessionState())
    val state: StateFlow<SessionState> = _state

    private var ocrJob: Job? = null
    private var translateJob: Job? = null
    private var breakdownJob: Job? = null
    private var wordJob: Job? = null
    private var phaseJob: Job? = null
    private var prepareJob: Job? = null

    init {
        phaseJob = scope.launch {
            local.phase.collect { phase ->
                _state.update { it.copy(localPhase = phase) }
            }
        }
        scope.launch {
            mlKit.downloading.collect { downloading ->
                _state.update { it.copy(mlKitDownloading = downloading) }
            }
        }
    }

    /**
     * Scan screen opened: gets the on-device translator ready while the user takes the photo. Does
     * nothing for the cloud. Failures are only logged; the translation itself reports them.
     */
    fun prepareTranslation() {
        if (prepareJob?.isActive == true) return
        prepareJob = scope.launch {
            val s = settings.current()
            if (s.llmProvider != LlmProvider.LOCAL) return@launch
            try {
                if (s.useMlKitTranslation) mlKit.prepare(s.learned, s.explanation) else local.preload()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Preparing on-device translation failed", e)
            }
        }
    }

    /** "Type" entry point: empty editable source, no network. */
    fun startEmpty() {
        cancelAll()
        _state.value = SessionState(localPhase = local.phase.value, mlKitDownloading = mlKit.downloading.value)
    }

    /**
     * Scan / Upload entry point: run on-device OCR, then one translate call.
     * The shutter / picker confirmation is the user action that authorises the call.
     */
    fun startFromImage(uri: Uri) {
        cancelAll()
        _state.value = SessionState(
            ocrInProgress = true,
            localPhase = local.phase.value,
            mlKitDownloading = mlKit.downloading.value,
        )
        ocrJob = scope.launch {
            val learned = settings.current().learned
            val result = runCatching { ocr.recognize(uri, learned.script) }
            result.onSuccess { text ->
                _state.update { it.copy(sourceText = text, ocrInProgress = false) }
                if (text.isNotBlank()) translate() else {
                    _state.update { it.copy(ocrError = "No text found in the image. You can type it instead.") }
                }
            }.onFailure { e ->
                if (e is CancellationException) throw e
                _state.update { it.copy(ocrInProgress = false, ocrError = e.message ?: "OCR failed") }
            }
        }
    }

    /** Called on every keystroke; only updates text (and stale flags). No network. */
    fun updateSource(text: String) {
        _state.update { it.copy(sourceText = text, ocrError = null) }
    }

    /** Explicit Translate button (or OCR completion). Translates every sentence again. */
    fun translate() = startTranslation(resumeFrom = null)

    /**
     * Retry after a failed translation. A partial on-device translation keeps the sentences that
     * already arrived and only generates the rest; otherwise this is a full translation.
     */
    fun retryTranslation() {
        val st = _state.value
        val partial = st.translation?.takeIf { !it.isComplete && it.sourceText == st.sourceText.trim() }
        startTranslation(resumeFrom = partial)
    }

    private fun startTranslation(resumeFrom: TranslationResult?) {
        val source = _state.value.sourceText.trim()
        if (source.isBlank() || _state.value.translating) return
        translateJob?.cancel()
        cancelWordLookup()
        _state.update { it.copy(translating = true, translateError = null) }
        translateJob = scope.launch {
            val s = settings.current()
            try {
                val translated = when (s.llmProvider) {
                    LlmProvider.LOCAL -> translateOnDevice(source, s, resumeFrom)
                    LlmProvider.CLOUD -> llm.translate(source, s.learned, s.explanation)
                }
                val result = translated.copy(
                    tokens = WordSegmenter.tokenize(source, s.learned, translated.sentences.map { it.text }),
                )
                _state.update {
                    it.copy(
                        translation = result,
                        translatedSource = it.sourceText,
                        translating = false,
                        // A new translation invalidates any older breakdown for different text.
                        breakdown = if (it.breakdownSource == it.sourceText) it.breakdown else null,
                        breakdownSource = if (it.breakdownSource == it.sourceText) it.breakdownSource else null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: LlmException) {
                _state.update { it.copy(translating = false, translateError = e.message) }
            } catch (e: Exception) {
                _state.update { it.copy(translating = false, translateError = e.message ?: "Translation failed") }
            }
        }
    }

    /**
     * On-device generation is slow, so each sentence is shown as soon as it arrives. Only partial
     * snapshots are stored here; the complete one is stored by the caller together with its tokens,
     * so words become tappable only once the whole translation has arrived.
     */
    private suspend fun translateOnDevice(
        source: String,
        s: AppSettings,
        resumeFrom: TranslationResult?,
    ): TranslationResult {
        if (resumeFrom == null) {
            // A full run replaces the old translation, so no old words stay tappable while it loads.
            _state.update { it.copy(translation = null, translatedSource = null) }
        }
        val translations = if (s.useMlKitTranslation) {
            mlKit.translateProgressive(source, s.learned, s.explanation, resumeFrom)
        } else {
            local.translateProgressive(source, s.learned, s.explanation, resumeFrom)
        }
        val start = SystemClock.elapsedRealtime()
        // The first emission comes once the engine is ready, the second with the first new sentence.
        val emittedAt = mutableListOf<Long>()
        val result = translations
            .onEach { partial ->
                emittedAt += SystemClock.elapsedRealtime()
                if (!partial.isComplete) {
                    _state.update { it.copy(translation = partial, translatedSource = it.sourceText) }
                }
            }
            .last()
        val ready = emittedAt.first()
        Log.i(
            TAG,
            "translation engine=${if (s.useMlKitTranslation) "ML Kit" else s.localModelId} " +
                "chars=${source.length} newSentences=${emittedAt.size - 1} prepareMs=${ready - start} " +
                "firstSentenceMs=${(emittedAt.getOrNull(1) ?: ready) - ready} translateMs=${emittedAt.last() - ready}",
        )
        return result
    }

    /** Word tap. Fetches details once; a word that already has them makes no call. */
    fun requestWord(index: Int) {
        val token = _state.value.translation?.tokens?.getOrNull(index) ?: return
        if (token.hasDetails) return
        cancelWordLookup()
        _state.update { it.copy(lookingUpWord = index) }
        wordJob = scope.launch {
            try {
                when (settings.current().llmProvider) {
                    LlmProvider.LOCAL -> fetchWordOnDevice(index)
                    LlmProvider.CLOUD -> fetchMissingWordDetails(listOf(index))
                }
                _state.update { it.copy(lookingUpWord = null, wordPreview = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(lookingUpWord = null, wordPreview = null, wordLookupError = e.message ?: "Word lookup failed")
                }
            }
        }
    }

    fun cancelWordLookup() {
        wordJob?.cancel()
        wordJob = null
        _state.update { it.copy(lookingUpWord = null, wordLookupError = null, wordPreview = null) }
    }

    /** On-device generation is slow, so the open word card shows each field as soon as it arrives. */
    private suspend fun fetchWordOnDevice(index: Int) {
        val start = _state.value
        val translation = start.translation ?: return
        val token = translation.tokens.getOrNull(index) ?: return
        val query = WordQuery(token.surface, translation.sentenceOf(token)?.text ?: translation.sourceText)
        val s = settings.current()
        val details = local.lookupWordProgressive(query, s.learned, s.explanation, includeReading = s.showReading)
            .onEach { partial ->
                _state.update { it.copy(wordPreview = WordPreview(index, start.translatedSource, partial)) }
            }
            .last()
        storeWordDetails(start, mapOf(index to details))
    }

    /** Stores details on the tokens at [indices], skipping those already loaded. Throws on failure. */
    suspend fun fetchMissingWordDetails(indices: Collection<Int>) {
        val start = _state.value
        val translation = start.translation ?: return
        val missing = indices.filter { translation.tokens.getOrNull(it)?.hasDetails == false }
        if (missing.isEmpty()) return
        val queries = missing.map { i ->
            val token = translation.tokens[i]
            WordQuery(token.surface, translation.sentenceOf(token)?.text ?: translation.sourceText)
        }
        val s = settings.current()
        val details = missing.zip(llm.lookupWords(queries, s.learned, s.explanation, includeReading = s.showReading)).toMap()
        storeWordDetails(start, details)
    }

    /** Puts [details] (by token index) on the tokens, if the translation is still the one [start] had. */
    private fun storeWordDetails(start: SessionState, details: Map<Int, WordDetails>) {
        _state.update { current ->
            // Indices only apply to the translation they were requested for.
            val latest = current.translation
            if (latest == null || current.translatedSource != start.translatedSource) return@update current
            current.copy(
                translation = latest.copy(
                    tokens = latest.tokens.mapIndexed { i, token -> details[i]?.let(token::withDetails) ?: token },
                ),
            )
        }
    }

    /** Explicit Grammar Breakdown button. Reuses a fresh breakdown for the same source. */
    fun requestBreakdown(force: Boolean = false) {
        val st = _state.value
        val source = st.sourceText.trim()
        if (source.isBlank() || st.breakingDown) return
        if (!force && st.breakdown != null && st.breakdownSource == st.sourceText) return
        breakdownJob?.cancel()
        _state.update { it.copy(breakingDown = true, breakdownError = null) }
        breakdownJob = scope.launch {
            val s = settings.current()
            try {
                val result = llm.breakdown(source, s.learned, s.explanation, includeReading = s.showReading)
                _state.update { it.copy(breakdown = result, breakdownSource = it.sourceText, breakingDown = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: LlmException) {
                _state.update { it.copy(breakingDown = false, breakdownError = e.message) }
            } catch (e: Exception) {
                _state.update { it.copy(breakingDown = false, breakdownError = e.message ?: "Breakdown failed") }
            }
        }
    }

    fun clearErrors() {
        _state.update { it.copy(ocrError = null, translateError = null, breakdownError = null) }
    }

    private fun cancelAll() {
        ocrJob?.cancel(); translateJob?.cancel(); breakdownJob?.cancel(); wordJob?.cancel()
    }

    private companion object {
        const val TAG = "SessionController"
    }
}
