package com.stickylanguage.shared.dictionary

import com.stickylanguage.shared.model.Language
import com.stickylanguage.shared.model.Script
import com.stickylanguage.shared.model.WordDetails

/** One dictionary article. [pos] is the dictionary's own short code, e.g. "n". */
data class DictionaryEntry(val reading: String, val pos: String, val glosses: List<String>)

/** Says that a word is an inflected form of [lemma]; [label] names the form, e.g. "singular inessive". */
data class DictionaryForm(val lemma: String, val label: String)

/** Exact-match access to one installed dictionary. Results keep the dictionary's order. */
interface DictionarySource {
    fun entries(term: String): List<DictionaryEntry>
    fun forms(form: String): List<DictionaryForm>
}

/**
 * A spelling to try in the dictionary.
 * @param entryTags dictionary codes that fit the word in its sentence, when an analyser knows them.
 * @param analysis replaces the dictionary's part of speech on the word card.
 */
data class WordCandidate(
    val text: String,
    val entryTags: Set<String> = emptySet(),
    val analysis: String = "",
)

object DictionaryLookup {
    private const val MAX_MEANINGS = 5
    private const val MEANINGS_PER_EXTRA_LEMMA = 2
    private const val SIMPLIFIED = "Simplified-Chinese"

    /** Names, and entries about a written character instead of a word, go after everything else. */
    private val lowPriorityTags = setOf("name", "")

    private val posNames = mapOf(
        "n" to "noun", "v" to "verb", "adj" to "adjective", "adv" to "adverb", "name" to "proper noun",
        "pron" to "pronoun", "ptcl" to "particle", "prep" to "preposition", "postp" to "postposition",
        "conj" to "conjunction", "intj" to "interjection", "num" to "numeral", "det" to "determiner",
        "art" to "article", "suf" to "suffix", "pref" to "prefix", "phrase" to "phrase", "prov" to "proverb",
        "abbv" to "abbreviation",
    )

    /** The meanings found under one dictionary form. [label] is empty when the word itself is that form. */
    private data class Match(val lemma: String, val label: String, val entries: List<DictionaryEntry>)

    /** Returns the details for the first candidate that has any meaning, or null. The grammar note stays empty. */
    fun find(surface: String, candidates: List<WordCandidate>, language: Language, source: DictionarySource): WordDetails? =
        candidates.firstNotNullOfOrNull { candidate ->
            matches(candidate, source).takeIf { it.isNotEmpty() }?.let { toDetails(surface, candidate, it, language) }
        }

    private fun matches(candidate: WordCandidate, source: DictionarySource): List<Match> {
        val forms = source.forms(candidate.text).filter { it.lemma != candidate.text }.distinctBy { it.lemma }
        // "past tense form of 食べる" says nothing once 食べる itself is listed.
        val own = source.entries(candidate.text)
            .map { entry -> entry.copy(glosses = entry.glosses.filterNot { g -> forms.any { "of ${it.lemma}" in g } }) }
            .filter { it.glosses.isNotEmpty() }
        val fitting = own.filter { it.pos in candidate.entryTags }
        // The analyser already found the dictionary form, so other readings of the spelling don't apply.
        if (fitting.isNotEmpty()) return listOf(Match(candidate.text, "", fitting))

        val inflected = forms
            .filter { own.isEmpty() || !isSpellingVariant(it.label) }
            .map { Match(it.lemma, it.label, prioritized(source.entries(it.lemma))) }
        return (listOf(Match(candidate.text, "", prioritized(own))) + inflected)
            .filter { it.entries.isNotEmpty() }
            .sortedBy { match -> match.entries.all { it.pos in lowPriorityTags } }
    }

    private fun prioritized(entries: List<DictionaryEntry>) = entries.sortedBy { it.pos in lowPriorityTags }

    private fun isSpellingVariant(label: String) = label.startsWith("alternative") || label == "hangeul"

    private fun toDetails(surface: String, candidate: WordCandidate, matches: List<Match>, language: Language): WordDetails {
        val main = matches.first()
        val extra = matches.drop(1).flatMap { match ->
            match.entries.flatMap { it.glosses }.take(MEANINGS_PER_EXTRA_LEMMA).map { "${match.lemma}: $it" }
        }
        val room = MAX_MEANINGS - extra.size.coerceAtMost(MEANINGS_PER_EXTRA_LEMMA)
        val meanings = main.entries.flatMap { it.glosses }.distinct().take(room) + extra
        val simplified = main.label == SIMPLIFIED
        return WordDetails(
            surface = surface,
            // Someone reading simplified characters shouldn't get the traditional spelling as dictionary form.
            lemma = if (simplified) candidate.text else main.lemma,
            reading = if (language.script == Script.LATIN) "" else main.entries.first().reading,
            pos = candidate.analysis.ifBlank {
                listOf(posNames[main.entries.first().pos].orEmpty(), if (simplified) "" else main.label)
                    .filter { it.isNotBlank() }
                    .joinToString(" + ")
            },
            meanings = meanings.take(MAX_MEANINGS),
        )
    }
}
