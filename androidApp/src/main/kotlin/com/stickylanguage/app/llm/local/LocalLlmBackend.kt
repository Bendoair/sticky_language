package com.stickylanguage.app.llm.local

import com.stickylanguage.app.data.settings.SettingsRepository
import com.stickylanguage.shared.llm.GrammarNotes
import com.stickylanguage.shared.llm.LlmBackend
import com.stickylanguage.shared.llm.LlmException
import com.stickylanguage.shared.llm.LlmJson
import com.stickylanguage.shared.llm.LlmPrompts
import com.stickylanguage.shared.llm.LlmSchemas
import com.stickylanguage.shared.llm.SentenceChunker
import com.stickylanguage.shared.llm.WordDetailsBatch
import com.stickylanguage.shared.llm.alignWordDetails
import com.stickylanguage.shared.llm.parsePartialGrammarNote
import com.stickylanguage.shared.llm.parsePartialWordDetails
import com.stickylanguage.shared.model.BreakdownResult
import com.stickylanguage.shared.model.GrammarQuery
import com.stickylanguage.shared.model.Language
import com.stickylanguage.shared.model.LocalSentenceBreakdown
import com.stickylanguage.shared.model.SentenceTranslation
import com.stickylanguage.shared.model.TranslationResult
import com.stickylanguage.shared.model.WordDetails
import com.stickylanguage.shared.model.WordQuery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonObject
import javax.inject.Inject
import javax.inject.Singleton

enum class LocalEnginePhase {
    Idle,
    LoadingModel,
    Generating,
}

