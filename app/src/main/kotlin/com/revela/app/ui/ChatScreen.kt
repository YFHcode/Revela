package com.revela.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.revela.app.R
import com.revela.insights.llm.QueryEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** The conversation; held above the screen so switching tabs does not lose it. */
class ChatSession(private val engine: QueryEngine, private val scope: CoroutineScope) {
    val turns = mutableStateListOf<QueryEngine.Turn>()
    var busy by mutableStateOf(false)
        private set

    fun ask(question: String) {
        if (busy || question.isBlank()) return
        val history = turns.toList()
        turns += QueryEngine.Turn("user", question.trim())
        busy = true
        scope.launch {
            try {
                turns += QueryEngine.Turn("assistant", engine.ask(history, question.trim()))
            } finally {
                busy = false
            }
        }
    }
}

private val EXAMPLES = listOf(
    "Which app grew the most this month?",
    "When do I first pick up my phone on weekends?",
    "How was last week different?",
)

/** L3 — ask questions over the summary tables. */
@Composable
fun ChatScreen(session: ChatSession, available: Boolean, onOpenSettings: () -> Unit) {
    var input by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()
    LaunchedEffect(session.turns.size) {
        if (session.turns.isNotEmpty()) listState.animateScrollToItem(session.turns.size)
    }

    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 16.dp)) {
        LazyColumn(
            state = listState,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            item { TabHeader("Ask") }
            if (!available) {
                item {
                    SectionCard("Ask about your own data") {
                        Text(
                            "This is the only part of Revela that uses the internet. It needs your own OpenAI " +
                                "key. Your question and summary numbers are sent; raw events, contacts and places are not.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = onOpenSettings) { Text("Set up in settings") }
                    }
                }
            } else if (session.turns.isEmpty()) {
                item {
                    Column {
                        Text("Try one of these", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        EXAMPLES.forEach { SuggestionChip(onClick = { session.ask(it) }, label = { Text(it) }) }
                    }
                }
            }
            items(session.turns) { Bubble(it) }
            if (session.busy) item { CircularProgressIndicator(Modifier.padding(8.dp).size(24.dp)) }
        }
        if (available) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    placeholder = { Text("Ask about your patterns") },
                    shape = RoundedCornerShape(24.dp),
                    maxLines = 4,
                    modifier = Modifier.weight(1f),
                )
                FilledIconButton(
                    onClick = {
                        session.ask(input)
                        input = ""
                    },
                    enabled = !session.busy && input.isNotBlank(),
                    modifier = Modifier.padding(start = 8.dp).size(48.dp),
                ) { Icon(painterResource(R.drawable.ic_send), contentDescription = "Send") }
            }
        }
    }
}

@Composable
private fun Bubble(turn: QueryEngine.Turn) {
    val mine = turn.role == "user"
    Box(Modifier.fillMaxWidth(), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
        Text(
            turn.text,
            style = MaterialTheme.typography.bodyLarge,
            color = if (mine) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .widthIn(max = 320.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(if (mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer)
                .padding(horizontal = 14.dp, vertical = 10.dp),
        )
    }
}
