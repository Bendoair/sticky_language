package com.stickylanguage.app.dictionary

import android.content.Context
import com.stickylanguage.shared.dictionary.KoreanWordAnalysis
import com.stickylanguage.shared.dictionary.Morpheme
import com.stickylanguage.shared.dictionary.WordCandidate
import com.stickylanguage.shared.model.WordQuery
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kr.pe.bab2min.Kiwi
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Splits Korean words into their dictionary form, particles and endings with Kiwi. Runs offline. */
@Singleton
class KoreanAnalyzer @Inject constructor(@ApplicationContext private val context: Context) {

    private val lock = Mutex()
    private var kiwi: Kiwi? = null

    private val modelDir: File get() = File(context.filesDir, "kiwi-model")

    val isInstalled: Boolean get() = modelDir.isDirectory

    /** Unpacks the downloaded model. It only counts as installed once every file is there. */
    suspend fun install(archive: File) = withContext(Dispatchers.IO) {
        val partial = File(context.filesDir, "kiwi-model.partial")
        partial.deleteRecursively()
        try {
            TarGz.extractFlat(archive, partial)
            lock.withLock {
                closeLocked()
                modelDir.deleteRecursively()
                check(partial.renameTo(modelDir)) { "Couldn't save the Korean analyser" }
            }
        } finally {
            partial.deleteRecursively()
        }
    }

    suspend fun delete() = withContext(Dispatchers.IO) {
        lock.withLock {
            closeLocked()
            modelDir.deleteRecursively()
        }
    }

    /** Frees the model's memory; the next look-up loads it again. */
    suspend fun unload() = withContext(Dispatchers.IO) { lock.withLock { closeLocked() } }

    /** Dictionary forms of the word, found from its whole sentence. Empty if the model isn't installed. */
    suspend fun candidates(query: WordQuery): List<WordCandidate> = withContext(Dispatchers.Default) {
        lock.withLock {
            if (!isInstalled) return@withLock emptyList()
            val analyzer = kiwi ?: Kiwi.init(modelDir.path).also { kiwi = it }
            val inSentence = query.sentence.indexOf(query.surface)
            val text = if (inSentence >= 0) query.sentence else query.surface
            val start = inSentence.coerceAtLeast(0)
            val span = start until start + query.surface.length
            val options = Kiwi.AnalyzeOption(MATCH_OPTIONS)
            val morphemes = analyzer.tokenize(text, options)
                .filter { it.position in span }
                .map { Morpheme(form = it.form, tag = Kiwi.POSTag.toString(it.tag), start = it.position) }
            KoreanWordAnalysis.candidates(morphemes)
        }
    }

    private fun closeLocked() {
        kiwi?.close()
        kiwi = null
    }

    private companion object {
        /**
         * Keeps derived words such as "공부하다" and "선생님" whole, as the dictionary lists them, and
         * writes endings with ordinary letters ("ㅂ니다") that every font can show.
         */
        val MATCH_OPTIONS =
            Kiwi.AnalyzeOption().match or Kiwi.Match.joinAffix or Kiwi.Match.compatibleJamo
    }
}