@Singleton
class LocalLlmBackend @Inject constructor(
    private val settings: SettingsRepository,
    private val store: ModelStore,
    private val engine: LlamaCppEngine,
) : LlmBackend {

    private val _phase = MutableStateFlow(LocalEnginePhase.Idle)
    val phase: StateFlow<LocalEnginePhase> = _phase.asStateFlow()

    /** Whole requests in progress. The engine's own lock is free between the sentences of one request. */
    private val activeRequests = MutableStateFlow(0)

    /** Held while a request starts, so [unloadWhenIdle] can't unload the model it is about to use. */
    private val startLock = Mutex()

    override suspend fun translate(source: String, learned: Language, explain: Language): TranslationResult =
        translateProgressive(source, learned, explain, resumeFrom = null).last()

    /**
     * Emits the translation as it arrives: first with every sentence pending, then each time one finishes.
     * On failure the flow throws after the finished sentences have been emitted. Sentences already
     * translated in [resumeFrom] are not generated again, if it was made for the same [source].
     */
    fun translateProgressive(
        source: String,
        learned: Language,
        explain: Language,
        resumeFrom: TranslationResult?,
    ): Flow<TranslationResult> = modelFlow {
        // The engine runs one generation at a time; less context means less prompt to read on the CPU.
        val sentences = SentenceChunker.translateEachSentenceProgressive(
            source, learned, explain, contextSentences = 1, concurrency = 1, resumeFrom = resumeFrom,
        ) { sentence, previous ->
            complete(
                system = LlmPrompts.translateSentenceSystem(learned, explain),
                user = LlmPrompts.translateSentenceUser(sentence, previous, learned, explain),
                schema = LlmSchemas.sentenceTranslation,
                serializer = SentenceTranslation.serializer(),
            ).translation
        }
        emitAll(sentences)
    }

    override suspend fun breakdown(
        source: String,
        learned: Language,
        explain: Language,
        includeReading: Boolean,
    ): BreakdownResult = breakdownProgressive(
        source, learned, explain, includeReading, resumeFrom = null, translation = null,
    ).last()

    /**
     * Emits a growing breakdown after each finished sentence. On failure the flow throws after the
     * finished sentences have been emitted. Sentences already analysed in [resumeFrom] are not
     * generated again, if they are a prefix of the current grammar split.
     */
    fun breakdownProgressive(
        source: String,
        learned: Language,
        explain: Language,
        includeReading: Boolean,
        resumeFrom: BreakdownResult?,
        translation: TranslationResult?,
    ): Flow<BreakdownResult> = modelFlow {
        emitAll(
            SentenceChunker.breakdownEachSentenceProgressive(
                source, learned, explain, resumeFrom, translation,
            ) { sentence, previous, next, reusedTranslation ->
                val includeTranslation = reusedTranslation.isNullOrBlank()
                complete(
                    system = LlmPrompts.localBreakdownSystem(learned, explain, includeTranslation),
                    user = LlmPrompts.localBreakdownUser(sentence, previous, next, learned, explain),
                    schema = LlmSchemas.localSentenceBreakdown(includeTranslation),
                    serializer = LocalSentenceBreakdown.serializer(),
                    appendSchema = false,
                ).toSentenceBreakdown(sentence, reusedTranslation)
            },
        )
    }

    /** One word per call: small models can't reliably emit a large structured batch. */
    override suspend fun lookupWords(
        queries: List<WordQuery>,
        learned: Language,
        explain: Language,
        includeReading: Boolean,
    ): List<WordDetails> = withModel {
        queries.map { query ->
            val single = listOf(query)
            val response = complete(
                system = LlmPrompts.wordLookupSystem(learned, explain, includeExample = false, includeReading = includeReading),
                user = LlmPrompts.wordLookupUser(single, learned, explain),
                schema = lookupSchema(includeReading),
                serializer = WordDetailsBatch.serializer(),
            )
            alignWordDetails(single, response.words).single()
        }
    }

    /** One word per call, like [lookupWords]. */
    override suspend fun explainGrammar(
        queries: List<GrammarQuery>,
        learned: Language,
        explain: Language,
    ): List<String> = withModel {
        queries.map { query ->
            complete(
                system = LlmPrompts.grammarNoteSystem(learned, explain),
                user = LlmPrompts.grammarNoteUser(listOf(query)),
                schema = LlmSchemas.grammarNotes,
                serializer = GrammarNotes.serializer(),
            ).forQueries(1).single()
        }
    }

    /**
     * Looks up one word and emits its details as the fields finish generating. Every emission but the
     * last is partial; the last one is the checked, complete result. Throws if no usable details arrive.
     */
    fun lookupWordProgressive(
        query: WordQuery,
        learned: Language,
        explain: Language,
        includeReading: Boolean,
    ): Flow<WordDetails> = modelFlow {
        val single = listOf(query)
        streamComplete(
            system = LlmPrompts.wordLookupSystem(learned, explain, includeExample = false, includeReading = includeReading),
            user = LlmPrompts.wordLookupUser(single, learned, explain),
            schema = lookupSchema(includeReading),
            serializer = WordDetailsBatch.serializer(),
            partial = ::parsePartialWordDetails,
            toResult = { alignWordDetails(single, it.words).single() },
        )
    }

    /**
     * Writes the grammar note of one word and emits it as it is written, unfinished end included.
     * The last emission is the complete, trimmed note.
     */
    fun explainGrammarProgressive(
        query: GrammarQuery,
        learned: Language,
        explain: Language,
    ): Flow<String> = modelFlow {
        streamComplete(
            system = LlmPrompts.grammarNoteSystem(learned, explain),
            user = LlmPrompts.grammarNoteUser(listOf(query)),
            schema = LlmSchemas.grammarNotes,
            serializer = GrammarNotes.serializer(),
            partial = ::parsePartialGrammarNote,
            toResult = { it.forQueries(1).single() },
        )
    }

    /**
     * Streams one generation: emits [partial] of the output so far each time it changes, then [toResult]
     * of the decoded response. Same retry rule as [complete]: only output that isn't valid JSON is
     * generated again.
     */
    private suspend fun <T, R> FlowCollector<R>.streamComplete(
        system: String,
        user: String,
        schema: JsonObject,
        serializer: KSerializer<T>,
        partial: (String) -> R?,
        toResult: (T) -> R,
    ) {
        val systemWithSchema = system + LlmPrompts.schemaFallbackSuffix(LlmSchemas.describe(schema))
        var retries = 1
        _phase.value = LocalEnginePhase.Generating
        try {
            while (true) {
                var text = ""
                var lastPartial: R? = null
                try {
                    engine.completeStreaming(system = systemWithSchema, user = user, jsonSchema = schema.toString())
                        .collect { soFar ->
                            text = soFar
                            val current = partial(soFar)
                            if (current != null && current != lastPartial) {
                                lastPartial = current
                                emit(current)
                            }
                        }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    throw LlmException.LocalNotReady("On-device generation failed: ${e.message}")
                }
                val response = try {
                    LlmJson.decode(serializer, text)
                } catch (e: Exception) {
                    if (retries-- <= 0) throw LlmException.InvalidResponse("invalid JSON (${e.message?.take(120)})", e)
                    continue
                }
                emit(toResult(response))
                return
            }
        } finally {
            _phase.value = LocalEnginePhase.Idle
        }
    }

    /** Loads the selected model ahead of the first request. Throws like a request would if it can't be loaded. */
    suspend fun preload() {
        withModel { }
        // Nothing is generated next, so clear the phase here, unless a request has already moved it on.
        _phase.compareAndSet(LocalEnginePhase.LoadingModel, LocalEnginePhase.Idle)
    }

    /** Loads the model if needed and keeps [unloadWhenIdle] from unloading it until [block] ends. */
    private suspend fun <T> withModel(block: suspend () -> T): T {
        startLock.withLock {
            ensureReady()
            activeRequests.update { it + 1 }
        }
        try {
            return block()
        } finally {
            activeRequests.update { it - 1 }
        }
    }

    private fun <T> modelFlow(block: suspend FlowCollector<T>.() -> Unit): Flow<T> = flow {
        withModel { block() }
    }

    private suspend fun ensureReady() {
        val s = settings.current()
        val spec = ModelCatalog.byId(s.localModelId)
            ?: throw LlmException.LocalNotReady("Unknown on-device model. Pick one in Settings.")
        val unsupported = listOf(s.learned, s.explanation).distinct().filterNot(spec::supports)
        if (unsupported.isNotEmpty()) {
            throw LlmException.LocalNotReady(
                "The ${spec.label} model doesn't support ${unsupported.joinToString(" or ") { it.englishName }}. " +
                    "Pick another language or model in Settings.",
            )
        }
        if (!store.isReady(spec)) {
            throw LlmException.LocalNotReady("Download the ${spec.label} model in Settings before using on-device mode.")
        }
        if (engine.loadedModelId != spec.id) {
            _phase.value = LocalEnginePhase.LoadingModel
            try {
                engine.ensureLoaded(spec.id, store.fileFor(spec))
            } catch (e: CancellationException) {
                _phase.value = LocalEnginePhase.Idle
                throw e
            } catch (e: Exception) {
                _phase.value = LocalEnginePhase.Idle
                throw LlmException.LocalNotReady("Failed to load the ${spec.label} model: ${e.message}")
            }
        }
    }

    private suspend fun <T> complete(
        system: String,
        user: String,
        schema: JsonObject,
        serializer: KSerializer<T>,
        appendSchema: Boolean = true,
    ): T {
        val systemWithSchema = if (appendSchema) {
            system + LlmPrompts.schemaFallbackSuffix(LlmSchemas.describe(schema))
        } else {
            system
        }
        var retries = 1
        var lastError: LlmException? = null
        _phase.value = LocalEnginePhase.Generating
        try {
            while (true) {
                val text = try {
                    engine.complete(
                        system = systemWithSchema,
                        user = user,
                        jsonSchema = schema.toString(),
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    throw LlmException.LocalNotReady("On-device generation failed: ${e.message}")
                }
                try {
                    return LlmJson.decode(serializer, text)
                } catch (e: Exception) {
                    lastError = LlmException.InvalidResponse("invalid JSON (${e.message?.take(120)})", e)
                    if (retries-- <= 0) throw lastError
                }
            }
        } finally {
            _phase.value = LocalEnginePhase.Idle
        }
    }

    /**
     * Waits until no request is running, then unloads the model if [stillNeeded] returns true.
     * It is checked after the wait, as the reason to unload may have passed by then.
     */
    suspend fun unloadWhenIdle(stillNeeded: () -> Boolean) {
        while (true) {
            activeRequests.first { it == 0 }
            startLock.withLock {
                // A request may have started since the wait ended.
                if (activeRequests.value == 0) {
                    if (stillNeeded()) engine.unload()
                    return
                }
            }
        }
    }

    /** Unloads now, even if a request is between two generations. */
    suspend fun unload() {
        engine.unload()
        _phase.value = LocalEnginePhase.Idle
    }

    /** No example on-device: it is the longest field to generate. */
    private fun lookupSchema(includeReading: Boolean): JsonObject =
        LlmSchemas.wordDetails(includeExample = false, includeReading = includeReading)
}
