package com.stickylanguage.shared.llm

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * JSON Schemas sent as OpenAI "Structured Outputs" (`response_format.json_schema`, strict mode).
 * Strict mode requires every property to be listed in `required` and `additionalProperties: false`.
 * These must stay in sync with the `@Serializable` classes in `model/Translation.kt`.
 */
object LlmSchemas {

    private fun str(description: String) = buildJsonObject {
        put("type", "string")
        put("description", description)
    }

    private fun arr(items: JsonObject, description: String) = buildJsonObject {
        put("type", "array")
        put("description", description)
        put("items", items)
    }

    private fun obj(vararg props: Pair<String, JsonObject>) = buildJsonObject {
        put("type", "object")
        put("properties", JsonObject(props.toMap()))
        put("required", JsonArray(props.map { JsonPrimitive(it.first) }))
        put("additionalProperties", false)
    }

    private fun stringArray(description: String) = arr(buildJsonObject { put("type", "string") }, description)

    private fun wordDetail(includeExample: Boolean, includeReading: Boolean): JsonObject {
        val props = listOfNotNull(
            "surface" to str("The word exactly as listed in the request."),
            "lemma" to str("Dictionary / base form of the word."),
            ("reading" to str("Romanization or reading. Empty string if not applicable."))
                .takeIf { includeReading },
            "pos" to str("Part of speech, plus attached particle/ending if any, e.g. 'noun + topic particle'."),
            "meanings" to stringArray(
                "Concise meanings in the explanation language. First the meaning as used in the sentence; " +
                    "another only if the word has a genuinely different common sense. Usually exactly one.",
            ),
            "grammar" to str("One or two sentences explaining the grammar attached to this token (particle, conjugation, honorific). Empty if none."),
            ("example" to str("A short example sentence in the learned language followed by ' — ' and its translation. Empty string if none."))
                .takeIf { includeExample },
        )
        return obj(*props.toTypedArray())
    }

    /**
     * [includeExample] is false on-device: the example is the longest field and the slowest to generate.
     * [includeReading] is false when the user turned pronunciation off in Settings.
     */
    fun wordDetails(includeExample: Boolean, includeReading: Boolean): JsonObject = obj(
        "words" to arr(wordDetail(includeExample, includeReading), "One entry per requested word, in the same order."),
    )

    val sentenceTranslation: JsonObject = obj(
        "translation" to str("Natural, context-aware translation of the text."),
    )

    val grammarNotes: JsonObject = obj(
        "notes" to stringArray("One short grammar note per requested word, in the same order. Empty string if none."),
    )

    private val subject = str("Subject of the sentence, copied from the original sentence in the learned language. Do not translate. Empty string if omitted.")
    private val verb = str("Main verb or predicate, copied from the original sentence in the learned language. Do not translate. Empty string if omitted. Do not invent a separate 'is' if the sentence has none.")
    private val objectOrComplement = str(
        "Direct object, or subject complement after a linking verb such as 'is', copied from the original sentence in the learned language. Do not translate. Empty string if none.",
    )
    private val grammarNotesField = str(
        "One or two short sentences about modifying grammar such as a conditional. Empty string if none.",
    )

    private fun sentenceBreakdown(): JsonObject = obj(
        "text" to str("The sentence exactly as in the source text."),
        "translation" to str("Natural translation of the sentence."),
        "subject" to subject,
        "verb" to verb,
        "object_or_complement" to objectOrComplement,
        "grammar_notes" to grammarNotesField,
    )

    fun breakdown(): JsonObject = obj(
        "source_language" to str("ISO 639-1 code of the source language."),
        "explanation_language" to str("ISO 639-1 code of the explanation language."),
        "sentences" to arr(sentenceBreakdown(), "Every sentence of the source text, in order."),
    )

    /**
     * Slim on-device payload for one sentence. Language codes and sentence text are filled by the app.
     * [includeTranslation] is false when a matching Reader translation is reused.
     */
    fun localSentenceBreakdown(includeTranslation: Boolean): JsonObject {
        val props = listOfNotNull(
            ("translation" to str("Natural translation of this sentence."))
                .takeIf { includeTranslation },
            "subject" to subject,
            "verb" to verb,
            "object_or_complement" to objectOrComplement,
            "grammar_notes" to grammarNotesField,
        )
        return obj(*props.toTypedArray())
    }

    /** Human-readable shape description for providers without JSON-schema support. */
    fun describe(schema: JsonObject): String = schema.toString()

    internal fun emptyArray(): JsonArray = buildJsonArray { }
}
