package com.example.tvhub

import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * "Ask for something": ready-made requests made from your own habits and today's trends, and a mic button to say
 * your own. Picking one makes a row of matching titles from your Plex.
 */
object AskPrompts {
    data class Prompt(val text: String, val trending: Boolean = false)

    fun suggest(section: String?): List<Prompt> {
        val kind = when (section) { "movie" -> Ui.tr("movies"); "show" -> Ui.tr("shows"); else -> Ui.tr("movies and shows") }
        val plays = runCatching { Habits.plays() }.getOrDefault(emptyList())
            .filter { section == null || (if (section == "show") it.kind == "episode" else it.kind == "movie") }
        val finished = plays.filter { it.pct >= 85 }.reversed()
        val genres = finished.flatMap { it.genres }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }
            .ifEmpty { listOf("Crime", "Comedy", "Sci-Fi") }
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val december = java.util.Calendar.getInstance().get(java.util.Calendar.MONTH) == java.util.Calendar.DECEMBER
        val out = ArrayList<Prompt>()
        out += Prompt(Ui.tr("What's worth watching this week?"))
        finished.firstOrNull()?.let { p -> out += Prompt(Ui.tr("More like {0}").replace("{0}", p.show.ifEmpty { p.title })) }
        out += Prompt(Ui.tr("Find me top-rated {0} {1}").replace("{0}", genres[0].lowercase()).replace("{1}", kind))
        Trends.cached().take(2).forEach { t -> out += Prompt(Ui.tr("{0} and others like it").replace("{0}", t.title), trending = true) }
        if (hour >= 21 || hour < 4) out += Prompt(Ui.tr("Something short for late night"))
        if (december) out += Prompt(Ui.tr("Cozy holiday {0}").replace("{0}", kind), trending = true)
        genres.getOrNull(1)?.let { g -> out += Prompt(Ui.tr("Fan-favourite {0} {1}").replace("{0}", g.lowercase()).replace("{1}", kind)) }
        out += Prompt(Ui.tr("Hidden gems I haven't watched"))
        out += Prompt(Ui.tr("Feel-good {0} to unwind").replace("{0}", kind))
        out += Prompt(Ui.tr("Mind-bending {0} with big twists").replace("{0}", kind))
        return out.distinctBy { it.text.lowercase() }.take(10)
    }
}

@Composable
fun AskBar(section: String?, onAsk: (String) -> Unit) {
    val prompts = remember(section) { AskPrompts.suggest(section) }
    val voice = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let(onAsk)
    }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val tv = rememberIsTv()
    val edge = if (tv) 40.dp else 14.dp   // in line with the rows above and below
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(Ui.tr("Ask for something"), color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(start = edge, bottom = 8.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(horizontal = edge)) {
            item(key = "mic") {
                val shape = RoundedCornerShape(40.dp)
                Row(Modifier.height(72.dp).focusRing(shape).clip(shape)
                    .background(Brush.horizontalGradient(listOf(Color(0xFF3D2C8D), Color(0xFF1F6FEB))))
                    .clickable {
                        try {
                            voice.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                .putExtra(RecognizerIntent.EXTRA_PROMPT, Ui.tr("What do you feel like watching?")))
                        } catch (_: Exception) {
                            android.widget.Toast.makeText(ctx, Ui.tr("No voice input on this device. Pick a suggestion instead."), android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }.padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("🎙", fontSize = 22.sp)
                    Text(if (tv) Ui.tr("Press OK and say what you want") else Ui.tr("Tap and say what you want"), color = Color.White, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 12.dp))
                }
            }
            items(prompts.distinctBy { "p:" + it.text }, key = { "p:" + it.text }) { p ->
                val shape = RoundedCornerShape(14.dp)
                Column(Modifier.width(230.dp).height(72.dp).focusRing(shape).clip(shape).background(Color(0xFF1C2742))
                    .border(1.dp, Color(0x332F81F7), shape).clickable { onAsk(p.text) }.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.Center) {
                    if (p.trending) Text(Ui.tr("TRENDING"), color = Color(0xFF8AB4F8), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    Text(p.text, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}
