package com.stickylanguage.shared.dictionary

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeToSequence
import java.io.InputStream

/** One row of a Yomitan term bank, reduced to what the word card shows. */
sealed interface DictionaryRow {
    data class Entry(val term: String, val entry: DictionaryEntry) : DictionaryRow
    data class Forms(val form: String, val lemmas: List<DictionaryForm>) : DictionaryRow
}

/** Reads the Wiktionary dictionaries that the wty project publishes in Yomitan's format. */
object YomitanTermParser {
    private const val MAX_GLOSSES = 8
    private val romanization = Regex("""• \(([^)]+)\)""")
    private val outdated = setOf("obsolete", "archaic")

    /** Streams one `term_bank_*.json`, which can be tens of MB. The caller closes [input]. */
    @OptIn(ExperimentalSerializationApi::class)
    fun readBank(input: InputStream): Sequence<DictionaryRow> =
        Json.decodeToSequence(input, JsonElement.serializer(), DecodeSequenceMode.ARRAY_WRAPPED).mapNotNull(::parse)

    /** Row layout: term, reading, tags, rules, score, definitions, sequence, term tags. */
    fun parse(row: JsonElement): DictionaryRow? {
        val columns = row as? JsonArray ?: return null
        val term = columns.getOrNull(0).text().ifBlank { return null }
        val pos = columns.getOrNull(2).text().substringBefore(' ')
        val definitions = columns.getOrNull(5) as? JsonArray ?: return null
        if (pos == "non-lemma") {
            val lemmas = definitions.mapNotNull(::parseForm)
            return if (lemmas.isEmpty()) null else DictionaryRow.Forms(term, lemmas)
        }
        val glosses = parseGlosses(definitions)
        if (glosses.isEmpty()) return null
        val reading = columns.getOrNull(1).text().ifBlank { findRomanization(definitions) }
        return DictionaryRow.Entry(term, DictionaryEntry(reading, pos, glosses.take(MAX_GLOSSES)))
    }

    private fun parseForm(element: JsonElement): DictionaryForm? {
        val pair = element as? JsonArray ?: return null
        val lemma = pair.getOrNull(0).text().ifBlank { return null }
        val label = (pair.getOrNull(1) as? JsonArray)?.firstOrNull().text()
        // Page redirects also link to other languages ("better" → "meilleur").
        return if (label.startsWith("redirected from")) null else DictionaryForm(lemma, label)
    }

    private fun parseGlosses(definitions: JsonArray): List<String> {
        val current = mutableListOf<String>()
        val old = mutableListOf<String>()
        for (definition in definitions) {
            if (definition is JsonPrimitive) {
                current += definition.text()
                continue
            }
            when (val content = (definition as? JsonObject)?.get("content")) {
                // "-gloss" dictionaries: one object per sense, with a list of translations.
                is JsonObject -> current += content.children()
                    .filter { it.dataContent() == "glossary" }
                    .flatMap { list -> list.children().map { it.directText() } }
                    .filter { it.isNotBlank() }
                    .joinToString(", ")

                // Main dictionaries: one object per word, with a numbered list of senses.
                is JsonArray -> content.filterIsInstance<JsonObject>()
                    .filter { it.dataContent() == "glosses" }
                    .flatMap { it.children() }
                    .forEach { item ->
                        // The first child is the sense itself; a list of sub-senses may follow.
                        val sense = item.children().firstOrNull() ?: return@forEach
                        val text = sense.directText().substringBefore('\n').trim()
                        val target = if (sense.tagTitles().any { it in outdated }) old else current
                        target += text
                    }

                else -> Unit
            }
        }
        return (current + old).filter { it.isNotBlank() }.distinct()
    }

    private fun findRomanization(element: JsonElement): String = when (element) {
        is JsonPrimitive -> ""
        is JsonArray -> element.firstNotNullOfOrNull { child -> findRomanization(child).ifEmpty { null } }.orEmpty()
        is JsonObject ->
            if (element.dataContent() == "Grammar-content") {
                romanization.find(element.directText())?.groupValues?.get(1).orEmpty()
            } else {
                element["content"]?.let(::findRomanization).orEmpty()
            }
    }

    private fun JsonElement?.text(): String = (this as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun JsonObject.dataContent(): String? = (this["data"] as? JsonObject)?.get("content")?.text()

    private fun JsonObject.children(): List<JsonObject> = when (val content = this["content"]) {
        is JsonArray -> content.filterIsInstance<JsonObject>()
        is JsonObject -> listOf(content)
        else -> emptyList()
    }

    /** Only the text directly inside this node: tags and example sentences are nested deeper. */
    private fun JsonObject.directText(): String = when (val content = this["content"]) {
        is JsonPrimitive -> content.text()
        is JsonArray -> content.filterIsInstance<JsonPrimitive>().joinToString("") { it.text() }
        else -> ""
    }

    private fun JsonObject.tagTitles(): List<String> =
        children().filter { it.dataContent() == "tags" }.flatMap { tags -> tags.children().map { it["title"].text() } }
}
