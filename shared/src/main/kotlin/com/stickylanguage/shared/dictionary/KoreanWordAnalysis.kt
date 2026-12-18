package com.stickylanguage.shared.dictionary

/** A morpheme found by Kiwi. [tag] is a Sejong tag such as "NNG"; [start] is an index into the analysed text. */
data class Morpheme(val form: String, val tag: String, val start: Int)

/** Turns the morphemes of one spaced Korean unit into dictionary forms: "도서관에서" → "도서관". */
object KoreanWordAnalysis {
    private val nounTags = setOf("NNG", "NNP", "NNB", "NR", "NP")
    private val nounEntryTags = setOf("n", "name", "pron", "num")
    // The dictionary and Kiwi don't always agree on whether a word is a verb or an adjective.
    private val verbEntryTags = setOf("v", "adj")

    private val tagNames = mapOf(
        "NNG" to "noun", "NNP" to "proper noun", "NNB" to "dependent noun", "NR" to "numeral", "NP" to "pronoun",
        "VV" to "verb", "VA" to "adjective", "VX" to "auxiliary verb", "VCP" to "copula", "VCN" to "negative copula",
        "MM" to "determiner", "MAG" to "adverb", "MAJ" to "conjunctive adverb", "IC" to "interjection", "XR" to "root",
        "XPN" to "prefix", "XSN" to "noun suffix", "XSV" to "verb suffix", "XSA" to "adjective suffix", "XSM" to "adverb suffix",
        "JKS" to "subject particle", "JKC" to "complement particle", "JKG" to "possessive particle",
        "JKO" to "object particle", "JKB" to "adverbial particle", "JKV" to "vocative particle",
        "JKQ" to "quotation particle", "JX" to "auxiliary particle", "JC" to "connecting particle",
        "EP" to "pre-final ending", "EF" to "final ending", "EC" to "connective ending",
        "ETN" to "nominal ending", "ETM" to "modifier ending",
    )
    private val entryTags = mapOf(
        "MM" to setOf("det", "adj"), "MAG" to setOf("adv"), "MAJ" to setOf("adv", "conj"), "IC" to setOf("intj"),
    )

    /** Candidates in the order to try them. Empty if [morphemes] has no word to look up. */
    fun candidates(morphemes: List<Morpheme>): List<WordCandidate> {
        // Irregular verbs have a suffix on their tag ("VV-I").
        val units = morphemes.map { it.copy(tag = it.tag.substringBefore('-')) }.filter { it.tag in tagNames }
        val start = units.indexOfFirst { isContent(it.tag) }
        if (start < 0) return units.take(1).map { WordCandidate(it.form, emptySet(), describe(units)) }

        val analysis = describe(units)
        val head = units[start]
        return when (head.tag) {
            in nounTags, "XR" -> {
                val run = units.drop(start).takeWhile { it.tag in nounTags || it.tag == "XR" || it.tag == "XSN" }
                val joined = run.joinToString("") { it.form }
                val next = units.getOrNull(start + run.size)?.takeIf { it.tag == "XSV" || it.tag == "XSA" }
                buildList {
                    // "공부" + "하" → "공부하다"
                    if (next != null) add(WordCandidate(joined + next.form + "다", verbEntryTags, analysis))
                    add(WordCandidate(joined, nounEntryTags, analysis))
                    run.filter { it.tag != "XSN" }.forEach { add(WordCandidate(it.form, nounEntryTags, analysis)) }
                }.distinct()
            }
            "VV", "VA", "VX", "VCN" -> listOf(WordCandidate(head.form + "다", verbEntryTags, analysis))
            else -> listOf(WordCandidate(head.form, entryTags[head.tag].orEmpty(), analysis))
        }
    }

    private fun isContent(tag: String) =
        tag in nounTags || tag in setOf("XR", "VV", "VA", "VX", "VCN", "MM", "MAG", "MAJ", "IC")

    /** "noun + 에서 adverbial particle". The word card shows each part as its own tag. */
    private fun describe(units: List<Morpheme>): String = units.joinToString(" + ") { unit ->
        val name = tagNames.getValue(unit.tag)
        if (isContent(unit.tag)) name else "${unit.form} $name"
    }
}
