package com.stickylanguage.app.dictionary

import android.content.Context
import com.stickylanguage.app.llm.local.MlKitTranslator
import com.stickylanguage.shared.model.Language
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

sealed interface DictionaryInstallState {
    data object Idle : DictionaryInstallState
    /** [percent] is null for steps that can't report progress. */
    data class Working(val step: String, val percent: Int?) : DictionaryInstallState
    data class Failed(val message: String) : DictionaryInstallState
}

/** What the dictionary for the chosen languages still needs. Everything works offline once complete. */
data class DictionaryStatus(
    val needsDictionary: Boolean,
    val needsKoreanAnalyzer: Boolean,
    /** ML Kit translates the English meanings when the explanation language isn't English. */
    val needsMeaningTranslation: Boolean,
    val downloadBytes: Long,
) {
    val isComplete: Boolean get() = !needsDictionary && !needsKoreanAnalyzer && !needsMeaningTranslation
}

/** Downloads everything offline word look-ups need. One installation runs at a time. */
@Singleton
class DictionaryInstaller @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: DictionaryStore,
    private val korean: KoreanAnalyzer,
    private val mlKit: MlKitTranslator,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null

    private val _state = MutableStateFlow<DictionaryInstallState>(DictionaryInstallState.Idle)
    val state: StateFlow<DictionaryInstallState> = _state.asStateFlow()

    private val _changes = MutableStateFlow(0)
    /** Changes whenever [status] may give a new answer. */
    val changes: StateFlow<Int> = _changes.asStateFlow()

    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(1, TimeUnit.MINUTES)
        .build()

    suspend fun status(learned: Language, explain: Language): DictionaryStatus {
        val pack = DictionaryCatalog.packFor(learned, explain)
        val needsDictionary = !store.isInstalled(pack)
        val needsKorean = learned == Language.KOREAN && !korean.isInstalled
        return DictionaryStatus(
            needsDictionary = needsDictionary,
            needsKoreanAnalyzer = needsKorean,
            needsMeaningTranslation = pack.meaningsIn != explain && !mlKit.isReady(pack.meaningsIn, explain),
            downloadBytes = (if (needsDictionary) pack.archives.sumOf { it.file.bytes } else 0L) +
                (if (needsKorean) DictionaryCatalog.kiwiModel.bytes else 0L),
        )
    }

    /** Gets whatever [status] reports as missing. Parts that finished are kept if a later one fails. */
    fun install(learned: Language, explain: Language) {
        if (job?.isActive == true) return
        job = scope.launch {
            try {
                val pack = DictionaryCatalog.packFor(learned, explain)
                val missing = status(learned, explain)
                if (missing.needsDictionary) installDictionary(pack)
                if (missing.needsKoreanAnalyzer) installKorean()
                if (missing.needsMeaningTranslation) {
                    _state.value = DictionaryInstallState.Working("Downloading ML Kit translation…", null)
                    mlKit.prepare(pack.meaningsIn, explain)
                }
                _state.value = DictionaryInstallState.Idle
            } catch (e: CancellationException) {
                _state.value = DictionaryInstallState.Idle
                throw e
            } catch (e: Exception) {
                _state.value = DictionaryInstallState.Failed(e.message ?: "Download failed")
            } finally {
                _changes.update { it + 1 }
            }
        }
    }

    fun cancel() {
        job?.cancel()
    }

    suspend fun delete(learned: Language, explain: Language) {
        store.delete(DictionaryCatalog.packFor(learned, explain))
        if (learned == Language.KOREAN) korean.delete()
        _changes.update { it + 1 }
    }

    private suspend fun installDictionary(pack: DictionaryPack) {
        val files = mutableListOf<File>()
        try {
            val archives = pack.archives.map { archive ->
                archive to download(archive.file, "Downloading dictionary…").also { files += it }
            }
            _state.value = DictionaryInstallState.Working("Preparing dictionary… This can take a few minutes.", null)
            store.install(pack, archives)
        } finally {
            files.forEach { it.delete() }
        }
    }

    private suspend fun installKorean() {
        val archive = download(DictionaryCatalog.kiwiModel, "Downloading Korean analyser…")
        try {
            _state.value = DictionaryInstallState.Working("Unpacking Korean analyser…", null)
            korean.install(archive)
        } finally {
            archive.delete()
        }
    }

    /** Downloads to the cache folder and checks the file. Nothing is left behind on failure. */
    private suspend fun download(file: RemoteFile, step: String): File = withContext(Dispatchers.IO) {
        val target = File(context.cacheDir, file.name)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            _state.value = DictionaryInstallState.Working(step, 0)
            http.newCall(Request.Builder().url(file.url).build()).execute().use { response ->
                if (!response.isSuccessful) throw IOException("Download failed (HTTP ${response.code})")
                val body = response.body ?: throw IOException("Download failed: empty response")
                target.outputStream().use { output ->
                    val input = body.byteStream()
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        downloaded += read
                        // Equal values are dropped, so this only emits when the percentage changes.
                        val percent = (downloaded * 100 / file.bytes).toInt().coerceAtMost(100)
                        _state.value = DictionaryInstallState.Working(step, percent)
                    }
                }
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            if (hash != file.sha256) throw IOException("The download was damaged. Please try again.")
            target
        } catch (e: Throwable) {
            target.delete()
            throw e
        }
    }
}
