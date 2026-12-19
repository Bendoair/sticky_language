package com.stickylanguage.shared.llm

import com.stickylanguage.shared.model.BreakdownResult
import com.stickylanguage.shared.model.Language
import com.stickylanguage.shared.model.LocalSentenceBreakdown
import com.stickylanguage.shared.model.SentenceBreakdown
import com.stickylanguage.shared.model.SentencePair
import com.stickylanguage.shared.model.TranslationResult
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BreakdownProgressTest {
    @Test
    fun splitForBreakdown_keeps_newlines_inside_a_sentence() {
        assertEquals(
            listOf("저는 도서관에 갑니다.", "그리고 책을 읽습니다."),
            SentenceChunker.splitForBreakdown("저는 도서관에\n갑니다. 그리고 책을 읽습니다."),
        )
    }

    @Test
    fun splitForBreakdown_splits_cjk_stops_without_following_space() {
        assertEquals(
            listOf("저는 학생입니다.", "다음 문장입니다."),
            SentenceChunker.splitForBreakdown("저는 학생입니다.다음 문장입니다."),
        )
        assertEquals(
            listOf("今日は晴れです。", "明日は雨です。"),
            SentenceChunker.splitForBreakdown("今日は晴れです。明日は雨です。"),
        )
    }

    @Test
    fun splitForBreakdown_keeps_an_unpunctuated_tail() {
        assertEquals(
            listOf("Hello.", "No stop here"),
            SentenceChunker.splitForBreakdown("Hello.\nNo stop here"),
        )
    }

    @Test
    fun splitForBreakdown_does_not_split_on_commas() {
        assertEquals(
            listOf("First, second, and third."),
            SentenceChunker.splitForBreakdown("First, second, and third."),
        )
    }

    @Test
    fun neighbors_skip_letterless_pieces_and_omit_missing_sides() {
        val parts = SentenceChunker.splitForBreakdown("가. ... 나. 다.")
        assertEquals(listOf("가.", "...", "나.", "다."), parts)
        assertEquals(null to "나.", SentenceChunker.breakdownNeighbors(parts, 0))
        assertEquals("가." to "다.", SentenceChunker.breakdownNeighbors(parts, 2))
        assertEquals("나." to null, SentenceChunker.breakdownNeighbors(parts, 3))
        assertEquals(null to null, SentenceChunker.breakdownNeighbors(listOf("혼자."), 0))
    }

    @Test
    fun mapper_fills_text_and_prefers_a_reused_translation() {
        val generated = LocalSentenceBreakdown(
            translation = "generated",
            subject = "저",
            verb = "입니다",
            objectOrComplement = "학생",
        )
        val mapped = generated.toSentenceBreakdown("저는 학생입니다.", reusedTranslation = "I am a student.")
        assertEquals("저는 학생입니다.", mapped.text)
        assertEquals("I am a student.", mapped.translation)
        assertEquals("저", mapped.subject)
        assertEquals("학생", mapped.objectOrComplement)
    }

    @Test
    fun reusedTranslation_joins_newline_split_translation_sentences() {
        val translation = TranslationResult(
            sourceText = "저는 도서관에\n갑니다.",
            translation = "I go to the library.",
            sentences = listOf(
                SentencePair("저는 도서관에", "I"),
                SentencePair("갑니다.", "go to the library."),
            ),
        )
        assertEquals(
            "I go to the library.",
            SentenceChunker.reusedTranslation("저는 도서관에 갑니다.", translation),
        )
    }

    @Test
    fun reusedTranslation_is_null_without_a_reliable_match() {
        val translation = TranslationResult(
            sourceText = "다른 문장.",
            translation = "Other.",
            sentences = listOf(SentencePair("다른 문장.", "Other.")),
        )
        assertNull(SentenceChunker.reusedTranslation("저는 학생입니다.", translation))
    }

    @Test
    fun progressive_emits_each_finished_sentence_in_order() = runTest {
        val calls = mutableListOf<Triple<String, String?, String?>>()
        val snapshots = SentenceChunker.breakdownEachSentenceProgressive(
            source = "가\n이어짐. 나.",
            learned = Language.KOREAN,
            explain = Language.ENGLISH,
            resumeFrom = null,
            translation = null,
        ) { sentence, previous, next, _ ->
            calls += Triple(sentence, previous, next)
            analysed(sentence)
        }.toList()

        assertEquals(
            listOf(
                Triple("가 이어짐.", null, "나."),
                Triple("나.", "가 이어짐.", null),
            ),
            calls,
        )
        assertEquals(listOf(1, 2), snapshots.map { it.sentences.size })
        assertEquals(listOf("가 이어짐.", "나."), snapshots.last().sentences.map { it.text })
        assertTrue(SentenceChunker.breakdownCovers(snapshots.last(), "가\n이어짐. 나."))
    }

    @Test
    fun progressive_skips_letterless_pieces_without_calling_the_model() = runTest {
        val calls = mutableListOf<String>()
        val result = SentenceChunker.breakdownEachSentenceProgressive(
            source = "가. ... 나.",
            learned = Language.KOREAN,
            explain = Language.ENGLISH,
            resumeFrom = null,
            translation = null,
        ) { sentence, _, _, _ ->
            calls += sentence
            analysed(sentence)
        }.toList().last()

        assertEquals(listOf("가.", "나."), calls)
        assertEquals(listOf("가.", "...", "나."), result.sentences.map { it.text })
        assertEquals("...", result.sentences[1].translation)
        assertTrue(result.sentences[1].subject.isBlank() && result.sentences[1].verb.isBlank())
    }

    @Test
    fun progressive_resume_only_analyses_the_missing_sentences() = runTest {
        val partial = BreakdownResult(
            sentences = listOf(analysed("가.")),
        )
        val calls = mutableListOf<String>()
        val snapshots = SentenceChunker.breakdownEachSentenceProgressive(
            source = "가. 나. 다.",
            learned = Language.KOREAN,
            explain = Language.ENGLISH,
            resumeFrom = partial,
            translation = null,
        ) { sentence, _, _, _ ->
            calls += sentence
            analysed(sentence)
        }.toList()

        assertEquals(listOf("나.", "다."), calls)
        assertEquals(listOf("가."), snapshots.first().sentences.map { it.text })
        assertEquals(listOf("가.", "나.", "다."), snapshots.last().sentences.map { it.text })
    }

    @Test
    fun progressive_resume_is_ignored_when_sentence_texts_differ() = runTest {
        val partial = BreakdownResult(sentences = listOf(analysed("가.")))
        val calls = mutableListOf<String>()
        SentenceChunker.breakdownEachSentenceProgressive(
            source = "다. 라.",
            learned = Language.KOREAN,
            explain = Language.ENGLISH,
            resumeFrom = partial,
            translation = null,
        ) { sentence, _, _, _ ->
            calls += sentence
            analysed(sentence)
        }.toList()
        assertEquals(listOf("다.", "라."), calls)
    }

    @Test
    fun progressive_passes_a_matching_reader_translation() = runTest {
        val translation = TranslationResult(
            sourceText = "가. 나.",
            translation = "A. B.",
            sentences = listOf(SentencePair("가.", "A."), SentencePair("나.", "B.")),
        )
        val reused = mutableListOf<String?>()
        SentenceChunker.breakdownEachSentenceProgressive(
            source = "가. 나.",
            learned = Language.KOREAN,
            explain = Language.ENGLISH,
            resumeFrom = null,
            translation = translation,
        ) { sentence, _, _, reusedTranslation ->
            reused += reusedTranslation
            analysed(sentence, reusedTranslation ?: "generated")
        }.toList()
        assertEquals(listOf("A.", "B."), reused)
    }

    @Test
    fun local_sentence_json_decodes_without_a_translation_field() {
        val decoded = LlmJson.decode(
            LocalSentenceBreakdown.serializer(),
            """{"subject":"저","verb":"입니다","object_or_complement":"학생","grammar_notes":""}""",
        )
        assertEquals("", decoded.translation)
        assertEquals("저", decoded.subject)
        assertEquals("학생", decoded.objectOrComplement)
        assertTrue(decoded.grammarNotes.isEmpty())
    }

    private fun analysed(text: String, translation: String = "T($text)") = SentenceBreakdown(
        text = text,
        translation = translation,
        subject = text,
        verb = "이다",
    )
}
