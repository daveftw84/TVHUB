package com.example.tvhub

import android.app.Application
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

class LiveViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = AppPrefs(app)
    private val shift = TimeShift(app)      // pause and rewind live TV (before the player: it reads through it)
    val player: ExoPlayer = buildPlayer(app).also { RingDoor.track(it); VoiceControl.track(it); PlayerExtras.track(it) }

    /** The Live TV player, built with Settings > Playback: buffer size, real-time streams, user agent, captions. */
    private fun buildPlayer(app: Application): ExoPlayer {
        Opt.init(app)
        // "Default" picks for the device: a smaller buffer on a Fire TV Stick (less memory), bigger on a Shield.
        val buffer = Opt.str("buffer_size", "default").let { b ->
            if (b != "default") b else when (BuiltinCores.tier(app)) { "low" -> "s"; "high" -> "big"; else -> "default" }
        }
        val realtime = Opt.bool("realtime_live", false)
        val (minMs, maxMs, startMs) = when {
            realtime -> Triple(1_000, 8_000, 500)
            buffer == "xs" -> Triple(2_000, 10_000, 1_000)
            buffer == "s" -> Triple(8_000, 25_000, 1_500)
            buffer == "big" -> Triple(30_000, 90_000, 3_000)
            buffer == "xl" -> Triple(60_000, 180_000, 5_000)
            else -> Triple(15_000, 50_000, 2_500)
        }
        val load = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(minMs, maxMs, startMs, startMs * 2).build()
        val ua = Opt.str("user_agent", "").ifBlank { USER_AGENT }
        // Kept-alive connections (and Cloudflare DNS when it's on, Settings > Network) for faster channel changes.
        val sources = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(app)
            .setDataSourceFactory(shift.wrap(androidx.media3.datasource.DefaultDataSource.Factory(app, Net.dataSource(ua)), ua))
        if (realtime) sources.setLiveTargetOffsetMs(2_000)
        val renderers = androidx.media3.exoplayer.DefaultRenderersFactory(app).setEnableDecoderFallback(true)
            .setExtensionRendererMode(androidx.media3.exoplayer.DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
        // Settings > Player Behavior > Video decoder: software first fixes some streams that stutter on cheap TV boxes.
        if (Opt.str("video_decoder", "hw") == "sw") renderers.setMediaCodecSelector { mime, secure, tunneling ->
            androidx.media3.exoplayer.mediacodec.MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)
                .sortedBy { if (it.softwareOnly) 0 else 1 }
        }
        // Tunneled playback: video goes straight to the TV's video hardware (smoother on Shield / Fire TV).
        val selector = androidx.media3.exoplayer.trackselection.DefaultTrackSelector(app).apply {
            parameters = buildUponParameters().setTunnelingEnabled(Opt.bool("tunneling", false) && !Upscale.on).build()
        }
        return ExoPlayer.Builder(app, renderers).setLoadControl(load).setMediaSourceFactory(sources).setTrackSelector(selector).build().apply {
            // Settings > Player Behavior: pick the surround (5.1) audio track when there is one.
            if (Opt.bool("prefer_surround", false)) {
                trackSelectionParameters = trackSelectionParameters.buildUpon()
                    .setPreferredAudioMimeTypes(androidx.media3.common.MimeTypes.AUDIO_E_AC3_JOC, androidx.media3.common.MimeTypes.AUDIO_E_AC3,
                        androidx.media3.common.MimeTypes.AUDIO_AC3, androidx.media3.common.MimeTypes.AUDIO_DTS).build()
            }
            // Audio in your language when a channel or video has several (Settings > Playback: the device's language by default).
            AppPrefs.lang(AppPrefs(app).audioLang)?.let { trackSelectionParameters = trackSelectionParameters.buildUpon().setPreferredAudioLanguage(it).build() }
            if (Opt.bool(Opt.ALWAYS_CC, false) || LiveTranslate.on) {
                trackSelectionParameters = trackSelectionParameters.buildUpon().setSelectUndeterminedTextLanguage(true)
                    .setPreferredTextLanguage(java.util.Locale.getDefault().language).build()
            }
            addListener(LangMode.listener(this, live = true))
            PlaybackDoctor.attach(this)
            SceneContext.attach(this)
            Upscale.attach(getApplication(), this)
            addListener(object : androidx.media3.common.Player.Listener {
                override fun onPlaybackStateChanged(state: Int) { onState(state) }
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    val cur = current
                    // Watching from the archive: the backups, http retry, free stand-in and reconnect below are all for the
                    // live stream, and quietly switching to live while it still says "from the archive" was confusing.
                    if (catchupOf != null) { playError = describe(error); return }
                    // Paused so long that the provider dropped this part: it goes on from the copy when you press play.
                    if (pausedAt > 0 && error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) return
                    // Watching from the copy on this device and it ended or broke: the channel itself again.
                    if (onCopy()) { tune(liveUrl); return }
                    // Fell behind the live window (the provider moved its edge): back to live quietly, up to 3 times a minute.
                    if (error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW && catchupOf == null) {
                        val now = System.currentTimeMillis()
                        if (now - edgeSince > 300_000L) { edgeSince = now; edgeTries = 0 }
                        if (edgeTries++ < 3) { lastSeekAt = now; player.seekToDefaultPosition(); player.prepare(); player.playWhenReady = playbackAllowed; return }
                    }
                    // Merged duplicates: try the channel's next source.
                    val alts = cur?.let { PlaylistMix.backups[it.url] }.orEmpty()
                    if (cur != null && backupTry < alts.size) {
                        val alt = alts[backupTry++]
                        tune(alt)
                        android.widget.Toast.makeText(getApplication(), Ui.tr("Trying backup link {0} of {1}", backupTry, alts.size), android.widget.Toast.LENGTH_SHORT).show()
                        return
                    }
                    // https failed? Try the same link over http once.
                    if (cur != null && !triedHttp && cur.url.startsWith("https://")) {
                        triedHttp = true
                        tune(XtreamApi.httpVersion(cur.url))
                        return
                    }
                    // A game's feed is down: its next feed.
                    if (cur != null && nextFeed()) return
                    // Down? Try the same channel from the free public list (iptv-org) before giving up.
                    if (cur != null && !triedFree && Opt.bool(LangMode.FREE, true) && !cur.group.startsWith(FreeChannels.GROUP_PREFIX)) {
                        triedFree = true
                        viewModelScope.launch {
                            val alt = withContext(Dispatchers.IO) { runCatching { FreeChannels.standIn(cur.name) }.getOrNull() }
                            if (alt != null && current == cur) {
                                playError = null
                                tune(alt.url)
                                android.widget.Toast.makeText(getApplication(), Ui.tr("Playing a free backup of {0}", cur.name), android.widget.Toast.LENGTH_SHORT).show()
                            } else { playError = describe(error); if (Opt.bool(Opt.LIVE_RECONNECT, true)) reconnect() }
                        }
                        return
                    }
                    playError = describe(error)
                    if (Opt.bool(Opt.LIVE_RECONNECT, true)) reconnect()
                }
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { onPauseChanged(playWhenReady) }
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isPlaying) { playError = null; reconnects = 0 }
                }
                override fun onPositionDiscontinuity(old: androidx.media3.common.Player.PositionInfo, new: androidx.media3.common.Player.PositionInfo, reason: Int) {
                    if (reason == androidx.media3.common.Player.DISCONTINUITY_REASON_SEEK || reason == androidx.media3.common.Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT)
                        lastSeekAt = System.currentTimeMillis()
                }
                // Auto frame rate: match the TV's refresh rate to the channel.
                override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                    val fps = tracks.groups.filter { it.type == androidx.media3.common.C.TRACK_TYPE_VIDEO && it.isSelected }
                        .firstNotNullOfOrNull { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it).frameRate } } ?: return
                    Afr.match(CastHub.activity?.get(), fps)
                }
            })
        }
    }

    // --- Auto failover: a stream that buffers too long or freezes switches to the next copy of the channel ---
    private var stallJob: Job? = null
    private var watchJob: Job? = null
    private var stalls = 0
    private fun onState(state: Int) {
        connecting = state == androidx.media3.common.Player.STATE_BUFFERING
        stallJob?.cancel()
        if (state == androidx.media3.common.Player.STATE_BUFFERING && Opt.bool(Opt.LIVE_RECONNECT, true) && catchupOf == null) {
            stallJob = viewModelScope.launch { delay(7_000); if (player.playbackState == androidx.media3.common.Player.STATE_BUFFERING && player.playWhenReady) failover("buffering") }
        }
        // The provider closed the stream (or the copy on this device ran out): the picture used to just stop there.
        if (state == androidx.media3.common.Player.STATE_ENDED && player.playbackState == state && current != null && catchupOf == null) {
            if (onCopy() || behind) tune(liveUrl)
            else if (!player.isCurrentMediaItemSeekable && Opt.bool(Opt.LIVE_RECONNECT, true)) reconnect()
        }
        if (watchJob == null) watchJob = viewModelScope.launch { freezeWatch() }
    }
    /**
     * Frozen: it says it's playing but the position stops moving, or (the common case) the sound and clock go on while the
     * picture stops: no new video frames for 9 seconds. Games check a little sooner, since another feed is usually ready.
     */
    private suspend fun freezeWatch() {
        var lastPos = -1L; var still = 0
        var lastFrames = -1; var noFrames = 0
        var lastAbs = -1L; var lastKey: String? = null
        val loops = ArrayList<Long>()
        while (true) {
            delay(3_000)
            if (!Opt.bool(Opt.LIVE_RECONNECT, true) || catchupOf != null || current == null) { still = 0; noFrames = 0; lastAbs = -1; continue }
            val playing = player.playbackState == androidx.media3.common.Player.STATE_READY && player.playWhenReady
            val pos = player.currentPosition
            // Looping: the stream's own clock (live window start + position) jumps backwards on its own, so the same
            // stretch of the event plays again and again (a stuck provider playlist, or the live edge slipping).
            // Twice in 3 minutes (not counting your own rewinds): the next link or feed, else a fresh reload.
            val key = current?.key
            if (key != lastKey) { lastKey = key; lastAbs = -1; loops.clear() }
            val abs = runCatching {
                val tl = player.currentTimeline
                if (tl.isEmpty) -1L else tl.getWindow(player.currentMediaItemIndex, androidx.media3.common.Timeline.Window()).let { w ->
                    if (w.isLive && w.windowStartTimeMs != androidx.media3.common.C.TIME_UNSET) w.windowStartTimeMs + pos else -1L }
            }.getOrDefault(-1L)
            val now = System.currentTimeMillis()
            if (playing && abs > 0 && lastAbs > 0 && abs < lastAbs - 2_000 && now - lastSeekAt > 8_000) {
                loops += now; loops.removeAll { now - it > 180_000 }
                if (loops.size >= 2) { loops.clear(); lastAbs = -1; failover("loop"); continue }
            }
            if (abs > 0) lastAbs = abs
            val limit = if (gameFeeds.size > 1) 3 else 4
            if (playing && pos == lastPos) { if (++still >= limit) { still = 0; noFrames = 0; failover("frozen") } } else still = 0
            lastPos = pos
            // Frames shown (not measurable with tunneled playback, where the TV's hardware draws them).
            val counters = player.videoDecoderCounters
            val frames = counters?.let { it.ensureUpdated(); it.renderedOutputBufferCount } ?: -1
            // Only with a picture on screen: on the Guide the sound plays with no video surface, so no frames are drawn.
            val hasSurface = player.surfaceSize.width > 0
            if (playing && hasSurface && player.videoFormat != null && frames >= 0 && !Opt.bool("tunneling", false)) {
                if (frames == lastFrames) { if (++noFrames >= 3) { noFrames = 0; still = 0; failover("frozen") } } else noFrames = 0
            } else noFrames = 0
            lastFrames = frames
        }
    }
    /** Next backup link of the channel (merged duplicates), then a plain reload. Remembers which links work. */
    private fun failover(why: String) {
        val cur = current ?: return
        if (behind) { tune(liveUrl); return }      // what was kept has a hole in it: the channel itself again
        StreamHealth.bad(liveUrl.ifEmpty { cur.url })
        val alts = (listOf(cur.url) + PlaylistMix.backups[cur.url].orEmpty()).distinct()
        stalls++
        // A game with other feeds: go straight to the next feed (reloading a frozen feed rarely helps).
        if (gameFeeds.size > 1 && nextFeed()) return
        if (alts.size > 1) {
            val next = alts[stalls % alts.size]
            tune(next)
            android.widget.Toast.makeText(getApplication(), Ui.tr(when (why) { "frozen" -> "Picture froze: switched to another link"; "loop" -> "The stream kept repeating: switched to another link"; else -> "Buffering: switched to another link" }), android.widget.Toast.LENGTH_SHORT).show()
        } else if (stalls >= 2 && nextFeed()) Unit else reconnect()
    }
    /** Reconnect attempts for the channel on screen; reset when it plays or another channel starts. */
    private var reconnects = 0
    private var reconnectJob: kotlinx.coroutines.Job? = null
    /** Tries the channel again, waiting longer each time (1, 2, 4, 8, 16, 30 s), then gives up so a dead channel isn't hammered. */
    private fun reconnect() {
        if (reconnectJob?.isActive == true) return
        if (reconnects >= 6) { if (playError == null) playError = Ui.tr("This channel isn't responding. Try again later or pick another channel."); return }
        val wait = minOf(30_000L, 1_000L shl reconnects++)
        val forCh = current
        reconnectJob = viewModelScope.launch {
            delay(wait)
            val cur = current ?: return@launch
            if (cur != forCh) return@launch
            tune(cur.url)
        }
    }

    // --- Catch-up ---
    /** Plays a programme that already aired, from the provider's archive. Returns false if it doesn't have it. */
    fun playCatchup(ch: Channel, p: Programme): Boolean {
        if (!Catchup.providerHas(ch, p, Opt.str(Opt.CATCHUP, "auto"))) return false
        val u = Catchup.url(ch, p) ?: return false
        if (current?.url != ch.url) last = current
        current = ch
        catchupOf = p
        shift.arm(null); behind = false; pausedAt = 0; keepJob?.cancel()
        player.setMediaItem(MediaItem.fromUri(u))
        player.prepare()
        player.playWhenReady = true
        return true
    }
    /** Replays from the archive: jump [minutes] ahead (⏩ skips a game's halftime, 15 minutes). Asks the archive again from the new time. */
    fun skipAhead(minutes: Int = 15): Boolean = moveInArchive(minutes * 60_000L)
    private fun moveInArchive(ms: Long): Boolean {
        val p = catchupOf ?: return false
        val ch = current ?: return false
        val from = p.start + player.currentPosition + ms
        if (from >= minOf(p.end, System.currentTimeMillis()) - 60_000L) return false
        return playCatchup(ch, p.copy(start = from))
    }

    // --- Pause and rewind live TV (TimeShift) ---
    /** Watching behind live, after a pause or a rewind. */
    var behind by mutableStateOf(false)
        private set
    private var liveUrl = ""
    private var pausedAt = 0L
    private var keepJob: Job? = null
    /** HLS (or DASH): the player itself can move inside what the provider keeps. A raw stream counts as "live" too, but has no playlist. */
    private val hlsLive: Boolean get() = player.isCurrentMediaItemLive && player.currentManifest != null
    private fun onCopy() = player.currentMediaItem?.localConfiguration?.uri?.scheme == TimeShift.SCHEME

    /** Plays a live link from now. A paused channel that has to connect again stays paused. */
    private fun tune(url: String, play: Boolean = playbackAllowed && player.playWhenReady) {
        behind = false; keepJob?.cancel(); left = false
        pausedAt = 0
        liveUrl = url
        shift.arm(url)
        player.setMediaItem(MediaItem.fromUri(url)); player.prepare(); player.playWhenReady = play
    }
    private fun playCopy(from: Long) {
        val s = shift.session ?: return
        shift.keepAlive = true; behind = true
        shift.opened(s.ring.msAt(from)); lastSeekAt = System.currentTimeMillis()
        player.setMediaItem(MediaItem.fromUri(TimeShift.uri(from))); player.prepare()
    }

    /** Every pause and play comes through here: the remote, the buttons, the phone, a voice command. */
    private fun onPauseChanged(play: Boolean) {
        if (current == null || catchupOf != null || !playbackAllowed) return
        if (SportMix.active) { if (!play) shift.stop(); return }     // four other streams are playing: not a pause
        if (!play) {
            pausedAt = System.currentTimeMillis()
            shift.keepAlive = true; shift.paused = true
            if (hlsLive) keepJob = viewModelScope.launch { delay(3_000); keepHls() }
            return
        }
        if (pausedAt == 0L) return
        val away = System.currentTimeMillis() - pausedAt
        pausedAt = 0; keepJob?.cancel(); shift.paused = false
        val s = shift.session
        if (!hlsLive) {         // a raw stream: simply reads on from where it was
            if (s != null && away > 3_000) behind = true
            shift.keepAlive = behind
        } else if (player.playbackState != androidx.media3.common.Player.STATE_IDLE && player.currentPosition > 4_000) {
            if (s?.hls == true) shift.close()        // HLS, and the provider still has this part
            if (away > 3_000) behind = true
        } else if (s?.hls == true && s.ring.end > 0) playCopy(s.ring.start)
        else { player.seekToDefaultPosition(); player.prepare(); behind = false }
    }
    /** Paused on an HLS channel: its provider only keeps the last half minute or so, so the rest is kept here. */
    private fun keepHls() {
        if (pausedAt == 0L || !hlsLive) return
        val m = player.currentManifest as? androidx.media3.exoplayer.hls.HlsManifest ?: return
        val pl = m.mediaPlaylist
        if (pl.hasEndTag || pl.segments.isEmpty() || player.duration > 30 * 60_000L) return
        if (pl.segments.any { it.initializationSegment != null } || m.multivariantPlaylist.audios.any { it.url != null }) return
        val pos = player.currentPosition * 1000
        val i = pl.segments.indexOfLast { it.relativeStartTimeUs <= pos }.coerceAtLeast(0)
        shift.keepHls(pl.baseUri, pl.mediaSequence + i, Opt.str("user_agent", "").ifBlank { USER_AGENT })
        shift.paused = true
    }

    /** Can this channel go back right now? */
    val canShift: Boolean get() = when {
        current == null -> false
        catchupOf != null -> true
        hlsLive -> player.isCurrentMediaItemSeekable && player.duration > 25_000
        else -> shift.session?.let { it.ring.end > 0 } == true
    }
    /** How far behind live the picture is. */
    val behindMs: Long get() = when {
        catchupOf != null -> 0L
        hlsLive -> (player.duration - player.currentPosition).coerceAtLeast(0)
        else -> shift.session?.let { (it.ring.endMs - shift.at(player.currentPosition)).coerceAtLeast(0) } ?: 0L
    }
    /** Back (negative) or forward in a live channel; forward past the end is live again. False when it can't. */
    fun shiftBy(ms: Long): Boolean {
        if (current == null) return false
        if (catchupOf != null) return moveInArchive(ms)
        if (hlsLive) {
            if (!canShift) return false
            val to = player.currentPosition + ms
            if (ms > 0 && to > player.duration - 10_000) { if (!behind) return false; goLive(); return true }
            if (ms < 0 && player.currentPosition < 2_000) return false
            player.seekTo(to.coerceAtLeast(0)); behind = true
            return true
        }
        val ring = shift.session?.ring ?: return false
        if (ring.end == 0L) return false
        val at = shift.at(player.currentPosition)
        if (ms > 0 && at + ms > ring.endMs - 6_000) { if (!behind) return false; goLive(); return true }
        if (ms < 0 && at - ring.startMs < 2_000) return false
        playCopy(ring.placeFor(maxOf(at + ms, ring.startMs)))
        return true
    }
    /** Back to what's on now. */
    fun goLive() {
        if (current == null || catchupOf != null) return
        val s = shift.session
        when {
            hlsLive -> { player.seekToDefaultPosition(); player.prepare(); behind = false }
            // Still connected: the newest part is here already, no new connection needed.
            s != null && !s.hls && s.receiving && s.ring.endMs - s.ring.startMs > 8_000 -> { playCopy(s.ring.placeFor(s.ring.endMs - 5_000)); behind = false; shift.keepAlive = false }
            else -> tune(liveUrl)
        }
        pausedAt = 0; shift.paused = false; keepJob?.cancel()
        if (playbackAllowed) player.playWhenReady = true
    }

    /** Another section has been open for a minute: the channel stops downloading, and connects again when you're back. */
    private var left = false
    private var leaveJob: Job? = null
    private fun onAllowed(on: Boolean) {
        leaveJob?.cancel()
        if (!on) leaveJob = viewModelScope.launch {
            delay(60_000)
            if (current != null && catchupOf == null && !playbackAllowed) { shift.stop(); player.stop(); left = true }
        } else if (left) tune(liveUrl, play = true)
        // Back within the minute: what came in meanwhile is skipped, unless you were watching behind live on purpose.
        else if (current != null && catchupOf == null && !behind && pausedAt == 0L && !hlsLive && shift.session != null && behindMs > 15_000) goLive()
    }

    private var edgeSince = 0L
    @Volatile private var lastSeekAt = 0L
    private var edgeTries = 0
    /** The programme being watched from the archive (null when live). */
    var catchupOf by mutableStateOf<Programme?>(null)
        private set

    // --- Watch time per channel (Home's Top 10 Watched Channels) ---
    var watchTime by mutableStateOf(loadWatch())
        private set
    private fun loadWatch(): Map<String, Long> = try {
        val o = org.json.JSONObject(getApplication<Application>().getSharedPreferences("tvhub", android.content.Context.MODE_PRIVATE).getString("watch_time", "{}") ?: "{}")
        o.keys().asSequence().associateWith { o.getLong(it) }
    } catch (_: Exception) { emptyMap() }
    private fun saveWatch() {
        val o = org.json.JSONObject()
        watchTime.forEach { (k, v) -> o.put(k, v) }
        getApplication<Application>().getSharedPreferences("tvhub", android.content.Context.MODE_PRIVATE).edit().putString("watch_time", o.toString()).apply()
    }
    val topWatched: List<Pair<Channel, Long>> by derivedStateOf {
        val byKey = channels.associateBy { it.key }
        watchTime.entries.sortedByDescending { it.value }.mapNotNull { (k, v) -> byKey[k]?.let { it to v } }.take(10)
    }

    // --- Recently added channels (new since earlier loads) ---
    var recentlyAdded by mutableStateOf<List<Channel>>(emptyList())
        private set
    /** Remembers when each channel first appeared (in the background: big playlists have tens of thousands). */
    private fun markNew(list: List<Channel>) {
        val key = "seen_" + (Playlists.active?.id ?: "x")
        viewModelScope.launch {
            recentlyAdded = withContext(Dispatchers.Default) {
                val p = getApplication<Application>().getSharedPreferences("tvhub", android.content.Context.MODE_PRIVATE)
                val seen = try { org.json.JSONObject(p.getString(key, "{}") ?: "{}") } catch (_: Exception) { org.json.JSONObject() }
                val first = seen.length() == 0
                val now = System.currentTimeMillis()
                var changed = false
                for (c in list) if (!seen.has(c.key)) { seen.put(c.key, if (first) 0L else now); changed = true }
                // Channels gone from the playlist are dropped (event channels rename all the time: the list only grew).
                val here = list.mapTo(HashSet()) { it.key }
                seen.keys().asSequence().toList().forEach { k -> if (k !in here) { seen.remove(k); changed = true } }
                if (changed) p.edit().putString(key, seen.toString()).apply()
                val week = now - 7 * 86_400_000L
                list.filter { seen.optLong(it.key) > week }.distinctBy { it.key }.sortedByDescending { seen.optLong(it.key) }.take(30)
            }
        }
    }

    /** Every channel from the playlist, before your order and hidden choices. */
    var allChannels by mutableStateOf<List<Channel>>(emptyList())
        private set
    var epg by mutableStateOf<Map<String, List<Programme>>>(emptyMap())
        private set
    /** Guide channel ids by normalized channel name, for channels whose tvg-id doesn't match. */
    private var guideIdsByName by mutableStateOf<Map<String, String>>(emptyMap())
    var guideUpdatedAt by mutableStateOf(0L)
        private set

    // --- Your lineup: group order, channel order, hidden groups and channels ---
    var groupOrder by mutableStateOf(prefs.groupOrder)
        private set
    var channelOrder by mutableStateOf(prefs.channelOrder)
        private set
    var hiddenGroups by mutableStateOf(prefs.hiddenGroups)
        private set
    var hiddenChannels by mutableStateOf(prefs.hiddenChannels)
        private set

    /** Groups in your order (new groups at the end, in playlist order). */
    val allGroups: List<String> by derivedStateOf {
        val raw = allChannels.map { it.group }.distinct()
        val pos = groupOrder.withIndex().associate { it.value to it.index }
        raw.withIndex().sortedBy { pos[it.value] ?: (100_000 + it.index) }.map { it.value }
    }

    /** Your channels: grouped in your group order, each group in your channel order, hidden ones left out. */
    val channels: List<Channel> by derivedStateOf {
        val pos = channelOrder.withIndex().associate { it.value to it.index }
        val gpos = allGroups.withIndex().associate { it.value to it.index }
        val langOn = LangMode.on
        allChannels.withIndex()
            .filter { it.value.group !in hiddenGroups && it.value.key !in hiddenChannels && (!Profiles.kids || Kids.isKidsChannel(it.value)) }
            // Spanish mode: Spanish channels first (in their own order), then everything else. The language check runs
            // once per channel here, not twice per comparison inside the sort (a long freeze on big lists).
            .map { Triple(it, if (langOn) LangMode.rank(it.value) else 0, it.index) }
            .sortedWith(compareBy({ it.second }, { gpos[it.first.value.group] ?: 0 }, { pos[it.first.value.key] ?: (100_000 + it.third) }))
            .map { it.first.value }
    }
    var current by mutableStateOf<Channel?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var favorites by mutableStateOf(prefs.favorites)
        private set
    // The group is kept by name, so a refreshed list (groups added or gone) never lands you in a different one.
    private var selectedGroup by mutableStateOf("")
    var groupIndex: Int
        get() = groups.indexOf(selectedGroup).coerceAtLeast(0)
        private set(v) { selectedGroup = groups.getOrElse(v) { "" } }

    /** Keep Live TV playing in a small window while you use other tabs. */
    var miniPlayer by mutableStateOf(prefs.miniPlayer)
        private set

    fun toggleMiniPlayer() {
        miniPlayer = !miniPlayer
        prefs.miniPlayer = miniPlayer
    }

    /** False while another tab is showing, so channel changes from Home don't start sound there. */
    var playbackAllowed = true
        set(v) { if (field != v) { field = v; onAllowed(v) } }

    /** Channels you watched, newest first (for Home). */
    private var recentKeys by mutableStateOf(prefs.recentChannels)
    /** On a TV, opening Live TV shows the channel list (the last channel picked) instead of
     *  starting a stream out of nowhere. Phones keep starting the last channel straight away. */
    private val onTv: Boolean by lazy {
        val app = getApplication<Application>()
        (app.getSystemService(android.content.Context.UI_MODE_SERVICE) as android.app.UiModeManager).currentModeType ==
            android.content.res.Configuration.UI_MODE_TYPE_TELEVISION ||
            app.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)
    }
    private fun autoStart() {
        if (current != null) return
        if (onTv && !Opt.bool("tv_live_autostart", false)) return
        (recentChannels.firstOrNull() ?: channels.firstOrNull())?.let { play(it, remember = false) }
    }
    val recentChannels: List<Channel> by derivedStateOf {
        val byKey = channels.associateBy { it.key }
        recentKeys.mapNotNull { byKey[it] }
    }

    private var last: Channel? = null
    private var loadJob: Job? = null

    val groups: List<String> by derivedStateOf {
        listOf("All", "Favorites", "Sports") + (if (MyChannels.all.isNotEmpty()) listOf(MyChannels.GROUP) else emptyList()) + listOf(SportMix.GROUP) + LiveThemes.groups.keys + allGroups.filter { it !in hiddenGroups }.let { g ->
            if (LangMode.on) g.sortedBy { if (LangMode.isModeGroup(it)) 0 else 1 } else g }
    }
    val groupName: String by derivedStateOf { groups.getOrElse(groupIndex) { "All" } }
    val visibleChannels: List<Channel> by derivedStateOf {
        when (groupName) {
            "All" -> channels.distinctBy { it.key }
            "Favorites" -> channels.filter { it.key in favorites }.distinctBy { it.key }
            "Sports" -> channels.filter { Sports.isSportsChannel(it.name) || Sports.isSportsChannel(it.group) }.distinctBy { it.key }
                .let { l -> val order = allGroups.withIndex().associate { it.value to it.index }; l.sortedBy { order[it.group] ?: Int.MAX_VALUE } }   // kept together by group
            MyChannels.GROUP -> MyChannels.asLive()
            SportMix.GROUP -> SportMix.asLive()
            in LiveThemes.groups.keys -> LiveThemes.groups[groupName].orEmpty()
            else -> channels.filter { it.group == groupName }
        }.distinctBy { it.key }   // one row per channel (the lists key their rows by channel)
    }

    /** What the last load did, step by step (shown after adding a playlist). Ends with "done" or "failed". */
    var loadLog by mutableStateOf<List<String>>(emptyList())
        private set
    var loadState by mutableStateOf("")      // loading, done, failed
        private set
    private fun log(line: String) { loadLog = loadLog + line }

    /** What a saved channel list belongs to: this playlist with this login or link. */
    private fun cacheKey(pl: Playlist) = listOf(pl.id, pl.type, pl.server.trim(), pl.user.trim(), pl.url.trim()).joinToString("|")

    /**
     * (Re)loads playlist and guide from the saved settings. With [useSaved] (app start, switching playlists) Live TV opens
     * from the copy saved last time and checks for changes in the background; otherwise (first time, Force Update, your
     * edits) everything is read again now.
     */
    fun reload(useSaved: Boolean = false) {
        loadJob?.cancel()
        shortGuide = emptyMap(); shortAsked.clear(); groupAsked.clear(); shortPending.clear()
        val app = getApplication<Application>()
        Playlists.load(app)
        val pl = Playlists.active
        error = null
        if (pl == null) {
            allChannels = emptyList()
            epg = emptyMap()
            error = "No playlist yet. Open Settings > Manage Playlists to add one."
            return
        }
        val xc = XtreamApi.Account(pl.server.trim(), pl.user.trim(), pl.pass)
        // With an Xtream Codes login the provider's own guide is used, unless a custom guide is set.
        val guide = pl.epgCustom.trim().ifEmpty { if (pl.type == "xc") XtreamApi.guideUrl(xc) else "" }
        loadLog = emptyList(); loadState = "loading"
        log("Starting playlist download…")
        loadJob = viewModelScope.launch {
            val saved = if (useSaved) withContext(Dispatchers.IO) { LiveCache.loadChannels(app, cacheKey(pl)) } else null
            if (saved != null && saved.first.isNotEmpty()) {
                allChannels = saved.first
                migrateKeys(allChannels)
                groupIndex = if (Opt.bool("live_favorites_default", false) && favorites.isNotEmpty()) 1 else 0
                log("Opened your saved channel list (${allChannels.size} channels)")
                loadState = "done"
                autoStart()
                // The guide from its saved copy too; downloaded again only when it's old.
                launch { loadGuide(guide, useSaved = true); runCatching { SeriesRecordings.apply(app, this@LiveViewModel) } }
                themesJob?.cancel()
                themesJob = viewModelScope.launch(Dispatchers.Default) { delay(5_000); while (true) { themesTick(); delay(20 * 60_000L) } }
                // New channels and renamed ones since last time, without touching what's playing.
                if (System.currentTimeMillis() - saved.second > 30 * 60_000L) { delay(4_000); quietly { quietRefresh() } }
                return@launch
            }
            try {
                log("Getting channels…")
                allChannels = withContext(Dispatchers.IO) {
                    if (pl.type == "xc") XtreamApi.liveChannels(xc, Opt.bool(Opt.FORCE_HLS, false)) else M3uParser.fetch(pl.url.trim())
                }
                // Your TV Hub server's channel check (your own panel): down channels left out until they work again, never events.
                allChannels = withContext(Dispatchers.IO) { LiveCheck.apply(app, allChannels, eventGroups(allChannels)) }
                if (LiveCheck.hidden > 0) log("Left out ${LiveCheck.hidden} channels your TV Hub server found down")
                groupIndex = if (Opt.bool("live_favorites_default", false) && favorites.isNotEmpty()) 1 else 0   // 1 = Favorites
                // Free public channels in the language mode's language (iptv-org), after the playlist's own.
                if (LangMode.on && Opt.bool(LangMode.FREE, true)) {
                    log("Adding free public channels…")
                    val own = allChannels.map { it.url }.toHashSet()
                    allChannels = allChannels + withContext(Dispatchers.IO) { FreeChannels.forMode() }.filter { it.url !in own }
                }
                // Playlist manager: other playlists you combined, duplicates merged into backup links, categories, your edits.
                if ((Opt.set(PlaylistMix.MERGE) - pl.id).isNotEmpty()) log("Adding your other playlists…")
                rawChannels = pl.id to allChannels
                allChannels = withContext(Dispatchers.IO) { PlaylistMix.apply(allChannels + PlaylistMix.loadExtra(pl)) }
                if (PlaylistMix.backups.isNotEmpty()) log("Merged duplicates: ${PlaylistMix.backups.size} channels have backup links")
                migrateKeys(allChannels)
                log("Found ${allChannels.size} channels in ${allChannels.map { it.group }.distinct().size} groups")
                Playlists.touched(app, pl.id)
                markNew(allChannels)
                val toSave = allChannels
                launch(Dispatchers.IO) { LiveCache.saveChannels(app, cacheKey(pl), toSave) }
                autoStart()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                val pass = pl.pass
                val msg = (e.message ?: "unknown error").let { m -> if (pass.isNotEmpty()) m.replace(pass, "***").replace(java.net.URLEncoder.encode(pass, "UTF-8"), "***") else m }
                error = (if (pl.type == "xc") "Xtream Codes: " else "") + msg
                log("Couldn't load the playlist: $msg")
                loadState = "failed"
                return@launch
            }
            if (guide.isNotEmpty()) log("Downloading EPG content…") else log("No TV guide link for this playlist")
            loadGuide(guide, useSaved = false)
            // Dynamic categories from the guide (Olympics, election night, Christmas...), then every 20 minutes.
            themesJob?.cancel()
            themesJob = viewModelScope.launch(Dispatchers.Default) { while (true) { themesTick(); delay(20 * 60_000L) } }
            if (guide.isNotEmpty()) log("Found EPG for ${allChannels.count { programmesFor(it).isNotEmpty() }} channels")
            log("Almost done, finishing last things…")
            log("Playlist was added successfully!")
            loadState = "done"
            // Series recordings: schedule new airings (episodes that haven't aired yet included).
            runCatching { SeriesRecordings.apply(app, this@LiveViewModel) }
        }
        // Playlist update interval (Settings > General).
        refreshPlaylistJob?.cancel()
        val hours = Opt.int("playlist_interval", 24)
        if (hours > 0) refreshPlaylistJob = viewModelScope.launch { while (true) { delay(hours * HOUR); quietly { quietRefresh() } } }
        startHourly()
    }
    fun startHourly() {
        // Event channels rename themselves through the day: refresh the channel list quietly at the top of every hour.
        hourlyJob?.cancel()
        startEventSync()
        if (Opt.bool(HOURLY, false)) hourlyJob = viewModelScope.launch {
            while (true) {
                // Next top of the hour in local time (works in half-hour time zones too), plus 45 s so providers have updated.
                val cal = java.util.Calendar.getInstance().apply {
                    set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 45); set(java.util.Calendar.MILLISECOND, 0)
                }
                if (cal.timeInMillis <= System.currentTimeMillis() + 5_000L) cal.add(java.util.Calendar.HOUR_OF_DAY, 1)
                val next = cal.timeInMillis
                delay((next - System.currentTimeMillis()).coerceAtLeast(5_000L))
                runCatching { quietRefresh() }
            }
        }
    }
    private var refreshPlaylistJob: Job? = null
    private var hourlyJob: Job? = null
    private var eventSyncJob: Job? = null
    @Volatile private var evCache: Pair<List<Channel>, List<Channel>>? = null
    private val eventGroupWords = Regex("(?i)event|ppv|pay.?per.?view|sunday ticket|game ?pass|espn\\+|peacock|dazn|flo ?sports|fanatiz|league pass|center ice|mlb\\.tv|ncaa|ufc|boxing|fight")

    /** Event categories: named like one, or where many channels carry an event in their name. */
    fun eventGroups(list: List<Channel> = allChannels): Set<String> =
        list.groupBy { it.origGroup ?: it.group }.filter { (g, chs) ->
            eventGroupWords.containsMatchIn(g) || chs.count { EventName.event(it.name) != null } >= maxOf(2, chs.size * 3 / 10)
        }.keys

    /**
     * Keeps event channel names current without reloading the playlist: every few minutes, only the event categories are
     * asked for their channel names (Xtream Codes). M3U playlists can't be asked for part of the list, so those get a quiet
     * full refresh every 30 minutes instead (only when they have event channels).
     */
    fun startEventSync() {
        eventSyncJob?.cancel()
        if (!Opt.bool(EVENT_SYNC, true)) return
        // Today's games loaded in the background: redraw the guide with them.
        EventEpg.onGames = { viewModelScope.launch(Dispatchers.Main) { guideUpdatedAt = System.currentTimeMillis() } }
        eventSyncJob = viewModelScope.launch {
            var lastFull = System.currentTimeMillis()
            val done = HashSet<Long>()
            while (true) {
                // Providers rename an event channel a few minutes after its event ends: ask again 3, 6 and 12 minutes
                // after each end (and every 5 minutes anyway).
                val now = System.currentTimeMillis()
                val list = allChannels
                val ends = withContext(Dispatchers.Default) {
                    runCatching {
                        // The event channels only change when the lineup does: worked out once per lineup, not every loop.
                        val evs = evCache?.takeIf { it.first === list }?.second ?: run {
                            val groups = eventGroups(list)
                            list.filter { (it.origGroup ?: it.group) in groups && EventName.event(it.name) != null }.also { evCache = list to it }
                        }
                        evs.mapNotNull { EventEpg.endFor(it) }.distinct()
                    }.getOrDefault(emptyList())
                }
                val due = ends.flatMap { e -> listOf(3, 6, 12).map { e + it * 60_000L } }.filter { it > now && it !in done }.minOrNull()
                val wake = if (due != null && due < now + 5 * 60_000L) due else now + 5 * 60_000L
                delay((wake - now).coerceAtLeast(5_000L))
                val atEnd = wake == due
                if (atEnd) { done += wake; if (done.size > 500) done.clear() }
                val full = atEnd || System.currentTimeMillis() - lastFull > 30 * 60_000L
                if (full) lastFull = System.currentTimeMillis()
                runCatching { syncEventTitles(fullForM3u = full) }
                if (atEnd) { EventEpg.forget(); guideUpdatedAt = System.currentTimeMillis() }
            }
        }
    }

    suspend fun syncEventTitles(fullForM3u: Boolean = true) {
        val pl = Playlists.active ?: return
        val groups = eventGroups()
        if (groups.isEmpty()) return
        if (pl.type != "xc") { if (fullForM3u) quietRefresh(); return }
        val xc = XtreamApi.Account(pl.server.trim(), pl.user.trim(), pl.pass)
        applyNames(withContext(Dispatchers.IO) { XtreamApi.namesIn(xc, groups) })
    }

    /** Puts the provider's current channel names ("xc:<id>" -> name) on the channels, if any changed. */
    private suspend fun applyNames(names: Map<String, String>) {
        if (names.isEmpty()) return
        val before = allChannels
        val updated = withContext(Dispatchers.Default) {
            var changed = false
            before.map { c -> val n = c.uid?.let { names[it] }; if (n != null && n.isNotEmpty() && n != c.name) { changed = true; c.copy(name = n) } else c }.takeIf { changed }
        } ?: return
        if (allChannels !== before) return   // the list was replaced meanwhile (a refresh has the new names anyway)
        allChannels = updated
        current?.let { c -> updated.firstOrNull { it.key == c.key }?.let { current = it } }
        EventEpg.forget()
        guideUpdatedAt = System.currentTimeMillis()
        withContext(Dispatchers.Default) { runCatching { LiveThemes.rebuild(this@LiveViewModel) } }
    }

    /**
     * Downloads the playlist again without touching what's playing or the guide: new event names ("NFL 04: Chiefs vs
     * Bills"), new channels, removed ones. The channel on screen keeps playing.
     */
    suspend fun quietRefresh() {
        val pl = Playlists.active ?: return
        val xc = XtreamApi.Account(pl.server.trim(), pl.user.trim(), pl.pass)
        var list = withContext(Dispatchers.IO) {
            if (pl.type == "xc") XtreamApi.liveChannels(xc, Opt.bool(Opt.FORCE_HLS, false)) else M3uParser.fetch(pl.url.trim())
        }
        if (list.isEmpty()) return   // a failed download never empties Live TV
        list = withContext(Dispatchers.IO) { LiveCheck.apply(getApplication(), list, eventGroups(list)) }
        if (LangMode.on && Opt.bool(LangMode.FREE, true)) {
            val own = list.map { it.url }.toHashSet()
            list = list + withContext(Dispatchers.IO) { runCatching { FreeChannels.forMode() }.getOrDefault(emptyList()) }.filter { it.url !in own }
        }
        val raw = list
        list = withContext(Dispatchers.IO) { PlaylistMix.apply(list + PlaylistMix.loadExtra(pl)) }
        if (Playlists.active?.id != pl.id) return   // switched playlists meanwhile
        rawChannels = pl.id to raw
        // Unchanged list: nothing to redraw, re-save or re-sort (every screen keyed on the channel list would rebuild).
        if (list.size == allChannels.size && list.indices.all { list[it] == allChannels[it] }) return
        allChannels = list
        migrateKeys(list)
        markNew(list)
        withContext(Dispatchers.IO) { LiveCache.saveChannels(getApplication(), cacheKey(pl), list) }
        // The channel on screen gets its new name, without restarting it.
        current?.let { c -> list.firstOrNull { it.key == c.key || it.url == c.url }?.let { current = it } }
        EventEpg.forget()
        guideUpdatedAt = System.currentTimeMillis()
        withContext(Dispatchers.Default) { runCatching { LiveThemes.rebuild(this@LiveViewModel) } }
    }
    private var themesJob: Job? = null

    /** Rebuilds the big-event categories from the guide. */
    private suspend fun themesTick() {
        runCatching { LiveThemes.rebuild(this@LiveViewModel) }
    }

    /** Older versions keyed channels by guide id or name, which mixed up channels sharing a guide id
     *  (FHD / HD versions, game channels). Moves saved favorites, order, hidden channels and history to the new keys. */
    private fun migrateKeys(list: List<Channel>) {
        val keys = list.map { it.key }.toSet()
        val byLegacy = list.groupBy { it.legacyKey }
        fun one(k: String): List<String> = if (k in keys) listOf(k) else byLegacy[k]?.map { it.key }?.distinct() ?: listOf(k)
        fun firstOnly(k: String): String = if (k in keys) k else byLegacy[k]?.firstOrNull()?.key ?: k
        val fav = favorites.flatMap { one(it) }.toSet()
        if (fav != favorites) { favorites = fav; prefs.favorites = fav }
        val hid = hiddenChannels.flatMap { one(it) }.toSet()
        if (hid != hiddenChannels) { hiddenChannels = hid; prefs.hiddenChannels = hid }
        val ord = channelOrder.flatMap { one(it) }.distinct()
        if (ord != channelOrder) { channelOrder = ord; prefs.channelOrder = ord }
        val rec = recentKeys.map { firstOnly(it) }.distinct()
        if (rec != recentKeys) { recentKeys = rec; prefs.recentChannels = rec }
        val wt = watchTime.entries.groupBy({ firstOnly(it.key) }, { it.value }).mapValues { it.value.sum() }
        if (wt != watchTime) { watchTime = wt; saveWatch() }
    }

    /** After playlist manager edits (rename, move, categories): reload so they apply. */
    /** The playlist as downloaded (before your category edits and merges), so an edit is applied without downloading it again. */
    private var rawChannels: Pair<String, List<Channel>>? = null

    /** Applies your category edits (moved channels, renamed or new categories, merge settings) again. */
    fun reapply() {
        val pl = Playlists.active
        val raw = rawChannels
        if (pl == null || raw == null || raw.first != pl.id) { reload(); return }
        viewModelScope.launch {
            val list = withContext(Dispatchers.IO) { PlaylistMix.apply(raw.second + PlaylistMix.loadExtra(pl)) }
            if (Playlists.active?.id != pl.id) return@launch
            allChannels = list
            migrateKeys(list)
            current?.let { c -> list.firstOrNull { it.key == c.key || it.url == c.url }?.let { current = it } }
            EventEpg.forget()
            guideUpdatedAt = System.currentTimeMillis()
            launch(Dispatchers.IO) { LiveCache.saveChannels(getApplication(), cacheKey(pl), list) }
            withContext(Dispatchers.Default) { runCatching { LiveThemes.rebuild(this@LiveViewModel) } }
        }
    }

    /** Switches Live TV to another playlist. */
    fun usePlaylist(id: String) {
        Playlists.select(getApplication(), id)
        reload(useSaved = true)
    }

    private var guideUrl = ""
    private var refreshJob: Job? = null

    /** When the guide was last downloaded (or came from its saved copy). */
    private var guideFetchedAt = 0L

    /**
     * The guide: from its saved copy when [useSaved] and it's recent, else downloaded (only your channels, yesterday to
     * tomorrow) and saved. A stale saved copy is shown first while the new one downloads.
     */
    private suspend fun loadGuide(guide: String, useSaved: Boolean) {
        guideUrl = guide
        if (guide.isEmpty()) {
            epg = emptyMap()
            loadSports()
            return
        }
        val app = getApplication<Application>()
        var fresh = false
        if (useSaved) withContext(Dispatchers.IO) { LiveCache.loadGuide(app, guide) }?.let { (g, at) ->
            showGuide(g); guideFetchedAt = at
            fresh = System.currentTimeMillis() - at < GUIDE_MAX_AGE
        }
        // The guide is optional: failures just leave it as it was.
        if (!fresh) try {
            val ids = allChannels.mapNotNull { it.tvgId }.toSet()
            val names = allChannels.map { normalizeChannelName(it.name) }.filter { it.isNotEmpty() }.toSet()
            val now = System.currentTimeMillis()
            var g = withContext(Dispatchers.IO) {
                XmltvParser.fetch(guide, ids, names, now - 24 * HOUR, now + 30 * HOUR)
            }
            g = withContext(Dispatchers.IO) { withBackupGuides(g, now) }
            if (guideUrl != guide) return   // switched playlists meanwhile
            showGuide(g); guideFetchedAt = now
            withContext(Dispatchers.IO) { LiveCache.saveGuide(app, guide, g) }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            // Try again in half an hour, not on every tick.
            guideFetchedAt = System.currentTimeMillis() - GUIDE_MAX_AGE + 30 * 60_000L
        }
        loadSports()
        // Keep the guide fresh while the app runs.
        if (refreshJob?.isActive != true) {
            refreshJob = viewModelScope.launch {
                while (true) {
                    delay((GUIDE_MAX_AGE - (System.currentTimeMillis() - guideFetchedAt)).coerceAtLeast(60_000L))
                    if (guideUrl.isNotEmpty() && System.currentTimeMillis() - guideFetchedAt >= GUIDE_MAX_AGE - 60_000L) loadGuide(guideUrl, useSaved = false)
                }
            }
        }
    }

    /**
     * Backup guide links (Settings > Live TV > Backup guides: XMLTV links, plain or .gz, one per line): only for
     * channels the main guide has nothing for, matched by guide id or channel name. The main guide always wins.
     */
    private fun withBackupGuides(main: Guide, now: Long): Guide {
        val links = Opt.str(EXTRA_GUIDES, "").lines().map { it.trim() }.filter { it.startsWith("http") }
        if (links.isEmpty()) return main
        fun has(g: Guide, ch: Channel) = (ch.tvgId?.let { g.programmes[it] }?.isNotEmpty() == true) ||
            (g.idsByName[normalizeChannelName(ch.name)]?.let { g.programmes[it] }?.isNotEmpty() == true)
        var merged = main
        for (url in links) {
            val missing = allChannels.filter { !has(merged, it) }
            if (missing.isEmpty()) break
            val extra = runCatching {
                XmltvParser.fetch(url, missing.mapNotNull { it.tvgId }.toSet(),
                    missing.map { normalizeChannelName(it.name) }.filter { it.isNotEmpty() }.toSet(), now - 24 * HOUR, now + 30 * HOUR)
            }.getOrNull() ?: continue
            merged = Guide(extra.programmes.filterKeys { it !in merged.programmes } + merged.programmes, extra.idsByName + merged.idsByName)
        }
        return merged
    }

    private fun showGuide(g: Guide) {
        // Settings > General > EPG offset (hours), for guides in the wrong time zone.
        val shift = Opt.int("epg_offset", 0) * HOUR
        epg = if (shift == 0L) g.programmes else g.programmes.mapValues { (_, l) -> l.map { it.copy(start = it.start + shift, end = it.end + shift) } }
        guideIdsByName = g.idsByName
        guideUpdatedAt = System.currentTimeMillis()
    }

    /** Runs a background step; failures are ignored (a failed download never empties Live TV). */
    private suspend fun quietly(block: suspend () -> Unit) {
        try { block() } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e }
    }

    // --- On-demand pieces (Xtream Codes): one channel's guide, one category's names ---

    /** Guides fetched one channel at a time from the panel, for channels the full guide doesn't cover. */
    private var shortGuide by mutableStateOf<Map<String, List<Programme>>>(emptyMap())
    private val shortAsked = HashMap<String, Long>()
    private val shortGate = kotlinx.coroutines.sync.Semaphore(3)
    private val groupAsked = HashMap<String, Long>()

    private fun fullGuideFor(ch: Channel): List<Programme>? {
        ch.tvgId?.let { id -> epg[id]?.takeIf { it.isNotEmpty() }?.let { return it } }
        return epg[guideIdsByName[normalizeChannelName(ch.name)]]?.takeIf { it.isNotEmpty() }
    }

    /** The active Xtream login, when this channel comes from it (not from a playlist merged in). */
    private fun ownXc(ch: Channel): XtreamApi.Account? {
        val pl = Playlists.active ?: return null
        if (pl.type != "xc" || ch.uid?.startsWith("xc:") != true) return null
        if (!ch.url.contains("/" + XtreamApi.seg(pl.user.trim()) + "/" + XtreamApi.seg(pl.pass) + "/")) return null
        return XtreamApi.Account(pl.server.trim(), pl.user.trim(), pl.pass)
    }

    /** A channel is on screen: if the full guide has nothing coming up for it, ask the panel for just this channel. */
    fun wantGuide(ch: Channel) {
        val xc = ownXc(ch) ?: return
        val uid = ch.uid ?: return
        val now = System.currentTimeMillis()
        if (fullGuideFor(ch)?.any { it.end > now } == true) return
        if (shortGuide[uid]?.any { it.end > now + 30 * 60_000L } == true) return
        if ((shortAsked[uid] ?: 0L) > now - 30 * 60_000L) return
        shortAsked[uid] = now
        viewModelScope.launch {
            val list = withContext(Dispatchers.IO) {
                shortGate.acquire()
                try { runCatching { XtreamApi.shortEpg(xc, uid.removePrefix("xc:")) }.getOrDefault(emptyList()) } finally { shortGate.release() }
            }
            if (list.isNotEmpty()) { shortPending[uid] = list; flushShortGuide() }
        }
    }

    /** Guide answers for single channels arrive one by one while you scroll; putting each straight into the guide made
     *  every row on screen redraw each time (a stutter on Fire TV sticks). They're added together, at most every 1.5 s. */
    private val shortPending = HashMap<String, List<Programme>>()
    private var shortFlush: kotlinx.coroutines.Job? = null
    private fun flushShortGuide() {
        if (shortFlush?.isActive == true) return
        shortFlush = viewModelScope.launch {
            delay(1_500)
            if (shortPending.isNotEmpty()) { shortGuide = shortGuide + shortPending; shortPending.clear() }
        }
    }

    /** Channel numbers (position in the full list), worked out once per list instead of per row. */
    val channelNumbers: Map<String, Int> by derivedStateOf {
        val m = HashMap<String, Int>(channels.size * 2); var n = 0
        for (c in channels) if (c.key !in m) m[c.key] = ++n
        m
    }

    /** Opening a category: its channel names fresh from the panel (at most every 10 minutes), not the whole list. */
    private fun freshenGroup(name: String) {
        val pl = Playlists.active ?: return
        if (pl.type != "xc") return
        val now = System.currentTimeMillis()
        if ((groupAsked[name] ?: 0L) > now - 10 * 60_000L) return   // before scanning the list: this runs on every group change
        groupAsked[name] = now
        val xc = XtreamApi.Account(pl.server.trim(), pl.user.trim(), pl.pass)
        val all = allChannels
        viewModelScope.launch {
            val cats = withContext(Dispatchers.Default) { all.filter { it.group == name }.mapTo(HashSet()) { it.origGroup ?: it.group } }
            if (cats.isEmpty()) return@launch
            quietly { applyNames(withContext(Dispatchers.IO) { XtreamApi.namesIn(xc, cats) }) }
        }
    }

    // ------------------------------------------------------------ Sports

    var sportsEvents by mutableStateOf<List<SportsEvent>>(emptyList())
        private set
    var sportsMessage by mutableStateOf<String?>(null)
        private set
    var sportsFavorites by mutableStateOf(prefs.sportsFavorites)
        private set
    private var sportsJob: Job? = null

    /** Rebuilds the Sports section from the guide (and TheSportsDB, when a key is set). */
    fun loadSports() {
        sportsJob?.cancel()
        sportsJob = viewModelScope.launch {
            // Event channels' guide: today's real games, for logos, scores and start times.
            launch(Dispatchers.IO) { EventEpg.refresh(); EventEpg.forget(); withContext(Dispatchers.Main) { guideUpdatedAt = System.currentTimeMillis() } }
            val guideEvents = withContext(Dispatchers.Default) { Sports.fromGuide(this@LiveViewModel) }
            sportsEvents = guideEvents
            val key = prefs.sportsDbKey.trim()
            sportsMessage = null
            if (key.isNotEmpty()) {
                val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).apply {
                    timeZone = java.util.TimeZone.getTimeZone("UTC")
                }
                val now = System.currentTimeMillis()
                // UTC today and tomorrow, so evening games in the Americas are included.
                val listings = try {
                    withContext(Dispatchers.IO) {
                        listOf(now, now + 24 * HOUR).flatMap { Sports.fromListings(key, prefs.sportsCountry, day.format(java.util.Date(it)), this@LiveViewModel) }
                    }
                } catch (e: Exception) {
                    sportsMessage = "Sports listings: ${e.message}"
                    emptyList()
                }
                val soon = listings.filter { it.end > now && it.start < now + 30 * HOUR }
                sportsEvents = Sports.merge(guideEvents, soon)
                if (sportsMessage == null) sportsMessage = if (soon.isEmpty()) "TheSportsDB: no TV listings for ${prefs.sportsCountry} right now (check the key and country)."
                    else "TheSportsDB: ${soon.size} games on TV, ${soon.count { it.channels.isNotEmpty() }} on your channels."
            }
        }
    }

    fun updateSportsFavorites(list: List<String>) {
        sportsFavorites = list
        prefs.sportsFavorites = list
    }

    /** Downloads the guide again now. */
    fun refreshGuide() {
        if (guideUrl.isNotEmpty()) viewModelScope.launch { loadGuide(guideUrl, useSaved = false) }
    }

    /** This channel's guide: by its tvg-id, or else by its name. */
    fun programmesFor(ch: Channel): List<Programme> {
        MyChannels.defOf(ch)?.let { MyChannels.guideVersion; return MyChannels.guide(it) }
        if (SportMix.kindOf(ch) != null) return SportMix.guide(ch)
        ch.tvgId?.let { id -> epg[id]?.takeIf { it.isNotEmpty() }?.let { return it } }
        val id = guideIdsByName[normalizeChannelName(ch.name)]
        epg[id]?.takeIf { it.isNotEmpty() }?.let { return it }
        ch.uid?.let { u -> shortGuide[u]?.takeIf { it.isNotEmpty() }?.let { return it } }
        return eventProgramme(ch)
    }

    /** Where a show or movie airs on Live TV (now and coming up in the guide), soonest first, one per airing. */
    fun findAirings(title: String, max: Int = 20): List<Pair<Channel, Programme>> {
        val want = normalizeTitle(title)
        if (want.length < 3) return emptyList()
        val now = System.currentTimeMillis()
        val out = ArrayList<Pair<Channel, Programme>>()
        for (ch in channels.distinctBy { it.key }) for (p in programmesFor(ch)) {
            if (p.end <= now) continue
            val t = normalizeTitle(p.title)
            if (t == want || (want.length >= 6 && t.startsWith(want))) out += ch to p
        }
        return out.sortedWith(compareBy({ it.second.start }, { it.first.key !in favorites }))
            .distinctBy { normalizeTitle(it.second.title) + it.second.start }.take(max)
    }

    /**
     * Your followed titles (Trakt shows, watchlist) on Live TV: on now, starting in the next 4 hours, or aired in the
     * last 6 hours on a channel with catch-up. One pass over the guide (run off the main thread). Live first.
     */
    fun onTonight(titles: List<String>, max: Int = 20): List<Pair<Channel, Programme>> {
        val want = titles.map { normalizeTitle(it) }.filter { it.length >= 3 }.toHashSet()
        if (want.isEmpty()) return emptyList()
        val now = System.currentTimeMillis()
        val out = ArrayList<Pair<Channel, Programme>>()
        for (ch in channels.distinctBy { it.key }) for (p in programmesFor(ch)) {
            if (p.start > now + 4 * HOUR || p.end < now - 6 * HOUR) continue
            if (p.end <= now && ch.archiveDays <= 0) continue
            if (normalizeTitle(p.title) in want) out += ch to p
        }
        fun rank(p: Programme) = when { p.start <= now && p.end > now -> 0; p.start > now -> 1; else -> 2 }
        return out.sortedWith(compareBy({ rank(it.second) }, { if (rank(it.second) == 2) -it.second.start else it.second.start }, { it.first.key !in favorites }))
            .distinctBy { normalizeTitle(it.second.title) + "|" + it.second.start }.take(max)
    }

    /** Event channels without a guide: what the provider's daily name says is on, shown as today's programme. */
    private val eventCache = HashMap<String, List<Programme>>()
    private fun eventProgramme(ch: Channel): List<Programme> = EventEpg.programmes(ch)

    // ------------------------------------------------------------ Managing the lineup

    fun moveGroup(g: String, delta: Int) {
        val list = allGroups.toMutableList()
        val i = list.indexOf(g)
        val j = i + delta
        if (i < 0 || j !in list.indices) return
        list.removeAt(i)
        list.add(j, g)
        groupOrder = list
        prefs.groupOrder = list
    }

    fun toggleGroupHidden(g: String) {
        hiddenGroups = if (g in hiddenGroups) hiddenGroups - g else hiddenGroups + g
        prefs.hiddenGroups = hiddenGroups
    }

    /** All channels of a group in your order, hidden ones included (for the manager). */
    fun groupChannels(g: String): List<Channel> {
        val pos = channelOrder.withIndex().associate { it.value to it.index }
        return allChannels.withIndex().filter { it.value.group == g }
            .sortedBy { pos[it.value.key] ?: (100_000 + it.index) }.map { it.value }.distinctBy { it.key }
    }

    fun moveChannel(ch: Channel, delta: Int) {
        val inGroup = groupChannels(ch.group).toMutableList()
        val i = inGroup.indexOfFirst { it.key == ch.key }
        val j = i + delta
        if (i < 0 || j !in inGroup.indices) return
        inGroup.removeAt(i)
        inGroup.add(j, ch)
        // Store the whole lineup's order so every group keeps its place.
        val order = allGroups.flatMap { g -> if (g == ch.group) inGroup else groupChannels(g) }.map { it.key }
        channelOrder = order
        prefs.channelOrder = order
    }

    fun toggleChannelHidden(ch: Channel) {
        hiddenChannels = if (ch.key in hiddenChannels) hiddenChannels - ch.key else hiddenChannels + ch.key
        prefs.hiddenChannels = hiddenChannels
    }

    fun resetLineup() {
        groupOrder = emptyList(); channelOrder = emptyList(); hiddenGroups = emptySet(); hiddenChannels = emptySet()
        prefs.groupOrder = emptyList(); prefs.channelOrder = emptyList(); prefs.hiddenGroups = emptySet(); prefs.hiddenChannels = emptySet()
    }

    // ------------------------------------------------------------ Artwork from Trakt for the guide

    /** Poster for a programme title (from the guide itself, or looked up on Trakt). Null until found. */
    val artwork = androidx.compose.runtime.mutableStateMapOf<String, String>()
    private val artworkAsked = HashSet<String>()

    fun artworkFor(p: Programme): String? {
        p.icon?.let { return it }
        val key = p.title.trim().lowercase()
        artwork[key]?.let { return it }
        if (Sports.isSportsProgramme(p)) return null    // Trakt has no sports
        val id = TraktAccount.clientId(getApplication())
        if (id.isEmpty() || key.length < 2) return null
        synchronized(artworkAsked) { if (!artworkAsked.add(key)) return null }
        viewModelScope.launch {
            val url = try { withContext(Dispatchers.IO) { TraktApi.lookupArtwork(id, p.title) } } catch (_: Exception) { null }
            if (url != null) artwork[key] = url
        }
        return null
    }

    // ------------------------------------------------------------ Trakt scrobbling for Live TV

    private data class LiveSession(val key: String, val media: JSONObject, val start: Long, val end: Long)

    private var liveSession: LiveSession? = null
    private val matchCache = HashMap<String, JSONObject?>()

    private val nonAlnumRx = Regex("[^a-z0-9]")
    private val spaceRx = Regex("\\s+")
    private val titlePrefixRx = Regex("(?i)^(new|movie|film|premiere)\\s*:\\s*")
    private fun norm(s: String) = s.lowercase().replace(nonAlnumRx, "")

    /**
     * Finds the guide programme on Trakt. Episodes need season and episode numbers in the guide;
     * movies need an exact, unambiguous title match. Anything uncertain is skipped, not guessed.
     */
    private fun matchOnTrakt(p: Programme): JSONObject? {
        val ctx = getApplication<Application>()
        val id = TraktAccount.clientId(ctx).ifEmpty { return null }
        val title = p.title.replace(titlePrefixRx, "").trim()
        if (title.isEmpty()) return null
        val cacheKey = "${norm(title)}|${p.season}|${p.episode}|${p.year}"
        synchronized(matchCache) { if (matchCache.containsKey(cacheKey)) return matchCache[cacheKey] }
        val result: JSONObject? = try {
            if (p.season > 0 && p.episode > 0) {
                val hit = TraktApi.search(id, "show", title).firstOrNull { norm(it.title) == norm(title) }
                hit?.let {
                    JSONObject()
                        .put("show", JSONObject().put("ids", JSONObject().put("trakt", it.traktId)))
                        .put("episode", JSONObject().put("season", p.season).put("number", p.episode))
                }
            } else if (p.end - p.start >= 70 * 60_000L) {
                val hits = TraktApi.search(id, "movie", title).filter { norm(it.title) == norm(title) }
                val hit = if (p.year > 0) hits.firstOrNull { it.year == p.year } ?: hits.singleOrNull() else hits.singleOrNull()
                hit?.let { JSONObject().put("movie", JSONObject().put("ids", JSONObject().put("trakt", it.traktId))) }
            } else {
                null
            }
        } catch (_: Exception) {
            return null   // network trouble: try again next time, don't cache
        }
        synchronized(matchCache) { matchCache[cacheKey] = result }
        return result
    }

    private fun progress(s: LiveSession, now: Long) =
        ((now - s.start) * 100.0 / (s.end - s.start).coerceAtLeast(1)).coerceIn(0.0, 100.0)

    /** Checks what's playing and tells Trakt (start / pause / stop), at most once a minute. */
    private suspend fun checkLiveScrobble() {
        val ctx = getApplication<Application>()
        if (!prefs.scrobbleLive || !TraktAccount.signedIn || !TraktAccount.scrobbleOn) {
            liveSession = null
            return
        }
        val now = System.currentTimeMillis()
        val ch = current
        val playing = player.isPlaying
        val prog = ch?.let { nowNext(it, now).first }
        val key = if (ch != null && prog != null) "live:${ch.key}:${prog.start}" else null
        val s = liveSession
        if (s != null && s.key != key) {
            withContext(Dispatchers.IO) { TraktAccount.scrobble(ctx, s.key, "stopped", progress(s, now), s.media) }
            liveSession = null
        } else if (s != null) {
            withContext(Dispatchers.IO) {
                TraktAccount.scrobble(ctx, s.key, if (playing) "playing" else "paused", progress(s, now), s.media)
            }
        }
        if (key != null && prog != null && playing && liveSession == null) {
            val media = withContext(Dispatchers.IO) { matchOnTrakt(prog) } ?: return
            val n = LiveSession(key, media, prog.start, prog.end)
            liveSession = n
            withContext(Dispatchers.IO) { TraktAccount.scrobble(ctx, key, "playing", progress(n, now), media) }
        }
    }

    private val scrobbleLoop = viewModelScope.launch {
        TraktAccount.load(app)
        while (true) {
            delay(15_000)
            try {
                checkLiveScrobble()
            } catch (_: Exception) {
            }
            delay(45_000)
        }
    }

    val favoriteChannels: List<Channel> by derivedStateOf { channels.filter { it.key in favorites }.distinctBy { it.key } }

    // --- Mobile list ---

    /** True while the phone shows the channel list (nothing plays until you pick a channel). */
    var listMode by mutableStateOf(false)

    /** A search to open on Live TV (from Sports: "Search \"Denver Broncos\""). */
    var searchRequest by mutableStateOf<String?>(null)

    /** Names you gave channels ("Edit name"). */
    var customNames by mutableStateOf(loadNames())
        private set

    private fun loadNames(): Map<String, String> = try {
        val o = org.json.JSONObject(getApplication<Application>().getSharedPreferences("tvhub", android.content.Context.MODE_PRIVATE)
            .getString("channel_names", "{}") ?: "{}")
        o.keys().asSequence().associateWith { o.getString(it) }
    } catch (_: Exception) { emptyMap() }

    /** The name to show: yours if you renamed it; for daily event channels the slot ("NFL 14"), since the event shows as what's on. */
    fun nameOf(ch: Channel): String = customNames[ch.key] ?: customNames[ch.legacyKey] ?: EventName.split(ch.name).let { p ->
        when { EventName.isOffline(ch.name) -> p.slot + " · no event"; p.event != null -> p.slot; else -> ch.name }
    }

    fun rename(ch: Channel, name: String) {
        customNames = if (name.isBlank() || name == ch.name) customNames - ch.key else customNames + (ch.key to name.trim())
        val o = org.json.JSONObject()
        customNames.forEach { (k, v) -> o.put(k, v) }
        getApplication<Application>().getSharedPreferences("tvhub", android.content.Context.MODE_PRIVATE).edit()
            .putString("channel_names", o.toString()).apply()
    }

    /** The "Recently Watched" chip on phones. */
    var recentOnly by mutableStateOf(false)

    /** Sort the list A to Z (else your order). */
    var sortAz by mutableStateOf(false)

    /** A programme in the guide that matched a search. */
    data class ProgrammeHit(val channel: Channel, val programme: Programme)

    /** Channels whose name matches, and guide programmes (on now or later) whose title matches. */
    fun searchLive(q: String): Pair<List<Channel>, List<ProgrammeHit>> {
        // "A | B | C" finds any of them (used for "Search all known channels").
        if (q.contains(" | ")) {
            val parts = q.split(" | ").map { searchLive(it) }
            return parts.flatMap { it.first }.distinctBy { it.key }.take(60) to parts.flatMap { it.second }.distinctBy { it.channel.key + it.programme.start }.sortedBy { it.programme.start }.take(80)
        }
        val t = q.trim().lowercase()
        if (t.length < 2) return emptyList<Channel>() to emptyList()
        val words = t.split(spaceRx)
        // No lowercase copy of every guide title: this runs over the whole guide (Sports asks once per game).
        fun hit(s: String) = words.all { s.contains(it, ignoreCase = true) }
        val chans = channels.filter { hit(nameOf(it)) || hit(it.name) }.take(40)
        val now = System.currentTimeMillis()
        val progs = ArrayList<ProgrammeHit>()
        for (ch in channels.distinctBy { it.key }) {
            for (p in programmesFor(ch)) if (p.end > now && (hit(p.title) || hit(p.subTitle))) progs += ProgrammeHit(ch, p)
        }
        return chans to progs.sortedBy { it.programme.start }.take(60)
    }

    /** Why the channel won't play (shown over the video), or null. */
    var playError by mutableStateOf<String?>(null)

    private fun describe(e: androidx.media3.common.PlaybackException): String {
        var c: Throwable? = e
        while (c != null) {
            if (c is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
                return when (c.responseCode) {
                    401, 403 -> "Your provider refused this stream (HTTP ${c.responseCode}). Often: too many devices using your account at once (close other IPTV apps), or the login expired."
                    404 -> "This channel is offline (HTTP 404)."
                    458, 509, 429 -> "Too many connections on your account (HTTP ${c.responseCode}). Close other IPTV apps and try again."
                    else -> "The stream failed (HTTP ${c.responseCode})."
                }
            }
            if (c is java.net.UnknownHostException) return "Can't reach your provider's server (no internet, or a VPN/DNS is blocking it)."
            c = c.cause
        }
        return when (e.errorCode) {
            androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ->
                "This stream's format isn't supported. Try Settings → Playback → Force HLS format (then reload channels), or another player."
            androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "Couldn't connect to the stream."
            androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED,
            androidx.media3.common.PlaybackException.ERROR_CODE_DECODER_INIT_FAILED -> "This device can't decode this channel's video."
            else -> "Can't play this channel: ${e.errorCodeName}"
        }
    }

    fun retry() { current?.let { play(it, remember = false) } }

    /** The one fallback: an https stream that fails is tried once over http. */
    private var triedHttp = false
    private var triedFree = false
    private var backupTry = 0

    /** True while a channel is loading (shown as "Connecting…"). */
    var connecting by mutableStateOf(false)
        private set

    fun play(ch: Channel, remember: Boolean = true) {
        // Your own channels play in the My Channels player (Plex, YouTube and add-on programmes back to back).
        MyChannels.defOf(ch)?.let { d -> MyChannels.watchFromLive?.invoke(d); return }
        SportMix.kindOf(ch)?.let { k -> SportMix.open?.invoke(k); return }
        Party.bind(player)
        // Another player for Live TV (only when picked, not on start-up).
        if (remember && ExternalPlayer.forLive) {
            ExternalPlayer.toastIf(getApplication(), ExternalPlayer.play(getApplication(), android.net.Uri.parse(ch.url), nameOf(ch)))
            return
        }
        playError = null
        if (gameFeeds.none { it.key == ch.key }) { gameFeeds = emptyList(); gameTitle = null }
        Kids.logWatch("Live TV: " + nameOf(ch))
        triedHttp = false; triedFree = false; backupTry = 0; stalls = 0; feedTries = 0; reconnects = 0; reconnectJob?.cancel()
        updateCornerChoices()
        catchupOf = null
        if (current?.url != ch.url) last = current
        current = ch
        LangMode.liveChannelInMode = LangMode.isModeChannel(ch)
        PlaybackDoctor.newStream()
        tune(StreamHealth.best(ch.url, PlaylistMix.backups[ch.url].orEmpty()), play = playbackAllowed)
        if (remember) {
            recentKeys = (listOf(ch.key) + recentKeys.filter { it != ch.key }).take(20)
            prefs.recentChannels = recentKeys
        }
        wantGuide(ch)
        viewModelScope.launch {
            delay(5_000)   // let it start, then tell Trakt about the channel change
            try { checkLiveScrobble() } catch (_: Exception) {}
        }
    }

    private fun step(delta: Int) {
        // Watching a game with several feeds: ▲▼ switch between its feeds.
        val feeds = gameFeeds
        val fi = feeds.indexOfFirst { it.key == current?.key }
        if (feeds.size > 1 && fi >= 0) { play(feeds[(fi + delta).mod(feeds.size)]); return }
        val list = visibleChannels
        if (list.isEmpty()) return
        val i = list.indexOfFirst { it.url == current?.url }
        play(list[(if (i < 0) 0 else i + delta).mod(list.size)])
    }

    // --- A game's feeds (Sports Center): every channel matched to one game, best first ---

    /** The feeds of the game being watched (empty when not watching from Sports). */
    var gameFeeds by mutableStateOf<List<Channel>>(emptyList())
        private set
    var gameTitle by mutableStateOf<String?>(null)
        private set

    /** Watches a game on [first] (or its best feed), keeping its other feeds one ▲▼ press away. */
    fun watchGame(title: String, feeds: List<Channel>, first: Channel? = null, start: Boolean = true) {
        val ranked = SportsCenter.rankFeeds(feeds.distinctBy { it.key })
        gameFeeds = ranked; gameTitle = title
        if (start) (first ?: ranked.firstOrNull())?.let { play(it) }
        // Few feeds: add the other copies of the same channels (ESPN, ESPN HD, US: ESPN…) so a frozen feed always has somewhere to go.
        if (ranked.size < 4) viewModelScope.launch {
            val all = allChannels
            val extra = withContext(Dispatchers.Default) {
                val keys = ranked.map { PlaylistMix.dedupKey(it.name) }.filter { it.isNotEmpty() }.toSet()
                if (keys.isEmpty()) emptyList() else all.filter { c -> ranked.none { it.key == c.key } && PlaylistMix.dedupKey(c.name) in keys }.take(6)
            }
            if (extra.isNotEmpty() && gameTitle == title) gameFeeds = (gameFeeds + extra).distinctBy { it.key }
        }
    }

    /** "Feed 2 of 4", or null. */
    val feedLabel: String? get() {
        val i = gameFeeds.indexOfFirst { it.key == current?.key }
        return if (gameFeeds.size > 1 && i >= 0) Ui.tr("Feed {0} of {1}").replace("{0}", "${i + 1}").replace("{1}", "${gameFeeds.size}") else null
    }

    /** The game's next feed after this one fails, once around. True when it switched. */
    private var feedTries = 0
    private fun nextFeed(): Boolean {
        val i = gameFeeds.indexOfFirst { it.key == current?.key }
        if (gameFeeds.size < 2 || i < 0 || feedTries >= gameFeeds.size * 2) return false
        feedTries++
        val next = gameFeeds[(i + 1) % gameFeeds.size]
        val keep = feedTries
        play(next)
        feedTries = keep
        android.widget.Toast.makeText(getApplication(), Ui.tr("Feed froze or failed: switched to {0}").replace("{0}", nameOf(next)), android.widget.Toast.LENGTH_SHORT).show()
        return true
    }

    fun next() = step(1)
    fun previous() = step(-1)
    fun playLast() { last?.let { play(it) } }

    fun cycleGroup() { groupIndex = (groupIndex + 1) % groups.size; freshenGroup(groupName) }
    fun selectGroup(i: Int) { if (i in groups.indices) { groupIndex = i; freshenGroup(groupName) } }

    fun toggleFavorite(ch: Channel) {
        favorites = if (ch.key in favorites) favorites - ch.key else favorites + ch.key
        prefs.favorites = favorites
    }

    /** Current and next programme for a channel, if guide data exists. */
    fun nowNext(ch: Channel, now: Long = System.currentTimeMillis()): Pair<Programme?, Programme?> {
        val list = programmesFor(ch).ifEmpty { return null to null }
        val idx = list.indexOfFirst { now >= it.start && now < it.end }
        return if (idx >= 0) list[idx] to list.getOrNull(idx + 1)
        else null to list.firstOrNull { it.start > now }
    }

    // ------------------------------------------------------------ Corner windows (picture-in-picture)

    /** A channel tapped while choosing a corner window goes there; otherwise it plays as usual. */
    fun choose(ch: Channel) {
        if (Corners.picking) Corners.addChannel(getApplication(), ch)?.let { error = it } else play(ch)
    }

    /** A corner channel becomes the main picture, and the main channel takes its corner. */
    fun swapCorner(slot: Corners.Slot) {
        val ch = slot.channel ?: return Corners.toggleSound(slot.id)
        val main = current
        Corners.close(slot.id)
        play(ch)
        if (main != null) Corners.addChannel(getApplication(), main)
        // "Unmute fullscreen": the picture that becomes main gets the sound.
        if (Opt.bool("mv_unmute_full", true)) Corners.giveSoundToMain()
    }

    /**
     * Every picture moves one place: the main channel goes to the first window, each window moves along,
     * and the last window's channel becomes the main picture. (Plex windows just move along.)
     */
    fun rotateScreens() {
        val last = Corners.slots.lastOrNull() ?: return
        val ch = last.channel ?: return Corners.rotateWindows()
        val main = current
        Corners.close(last.id)
        play(ch)
        if (main != null && Corners.addChannel(getApplication(), main) == null) {
            Corners.slots.lastOrNull()?.let { Corners.moveToFront(it.id) }
        }
    }

    /** Channels offered when adding a corner window from a game: recent and favorites first. */
    private fun updateCornerChoices() {
        Corners.channelChoices = (recentChannels + favoriteChannels + channels.take(400)).distinctBy { it.key }.take(400)
    }

    // Every hook this set on shared objects goes too: they held this (cleared) model and its whole channel list.
    // (Only while this is the newest model: a new screen's model may already have set them.)
    override fun onCleared() {
        if (newest === this) {
            EventEpg.onGames = null; FreeChannels.onChange = null; MyChannels.liveSource = { emptyList() }; KidsGuard.nowOn = null
            newest = null
        }
        player.release()
        shift.arm(null)
    }

    // ------------------------------------------------------------ Learning what you watch

    private val habits = getApplication<Application>().getSharedPreferences("tvhub_habits", android.content.Context.MODE_PRIVATE)
    /** Minutes watched per channel per hour of the day (weekday/weekend apart), so Home can suggest what you usually watch now. */
    private var hourly: org.json.JSONObject = try { org.json.JSONObject(habits.getString("hourly", "{}") ?: "{}") } catch (_: Exception) { org.json.JSONObject() }
    /** Minutes watched per programme title on Live TV (what shows you like). */
    var showMinutes by mutableStateOf(loadShowMinutes())
        private set
    private fun loadShowMinutes(): Map<String, Int> = try {
        val o = org.json.JSONObject(habits.getString("shows", "{}") ?: "{}")
        o.keys().asSequence().associateWith { o.getInt(it) }
    } catch (_: Exception) { emptyMap() }
    /** Show titles you follow elsewhere (Trakt, Plex Continue Watching), set by Home, to spot them in the guide. */
    var followTitles by mutableStateOf<Set<String>>(emptySet())

    private fun slot(now: java.util.Calendar = java.util.Calendar.getInstance()): String {
        val weekend = now.get(java.util.Calendar.DAY_OF_WEEK).let { it == java.util.Calendar.SATURDAY || it == java.util.Calendar.SUNDAY }
        return (if (weekend) "e" else "d") + now.get(java.util.Calendar.HOUR_OF_DAY)
    }

    private var learnTick = 0
    private fun learn(c: Channel) {
        val s = slot()
        val ch = hourly.optJSONObject(c.key) ?: org.json.JSONObject().also { hourly.put(c.key, it) }
        ch.put(s, ch.optDouble(s, 0.0) + 0.5)   // half a minute
        nowNext(c).first?.title?.let { t ->
            val k = normalizeTitle(t)
            if (k.length >= 3) showMinutes = showMinutes + (k to ((showMinutes[k] ?: 0) + 1))
        }
        if (++learnTick % 4 == 0) {   // save every 2 minutes
            val o = org.json.JSONObject(); showMinutes.forEach { (k, v) -> o.put(k, v) }
            habits.edit().putString("hourly", hourly.toString()).putString("shows", o.toString()).apply()
        }
    }

    /** Channels you usually watch at this time of day (this hour and the ones either side), best first. */
    fun usuallyNow(max: Int = 12): List<Channel> {
        val cal = java.util.Calendar.getInstance()
        val h = cal.get(java.util.Calendar.HOUR_OF_DAY)
        val prefix = slot(cal).take(1)
        val byKey = channels.associateBy { it.key }
        return hourly.keys().asSequence().mapNotNull { k ->
            val o = hourly.optJSONObject(k) ?: return@mapNotNull null
            val score = o.optDouble("$prefix$h", 0.0) * 2 + o.optDouble("$prefix${(h + 23) % 24}", 0.0) + o.optDouble("$prefix${(h + 1) % 24}", 0.0) +
                0.3 * o.optDouble((if (prefix == "d") "e" else "d") + h, 0.0)
            byKey[k]?.takeIf { score >= 5 }?.let { it to score }
        }.sortedByDescending { it.second }.map { it.first }.distinctBy { it.key }.take(max).toList()
    }

    /** Programmes on now, or starting within [soonMin] minutes, that are shows you watch on Live TV or follow on Trakt/Plex. */
    fun yourShowsOnNow(soonMin: Int = 30, max: Int = 20): List<Pair<Channel, Programme>> {
        val liked = showMinutes.filter { it.value >= 10 }.keys + followTitles.map { normalizeTitle(it) }
        if (liked.isEmpty()) return emptyList()
        val now = System.currentTimeMillis()
        val out = ArrayList<Pair<Channel, Programme>>()
        for (ch in channels.distinctBy { it.key }) {
            val p = programmesFor(ch).firstOrNull { it.end > now && it.start < now + soonMin * 60_000L } ?: continue
            if (normalizeTitle(p.title) in liked) out += ch to p
        }
        // One channel per programme (HD/FHD copies), on now before starting soon, favorites first.
        return out.sortedWith(compareBy({ it.second.start > now }, { it.first.key !in favorites }, { it.second.start }))
            .distinctBy { normalizeTitle(it.second.title) + it.second.start }.take(max)
    }

    private val titleNoiseRx = Regex("\\(.*?\\)|\\[.*?]|\\b(new|live|hd)\\b")
    private val normTitles = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** Guide titles repeat thousands of times, so each is worked out once. */
    private fun normalizeTitle(t: String): String {
        normTitles[t]?.let { return it }
        if (normTitles.size > 50_000) normTitles.clear()
        val n = t.lowercase().replace(titleNoiseRx, "").filter { it.isLetterOrDigit() }
        normTitles[t] = n
        return n
    }

    companion object { @Volatile private var newest: LiveViewModel? = null; const val HOUR = 3_600_000L; const val GUIDE_MAX_AGE = 4 * HOUR; const val EXTRA_GUIDES = "extra_guides"; const val HOURLY = "playlist_hourly"; const val EVENT_SYNC = "event_title_sync" }

    // Last, so every property above is ready before the first load (it uses several of them).
    init {
        newest = this
        FreeChannels.onChange = { reload() }
        MyChannels.liveSource = { allChannels }
        KidsGuard.nowOn = { ch -> System.currentTimeMillis().let { now -> programmesFor(ch).firstOrNull { it.start <= now && it.end > now } } }
        reload(useSaved = true)
        // Series recordings: look for new airings every hour (the guide grows as days pass).
        viewModelScope.launch { while (true) { delay(HOUR); runCatching { SeriesRecordings.apply(getApplication(), this@LiveViewModel) } } }
        // Count watching time per channel (only while it plays).
        viewModelScope.launch {
            while (true) {
                delay(30_000)
                val c = current
                if (c != null && player.isPlaying && catchupOf == null) {
                    watchTime = watchTime + (c.key to ((watchTime[c.key] ?: 0L) + 30_000L))
                    saveWatch()
                    learn(c)
                }
            }
        }
    }
}
