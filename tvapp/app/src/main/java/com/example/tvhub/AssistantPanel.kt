package com.example.tvhub

import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Questions and the chat's buttons run here, not in the panel: closing it (or a button that closes it) doesn't cut them off. */
private val assistantScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)

/** The assistant: a chat panel over the app, with voice (the remote's or phone's mic) and quick ideas. */
@Composable
fun AssistantPanel() {
    val scope = assistantScope
    val first = remember { androidx.compose.ui.focus.FocusRequester() }
    // On a TV the remote starts in the panel (it stayed on the screen behind it).
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(150); runCatching { first.requestFocus() } }
    val tv = rememberIsTv()
    var text by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    fun ask(q: String) { if (q.isNotBlank()) { text = ""; scope.launch { Assistant.send(q) } } }
    val voice = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { ask(it) }
    }
    fun listen() = try {
        voice.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Ask TV Hub"))
    } catch (_: Exception) {}
    LaunchedEffect(Assistant.chat.size) { if (Assistant.chat.isNotEmpty()) listState.animateScrollToItem(Assistant.chat.size - 1) }
    BackHandler { Assistant.open = false }
    Box(Modifier.fillMaxSize().background(Color(0x99000000)).clickable(enabled = false) {}) {
        Column(Modifier.align(if (tv) Alignment.CenterEnd else Alignment.BottomCenter).fillMaxHeight(if (tv) 1f else 0.85f)
            .then(if (tv) Modifier.width(560.dp) else Modifier.fillMaxWidth())
            .clip(RoundedCornerShape(topStart = 20.dp, topEnd = if (tv) 0.dp else 20.dp, bottomStart = if (tv) 20.dp else 0.dp))
            .background(Brush.verticalGradient(listOf(Color(0xFF141a33), Color(0xFF0b1020)))).padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("✨ Ask TV Hub", fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleLarge, color = Color.White, modifier = Modifier.weight(1f))
                TextButton(onClick = { Assistant.clear() }, modifier = Modifier.focusRing(ButtonShape)) { Text("New chat") }
                TextButton(onClick = { Assistant.open = false }, modifier = Modifier.focusRing(ButtonShape)) { Text("✕") }
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
                if (Assistant.chat.isEmpty()) item {
                    Text(if (AiPicks.apiKey.isEmpty()) "Ask what channel a game is on, or add your Anthropic API key in Settings > App Behavior > AI for everything else."
                        else "Ask for anything: play something, find a game, make a playlist, start a party, or ask about a movie or actor.",
                        color = Color(0xFFAAB2C8))
                }
                items(Assistant.chat) { line ->
                    Box(Modifier.fillMaxWidth(), contentAlignment = if (line.fromUser) Alignment.CenterEnd else Alignment.CenterStart) {
                        Column {
                            Text(line.text, color = Color.White, modifier = Modifier.widthIn(max = 460.dp).clip(RoundedCornerShape(14.dp))
                                .background(if (line.fromUser) Color(0xFF3D5AFE) else Color(0xFF232a45)).padding(horizontal = 12.dp, vertical = 8.dp))
                            if (line.actions.isNotEmpty()) {
                                Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    line.actions.forEach { (label, go) ->
                                        TextButton(onClick = { scope.launch { runCatching { go() } } }, modifier = Modifier.focusRing(ButtonShape)) { Text(label) }
                                    }
                                }
                            }
                        }
                    }
                }
                if (Assistant.busy) item { Text("Thinking…", color = Color(0xFFAAB2C8)) }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(vertical = 6.dp)) {
                items(listOf("Let's binge The Boys", "What channel is the game on?", "Play every football game right now",
                    "Make me a playlist of every Disney movie and show, keep it updated", "Party mode: 90s hits, you're the DJ",
                    "What should I watch tonight?", "What did the kids watch today?")) { s ->
                    Text(s, color = Color.White, style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50)).background(Color(0x22FFFFFF))
                            .clickable { ask(s) }.padding(horizontal = 12.dp, vertical = 7.dp))
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { listen() }, modifier = Modifier.focusRequester(first).focusRing(ButtonShape)) { Text("🎤") }
                Spacer(Modifier.width(8.dp))
                OutlinedTextField(text, { text = it }, singleLine = true, placeholder = { Text("Ask or tell TV Hub…") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { ask(text) }),
                    modifier = Modifier.weight(1f).focusRing(RoundedCornerShape(8.dp)))
                Spacer(Modifier.width(8.dp))
                Button(enabled = !Assistant.busy && text.isNotBlank(), onClick = { ask(text) }, modifier = Modifier.focusRing(ButtonShape)) { Text("Send") }
            }
        }
    }
}
