package com.stickylanguage.shared.dictionary

import com.stickylanguage.shared.model.Language
import com.stickylanguage.shared.model.WordDetails
import com.stickylanguage.shared.model.WordQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DictionaryLookupTest {

    private class FakeSource(
        private val entries: Map<String, List<DictionaryEntry>>,
        private val forms: Map<String, List<DictionaryForm>> = emptyMap(),
    ) : DictionarySource {
        override fun entries(term: String) = entries[term].orEmpty()
        override fun forms(form: String) = forms[form].orEmpty()
    }

    private fun entry(pos: String, vararg glosses: String, reading: String = "") =
        DictionaryEntry(reading, pos, glosses.toList())

    private fun find(word: String, language: Language, source: DictionarySource, sentence: String = word): WordDetails? =
        DictionaryLookup.find(word, WordCandidates.of(WordQuery(word, sentence), language), language, source)

    @Test
    fun `resolves an inflected form and names it`() {
        val source = FakeSource(
            mapOf("könyvtár" to listOf(entry("n", "library"))),
            mapOf("könyvtárban" to listOf(DictionaryForm("könyvtár", "singular inessive"))),
        )
        val details = find("Könyvtárban", Language.HUNGARIAN, source)!!
        assertEquals("könyvtár", details.lemma)
        assertEquals(listOf("library"), details.meanings)
        assertEquals("noun + singular inessive", details.pos)
    }

    @Test
    fun `names the lemma of meanings from other possible lemmas`() {
        val source = FakeSource(
            mapOf("megy" to listOf(entry("v", "to go")), "ment" to listOf(entry("v", "to save"))),
            mapOf("mentem" to listOf(DictionaryForm("megy", "past"), DictionaryForm("ment", "present"))),
        )
        val details = find("mentem", Language.HUNGARIAN, source)!!
        assertEquals("megy", details.lemma)
        assertEquals(listOf("to go", "ment: to save"), details.meanings)
    }

    @Test
    fun `replaces a reference to the lemma with its meaning`() {
        val source = FakeSource(
            mapOf(
                "食べた" to listOf(entry("v", "past tense form of 食べる (taberu); ate", reading = "たべた")),
                "食べる" to listOf(entry("v", "to eat", reading = "たべる")),
            ),
            mapOf("食べた" to listOf(DictionaryForm("食べる", "past"))),
        )
        val details = find("食べた", Language.JAPANESE, source)!!
        assertEquals("食べる", details.lemma)
        assertEquals("たべる", details.reading)
        assertEquals(listOf("to eat"), details.meanings)
    }

    @Test
    fun `keeps simplified characters as the dictionary form`() {
        val source = FakeSource(
            mapOf("圖書館" to listOf(entry("n", "library", reading = "túshūguǎn"))),
            mapOf("图书馆" to listOf(DictionaryForm("圖書館", "Simplified-Chinese"))),
        )
        val details = find("图书馆", Language.CHINESE, source)!!
        assertEquals("图书馆", details.lemma)
        assertEquals("noun", details.pos)
    }

    @Test
    fun `prefers entries that fit the analysis`() {
        val source = FakeSource(mapOf("배" to listOf(entry("v", "wrong"), entry("n", "pear"))))
        val candidates = listOf(WordCandidate("배", setOf("n"), "noun + 를 object particle"))
        val details = DictionaryLookup.find("배를", candidates, Language.KOREAN, source)!!
        assertEquals(listOf("pear"), details.meanings)
        assertEquals("noun + 를 object particle", details.pos)
    }

    @Test
    fun `finds words behind an apostrophe and Vietnamese compounds`() {
        val french = FakeSource(mapOf("homme" to listOf(entry("n", "man"))))
        assertEquals("homme", find("L’homme", Language.FRENCH, french)?.lemma)

        val vietnamese = FakeSource(mapOf("thư viện" to listOf(entry("n", "library")), "viện" to listOf(entry("n", "institute"))))
        assertEquals("thư viện", find("viện", Language.VIETNAMESE, vietnamese, "Tôi đến thư viện.")?.lemma)
    }

    @Test
    fun `returns null for an unknown word`() {
        assertNull(find("xyz", Language.GERMAN, FakeSource(emptyMap())))
    }
}
