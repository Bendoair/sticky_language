package com.stickylanguage.shared.dictionary

import com.stickylanguage.shared.model.Language
import com.stickylanguage.shared.model.WordQuery
import java.text.Normalizer
import java.util.Locale

/** Spellings to look up for a tapped word when no language-specific analyser is available. */
object WordCandidates {
    private val joiners = Regex("['’-]")
    private val spaces = Regex("""\s+""")

    fun of(query: WordQuery, language: Language): List<WordCandidate> {
        val word = normalize(query.surface)
        val locale = Locale.forLanguageTag(language.code)
        val parts = word.split(joiners).filter { it.isNotEmpty() }
        val spellings = buildList {
            if (language == Language.VIETNAMESE) addAll(vietnameseCompounds(word, normalize(query.sentence)))
            add(word)
            add(word.replace('’', '\''))
            // "l'homme", "İstanbul'da", "avez-vous": the longest part is usually the word itself.
            if (parts.size > 1) addAll(parts.sortedByDescending { it.length })
        }
        return spellings.flatMap { listOf(it, it.lowercase(locale)) }.distinct().map { WordCandidate(it) }
    }

    /** Vietnamese puts a space between syllables, so "thư" may be half of "thư viện". */
    private fun vietnameseCompounds(word: String, sentence: String): List<String> {
        val syllables = sentence.split(spaces).map { s -> s.trim { !it.isLetterOrDigit() } }
        val index = syllables.indexOf(word)
        if (index < 0) return emptyList()
        return listOfNotNull(
            syllables.getOrNull(index + 1)?.takeIf { it.isNotEmpty() }?.let { "$word $it" },
            syllables.getOrNull(index - 1)?.takeIf { it.isNotEmpty() }?.let { "$it $word" },
        )
    }

    private fun normalize(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFC)
}
