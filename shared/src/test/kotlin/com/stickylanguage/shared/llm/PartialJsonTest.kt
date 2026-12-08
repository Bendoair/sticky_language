package com.stickylanguage.shared.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PartialJsonTest {
    @Test
    fun nothing_complete_yet_returns_null() {
        assertNull(PartialJson.close(""))
        assertNull(PartialJson.close("   "))
    }

    @Test
    fun open_containers_are_closed() {
        assertEquals("{\"words\":[{}]}", PartialJson.close("{\"words\":[{"))
    }

    @Test
    fun half_written_string_value_is_dropped() {
        assertEquals("{\"lemma\":\"a\"}", PartialJson.close("{\"lemma\":\"a\",\"reading\":\"ha"))
    }

    @Test
    fun dangling_key_is_dropped() {
        assertEquals("{\"lemma\":\"a\"}", PartialJson.close("{\"lemma\":\"a\",\"reading\""))
        assertEquals("{\"lemma\":\"a\"}", PartialJson.close("{\"lemma\":\"a\",\"reading\":"))
    }

    @Test
    fun finished_array_items_are_kept() {
        assertEquals("{\"m\":[\"one\"]}", PartialJson.close("{\"m\":[\"one\",\"tw"))
    }

    @Test
    fun escaped_quotes_do_not_end_a_string() {
        assertEquals("{\"g\":\"say \\\"hi\\\"\"}", PartialJson.close("{\"g\":\"say \\\"hi\\\"\",\"x\":\"y"))
    }

    @Test
    fun complete_document_is_unchanged() {
        val full = "{\"words\":[{\"surface\":\"a\",\"meanings\":[\"x\"]}]}"
        assertEquals(full, PartialJson.close(full))
    }

    @Test
    fun parsePartialWordDetails_fills_only_finished_fields() {
        val details = parsePartialWordDetails(
            "{\"words\":[{\"surface\":\"도서관에\",\"lemma\":\"도서관\",\"reading\":\"doseo\",\"pos\":\"noun\",\"meanings\":[\"library\",\"rea",
        )
        assertEquals("도서관", details?.lemma)
        assertEquals(listOf("library"), details?.meanings)
        assertEquals("", details?.grammar)
    }

    @Test
    fun parsePartialWordDetails_is_null_before_the_first_word_starts() {
        assertNull(parsePartialWordDetails("{\"wor"))
    }
}
