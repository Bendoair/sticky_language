package com.stickylanguage.app.ui.grammar

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.stickylanguage.app.llm.local.LocalEnginePhase
import com.stickylanguage.app.ui.components.DashedRule
import com.stickylanguage.app.ui.components.ErrorBanner
import com.stickylanguage.app.ui.components.SectionLabel
import com.stickylanguage.app.ui.components.StickyCard
import com.stickylanguage.app.ui.components.StickyIconButton
import com.stickylanguage.app.ui.components.StickyTextButton
import com.stickylanguage.app.ui.components.StickyTopBar
import com.stickylanguage.app.ui.components.stickyContentInsets
import com.stickylanguage.app.ui.theme.sticky
import com.stickylanguage.shared.llm.SentenceChunker
import com.stickylanguage.shared.model.SentenceBreakdown

@Composable
fun GrammarScreen(
    onBack: () -> Unit,
    viewModel: GrammarViewModel = hiltViewModel(),
) {
    val ui by viewModel.ui.collectAsStateWithLifecycle()

    val c = MaterialTheme.sticky
    val s = ui.session
    val breakdown = s.breakdown?.takeIf { !s.breakdownIsStale }
    val sentences = breakdown?.sentences.orEmpty()
    val totalSentences = SentenceChunker.splitForBreakdown(s.sourceText).size

    Scaffold(
        topBar = {
            StickyTopBar(
                title = "Grammar breakdown",
                onBack = onBack,
                actions = {
                    StickyIconButton(
                        Icons.Default.Refresh,
                        "Regenerate",
                        onClick = viewModel::regenerate,
                        enabled = !s.breakingDown && s.sourceText.isNotBlank(),
                    )
                },
            )
        },
        contentWindowInsets = stickyContentInsets(),
        containerColor = c.paper,
    ) { padding ->
        when {
            sentences.isNotEmpty() -> LazyColumn(
                Modifier.padding(padding).fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            ) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            "${sentences.size} sentence${if (sentences.size == 1) "" else "s"} · tap one to expand",
                            style = MaterialTheme.typography.bodyMedium,
                            color = c.mid,
                            modifier = Modifier.weight(1f),
                        )
                        StickyTextButton(
                            text = if (ui.expanded.size == sentences.size) "Collapse all" else "Expand all",
                            onClick = {
                                if (ui.expanded.size == sentences.size) viewModel.collapseAll() else viewModel.expandAll(sentences.size)
                            },
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                }
                itemsIndexed(sentences) { index, sentence ->
                    SentenceCard(
                        index = index,
                        sentence = sentence,
                        expanded = index in ui.expanded,
                        onToggle = { viewModel.toggleSentence(index) },
                    )
                    Spacer(Modifier.height(12.dp))
                }
                if (s.breakingDown) {
                    item {
                        AnalysingFooter(
                            localPhase = s.localPhase,
                            current = (sentences.size + 1).coerceAtMost(totalSentences.coerceAtLeast(1)),
                            total = totalSentences.coerceAtLeast(1),
                        )
                    }
                }
                if (s.breakdownError != null) {
                    item { ErrorBanner(s.breakdownError, onRetry = viewModel::retry) }
                }
            }

            s.breakingDown -> Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = c.ink, trackColor = c.fill)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        analysingLabel(s.localPhase),
                        style = MaterialTheme.typography.bodyMedium,
                        color = c.mid,
                    )
                }
            }

            s.breakdownError != null -> Box(Modifier.padding(padding).padding(16.dp)) {
                ErrorBanner(s.breakdownError, onRetry = viewModel::retry)
            }

            else -> Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No breakdown yet.", color = c.mid)
            }
        }
    }
}

private fun analysingLabel(phase: LocalEnginePhase): String = when (phase) {
    LocalEnginePhase.LoadingModel -> "Loading on-device model…"
    LocalEnginePhase.Generating -> "Analysing on-device…"
    else -> "Analysing sentences…"
}

@Composable
private fun AnalysingFooter(localPhase: LocalEnginePhase, current: Int, total: Int) {
    val c = MaterialTheme.sticky
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = c.ink, trackColor = c.fill)
        Spacer(Modifier.width(12.dp))
        Text(
            if (total > 1) "Analysing sentence $current of $total…" else analysingLabel(localPhase),
            style = MaterialTheme.typography.bodyMedium,
            color = c.mid,
        )
    }
}

/** Prototype `.sent`: 2dp border (3dp when open); open head turns yellow with a dashed rule. */
@Composable
private fun SentenceCard(
    index: Int,
    sentence: SentenceBreakdown,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val c = MaterialTheme.sticky
    StickyCard(
        borderWidth = if (expanded) 3.dp else 2.dp,
        contentPadding = PaddingValues(0.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(if (expanded) c.highlight else c.paper)
                    .clickable(onClick = onToggle)
                    .padding(14.dp),
                verticalAlignment = Alignment.Top,
            ) {
                val headFg = if (expanded) c.onHighlight else c.ink
                Box(
                    Modifier
                        .size(26.dp)
                        .border(2.dp, headFg, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("${index + 1}", style = MaterialTheme.typography.labelMedium, color = headFg)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(sentence.text, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = headFg)
                    Text(
                        sentence.translation,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (expanded) headFg.copy(alpha = 0.75f) else c.mid,
                    )
                }
                Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null, tint = headFg)
            }

            AnimatedVisibility(visible = expanded) {
                Column {
                    DashedRule(color = c.ink)
                    Column(Modifier.padding(14.dp)) {
                        RoleRow("Subject", sentence.subject)
                        RoleRow("Verb", sentence.verb)
                        RoleRow("Object or complement", sentence.objectOrComplement)
                        if (sentence.grammarNotes.isNotBlank()) {
                            Spacer(Modifier.height(10.dp))
                            SectionLabel("Grammar notes")
                            Spacer(Modifier.height(6.dp))
                            Text(sentence.grammarNotes, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RoleRow(label: String, value: String) {
    if (value.isBlank()) return
    val c = MaterialTheme.sticky
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = c.mid, modifier = Modifier.width(148.dp))
        Text(value, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
    }
}
