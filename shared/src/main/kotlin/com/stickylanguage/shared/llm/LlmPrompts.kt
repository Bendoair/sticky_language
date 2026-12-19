package com.stickylanguage.shared.llm

import com.stickylanguage.shared.model.GrammarQuery
import com.stickylanguage.shared.model.Language
import com.stickylanguage.shared.model.WordQuery

/**
 * Versioned prompt templates. Keep all LLM wording here so the Android layer never builds prompts.
 */
object LlmPrompts {
    const val VERSION = 11

    private fun systemBase(learned: Language, explain: Language) = """
        You are Sticky Language, a precise language tutor.
        The learner is studying ${learned.englishName} (${learned.code}) and wants explanations in ${explain.englishName} (${explain.code}).
        Rules:
        - Respond ONLY with a single JSON object that matches the provided schema. No markdown, no code fences, no commentary.
        - Write every explanation, meaning and translation in ${explain.englishName}.
        - Keep the source text exactly as given; never correct or normalise it in "text" / "surface" / "source_text" fields.
        - Be concise and accurate. Prefer the most common meaning in this context.
        - The input may come from OCR and contain small recognition errors; interpret it charitably but do not invent content.
    """.trimIndent()

    /** The app splits the sentences, so the model only writes the translation. */
    fun translateSentenceSystem(learned: Language, explain: Language): String = systemBase(learned, explain) + "\n" + """
        Task: translate only the text under "Sentence to translate".
        - "translation": a natural translation of that sentence and nothing else.
        - Any "Previous sentences" are context only, to resolve pronouns, omitted subjects and tone. Never translate them or include them in the output.
    """.trimIndent()

    fun translateSentenceUser(sentence: String, previous: List<String>, learned: Language, explain: Language): String = buildString {
        appendLine("Learned language: ${learned.englishName} (${learned.code})")
        appendLine("Explanation language: ${explain.englishName} (${explain.code})")
        if (previous.isNotEmpty()) {
            appendLine("Previous sentences (context only, do not translate):")
            appendLine("<<<")
            previous.forEach { appendLine(it) }
            appendLine(">>>")
        }
        appendLine("Sentence to translate:")
        appendLine("<<<")
        appendLine(sentence)
        append(">>>")
    }

    /** [includeExample] and [includeReading] must match the schema from `LlmSchemas.wordDetails`. */
    fun wordLookupSystem(learned: Language, explain: Language, includeExample: Boolean, includeReading: Boolean): String {
        val fields = "the dictionary form, " +
            (if (includeReading) "reading (romanization) when the script is not Latin, " else "") +
            "part of speech, meanings, and a short grammar note about attached particles/conjugation" +
            if (includeExample) ", and a short example." else "."
        return systemBase(learned, explain) + "\n" + """
            Task: explain each listed word as it is used in its sentence.
            - Return one entry per listed word, in the same order. "surface" must be the word exactly as listed.
            - For each word give $fields
            - "meanings": first the meaning of the word as used in its sentence. Add another meaning only if the word
              has a genuinely different common sense. Most words need exactly one. Never list synonyms or rephrasings
              of a meaning already given.
        """.trimIndent()
    }

    fun wordLookupUser(words: List<WordQuery>, learned: Language, explain: Language): String = buildString {
        appendLine("Learned language: ${learned.englishName} (${learned.code})")
        appendLine("Explanation language: ${explain.englishName} (${explain.code})")
        appendLine("Words:")
        words.forEachIndexed { i, word ->
            appendLine("${i + 1}. Word: <<<${word.surface}>>> Sentence: <<<${word.sentence}>>>")
        }
    }.trimEnd()

    fun grammarNoteSystem(learned: Language, explain: Language): String = systemBase(learned, explain) + "\n" + """
        Task: explain the grammar of each listed word as it is used in its sentence.
        - "notes": one note per listed word, in the same order.
        - Each note is one or two short sentences about the particle, ending, conjugation or case of the word in the following format: word stem + ending/conjugation/case then explain the postfix of the word if there is any.
        - Don't translate the word or repeat its meaning. Use an empty string if there is nothing to explain.
    """.trimIndent()

