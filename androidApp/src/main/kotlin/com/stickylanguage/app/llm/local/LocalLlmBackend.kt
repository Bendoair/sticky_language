package com.stickylanguage.app.llm.local

import com.stickylanguage.app.data.settings.SettingsRepository
import com.stickylanguage.shared.llm.LlmBackend
import com.stickylanguage.shared.llm.LlmException
import com.stickylanguage.shared.llm.LlmJson
import com.stickylanguage.shared.llm.LlmPrompts
import com.stickylanguage.shared.llm.LlmSchemas
import com.stickylanguage.shared.llm.SentenceChunker
import com.stickylanguage.shared.llm.WordDetailsBatch
import com.stickylanguage.shared.llm.alignWordDetails
import com.stickylanguage.shared.llm.parsePartialWordDetails
import com.stickylanguage.shared.model.BreakdownResult
import com.stickylanguage.shared.model.Language
import com.stickylanguage.shared.model.SentenceTranslation
import com.stickylanguage.shared.model.TranslationResult
import com.stickylanguage.shared.model.WordDetails
import com.stickylanguage.shared.model.WordQuery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.last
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
    ): Flow<TranslationResult> = flow {
        ensureReady()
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
    ): BreakdownResult {
        ensureReady()
        val chunks = if (SentenceChunker.shouldChunk(source)) SentenceChunker.split(source) else listOf(source.trim())
        val parts = chunks.map { chunk ->
            complete(
                system = LlmPrompts.breakdownSystem(learned, explain),
                user = LlmPrompts.breakdownUser(chunk, learned, explain),
                schema = LlmSchemas.breakdown(includeReading),
                serializer = BreakdownResult.serializer(),
            )
        }
        return if (parts.size == 1) parts.first() else SentenceChunker.mergeBreakdowns(learned, explain, parts)
    }

    /** One word per call: small models can't reliably emit a large structured batch. */
    override suspend fun lookupWords(
        queries: List<WordQuery>,
        learned: Language,
        explain: Language,
        includeReading: Boolean,
    ): List<WordDetails> {
        ensureReady()
        return queries.map { query ->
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

    /**
     * Looks up one word and emits its details as the fields finish generating. Every emission but the
     * last is partial; the last one is the checked, complete result. Throws if no usable details arrive.
     */
    fun lookupWordProgressive(
        query: WordQuery,
        learned: Language,
        explain: Language,
        includeReading: Boolean,
    ): Flow<WordDetails> = flow {
        ensureReady()
        val single = listOf(query)
        val schema = lookupSchema(includeReading)
        val system = LlmPrompts.wordLookupSystem(learned, explain, includeExample = false, includeReading = includeReading) +
            LlmPrompts.schemaFallbackSuffix(LlmSchemas.describe(schema))
        val user = LlmPrompts.wordLookupUser(single, learned, explain)
        var retries = 1
        _phase.value = LocalEnginePhase.Generating
        try {
            while (true) {
                var text = ""
                var lastPartial: WordDetails? = null
                try {
                    engine.completeStreaming(system = system, user = user, jsonSchema = schema.toString())
                        .collect { soFar ->
                            text = soFar
                            val partial = parsePartialWordDetails(soFar)
                            if (partial != null && partial != lastPartial) {
                                lastPartial = partial
                                emit(partial)
                            }
                        }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    throw LlmException.LocalNotReady("On-device generation failed: ${e.message}")
                }
                // Same retry rule as complete(): only output that isn't valid JSON is generated again.
                val response = try {
                    LlmJson.decode(WordDetailsBatch.serializer(), text)
                } catch (e: Exception) {
                    if (retries-- <= 0) throw LlmException.InvalidResponse("invalid JSON (${e.message?.take(120)})", e)
                    continue
                }
                emit(alignWordDetails(single, response.words).single())
                return@flow
            }
        } finally {
            _phase.value = LocalEnginePhase.Idle
        }
    }

    private suspend fun ensureReady() {
        val s = settings.current()
        val spec = ModelCatalog.byId(s.localModelId)
            ?: throw LlmException.LocalNotReady("Unknown on-device model. Pick one in Settings.")
        val unsupported = listOf(s.learned, s.explanation).distinct().filterNot(spec::supports)
        if (unsupported.isNotEmpty()) {
            throw LlmException.LocalNotReady(
                "${spec.displayName} doesn't support ${unsupported.joinToString(" or ") { it.englishName }}. " +
                    "Pick another language or model in Settings.",
            )
        }
        if (!store.isReady(spec)) {
            throw LlmException.LocalNotReady("Download ${spec.displayName} in Settings before using on-device mode.")
        }
        if (engine.loadedModelId != spec.id) {
            _phase.value = LocalEnginePhase.LoadingModel
            try {
                engine.ensureLoaded(spec.id, store.fileFor(spec))
            } catch (e: Exception) {
                _phase.value = LocalEnginePhase.Idle
                throw LlmException.LocalNotReady("Failed to load ${spec.displayName}: ${e.message}")
            }
        }
    }

    private suspend fun <T> complete(
        system: String,
        user: String,
        schema: JsonObject,
        serializer: KSerializer<T>,
    ): T {
        val systemWithSchema = system + LlmPrompts.schemaFallbackSuffix(LlmSchemas.describe(schema))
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

    suspend fun unload() {
        engine.unload()
        _phase.value = LocalEnginePhase.Idle
    }

    /** No example on-device: it is the longest field to generate. */
    private fun lookupSchema(includeReading: Boolean): JsonObject =
        LlmSchemas.wordDetails(includeExample = false, includeReading = includeReading)
}
