package com.stickylanguage.app.dictionary

import android.util.Log
import com.stickylanguage.app.llm.local.MlKitTranslator
import com.stickylanguage.shared.dictionary.DictionaryLookup
import com.stickylanguage.shared.dictionary.WordCandidate
import com.stickylanguage.shared.dictionary.WordCandidates
import com.stickylanguage.shared.model.Language
import com.stickylanguage.shared.model.WordDetails
import com.stickylanguage.shared.model.WordQuery
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

/** Looks words up in the installed offline dictionary. Never uses the network. */
@Singleton
class WordDictionary @Inject constructor(
    private val store: DictionaryStore,
    private val korean: KoreanAnalyzer,
    private val mlKit: MlKitTranslator,
) {
    /**
     * Everything on the word card except the grammar note, or null if the word isn't found or no
     * dictionary is installed. Failures are logged and count as not found, so the LLM can take over.
     */
    suspend fun lookup(query: WordQuery, learned: Language, explain: Language): WordDetails? {
        val pack = DictionaryCatalog.packFor(learned, explain)
        if (!store.isInstalled(pack)) return null
        return try {
            val analyzed = if (learned == Language.KOREAN) analyzeKorean(query) else emptyList()
            val candidates = analyzed + WordCandidates.of(query, learned)
            val details = store.query(pack) { DictionaryLookup.find(query.surface, candidates, learned, it) }
            if (details == null || pack.meaningsIn == explain) details
            else details.copy(meanings = translateMeanings(details.meanings, pack.meaningsIn, explain))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Dictionary look-up failed", e)
            null
        }
    }

    /** Without the analyser, the dictionary's own list of inflected forms still finds many words. */
    private suspend fun analyzeKorean(query: WordQuery): List<WordCandidate> = try {
        korean.candidates(query)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Korean analysis failed", e)
        emptyList()
    }

    /** Keeps the original meanings if ML Kit's models aren't on the device or it fails. */
    private suspend fun translateMeanings(meanings: List<String>, from: Language, to: Language): List<String> = try {
        if (mlKit.isReady(from, to)) mlKit.translateTexts(meanings, from, to).distinct() else meanings
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Translating dictionary meanings failed", e)
        meanings
    }

    private companion object {
        const val TAG = "WordDictionary"
    }
}
