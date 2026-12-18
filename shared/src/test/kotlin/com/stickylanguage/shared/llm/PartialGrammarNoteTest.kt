package com.stickylanguage.shared.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PartialGrammarNoteTest {
    @Test
    fun null_until_the_note_starts() {
        assertNull(parsePartialGrammarNote(""))
        assertNull(parsePartialGrammarNote("{\"notes\""))
        assertNull(parsePartialGrammarNote("{\"notes\": ["))
    }

    @Test
    fun empty_once_the_string_opens() {
        assertEquals("", parsePartialGrammarNote("{\"notes\": [\""))
    }

    @Test
    fun unfinished_note_is_returned_so_far() {
        assertEquals("에서 marks the pl", parsePartialGrammarNote("{\"notes\":[\"에서 marks the pl"))
    }

    @Test
    fun finished_note_stops_at_its_closing_quote() {
        assertEquals("Topic particle.", parsePartialGrammarNote("{\"notes\": [\"Topic particle.\", \"other\"]}"))
    }

    @Test
    fun escapes_are_decoded() {
        assertEquals("say \"hi\"\n\\", parsePartialGrammarNote("{\"notes\":[\"say \\\"hi\\\"\\n\\\\\"]}"))
        assertEquals("é", parsePartialGrammarNote("{\"notes\":[\"\\u00e9"))
    }

    @Test
    fun half_written_escape_is_left_out() {
        assertEquals("ab", parsePartialGrammarNote("{\"notes\":[\"ab\\"))
        assertEquals("ab", parsePartialGrammarNote("{\"notes\":[\"ab\\u00"))
    }
}
