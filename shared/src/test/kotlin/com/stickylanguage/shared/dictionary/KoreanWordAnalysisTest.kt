package com.stickylanguage.shared.dictionary

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KoreanWordAnalysisTest {

    private fun candidates(vararg morphemes: Pair<String, String>) =
        KoreanWordAnalysis.candidates(morphemes.mapIndexed { i, (form, tag) -> Morpheme(form, tag, i) })

    @Test
    fun `separates a noun from its particle`() {
        val result = candidates("도서관" to "NNG", "에서" to "JKB").first()
        assertEquals("도서관", result.text)
        assertEquals("noun + 에서 adverbial particle", result.analysis)
    }

    @Test
    fun `adds 다 to verb stems, also irregular ones`() {
        assertEquals("먹다", candidates("먹" to "VV", "었" to "EP", "어요" to "EF").first().text)
        assertEquals("춥다", candidates("춥" to "VA-I", "어서" to "EC").first().text)
    }

    @Test
    fun `tries the derived verb before its noun`() {
        val result = candidates("공부" to "NNG", "하" to "XSV", "었" to "EP", "어요" to "EF").map { it.text }
        assertEquals(listOf("공부하다", "공부"), result)
    }

    @Test
    fun `tries a compound before its parts`() {
        assertEquals(
            listOf("한국사람", "한국", "사람"),
            candidates("한국" to "NNP", "사람" to "NNG", "은" to "JX").map { it.text },
        )
    }

    @Test
    fun `ignores punctuation and numbers`() {
        assertTrue(candidates("3" to "SN", "." to "SF").isEmpty())
    }
}
