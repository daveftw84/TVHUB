package com.example.tvhub

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Subtitles from the internet for Plex movies and episodes (OpenSubtitles, SubDL, YIFY Subtitles, Addic7ed),
 * through your TV Hub server. Added automatically when the video has none in your language (Spanish in
 * Spanish mode), or picked from the player's ⋯ > Subtitles online.
 */
object OnlineSubs {
    /** The language wanted now: Spanish in Spanish mode, else your subtitle language. */
    fun wanted(prefs: AppPrefs): String = if (LangMode.on) LangMode.lang else prefs.subtitleLang.ifBlank { "en" }.take(2)

    suspend fun search(vm: PlexViewModel, media: PlexItem, lang: String): List<HubServer.Sub> {
        val token = vm.plexAccountToken() ?: throw IllegalStateException("Sign in to Plex first.")
        val (imdb, tmdb) = vm.externalIds(media)
        val title = if (media.type == "episode") media.showTitle ?: media.title else media.title
        return withContext(Dispatchers.IO) { HubServer.searchSubs(token, imdb, tmdb, title, media.year, if (media.type == "episode") media.season else 0, media.index, lang) }
    }

    /** Downloads [sub] and adds it to the playing video, keeping the position. */
    suspend fun add(ctx: android.content.Context, vm: PlexViewModel, player: ExoPlayer, sub: HubServer.Sub) {
        val token = vm.plexAccountToken() ?: return
        val file = withContext(Dispatchers.IO) { HubServer.downloadSub(ctx, token, sub) }
        val mime = when (file.extension) { "vtt" -> MimeTypes.TEXT_VTT; "ass" -> MimeTypes.TEXT_SSA; else -> MimeTypes.APPLICATION_SUBRIP }
        val cur = player.currentMediaItem ?: return
        val subs = cur.localConfiguration?.subtitleConfigurations.orEmpty() + MediaItem.SubtitleConfiguration.Builder(android.net.Uri.fromFile(file))
            .setMimeType(mime).setLanguage(sub.lang).setLabel("${sub.provider}: ${sub.name}".take(60))
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()
        val pos = player.currentPosition
        val playing = player.playWhenReady
        player.setMediaItem(cur.buildUpon().setSubtitleConfigurations(subs).build(), pos)
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setPreferredTextLanguage(sub.lang).build()
        player.prepare()
        player.playWhenReady = playing
    }

    /** Adds a subtitle file that's already on the device. */
    fun addFile(player: ExoPlayer, file: java.io.File, lang: String, label: String) {
        val mime = if (file.extension == "vtt") MimeTypes.TEXT_VTT else MimeTypes.APPLICATION_SUBRIP
        val cur = player.currentMediaItem ?: return
        val subs = cur.localConfiguration?.subtitleConfigurations.orEmpty() + MediaItem.SubtitleConfiguration.Builder(android.net.Uri.fromFile(file))
            .setMimeType(mime).setLanguage(lang).setLabel(label).setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()
        val pos = player.currentPosition
        val playing = player.playWhenReady
        player.setMediaItem(cur.buildUpon().setSubtitleConfigurations(subs).build(), pos)
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).setPreferredTextLanguage(lang).build()
        player.prepare()
        player.playWhenReady = playing
    }

    private fun hasText(player: ExoPlayer, lang: String) = player.currentTracks.groups.any { g ->
        g.type == C.TRACK_TYPE_TEXT && (0 until g.length).any { g.getTrackFormat(it).language?.startsWith(lang, true) == true }
    }

    /** Automatic: once the video's own tracks are known, add the best online subtitle if none is in the wanted language. */
    suspend fun auto(ctx: android.content.Context, vm: PlexViewModel, player: ExoPlayer, media: PlexItem, prefs: AppPrefs) {
        if (!HubServer.configured || media.type !in setOf("movie", "episode")) return
        val lang = wanted(prefs)
        val needed = (LangMode.on && !LangMode.audioInMode) || prefs.subtitleMode == "always"
        if (!needed) return
        repeat(20) { if (player.currentTracks.groups.isNotEmpty()) return@repeat; delay(500) }
        delay(1500)
        if (LangMode.on && LangMode.audioInMode) return
        if (hasText(player, lang)) return
        val best = runCatching { search(vm, media, lang) }.getOrNull()?.firstOrNull { !it.hearingImpaired }
        if (best != null) { runCatching { add(ctx, vm, player, best) }; return }
        // None in the wanted language: translate the English ones with Claude (on the device, with the user's key).
        if (!ClaudeTranslate.forFiles || lang == "en") return
        val en = runCatching { search(vm, media, "en") }.getOrNull()?.firstOrNull { !it.hearingImpaired } ?: return
        val token = vm.plexAccountToken() ?: return
        val file = withContext(Dispatchers.IO) {
            runCatching { HubServer.downloadSub(ctx, token, en) }.getOrNull()?.takeIf { it.extension != "ass" }?.let { ClaudeTranslate.file(it, lang) }
        } ?: return
        addFile(player, file, lang, "AI (Claude) · " + java.util.Locale.forLanguageTag(lang).displayLanguage)
    }
}

/** ⋯ > Subtitles online: results from every provider, in your language (or another). */
@Composable
fun OnlineSubsDialog(vm: PlexViewModel, media: PlexItem, player: ExoPlayer, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { AppPrefs(ctx) }
    var lang by remember { mutableStateOf(OnlineSubs.wanted(prefs)) }
    var results by remember { mutableStateOf<List<HubServer.Sub>?>(null) }
    var msg by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(lang) {
        results = null; msg = null
        if (!HubServer.configured) { msg = "Set your TV Hub server in Settings > Network to search subtitles online."; results = emptyList(); return@LaunchedEffect }
        results = runCatching { OnlineSubs.search(vm, media, lang) }.onFailure { msg = it.message }.getOrDefault(emptyList())
    }
    Dialog(onDismissRequest = onClose) {
        Column(Modifier.clip(RoundedCornerShape(16.dp)).background(Color(0xFF1C1C1E)).padding(18.dp).widthIn(max = 560.dp)) {
            Text("Subtitles online", color = Color.White, fontWeight = FontWeight.Bold)
            Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                (listOfNotNull(LangMode.lang.takeIf { LangMode.on && it != "es" }?.let { it to it.uppercase() }) + listOf("es" to "Español", "en" to "English", "fr" to "Français", "pt" to "Português")).forEach { (c, l) ->
                    Text(l, color = if (c == lang) Color(0xFF0A0A0A) else Color.White, modifier = Modifier.focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50))
                        .background(if (c == lang) Color.White else Color(0x33FFFFFF)).clickable { lang = c }.padding(horizontal = 12.dp, vertical = 6.dp))
                }
            }
            msg?.let { Text(it, color = Color(0xFFBBBBBB)) }
            val r = results
            if (r == null) Text("Searching OpenSubtitles, SubDL, YIFY and Addic7ed…", color = Color(0xFFBBBBBB))
            else if (r.isEmpty() && msg == null) Text("Nothing found in this language.", color = Color(0xFFBBBBBB))
            else LazyColumn(Modifier.heightIn(max = 380.dp)) {
                items(r) { s ->
                    Row(Modifier.fillMaxWidth().focusRing(RoundedCornerShape(10.dp)).clip(RoundedCornerShape(10.dp)).clickable {
                        msg = "Adding…"
                        scope.launch { runCatching { OnlineSubs.add(ctx, vm, player, s) }.onSuccess { onClose() }.onFailure { msg = it.message } }
                    }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(s.provider, color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.width(110.dp))
                        Text(s.name + if (s.hearingImpaired) " (CC)" else "", color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