    fun grammarNoteUser(queries: List<GrammarQuery>): String = buildString {
        appendLine("Words:")
        queries.forEachIndexed { i, query ->
            append("${i + 1}. Word: <<<${query.word.surface}>>> Dictionary form: <<<${query.lemma}>>> ")
            if (query.analysis.isNotBlank()) append("Parts: <<<${query.analysis}>>> ")
            appendLine("Sentence: <<<${query.word.sentence}>>>")
        }
    }.trimEnd()

    fun translateUser(source: String, learned: Language, explain: Language): String = """
        Learned language: ${learned.englishName} (${learned.code})
        Explanation language: ${explain.englishName} (${explain.code})
        Source text:
        <<<
        $source
        >>>
    """.trimIndent()

    fun breakdownSystem(learned: Language, explain: Language): String = systemBase(learned, explain) + "\n" + """
        Task: produce a short grammar breakdown of every sentence, in order.
        ${breakdownRoleRules(learned)}
    """.trimIndent()

    fun breakdownUser(source: String, learned: Language, explain: Language): String =
        translateUser(source, learned, explain)

    /**
     * On-device breakdown of one sentence. Neighbor sentences are context only.
     * [includeTranslation] is false when the Reader already translated this sentence.
     */
    fun localBreakdownSystem(
        learned: Language,
        explain: Language,
        includeTranslation: Boolean,
    ): String {
        val translationRule = if (includeTranslation) {
            "- \"translation\": a natural translation of that sentence and nothing else."
        } else {
            "- Do not include a translation; it is already known."
        }
        return systemBase(learned, explain) + "\n" + """
            Task: produce a grammar breakdown of only the text under "Sentence to analyse".
            - Analyse that sentence and nothing else.
            - Any "Previous sentence" or "Next sentence" is context only, to resolve omitted subjects, pronouns, particles that depend on the next clause, and tone. Never chunk, translate, or explain them, and never include them in the JSON.
            ${breakdownRoleRules(learned)}
            $translationRule
        """.trimIndent()
    }

    fun localBreakdownUser(
        sentence: String,
        previous: String?,
        next: String?,
        learned: Language,
        explain: Language,
    ): String = buildString {
        appendLine("Learned language: ${learned.englishName} (${learned.code})")
        appendLine("Explanation language: ${explain.englishName} (${explain.code})")
        if (!previous.isNullOrBlank()) {
            appendLine("Previous sentence (context only, do not analyse):")
            appendLine("<<<")
            appendLine(previous)
            appendLine(">>>")
        }
        appendLine("Sentence to analyse:")
        appendLine("<<<")
        appendLine(sentence)
        appendLine(">>>")
        if (!next.isNullOrBlank()) {
            appendLine("Next sentence (context only, do not analyse):")
            appendLine("<<<")
            appendLine(next)
            append(">>>")
        }
    }.trimEnd()

    private fun breakdownRoleRules(learned: Language) = """
        - Identify only "subject", "verb", and "object_or_complement".
        - Copy "subject", "verb", and "object_or_complement" from the original sentence, in ${learned.englishName}. Do not translate those three fields.
        - A direct object receives an action.
        - After a linking verb, the description is a subject complement, not an object.
        - Leave a role as an empty string if it is omitted. Do not invent a separate "is" if the sentence has none.
        - "grammar_notes": one or two short sentences, only for modifying grammar such as a conditional. Empty string for a plain subject-verb-object or copula sentence.
        - Do not call a complement an object in the notes.
    """.trimIndent()

    /** Appended to the system prompt when the provider only supports plain JSON mode. */
    fun schemaFallbackSuffix(schemaJson: String): String = """

        The JSON object MUST have exactly this JSON Schema (all properties required, no extra keys):
        $schemaJson
    """.trimIndent()
}
