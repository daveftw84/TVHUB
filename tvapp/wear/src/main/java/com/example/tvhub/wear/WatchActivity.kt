package com.example.tvhub.wear

import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.material.*
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/**
 * TV Hub on your watch: say what to watch ("Sky News", "The Office", "Bluey on YouTube") and it plays
 * on your TV; plus play/pause, channel up/down and volume. Goes through TV Hub on your phone, which
 * finds the TV on your Wi-Fi.
 */
class WatchActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { WatchScreen() } }
    }

    @Composable
    private fun WatchScreen() {
        val scope = rememberCoroutineScope()
        var status by remember { mutableStateOf("Say what to watch") }
        fun send(path: String, text: String) = scope.launch {
            status = "Sending…"
            status = try {
                val nodes = Wearable.getNodeClient(this@WatchActivity).connectedNodes.await()
                if (nodes.isEmpty()) "Phone not connected"
                else { nodes.forEach { Wearable.getMessageClient(this@WatchActivity).sendMessage(it.id, path, text.toByteArray()).await() }; if (path == "/tvhub/voice") "▶ \"$text\"" else "✓" }
            } catch (e: Exception) { "Couldn't reach your phone" }
        }
        val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { send("/tvhub/voice", it) }
        }
        Scaffold(timeText = { TimeText() }) {
            ScalingLazyColumn(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                item {
                    Button(onClick = {
                        speech.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                            .putExtra(RecognizerIntent.EXTRA_PROMPT, "What should the TV play?"))
                    }, modifier = Modifier.size(ButtonDefaults.LargeButtonSize), colors = ButtonDefaults.buttonColors(backgroundColor = Color(0xFF3D7BFF))) {
                        Text("🎤")
                    }
                }
                item { Text(status, textAlign = TextAlign.Center, modifier = Modifier.padding(6.dp)) }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        CompactButton(onClick = { send("/tvhub/key", "channel_up") }) { Text("Ch▲") }
                        CompactButton(onClick = { send("/tvhub/key", "play_pause") }) { Text("⏯") }
                        CompactButton(onClick = { send("/tvhub/key", "channel_down") }) { Text("Ch▼") }
                    }
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        CompactButton(onClick = { send("/tvhub/key", "volume_down") }) { Text("🔉") }
                        CompactButton(onClick = { send("/tvhub/key", "back") }) { Text("↩") }
                        CompactButton(onClick = { send("/tvhub/key", "volume_up") }) { Text("🔊") }
                    }
                }
                item { Chip(onClick = { send("/tvhub/key", "home") }, label = { Text("TV Hub Home") }, colors = ChipDefaults.secondaryChipColors()) }
            }
        }
    }
}
