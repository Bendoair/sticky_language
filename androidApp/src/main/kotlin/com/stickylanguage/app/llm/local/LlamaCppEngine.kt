package com.stickylanguage.app.llm.local

import android.util.Log
import com.thalzeronlabs.llama.ChatMessage
import com.thalzeronlabs.llama.Grammar
import com.thalzeronlabs.llama.LlamaModel
import com.thalzeronlabs.llama.LlamaSession
import com.thalzeronlabs.llama.ModelParams
import com.thalzeronlabs.llama.SessionParams
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Thin lifecycle wrapper around llama-kotlin. All native work stays on [Dispatchers.IO]
 * behind a mutex so only one generation runs at a time.
 */
@Singleton
class LlamaCppEngine @Inject constructor() {
    private val mutex = Mutex()
    private val loaded = AtomicReference<Loaded?>(null)

    data class Loaded(
        val modelId: String,
        val model: LlamaModel,
        val session: LlamaSession,
    )

    val loadedModelId: String? get() = loaded.get()?.modelId

    suspend fun ensureLoaded(modelId: String, path: File) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = loaded.get()
            if (current?.modelId == modelId) return@withLock
            releaseLocked()
            Log.i(TAG, "Loading model $modelId from ${path.absolutePath}")
            val model = LlamaModel.load(path, ModelParams(useMmap = true))
            val session = model.newSession(
                SessionParams(
                    contextSize = CONTEXT_SIZE,
                    temperature = 0.2f,
                    topK = 40,
                    topP = 0.95f,
                    minP = 0.05f,
                    seed = -1,
                    threads = 0,
                ),
            )
            loaded.set(Loaded(modelId, model, session))
        }
    }

    suspend fun complete(
        system: String,
        user: String,
        jsonSchema: String,
        maxTokens: Int = MAX_TOKENS,
    ): String = completeStreaming(system, user, jsonSchema, maxTokens).lastOrNull().orEmpty()

    /**
     * Emits the whole output generated so far, each time a new piece arrives. The engine stays
     * locked until the flow finishes or its collector is cancelled.
     */
    fun completeStreaming(
        system: String,
        user: String,
        jsonSchema: String,
        maxTokens: Int = MAX_TOKENS,
    ): Flow<String> = flow {
        mutex.withLock {
            val current = loaded.get() ?: error("No local model loaded")
            // No session.reset() here: chat() reuses whatever start of the prompt is unchanged.
            val grammar = Grammar.jsonSchema(jsonSchema)
            val text = StringBuilder()
            current.session.chat(
                messages = listOf(
                    ChatMessage.system(system),
                    ChatMessage.user(user),
                ),
                maxTokens = maxTokens,
                grammar = grammar,
                temperature = 0.2f,
            ).collect { piece ->
                text.append(piece)
                emit(text.toString())
            }
            current.session.lastStats?.let { stats ->
                Log.d(
                    TAG,
                    "stats prompt=${stats.promptTokens} cached=${stats.cachedPromptTokens} " +
                        "promptMs=${stats.promptMillis} generated=${stats.generatedTokens} " +
                        "generationMs=${stats.generationMillis} stop=${stats.stopReason} " +
                        "contextUsed=${current.session.usedTokens()}/$CONTEXT_SIZE",
                )
            }
        }
    }.flowOn(Dispatchers.IO)

    suspend fun unload() = withContext(Dispatchers.IO) {
        mutex.withLock { releaseLocked() }
    }

    fun unloadBlocking() {
        // Best-effort for onTrimMemory / process teardown.
        try {
            val current = loaded.getAndSet(null) ?: return
            runCatching { current.session.close() }
            runCatching { current.model.close() }
            Log.i(TAG, "Unloaded model ${current.modelId}")
        } catch (e: Exception) {
            Log.w(TAG, "Unload failed", e)
        }
    }

    private fun releaseLocked() {
        val current = loaded.getAndSet(null) ?: return
        runCatching { current.session.close() }
        runCatching { current.model.close() }
        Log.i(TAG, "Released model ${current.modelId}")
    }

    companion object {
        private const val TAG = "LlamaCppEngine"
        const val CONTEXT_SIZE = 4096
        const val MAX_TOKENS = 2048
    }
}
