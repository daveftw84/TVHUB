package com.example.tvhub

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Small pop-ups in the corner of the screen that don't stop what you're watching: the doorbell camera (when set to
 * "corner"), and score changes in games of your favorite teams. Back closes the one showing.
 */
object Alerts {
    data class Alert(val id: Long, val icon: String, val title: String, val text: String, val image: (() -> String)? = null, val seconds: Int = 10,
                     val action: (() -> Unit)? = null)

    var showing by mutableStateOf<Alert?>(null); private set
    private val queue = ArrayDeque<Alert>()
    private var next = 0L

    const val SCORES = "alerts_scores"

    fun post(icon: String, title: String, text: String, seconds: Int = 10, image: (() -> String)? = null, action: (() -> Unit)? = null) {
        val a = Alert(++next, icon, title, text, image, seconds, action)
        synchronized(queue) { if (showing == null) showing = a else queue.addLast(a) }
    }
    fun dismiss() { synchronized(queue) { showing = queue.removeFirstOrNull() } }

    /** OK on the remote (or a tap) while an alert with an action shows: does it. True when it did. */
    fun act(): Boolean {
        val a = showing?.action ?: return false
        dismiss(); a(); return true
    }

    /** Set by the app: jump to a game (its channels, or the Sports tab). */
    var jumpToGame: ((Espn.Match) -> Unit)? = null
    /** Set by the app: open the Sports tab. */
    var openSports: (() -> Unit)? = null

    // --- Scores of your favorite teams (Settings › Sports favorites) ---
    private var started = false
    private val lastScore = HashMap<String, String>()
    fun start(ctx: Context) {
        if (started) return
        started = true
        val prefs = AppPrefs(ctx)
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            while (true) {
                runCatching {
                    val favs = prefs.sportsFavorites.filter { it.isNotBlank() }
                    if (Opt.bool(SCORES, true) && favs.isNotEmpty() && AppVisible.foreground && !SportsCenter.spoilerFree) checkScores(favs)
                    if (Opt.bool(SportsCenter.CLOSE_ALERTS, true) && AppVisible.foreground && !Profiles.kids) checkClose(favs)
                }
                delay(45_000)
            }
        }
    }
    // --- Close games: any live game today in its last minutes within one score, or in overtime ---
    private val closeSeen = HashMap<String, String>()
    private fun checkClose(favs: List<String>) {
        val games = Espn.todayCached().values.flatten().flatMap { it.second }.filter { it.live }.distinctBy { it.id }
        for (m in games) {
            val why = SportsCenter.clutch(m) ?: continue
            // Once per game, and again if it goes to overtime.
            val stage = if (why.startsWith("Overtime")) "ot" else "late"
            if (closeSeen[m.id] == stage || (closeSeen[m.id] == "ot")) continue
            closeSeen[m.id] = stage
            val fav = SportsCenter.isFavorite(m, favs)
            post(if (fav) "⭐" else "🔥", (if (stage == "ot") "Overtime · " else "Close game · ") + m.league,
                "${m.title}\n${why.removePrefix("Overtime · ")}\n" + Ui.tr("Press OK to watch"), seconds = 15, action = jumpToGame?.let { j -> { j(m) } })
        }
    }

    private fun checkScores(favs: List<String>) {
        val games = Espn.todayCached().values.flatten().flatMap { it.second }
            .filter { m -> favs.any { f -> m.title.contains(f, true) || m.league.equals(f, true) } }
        for (m in games) {
            if (m.state == "pre") continue
            val now = "${m.away?.score ?: "-"}-${m.home?.score ?: "-"}|${m.state}"
            val was = lastScore.put(m.id, now)
            if (was == null || was == now) continue       // first look just remembers the score
            // Watching Live TV with game switching on: the kickoff banner already says it started.
            if (was.endsWith("|pre") && SportsCenter.watchingLive) continue
            val line = "${m.away?.short?.ifEmpty { null } ?: m.away?.name} ${m.away?.score ?: ""}  –  ${m.home?.short?.ifEmpty { null } ?: m.home?.name} ${m.home?.score ?: ""}"
            val title = when { m.ended -> "Final"; was.endsWith("|pre") -> "Started"; else -> "Score" } + " · " + m.league
            post(if (m.ended) "🏁" else "🏆", title, "$line\n${m.status}", seconds = 8)
        }
    }
}

@Composable
fun AlertsOverlay() {
    val a = Alerts.showing
    LaunchedEffect(a?.id) { if (a != null) { delay(a.seconds * 1000L); if (Alerts.showing?.id == a.id) Alerts.dismiss() } }
    if (a != null) BackHandler { Alerts.dismiss() }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(a?.id) { while (a?.image != null) { delay(2_000); tick++ } }
    val tv = rememberIsTv()
    Box(Modifier.fillMaxSize().padding(top = if (tv) 24.dp else 12.dp, end = if (tv) 24.dp else 12.dp, start = if (tv) 0.dp else 12.dp), contentAlignment = Alignment.TopEnd) {
        AnimatedVisibility(a != null, enter = slideInHorizontally { it } + fadeIn(), exit = slideOutHorizontally { it } + fadeOut()) {
            val al = a ?: return@AnimatedVisibility
            Column(Modifier.width(340.dp).clip(RoundedCornerShape(16.dp)).background(Color(0xFF15192A))
                .then(if (al.action != null) Modifier.clickable { Alerts.act() } else Modifier)) {
                al.image?.let { img ->
                    AsyncImage(model = img() + "?$tick", contentDescription = null, contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black))
                }
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(al.icon, fontSize = 26.sp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(al.title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        // The alerts are written for a remote; on a phone you tap.
                        Text(if (tv) al.text else al.text.replace(Ui.tr("Press OK"), Ui.tr("Tap")), color = Color(0xFFC9CEDC), fontSize = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        if (tv) Text(Ui.tr("Back to close"), color = Color(0x99FFFFFF), fontSize = 11.sp)
                    }
                    if (!tv) Text("✕", color = Color(0xCCFFFFFF), fontSize = 16.sp,
                        modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClickLabel = Ui.tr("Close")) { Alerts.dismiss() }.padding(12.dp))
                }
            }
        }
    }
}
