package com.stickylanguage.shared.llm

import com.stickylanguage.shared.model.BreakdownResult
import com.stickylanguage.shared.model.Language
import com.stickylanguage.shared.model.SentenceBreakdown
import com.stickylanguage.shared.model.SentencePair
import com.stickylanguage.shared.model.TranslationResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Splits OCR / typed source into sentence-sized chunks. Translation sends one LLM call per
 * chunk; on-device breakdowns do too, as local models can't reliably emit a huge JSON blob.
 */
object SentenceChunker {
    private val splitter = Regex("""(?<=[.!?。！？…])\s+|\n+""")
    private val sentenceStops = setOf('.', '!', '?', '。', '！', '？', '…')
    private val whitespace = Regex("""\s+""")

    /** The delimiters around the text in the translate prompts, which models sometimes copy. */
    private val promptMarkers = Regex("<<<|>>>")

    fun split(text: String): List<String> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        val parts = splitter.split(trimmed).map { it.trim() }.filter { it.isNotEmpty() }
        return parts.ifEmpty { listOf(trimmed) }
    }

    /**
     * Grammar units: split only after sentence stops, never on newlines.
     * Newlines inside a unit become spaces so a wrapped clause stays one sentence.
     */
    fun splitForBreakdown(text: String): List<String> {
        val normalized = whitespace.replace(text.trim(), " ").trim()
        if (normalized.isEmpty()) return emptyList()
        val parts = mutableListOf<String>()
        val current = StringBuilder()
        var i = 0
        while (i < normalized.length) {
            val ch = normalized[i]
            current.append(ch)
            if (ch in sentenceStops) {
                while (i + 1 < normalized.length && normalized[i + 1] in sentenceStops) {
                    i++
                    current.append(normalized[i])
                }
                val piece = current.toString().trim()
                if (piece.isNotEmpty()) parts += piece
                current.clear()
                while (i + 1 < normalized.length && normalized[i + 1].isWhitespace()) i++
            }
            i++
        }
        val tail = current.toString().trim()
        if (tail.isNotEmpty()) parts += tail
        return parts.ifEmpty { listOf(normalized) }
    }

    /** True when [result] already has every grammar unit of [source]. */
    fun breakdownCovers(result: BreakdownResult, source: String): Boolean =
        result.sentences.map { it.text } == splitForBreakdown(source)

    /** Chunk when there is more than one sentence or the text is long. */
    fun shouldChunk(text: String, charThreshold: Int = 180): Boolean {
        val parts = split(text)
        return parts.size > 1 || text.length > charThreshold
    }

    /**
     * Translates [source] one sentence at a time, pairing each result with its sentence, and returns
     * the complete result. See [translateEachSentenceProgressive] for the arguments.
     */
    suspend fun translateEachSentence(
        source: String,
        learned: Language,
        explain: Language,
        contextSentences: Int,
        concurrency: Int,
        translateSentence: suspend (sentence: String, previous: List<String>) -> String,
    ): TranslationResult =
        translateEachSentenceProgressive(source, learned, explain, contextSentences, concurrency, null, translateSentence)
            .last()

    /**
     * Translates [source] one sentence at a time, pairing each result with its sentence.
     *
     * Emits a snapshot right away in which sentences still to translate have a null translation,
     * then a new snapshot each time one finishes, in the order they finish. The last emission is complete.
     * [translateSentence] receives the sentence and up to [contextSentences] sentences before it,
     * with at most [concurrency] calls running at once. If one call fails, the others are cancelled
     * and the flow throws; the snapshots already emitted keep the finished sentences.
     *
     * Translations in [resumeFrom] are reused, and not requested again, when it was made for the same
     * [source] and split into the same sentences; otherwise it is ignored.
     */
    fun translateEachSentenceProgressive(
        source: String,
        learned: Language,
        explain: Language,
        contextSentences: Int,
        concurrency: Int,
        resumeFrom: TranslationResult?,
        translateSentence: suspend (sentence: String, previous: List<String>) -> String,
    ): Flow<TranslationResult> {
        val parts = split(source)
        val reusable = resumeFrom
            ?.takeIf { it.sourceText == source && it.sentences.map(SentencePair::text) == parts }
            ?.sentences
        // Pieces without letters, such as "..." or OCR noise like "12 345.", are kept as they are:
        // models tend to echo the prompt or comment that the text makes no sense.
        val initial: List<String?> = parts.mapIndexed { index, sentence ->
            if (!hasLetters(sentence)) sentence else reusable?.get(index)?.translation
        }
        val pending = initial.indices.filter { initial[it] == null }

        return channelFlow {
            val permits = Semaphore(concurrency)
            for (index in pending) {
                val previous = parts.subList(0, index).filter(::hasLetters).takeLast(contextSentences)
                launch {
                    permits.withPermit {
                        val text = translateSentence(parts[index], previous).replace(promptMarkers, "").trim()
                        send(index to text)
                    }
                }
            }
        }
            .runningFold(initial) { translations, (index, text) ->
                translations.toMutableList().apply { set(index, text) }
            }
            .map { translations ->
                TranslationResult(
                    sourceLanguage = learned.code,
                    explanationLanguage = explain.code,
                    sourceText = source,
                    translation = translations.filterNotNull().joinToString(" "),
                    sentences = parts.zip(translations) { text, translation -> SentencePair(text, translation) },
                )
            }
    }

    /** Digits alone don't count: numbers need no translation, and the model only comments on them. */
    internal fun hasLetters(text: String): Boolean = text.any { it.isLetter() }

    /** Previous and next letter-bearing grammar units around [index], skipping letterless pieces. */
    fun breakdownNeighbors(parts: List<String>, index: Int): Pair<String?, String?> {
        val previous = parts.subList(0, index).lastOrNull(::hasLetters)
        val next = parts.subList(index + 1, parts.size).firstOrNull(::hasLetters)
        return previous to next
    }

    /**
     * Reuses a Reader translation when it matches [sentence], including when translation
     * split on newlines and several consecutive translated sentences cover this grammar unit.
     */
    fun reusedTranslation(sentence: String, translation: TranslationResult?): String? {
        if (translation == null || !translation.isComplete) return null
        val target = whitespace.replace(sentence, " ").trim()
        val parts = translation.sentences
        for (start in parts.indices) {
            val joinedSource = StringBuilder()
            val joinedTranslation = StringBuilder()
            for (end in start until parts.size) {
                val piece = parts[end]
                val pieceTranslation = piece.translation ?: return@reusedTranslation null
                if (joinedSource.isNotEmpty()) joinedSource.append(' ')
                if (joinedTranslation.isNotEmpty()) joinedTranslation.append(' ')
                joinedSource.append(whitespace.replace(piece.text, " ").trim())
                joinedTranslation.append(pieceTranslation.trim())
                val current = joinedSource.toString()
                if (current == target) return joinedTranslation.toString().ifBlank { null }
                if (current.length >= target.length || !target.startsWith("$current ")) break
            }
        }
        return null
    }

    /**
     * Breaks [source] down one grammar sentence at a time and emits a growing [BreakdownResult]
     * after each finished sentence. The last emission covers every unit.
     *
     * [analyse] receives the sentence, previous/next letter-bearing neighbors, and a reused
     * translation when one matches. Letterless pieces skip [analyse]. [resumeFrom] is reused
     * when its sentence texts are a prefix of the current split.
     */
    fun breakdownEachSentenceProgressive(
        source: String,
        learned: Language,
        explain: Language,
        resumeFrom: BreakdownResult?,
        translation: TranslationResult?,
        analyse: suspend (sentence: String, previous: String?, next: String?, reusedTranslation: String?) -> SentenceBreakdown,
    ): Flow<BreakdownResult> = flow {
        val parts = splitForBreakdown(source)
        val reusable = resumeFrom?.sentences?.takeIf { resumed ->
            resumed.isNotEmpty() &&
                resumed.size <= parts.size &&
                resumed.map(SentenceBreakdown::text) == parts.take(resumed.size) &&
                resumed.all { it.subject.isNotBlank() || it.verb.isNotBlank() || !hasLetters(it.text) }
        }.orEmpty()
        val assembled = mutableListOf<SentenceBreakdown>()
        fun snapshot() = BreakdownResult(
            sourceLanguage = learned.code,
            explanationLanguage = explain.code,
            sentences = assembled.toList(),
        )
        for (index in parts.indices) {
            val sentence = parts[index]
            val existing = reusable.getOrNull(index)
            val breakdown = when {
                existing != null -> existing
                !hasLetters(sentence) -> SentenceBreakdown(text = sentence, translation = sentence)
                else -> {
                    val (previous, next) = breakdownNeighbors(parts, index)
                    analyse(sentence, previous, next, reusedTranslation(sentence, translation))
                        .copy(text = sentence)
                }
            }
            assembled += breakdown
            emit(snapshot())
        }
    }

    fun mergeBreakdowns(
        learned: Language,
        explain: Language,
        parts: List<BreakdownResult>,
    ): BreakdownResult {
        val sentences = mutableListOf<SentenceBreakdown>()
        for (part in parts) sentences += part.sentences
        return BreakdownResult(
            sourceLanguage = learned.code,
            explanationLanguage = explain.code,
            sentences = sentences,
        )
    }
}
