package com.stickylanguage.app.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.stickylanguage.app.anki.AnkiDroidApi
import com.stickylanguage.app.data.settings.AppSettings
import com.stickylanguage.app.data.settings.SettingsRepository
import com.stickylanguage.app.data.settings.ThemeMode
import com.stickylanguage.app.dictionary.DictionaryInstallState
import com.stickylanguage.app.dictionary.DictionaryInstaller
import com.stickylanguage.app.dictionary.DictionaryStatus
import com.stickylanguage.app.llm.local.LocalLlmBackend
import com.stickylanguage.app.llm.local.ModelCatalog
import com.stickylanguage.app.llm.local.ModelDownloadState
import com.stickylanguage.app.llm.local.ModelDownloader
import com.stickylanguage.app.llm.local.ModelSpec
import com.stickylanguage.app.llm.local.ModelStore
import com.stickylanguage.shared.anki.AnkiNoteType
import com.stickylanguage.shared.anki.ExportTarget
import com.stickylanguage.shared.llm.LlmProvider
import com.stickylanguage.shared.model.Language
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class LocalModelRow(
    val spec: ModelSpec,
    val downloaded: Boolean,
    val selected: Boolean,
    val ramOk: Boolean,
    /** Selected app languages this model doesn't support. While non-empty, the model can't be picked. */
    val unsupportedLanguages: List<Language>,
)

data class SettingsUiState(
    val settings: AppSettings = AppSettings(),
    /** The active on-device model, when it supports only some languages; it limits the language pickers. */
    val languageLimit: ModelSpec? = null,
    val localModels: List<LocalModelRow> = emptyList(),
    val download: ModelDownloadState = ModelDownloadState.Idle,
    val deviceRamMb: Int = 0,
    val freeStorageLabel: String = "",
    /** Null until it has been checked. */
    val dictionary: DictionaryStatus? = null,
    val dictionaryInstall: DictionaryInstallState = DictionaryInstallState.Idle,
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repo: SettingsRepository,
    private val ankiDroid: AnkiDroidApi,
    private val store: ModelStore,
    private val downloader: ModelDownloader,
    private val localBackend: LocalLlmBackend,
    private val dictionaryInstaller: DictionaryInstaller,
) : ViewModel() {

    /** Starts with null, so the rest of the screen doesn't wait for the check. */
    private val dictionaryStatus: Flow<DictionaryStatus?> =
        combine<AppSettings, Int, DictionaryStatus?>(repo.settings, dictionaryInstaller.changes) { settings, _ ->
            dictionaryInstaller.status(settings.learned, settings.explanation)
        }.onStart { emit(null) }

    val ui: StateFlow<SettingsUiState> = combine(
        repo.settings,
        downloader.state,
        dictionaryStatus,
        dictionaryInstaller.state,
    ) { settings, download, dictionary, dictionaryInstall ->
        val selectedLanguages = listOf(settings.learned, settings.explanation).distinct()
        SettingsUiState(
            settings = settings,
            languageLimit = settings.languageLimit(),
            localModels = ModelCatalog.all.map { spec ->
                LocalModelRow(
                    spec = spec,
                    downloaded = store.isReady(spec),
                    selected = settings.localModelId == spec.id,
                    ramOk = store.meetsRam(spec),
                    unsupportedLanguages = selectedLanguages.filterNot(spec::supports),
                )
            },
            download = download,
            deviceRamMb = store.deviceRamMb(),
            freeStorageLabel = formatBytes(store.freeBytes()),
            dictionary = dictionary,
            dictionaryInstall = dictionaryInstall,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUiState())

    /** Convenience for screens that still want plain settings. */
    val settings: StateFlow<AppSettings> =
        repo.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

    val ankiDroidInstalled: Boolean get() = ankiDroid.isInstalled()

    // The pickers disable unsupported languages; these checks only guard against a stale UI.
    fun setLearned(l: Language) = launch {
        if (repo.current().languageLimit()?.supports(l) != false) repo.setLearned(l)
    }

    fun setExplanation(l: Language) = launch {
        if (repo.current().languageLimit()?.supports(l) != false) repo.setExplanation(l)
    }
    fun setApiKey(v: String) = launch { repo.setApiKeyOverride(v) }
    fun setBaseUrl(v: String) = launch { repo.setBaseUrlOverride(v) }
    fun setModel(v: String) = launch { repo.setModelOverride(v) }
    fun setDeck(v: String) = launch { repo.setAnkiDeck(v) }
    fun setNoteType(t: AnkiNoteType) = launch { repo.setAnkiNoteType(t) }
    fun setIncludeSentence(v: Boolean) = launch { repo.setAnkiIncludeSentence(v) }
    fun setExportTarget(t: ExportTarget) = launch { repo.setAnkiExportTarget(t) }
    fun setTheme(m: ThemeMode) = launch { repo.setThemeMode(m) }
    fun setShowReading(v: Boolean) = launch { repo.setShowReading(v) }

    fun setProvider(provider: LlmProvider) = launch {
        val previous = repo.current().llmProvider
        repo.setLlmProvider(provider)
        if (previous == LlmProvider.LOCAL && provider == LlmProvider.CLOUD) {
            localBackend.unload()
        }
    }

    fun setUseMlKitTranslation(v: Boolean) = launch { repo.setUseMlKitTranslation(v) }

    fun selectLocalModel(id: String) = launch {
        val current = repo.current()
        val spec = ModelCatalog.byId(id) ?: return@launch
        // Blocked while the chosen languages aren't supported; the card says which ones.
        if (!spec.supports(current.learned) || !spec.supports(current.explanation)) return@launch
        val previous = current.localModelId
        repo.setLocalModelId(id)
        if (previous != id && repo.current().llmProvider == LlmProvider.LOCAL) {
            localBackend.unload()
        }
    }

    fun installDictionary() = launch {
        val s = repo.current()
        dictionaryInstaller.install(s.learned, s.explanation)
    }

    fun cancelDictionaryInstall() = dictionaryInstaller.cancel()

    fun deleteDictionary() = launch {
        val s = repo.current()
        dictionaryInstaller.delete(s.learned, s.explanation)
    }

    fun downloadModel(spec: ModelSpec) = downloader.download(spec)
    fun cancelDownload() = downloader.cancel()
    fun deleteModel(spec: ModelSpec) = launch {
        val selected = repo.current().localModelId == spec.id
        downloader.delete(spec)
        if (selected) localBackend.unload()
    }

    /** The on-device model whose language limits apply right now, or null when every language is allowed. */
    private fun AppSettings.languageLimit(): ModelSpec? =
        if (llmProvider != LlmProvider.LOCAL) null
        else ModelCatalog.byId(localModelId)?.takeIf { it.supportedLanguageCodes != null }

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "—"
        val gb = bytes / (1024.0 * 1024.0 * 1024.0)
        return if (gb >= 1.0) String.format("%.1f GB free", gb) else String.format("%.0f MB free", bytes / (1024.0 * 1024.0))
    }
}
