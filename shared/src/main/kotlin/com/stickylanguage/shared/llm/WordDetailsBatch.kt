package com.stickylanguage.shared.llm

import com.stickylanguage.shared.model.WordDetails
import com.stickylanguage.shared.model.WordQuery
import kotlinx.serialization.Serializable

/** Wire format of the word-lookup call. */
@Serializable
data class WordDetailsBatch(
    val words: List<WordDetails> = emptyList(),
)

/** Wire format of the grammar-note call. */
@Serializable
data class GrammarNotes(
    val notes: List<String> = emptyList(),
) {
    /** One note per query. Extra notes are dropped; missing ones can't be matched to their word. */
    fun forQueries(count: Int): List<String> =
        if (notes.size >= count) notes.take(count).map { it.trim() }
        else throw LlmException.InvalidResponse("${notes.size} grammar notes returned for $count words")
}

private val notesStart = Regex("\"notes\"\\s*:\\s*\\[\\s*\"")

/**
 * The first note of a grammar-note response that is still being generated, including its unfinished
 * end, so it can be shown as it is written. Null until the note has started. A half-written escape
 * sequence is left out. Never use the result as the final note; decode the whole response for that.
 */
fun parsePartialGrammarNote(partialResponse: String): String? {
    val text = LlmJson.stripFences(partialResponse)
    var i = notesStart.find(text)?.range?.last?.plus(1) ?: return null
    val note = StringBuilder()
    while (i < text.length) {
        val ch = text[i]
        when {
            ch == '"' -> break
            ch != '\\' -> { note.append(ch); i++ }
            i + 1 >= text.length -> break
            else -> {
                val escaped = text[i + 1]
                if (escaped == 'u') {
                    val hex = text.substring(i + 2, minOf(i + 6, text.length))
                    val code = hex.takeIf { it.length == 4 }?.toIntOrNull(16) ?: break
                    note.append(code.toChar())
                    i += 6
                } else {
                    note.append(
                        when (escaped) {
                            'n' -> '\n'
                            't' -> '\t'
                            'r' -> '\r'
                            'b' -> '\b'
                            'f' -> '\u000C'
                            else -> escaped // " \ /
                        },
                    )
                    i += 2
                }
            }
        }
    }
    return note.toString()
}

/**
 * Details of the first word in a response that is still being generated: only the fields that are
 * already finished are filled. Null while nothing usable has arrived yet. Never use the result as final
 * details; it hasn't been checked by [alignWordDetails].
 */
fun parsePartialWordDetails(partialResponse: String): WordDetails? {
    val closed = PartialJson.close(LlmJson.stripFences(partialResponse)) ?: return null
    return runCatching { LlmJson.decode(WordDetailsBatch.serializer(), closed) }.getOrNull()?.words?.firstOrNull()
}

/**
 * Returns one entry per query, in query order. Matches by position when the counts agree and by
 * surface otherwise. Throws if a word has no usable details, so a blank result is never shown or exported.
 */
fun alignWordDetails(queries: List<WordQuery>, returned: List<WordDetails>): List<WordDetails> =
    queries.mapIndexed { index, query ->
        val match = if (returned.size == queries.size) returned[index] else returned.firstOrNull { it.surface == query.surface }
        match?.takeIf { it.meanings.isNotEmpty() }
            ?: throw LlmException.InvalidResponse("no details returned for \"${query.surface}\"")
    }
