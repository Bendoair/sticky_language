package com.stickylanguage.shared.dictionary

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Rows are shortened copies of real ones from the wty dictionaries. */
class YomitanTermParserTest {

    private fun parse(json: String) = YomitanTermParser.parse(Json.parseToJsonElement(json))

    @Test
    fun `reads meanings and romanization without examples`() {
        val row = parse(
            """["먹다","","v","v",0,[{"type":"structured-content","content":[
                {"tag":"div","content":[{"tag":"div","data":{"content":"preamble"},"content":[
                  {"tag":"details","data":{"content":"details-entry-Grammar"},"content":[
                    {"tag":"summary","data":{"content":"summary-entry"},"content":"Grammar"},
                    {"tag":"div","data":{"content":"Grammar-content"},"content":"먹다 • (meokda) (infinitive 먹어)"}]}]}]},
                {"tag":"ol","data":{"content":"glosses"},"lang":"en","content":[
                  {"tag":"li","content":[{"tag":"div","content":["to eat",
                    {"tag":"details","data":{"content":"details-entry-examples"},"content":[{"tag":"div","content":"to eat food"}]}]}]}]},
                {"tag":"div","data":{"content":"backlink"},"content":[{"tag":"a","href":"x","content":"Wiktionary"}]}]}],0,""]""",
        )
        assertEquals(DictionaryRow.Entry("먹다", DictionaryEntry("meokda", "v", listOf("to eat"))), row)
    }

    @Test
    fun `puts obsolete meanings last and skips sub-senses`() {
        val row = parse(
            """["word","","n fem","",0,[{"type":"structured-content","content":[
                {"tag":"ol","data":{"content":"glosses"},"content":[
                  {"tag":"li","content":[{"tag":"div","content":[
                    {"tag":"div","data":{"content":"tags"},"content":[{"tag":"span","title":"obsolete","content":"obs"}]},"old"]}]},
                  {"tag":"li","content":[{"tag":"div","content":["new"]},{"tag":"ul","content":[{"tag":"li","content":["sub"]}]}]}
                ]}]}],0,""]""",
        )
        assertEquals(DictionaryRow.Entry("word", DictionaryEntry("", "n", listOf("new", "old"))), row)
    }

    @Test
    fun `reads translation lists`() {
        val row = parse(
            """["run","","v","v",0,[{"type":"structured-content","content":{"tag":"div","content":[
                {"tag":"div","data":{"content":"sense-label"},"content":"to move quickly"},
                {"tag":"ul","data":{"content":"glossary"},"content":[{"tag":"li","content":"fut"},{"tag":"li","content":"szalad"}]}]}}],0,""]""",
        )
        assertEquals(DictionaryRow.Entry("run", DictionaryEntry("", "v", listOf("fut, szalad"))), row)
    }

    @Test
    fun `reads inflected forms without redirects`() {
        val row = parse("""["better","","non-lemma","",0,[["good",["comparative"]],["meilleur",["redirected from better"]]],0,""]""")
        assertEquals(DictionaryRow.Forms("better", listOf(DictionaryForm("good", "comparative"))), row)
    }

    @Test
    fun `skips rows without meanings`() {
        assertNull(parse("""["x","","n","",0,[],0,""]"""))
    }

    @Test
    fun `streams a whole bank`() {
        val bank = """[["went","","non-lemma","v",0,[["go",["preterite"]]],0,""],["x","","n","",0,["y"],0,""]]"""
        assertEquals(2, YomitanTermParser.readBank(bank.byteInputStream()).count())
    }
}
