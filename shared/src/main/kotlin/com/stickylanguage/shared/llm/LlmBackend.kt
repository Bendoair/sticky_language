package com.stickylanguage.shared.llm

import com.stickylanguage.shared.model.BreakdownResult
import com.stickylanguage.shared.model.GrammarQuery
import com.stickylanguage.shared.model.Language
import com.stickylanguage.shared.model.TranslationResult
import com.stickylanguage.shared.model.WordDetails
import com.stickylanguage.shared.model.WordQuery

/**
 * Provider-agnostic LLM surface used by the app. Cloud and on-device backends both implement this.
 */
interface LlmBackend {
    suspend fun translate(source: String, learned: Language, explain: Language): TranslationResult
    /** With [includeReading] false the chunk readings aren't generated and stay empty. */
    suspend fun breakdown(source: String, learned: Language, explain: Language, includeReading: Boolean): BreakdownResult

    /**
     * Returns exactly one entry per query, in query order, or throws [LlmException].
     * With [includeReading] false the reading isn't generated and stays empty.
     */
    suspend fun lookupWords(
        queries: List<WordQuery>,
        learned: Language,
        explain: Language,
        includeReading: Boolean,
    ): List<WordDetails>

    /**
     * Writes only the grammar note of words whose meaning came from a dictionary. Returns exactly one
     * note per query, in query order, or throws [LlmException]. A note may be empty.
     */
    suspend fun explainGrammar(queries: List<GrammarQuery>, learned: Language, explain: Language): List<String>
}

enum class LlmProvider(val label: String) {
    CLOUD("Cloud"),
    LOCAL("On-device"),
}
