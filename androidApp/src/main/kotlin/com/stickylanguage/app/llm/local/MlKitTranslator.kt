package com.stickylanguage.app.llm.local

import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.stickylanguage.shared.llm.LlmException
import com.stickylanguage.shared.llm.SentenceChunker
import com.stickylanguage.shared.model.Language
import com.stickylanguage.shared.model.TranslationResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.minutes

/**
 * On-device sentence translation with ML Kit instead of the LLM. It only translates: word look-ups
 * and grammar breakdowns still need [LocalLlmBackend]. Each sentence is translated without context.
 */
@Singleton
class MlKitTranslator @Inject constructor() {

    /** Open translators by language pair, least recently used first. */
    private val clients = LinkedHashMap<Pair<String, String>, Translator>(MAX_CLIENTS, 0.75f, true)

    private val _downloading = MutableStateFlow(false)
    /** True while a language model is being downloaded, which happens once per language. */
    val downloading: StateFlow<Boolean> = _downloading.asStateFlow()

    /** Downloads the language models if they are missing. Throws [LlmException] on failure. */
    suspend fun prepare(learned: Language, explain: Language) {
        readyTranslator(learned, explain)
    }

    /** True if both language models are on the device, so translating needs no connection. */
    suspend fun isReady(from: Language, to: Language): Boolean = try {
        isDownloaded(mlKitCode(from)) && isDownloaded(mlKitCode(to))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    /** Translates short texts one by one. Check [isReady] first to be sure nothing is downloaded. */
    suspend fun translateTexts(texts: List<String>, from: Language, to: Language): List<String> {
        val translator = readyTranslator(from, to)
        return texts.map { text -> mlKitCall("ML Kit translation failed") { translator.translate(text).await() } }
    }

    /** Emits and resumes like [LocalLlmBackend.translateProgressive]. */
    fun translateProgressive(
        source: String,
        learned: Language,
        explain: Language,
        resumeFrom: TranslationResult?,
    ): Flow<TranslationResult> = flow {
        val translator = readyTranslator(learned, explain)
        val sentences = SentenceChunker.translateEachSentenceProgressive(
            source, learned, explain, contextSentences = 0, concurrency = 1, resumeFrom = resumeFrom,
        ) { sentence, _ ->
            mlKitCall("ML Kit translation failed") { translator.translate(sentence).await() }
        }
        emitAll(sentences)
    }

    private suspend fun readyTranslator(learned: Language, explain: Language): Translator {
        val source = mlKitCode(learned)
        val target = mlKitCode(explain)
        val translator = translatorFor(source, target)
        mlKitCall("Couldn't get the ML Kit language models") {
            val missing = listOf(source, target).any { !isDownloaded(it) }
            if (missing) _downloading.value = true
            try {
                // Without a connection ML Kit can keep waiting instead of failing.
                withTimeoutOrNull(DOWNLOAD_TIMEOUT) {
                    translator.downloadModelIfNeeded().await()
                    true
                } ?: throw LlmException.LocalNotReady(
                    "Downloading the ML Kit language models took too long. Check your connection and try again.",
                )
            } finally {
                if (missing) _downloading.value = false
            }
        }
        return translator
    }

    /** Keeps translators open, so their models stay loaded between translations. */
    @Synchronized
    private fun translatorFor(source: String, target: String): Translator {
        clients[source to target]?.let { return it }
        if (clients.size >= MAX_CLIENTS) {
            val oldest = clients.keys.first()
            clients.remove(oldest)?.close()
        }
        val options = TranslatorOptions.Builder()
            .setSourceLanguage(source)
            .setTargetLanguage(target)
            .build()
        return Translation.getClient(options).also { clients[source to target] = it }
    }

    private suspend fun isDownloaded(code: String): Boolean =
        RemoteModelManager.getInstance().isModelDownloaded(TranslateRemoteModel.Builder(code).build()).await()

    private fun mlKitCode(language: Language): String =
        TranslateLanguage.fromLanguageTag(language.code)
            ?: throw LlmException.LocalNotReady("ML Kit doesn't support ${language.englishName}.")

    private suspend fun <T> mlKitCall(failure: String, block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: LlmException) {
        throw e
    } catch (e: Exception) {
        throw LlmException.LocalNotReady("$failure: ${e.message}")
    }

    private companion object {
        /** One for sentences and one for dictionary meanings. */
        const val MAX_CLIENTS = 2
        val DOWNLOAD_TIMEOUT = 3.minutes
    }
}
