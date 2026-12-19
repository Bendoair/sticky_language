package com.stickylanguage.app.ui.grammar

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.stickylanguage.app.data.session.SessionController
import com.stickylanguage.app.data.session.SessionState
import com.stickylanguage.app.data.settings.AppSettings
import com.stickylanguage.app.data.settings.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import javax.inject.Inject

data class GrammarUi(
    val session: SessionState = SessionState(),
    val settings: AppSettings = AppSettings(),
    val expanded: Set<Int> = setOf(0),
)

@HiltViewModel
class GrammarViewModel @Inject constructor(
    private val session: SessionController,
    settingsRepo: SettingsRepository,
) : ViewModel() {

    private val expanded = MutableStateFlow(setOf(0))

    val ui: StateFlow<GrammarUi> = combine(session.state, settingsRepo.settings, expanded) { s, settings, open ->
        GrammarUi(session = s, settings = settings, expanded = open)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), GrammarUi())

    init {
        // Opening this screen is the explicit "Grammar breakdown" action: fetch once if needed.
        session.requestBreakdown()
    }

    fun regenerate() = session.requestBreakdown(force = true)
    fun retry() = session.requestBreakdown()

    fun toggleSentence(index: Int) = expanded.update { open ->
        if (index in open) open - index else open + index
    }

    fun expandAll(count: Int) = expanded.update { (0 until count).toSet() }
    fun collapseAll() = expanded.update { emptySet() }
}
