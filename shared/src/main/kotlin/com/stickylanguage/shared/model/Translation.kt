package com.stickylanguage.shared.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Result of translating a text, assembled by the app from per-sentence LLM calls.
 * While on-device calls run it is partial: [translation] joins only the finished sentences.
 * [tokens] are split on the device afterwards.
 */
@Serializable
data class TranslationResult(
    @SerialName("source_language") val sourceLanguage: String = "",
    @SerialName("explanation_language") val explanationLanguage: String = "",
    @SerialName("source_text") val sourceText: String = "",
    val translation: String,
    val tokens: List<Token> = emptyList(),
    val sentences: List<SentencePair> = emptyList(),
) {
    /** True once every sentence has its translation. */
    val isComplete: Boolean get() = sentences.all { it.translation != null }

    fun sentenceOf(token: Token): SentencePair? =
        sentences.getOrNull(token.sentenceIndex)
            ?: sentences.firstOrNull { it.text.contains(token.surface) }
}

/** LLM response for one sentence. The app already has the source, so only the translation is generated. */
@Serializable
data class SentenceTranslation(
    val translation: String,
)

/** One word to look up, with the sentence that gives it context. */
data class WordQuery(
    val surface: String,
    val sentence: String,
)

/** A word whose meaning is already known from a dictionary and that only needs its grammar explained. */
data class GrammarQuery(
    val word: WordQuery,
    val lemma: String,
    /** Parts found by the dictionary or analyser, e.g. "noun + 에서 adverbial particle". May be empty. */
    val analysis: String,
)

/** Word-card details, fetched only when a word is opened or exported. */
@Serializable
data class WordDetails(
    val surface: String = "",
    val lemma: String = "",
    val reading: String = "",
    val pos: String = "",
    val meanings: List<String> = emptyList(),
    val grammar: String = "",
    val example: String = "",
)

@Serializable
data class Token(
    /** Exact surface form as it appears in the source text (e.g. "도서관에"). */
    val surface: String,
    /** Dictionary form (e.g. "도서관"). */
    val lemma: String = "",
    /** Romanization / reading; empty when not applicable. */
    val reading: String = "",
    /** Part of speech, e.g. "noun + particle". */
    val pos: String = "",
    val meanings: List<String> = emptyList(),
    /** Short note on the grammar attached to this token (particles, conjugation...). */
    val grammar: String = "",
    /** Example sentence in the learned language with translation, may be empty. */
    val example: String = "",
    @SerialName("sentence_index") val sentenceIndex: Int = 0,
) {
    val primaryMeaning: String get() = meanings.firstOrNull().orEmpty()

    val hasDetails: Boolean get() = meanings.isNotEmpty()

    fun withDetails(details: WordDetails): Token = copy(
        lemma = details.lemma,
        reading = details.reading,
        pos = details.pos,
        meanings = details.meanings,
        grammar = details.grammar,
        example = details.example,
    )
}

@Serializable
data class SentencePair(
    val text: String,
    /** Null while this sentence's translation has not arrived yet. */
    val translation: String? = null,
)

/**
 * Structured response of the "grammar breakdown" LLM call.
 */
@Serializable
data class BreakdownResult(
    @SerialName("source_language") val sourceLanguage: String = "",
    @SerialName("explanation_language") val explanationLanguage: String = "",
    val sentences: List<SentenceBreakdown> = emptyList(),
)

/**
 * On-device generation payload for one grammar sentence. The app fills [SentenceBreakdown.text]
 * and the parent [BreakdownResult] language codes.
 */
@Serializable
data class LocalSentenceBreakdown(
    val translation: String = "",
    val subject: String = "",
    val verb: String = "",
    @SerialName("object_or_complement") val objectOrComplement: String = "",
    @SerialName("grammar_notes") val grammarNotes: String = "",
) {
    fun toSentenceBreakdown(text: String, reusedTranslation: String? = null) = SentenceBreakdown(
        text = text,
        translation = reusedTranslation?.takeIf { it.isNotBlank() } ?: translation,
        subject = subject,
        verb = verb,
        objectOrComplement = objectOrComplement,
        grammarNotes = grammarNotes,
    )
}

@Serializable
data class SentenceBreakdown(
    val text: String,
    val translation: String,
    val subject: String = "",
    val verb: String = "",
    @SerialName("object_or_complement") val objectOrComplement: String = "",
    @SerialName("grammar_notes") val grammarNotes: String = "",
)
