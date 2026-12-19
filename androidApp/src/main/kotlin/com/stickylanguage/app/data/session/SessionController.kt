package com.stickylanguage.app.data.session

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import com.stickylanguage.app.data.settings.AppSettings
import com.stickylanguage.app.data.settings.SettingsRepository
import com.stickylanguage.app.dictionary.WordDictionary
import com.stickylanguage.app.llm.local.LocalEnginePhase
import com.stickylanguage.app.llm.local.LocalLlmBackend
import com.stickylanguage.app.llm.local.MlKitTranslator
import com.stickylanguage.app.ocr.OcrService
import com.stickylanguage.shared.llm.LlmBackend
import com.stickylanguage.shared.llm.LlmException
import com.stickylanguage.shared.llm.LlmProvider
import com.stickylanguage.shared.llm.SentenceChunker
import com.stickylanguage.shared.llm.WordSegmenter
import com.stickylanguage.shared.model.BreakdownResult
import com.stickylanguage.shared.model.GrammarQuery
import com.stickylanguage.shared.model.Token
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
     * The fields that have arrived so far: from the dictionary, or streamed by the on-device model.
     * Kept apart from the tokens so a cancelled lookup never leaves a half-filled word behind.
     */
    val wordPreview: WordPreview? = null,
    /** The dictionary had the meaning, so [wordPreview] stays usable, but the grammar note failed. */
    val wordGrammarError: String? = null,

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
    /** True if everything but the grammar note is complete. */
    val fromDictionary: Boolean = false,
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
    private val dictionary: WordDictionary,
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
    private var preloadJob: Job? = null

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
            if (s.useMlKitTranslation) preloadLocalModel()
        }
    }

    /**
     * ML Kit translates, but word lookups and grammar notes still use the on-device model, so it is
     * loaded ahead of the first word tap. Failures are only logged, e.g. when no model is downloaded;
     * the word lookup itself reports them.
     */
    private fun preloadLocalModel() {
        if (preloadJob?.isActive == true) return
        preloadJob = scope.launch {
            try {
                local.preload()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Preloading the on-device model failed", e)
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
        if (s.useMlKitTranslation) preloadLocalModel()
        val ready = emittedAt.first()
        Log.i(
            TAG,
            "translation engine=${if (s.useMlKitTranslation) "ML Kit" else s.localModelId} " +
                "chars=${source.length} newSentences=${emittedAt.size - 1} prepareMs=${ready - start} " +
                "firstSentenceMs=${(emittedAt.getOrNull(1) ?: ready) - ready} translateMs=${emittedAt.last() - ready}",
        )
        return result
    }

    /**
     * Word tap. Fetches details once; a word that already has them makes no call. The meaning comes from
     * the offline dictionary if it has the word, and then the LLM only writes the grammar note.
     */
    fun requestWord(index: Int) {
        val token = _state.value.translation?.tokens?.getOrNull(index) ?: return
        if (token.hasDetails) return
        cancelWordLookup()
        _state.update { it.copy(lookingUpWord = index) }
        wordJob = scope.launch {
            try {
                if (fetchWordFromDictionary(index)) return@launch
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
        _state.update {
            it.copy(lookingUpWord = null, wordLookupError = null, wordPreview = null, wordGrammarError = null)
        }
    }

    /** Returns false if the dictionary doesn't have the word. A failed grammar note doesn't lose the meaning. */
    private suspend fun fetchWordFromDictionary(index: Int): Boolean {
        val start = _state.value
        val translation = start.translation ?: return false
        val query = translation.tokens.getOrNull(index)?.let { wordQuery(translation, it) } ?: return false
        val s = settings.current()
        val details = dictionary.lookup(query, s.learned, s.explanation) ?: return false
        _state.update {
            it.copy(wordPreview = WordPreview(index, start.translatedSource, details, fromDictionary = true))
        }
        try {
            val grammarQuery = details.toGrammarQuery(query)
            val note = when (s.llmProvider) {
                // On-device generation is slow, so the note is shown as it is written.
                LlmProvider.LOCAL -> local.explainGrammarProgressive(grammarQuery, s.learned, s.explanation)
                    .onEach { partial ->
                        _state.update {
                            it.copy(
                                wordPreview = WordPreview(
                                    index, start.translatedSource, details.copy(grammar = partial), fromDictionary = true,
                                ),
                            )
                        }
                    }
                    .last()
                LlmProvider.CLOUD -> llm.explainGrammar(listOf(grammarQuery), s.learned, s.explanation).single()
            }
            storeWordDetails(start, mapOf(index to details.copy(grammar = note)))
            _state.update { it.copy(lookingUpWord = null, wordPreview = null) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(lookingUpWord = null, wordGrammarError = e.message ?: "Grammar note failed") }
        }
        return true
    }

    private fun wordQuery(translation: TranslationResult, token: Token) =
        WordQuery(token.surface, translation.sentenceOf(token)?.text ?: translation.sourceText)

    private fun WordDetails.toGrammarQuery(word: WordQuery) = GrammarQuery(word, lemma = lemma, analysis = pos)

    /** On-device generation is slow, so the open word card shows each field as soon as it arrives. */
    private suspend fun fetchWordOnDevice(index: Int) {
        val start = _state.value
        val translation = start.translation ?: return
        val token = translation.tokens.getOrNull(index) ?: return
        val query = wordQuery(translation, token)
        val s = settings.current()
        val details = local.lookupWordProgressive(query, s.learned, s.explanation, includeReading = s.showReading)
            .onEach { partial ->
                _state.update { it.copy(wordPreview = WordPreview(index, start.translatedSource, partial)) }
            }
            .last()
        storeWordDetails(start, mapOf(index to details))
    }

    /**
     * Gets details for the tokens at [indices] that have none yet. Words that aren't in the dictionary
     * are looked up with the LLM and stored on their tokens; throws if that fails. Dictionary words are
     * returned by token index without a grammar note and are not stored, so opening one later still
     * writes its note.
     */
    suspend fun fetchMissingWordDetails(indices: Collection<Int>): Map<Int, WordDetails> {
        val start = _state.value
        val translation = start.translation ?: return emptyMap()
        val queries = indices
            .filter { translation.tokens.getOrNull(it)?.hasDetails == false }
            .associateWith { wordQuery(translation, translation.tokens[it]) }
        if (queries.isEmpty()) return emptyMap()
        val s = settings.current()

        val known = mutableMapOf<Int, WordDetails>()
        for ((index, query) in queries) {
            dictionary.lookup(query, s.learned, s.explanation)?.let { known[index] = it }
        }
        val unknown = queries.filterKeys { it !in known }
        if (unknown.isNotEmpty()) {
            val details = llm.lookupWords(unknown.values.toList(), s.learned, s.explanation, includeReading = s.showReading)
            storeWordDetails(start, unknown.keys.zip(details).toMap())
        }
        return known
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

    /** Explicit Grammar Breakdown button. Reuses a complete breakdown for the same source. */
    fun requestBreakdown(force: Boolean = false) {
        val st = _state.value
        val source = st.sourceText.trim()
        if (source.isBlank() || st.breakingDown) return
        val existing = st.breakdown?.takeIf { st.breakdownSource == st.sourceText }
        if (!force && existing != null && SentenceChunker.breakdownCovers(existing, source)) return
        val resumeFrom = existing?.takeIf { !force && !SentenceChunker.breakdownCovers(it, source) }
        breakdownJob?.cancel()
        _state.update {
            it.copy(
                breakingDown = true,
                breakdownError = null,
                breakdown = if (force) null else it.breakdown,
                breakdownSource = if (force) null else it.breakdownSource,
            )
        }
        breakdownJob = scope.launch {
            val s = settings.current()
            try {
                val result = when (s.llmProvider) {
                    LlmProvider.LOCAL -> breakdownOnDevice(source, s, resumeFrom)
                    LlmProvider.CLOUD -> llm.breakdown(source, s.learned, s.explanation, includeReading = s.showReading)
                }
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

    /** On-device breakdown is slow, so each finished sentence is stored as soon as it arrives. */
    private suspend fun breakdownOnDevice(
        source: String,
        s: AppSettings,
        resumeFrom: BreakdownResult?,
    ): BreakdownResult {
        val start = _state.value
        val translation = start.translation?.takeIf {
            !start.translationIsStale && start.translatedSource == start.sourceText && it.isComplete
        }
        return local.breakdownProgressive(
            source, s.learned, s.explanation, includeReading = s.showReading,
            resumeFrom = resumeFrom, translation = translation,
        ).onEach { partial ->
            _state.update { it.copy(breakdown = partial, breakdownSource = it.sourceText) }
        }.last()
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
