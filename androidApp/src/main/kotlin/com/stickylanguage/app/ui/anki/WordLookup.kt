package com.stickylanguage.app.ui.anki

import com.stickylanguage.shared.anki.ExportNote
import com.stickylanguage.shared.model.Token
import com.stickylanguage.shared.model.TranslationResult

/**
 * Everything the word pop-up needs, built from a Reader token.
 */
data class WordLookup(
    val surface: String,
    val lemma: String,
    val reading: String,
    val pos: String,
    val meanings: List<String>,
    val grammar: String,
    val example: String,
    val sentence: String,
    val sentenceTranslation: String,
    val languageCode: String,
) {
    /** With [includeReading] false the note has no reading, so none reaches the Anki card. */
    fun toExportNote(includeReading: Boolean): ExportNote = ExportNote(
        word = lemma.ifBlank { surface },
        reading = if (includeReading) reading else "",
        meaning = meanings.joinToString("; ").ifBlank { surface },
        sentence = sentence,
        sentenceTranslation = sentenceTranslation,
        languageCode = languageCode,
    )

    companion object {
        fun fromToken(token: Token, translation: TranslationResult?, languageCode: String): WordLookup {
            val pair = translation?.sentenceOf(token)
            return WordLookup(
                surface = token.surface,
                lemma = token.lemma,
                reading = token.reading,
                pos = token.pos,
                meanings = token.meanings,
                grammar = token.grammar,
                example = token.example,
                sentence = pair?.text ?: translation?.sourceText.orEmpty(),
                sentenceTranslation = pair?.translation.orEmpty(),
                languageCode = languageCode,
            )
        }
    }
}
