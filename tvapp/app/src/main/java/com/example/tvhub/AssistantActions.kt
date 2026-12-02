package com.example.tvhub

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** What the assistant's tools do in the app. [go] opens a screen (home, live, guide, library, ...). */
fun assistantActions(
    ctx: Context, live: LiveViewModel, plex: PlexViewModel, tube: YouTubeViewModel,
    go: (String) -> Unit, onParty: () -> Unit,
): suspend (String, JSONObject) -> String {
    Assistant.knowledge = SettingsCatalog.knowledge(ctx)
    return assistantActions@{ name, input ->
    fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
    fun j(vararg pairs: Pair<String, Any?>) = JSONObject().apply { pairs.forEach { (k, v) -> put(k, v ?: JSONObject.NULL) } }.toString()
    when (name) {
        "navigate" -> {
            val screen = input.optString("screen")
            if (screen == "trakt") { go("library"); plex.openTrakt() } else go(screen)
            "Opened $screen."
        }

        "search_media" -> {
            val q = input.optString("query")
            val hits = plex.quickSearch(q).take(15).map {
                JSONObject().put("rating_key", it.ratingKey).put("title", it.title).put("year", it.year).put("type", it.type)
                    .put("watched", it.watched).put("episodes", it.leafCount).put("episodes_watched", it.viewedLeafCount)
            }
            val chans = live.channels.distinctBy { it.key }.filter { norm(live.nameOf(it)).contains(norm(q)) || norm(it.name).contains(norm(q)) }.take(8)
                .map { JSONObject().put("channel_key", it.key).put("channel", live.nameOf(it)).put("now", live.nowNext(it).first?.title) }
            JSONObject().put("plex", JSONArray(hits)).put("live_channels", JSONArray(chans)).toString()
        }

        "play_plex" -> {
            val rk = input.optString("rating_key")
            val s = plex.server ?: throw IllegalStateException("Not signed in to Plex.")
            val item = withContext(Dispatchers.IO) { PlexApi.page(s, plex.clientId, "/library/metadata/$rk", 0, 1).items.firstOrNull() }
                ?: throw IllegalStateException("Not found on Plex.")
            val target = if (item.type == "show" || item.type == "season") {
                val leaves = withContext(Dispatchers.IO) { PlexApi.page(s, plex.clientId, "/library/metadata/$rk/allLeaves", 0, 5000).items }
                    .sortedWith(compareBy({ it.season }, { it.index }))
                val se = input.optInt("season", 0); val ep = input.optInt("episode", 0)
                when {
                    se > 0 -> leaves.firstOrNull { it.season == se && (ep == 0 || it.index == ep) }
                    input.optString("mode") == "start" -> leaves.firstOrNull { it.season > 0 }
                    else -> leaves.firstOrNull { it.viewOffset > 0 && it.viewCount == 0 } ?: leaves.firstOrNull { it.viewCount == 0 && it.season > 0 } ?: leaves.firstOrNull()
                } ?: throw IllegalStateException("No episodes found.")
            } else item
            val start = if (input.optString("mode") == "start") 0L else target.viewOffset
            go("library")
            plex.play(target.copy(viewOffset = start))
            "Playing ${target.displayTitle}" + (if (target.type == "episode") " S${target.season} E${target.index} \"${target.title}\"" else "") +
                (if (start > 0) " from ${start / 60000} min" else "") + ". Episodes play on automatically."
        }

        "find_live" -> {
            val q = input.optString("query").lowercase()
            val words = q.split(' ').filter { it.length > 1 }
            val now = System.currentTimeMillis()
            val out = JSONArray()
            val seen = HashSet<String>()
            // Sports listings first (teams, leagues), then anything in the guide or the event channels' names.
            for (e in live.sportsEvents) {
                val text = (e.title + " " + e.sport + " " + (e.league ?: "")).lowercase()
                if (words.none { it in text } && !(q.contains("football") && e.sport.contains("football", true))) continue
                if (e.end < now) continue
                for (ch in e.channels.take(3)) if (seen.add(ch.key)) out.put(JSONObject().put("channel_key", ch.key).put("channel", live.nameOf(ch))
                    .put("what", e.title).put("league", e.league).put("live_now", e.start <= now).put("starts", java.text.SimpleDateFormat("EEE h:mm a").format(java.util.Date(e.start))))
            }
            for (ch in live.channels.distinctBy { it.key }) {
                if (out.length() >= 20) break
                val p = live.nowNext(ch).first
                val text = (live.nameOf(ch) + " " + ch.name + " " + ch.group + " " + (p?.title ?: "") + " " + (p?.desc ?: "")).lowercase()
                if (words.isNotEmpty() && words.all { it in text } && seen.add(ch.key))
                    out.put(JSONObject().put("channel_key", ch.key).put("channel", live.nameOf(ch)).put("what", p?.title).put("live_now", true))
            }
            if (out.length() == 0) "Nothing matching \"$q\" in the guide or on the event channels right now." else out.toString()
        }

        "play_channels" -> {
            val keys = input.optJSONArray("channel_keys")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
            val chans = keys.mapNotNull { k -> live.allChannels.firstOrNull { it.key == k } }
            if (chans.isEmpty()) throw IllegalStateException("Those channels aren't in the playlist.")
            Corners.closeAll()
            live.play(chans.first())
            go("live")
            chans.drop(1).take(3).forEach { Corners.addChannel(ctx, it) }
            if (chans.size == 2) Corners.useLayout(Corners.Layout.SIDE)
            "Playing " + chans.joinToString(" and ") { live.nameOf(it) } + if (chans.size > 1) " side by side." else "."
        }

        "play_youtube" -> {
            val v = tube.quickSearch(input.optString("query")).firstOrNull() ?: throw IllegalStateException("Nothing found on YouTube.")
            go("youtube"); tube.play(v)
            "Playing \"${v.title}\" from ${v.channel}."
        }

        "play_music" -> {
            val songs = withContext(Dispatchers.IO) { Music.searchAll(input.optString("query")).songs }.take(30)
            if (songs.isEmpty()) throw IllegalStateException("No songs found.")
            MusicPlayer.playAll(ctx, songs)
            "Playing ${songs.first().title} by ${songs.first().artist}, then ${songs.size - 1} more."
        }

        "party_mode" -> {
            if (input.optString("action") == "stop") { PartyMode.stop(); "Party's over." } else {
                val req = input.optJSONArray("songs")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
                val songs = withContext(Dispatchers.IO) { PartyMode.findSongs(req) }
                if (songs.isEmpty()) throw IllegalStateException("Couldn't find those songs.")
                PartyMode.start(ctx, songs, input.optString("dj_intro"), input.optString("vibe"))
                onParty()
                "Party mode on: ${songs.size} songs queued, visuals and lyrics on screen."
            }
        }

        "trakt_list" -> withContext(Dispatchers.IO) {
            val k = TraktAccount.clientId(ctx)
            val t = TraktAccount.token(ctx) ?: throw IllegalStateException("Sign in to Trakt first (Settings > Trakt).")
            val listName = input.optString("list_name")
            val lists = TraktApi.ownLists(k, t)
            when (input.optString("action")) {
                "list_all" -> JSONArray(lists.map { "${it.name} (${it.count})" }).toString()
                "show" -> {
                    val l = lists.firstOrNull { it.name.equals(listName, true) } ?: throw IllegalStateException("No list called $listName.")
                    JSONArray(TraktApi.listItems(k, t, l.id).map { "${it.id.title} (${it.year})" }).toString()
                }
                else -> {
                    val list = lists.firstOrNull { it.name.equals(listName, true) }
                        ?: if (input.optString("action") != "remove") TraktApi.createList(k, t, listName) else throw IllegalStateException("No list called $listName.")
                    val wanted = input.optJSONArray("titles")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty()
                    val found = wanted.mapNotNull { w ->
                        val hits = runCatching { TraktApi.searchTitles(k, w.getString("title")) }.getOrDefault(emptyList())
                        hits.firstOrNull { h -> norm(h.title) == norm(w.getString("title")) && (!w.has("year") || h.year == w.optInt("year")) &&
                            (!w.has("type") || h.id.isShow == (w.optString("type") == "show")) } ?: hits.firstOrNull()
                    }
                    if (input.optString("action") == "remove") found.forEach { TraktApi.removeFromList(k, t, list.id, it.id) }
                    else if (found.isNotEmpty()) TraktApi.addManyToList(k, t, list.id, found.map { it.id })
                    "${if (input.optString("action") == "remove") "Removed" else "Added"} ${found.size} of ${wanted.size} to \"${list.name}\": " + found.joinToString { it.title }
                }
            }
        }

        "auto_playlist" -> {
            val n = plex.addAutoPlaylist(input.optString("name"), input.optString("studio_or_network"), input.optString("genre"), input.optBoolean("sync_to_trakt"))
            "Made \"${input.optString("name")}\" with $n titles from Plex. It's a row on Home and updates itself" +
                (if (input.optBoolean("sync_to_trakt")) ", and the Trakt list of the same name is kept up to date." else ".")
        }

        "home_rows" -> {
            val hidden = Opt.set(Opt.HOME_HIDDEN).toMutableSet()
            when (input.optString("action")) {
                "list" -> JSONArray(HomeCategory.values().map { "${it.label}${if (it.name in hidden) " (hidden)" else ""}" }).toString()
                else -> {
                    val row = HomeCategory.values().firstOrNull { norm(it.label).contains(norm(input.optString("row"))) } ?: throw IllegalStateException("No row like that.")
                    if (input.optString("action") == "hide") hidden += row.name else hidden -= row.name
                    Opt.set(Opt.HOME_HIDDEN, hidden)
                    "${if (input.optString("action") == "hide") "Hid" else "Showing"} ${row.label}."
                }
            }
        }

        "set_reminder", "record" -> {
            val now = System.currentTimeMillis()
            val title = input.optString("title")
            val chKey = input.optString("channel_key").ifEmpty { null }
            val fmt = java.text.SimpleDateFormat("EEE h:mm a", java.util.Locale.getDefault())
            fun chan(k: String) = live.allChannels.firstOrNull { it.key == k }
            if (name == "record" && input.optString("action") == "list")
                return@assistantActions ScheduledRecordings.upcoming(ctx).joinToString("\n").ifEmpty { "No recordings scheduled." } +
                    (if (Recorder.active.isNotEmpty()) "\nRecording now: " + Recorder.active.values.joinToString() else "") +
                    SeriesRecordings.rules().joinToString("") { "\nSeries: ${it.first}" + (it.second?.let { k -> " on " + (chan(k)?.let(live::nameOf) ?: k) } ?: "") }
            if (name == "record" && input.optString("action") == "stop_series") { SeriesRecordings.remove(title); return@assistantActions "Stopped recording every \"$title\"." }
            // A series: a rule that keeps recording new airings (episodes that haven't aired yet included).
            if (name == "record" && input.optString("action") == "series") {
                if (title.isEmpty()) throw IllegalStateException("Which show?")
                SeriesRecordings.add(title, chKey)
                val n = SeriesRecordings.apply(ctx, live)
                return@assistantActions "Series recording on for \"$title\"" + (chKey?.let { " on " + (chan(it)?.let(live::nameOf) ?: it) } ?: "") +
                    ": $n airings in the guide scheduled now; new ones are added as the guide fills in (each goes into the Trakt collection when it records)." +
                    "\n" + ScheduledRecordings.upcoming(ctx).take(10).joinToString("\n")
            }
            // What's on now on a channel ("record this").
            if (name == "record" && title.isEmpty()) {
                val ch = chKey?.let(::chan) ?: live.current ?: throw IllegalStateException("Which channel? Nothing is playing.")
                val p = live.nowNext(ch).first
                return@assistantActions ScheduledRecordings.schedule(ctx, ch.url, live.nameOf(ch) + (p?.let { " · " + it.title } ?: ""), now, p?.end ?: (now + 3_600_000L))
            }
            var airings = live.findAirings(title, 40)
            if (chKey != null) airings = airings.filter { it.first.key == chKey }.ifEmpty { airings }
            // Games and events found by name (no guide): use the channel and the listed time.
            if (airings.isEmpty()) {
                val q = title.lowercase().split(' ').filter { it.length > 2 }
                val ev = live.sportsEvents.firstOrNull { e -> e.end > now && q.isNotEmpty() && q.all { it in (e.title + " " + (e.league ?: "")).lowercase() } }
                    ?: throw IllegalStateException("\"$title\" isn't in the guide. Try find_live for the exact name or channel.")
                val ch = (chKey?.let(::chan) ?: ev.channels.firstOrNull()) ?: throw IllegalStateException("No channel for ${ev.title}.")
                airings = listOf(ch to Programme(ch.key, ev.title, "", ev.start, ev.end))
            }
            airings.take(1).joinToString("\n") { (ch, p) ->
                if (name == "set_reminder") {
                    Reminders.set(ctx, "${ch.key}-${p.start}", p.title, "Starting now on ${live.nameOf(ch)}", p.start)
                    "Reminder set: ${p.title}, ${fmt.format(java.util.Date(p.start))} on ${live.nameOf(ch)}."
                } else ScheduledRecordings.schedule(ctx, ch.url, p.title, p.start, p.end, p.season, p.episode) + " (on ${live.nameOf(ch)})"
            }
        }

        "auto_download" -> {
            val rk = input.optString("rating_key")
            when (input.optString("action")) {
                "list" -> AutoDownloads.shows().joinToString("\n") { it.second }.ifEmpty { "No shows download automatically." }
                "remove" -> { AutoDownloads.remove(rk); "New episodes won't download automatically any more." }
                "run" -> plex.runAutoDownloads()
                else -> {
                    if (rk.isEmpty()) throw IllegalStateException("Need the show's rating_key from search_media.")
                    AutoDownloads.add(rk, input.optString("title").ifEmpty { rk })
                    plex.runAutoDownloads(rk) + "\nNew episodes will download as they arrive on Plex (checked every 6 hours while TV Hub runs)."
                }
            }
        }

        "change_setting" -> {
            val key = input.optString("key"); val value = input.optString("value")
            SettingsCatalog.change(ctx, key, value)
        }

        "diagnose_playback" -> withContext(Dispatchers.IO) {
            val url = live.current?.url?.takeIf { live.player.isPlaying || live.player.playbackState == androidx.media3.common.Player.STATE_BUFFERING }
                ?: plex.playing?.let { plex.streamUrl(it) } ?: live.current?.url
            if (url == null) "Nothing is playing. Start the channel or video that buffers, then ask again." else PlaybackDoctor.diagnose(ctx, url)
        }

        "restart_player" -> {
            val a = CastHub.activity?.get() ?: throw IllegalStateException("Open TV Hub on screen first.")
            val tab = if (input.optString("screen") == "library") "LIBRARY" else "LIVE"
            withContext(Dispatchers.Main) { kotlinx.coroutines.delay(1500); PlaybackDoctor.restart(a, tab) }
            "Restarting the player now; it comes back in a few seconds."
        }

        "kid_mode" -> {
            if (Profiles.kids) throw IllegalStateException("Kid Mode can only be changed from a grown-up's profile.")
            val v = input.optString("value")
            suspend fun focusOn(word: String): String {
                Kids.chooseFocus(word)
                if (word.isEmpty()) return "Kid Mode shows all kids content again."
                // Their YouTube channel too (e.g. PBS KIDS), so videos fill in.
                val c = withContext(Dispatchers.IO) { runCatching { YouTube.search("$word kids").second.firstOrNull { it.name.contains(word, true) } }.getOrNull() }
                if (c != null && !Kids.isApproved(c.url)) Kids.toggleTube(c)
                val n = live.allChannels.distinctBy { it.key }.count { Kids.isKidsChannel(it) }
                return "Kid Mode is now only $word: $n live channels" + (c?.let { ", ${it.name} on YouTube" } ?: "") + " and $word titles from Plex."
            }
            when (input.optString("action")) {
                "set_focus" -> focusOn(v)
                "start" -> {
                    val msg = focusOn(v)
                    val kidsProfile = Profiles.all.firstOrNull { it.kids } ?: Profiles.newProfile("Kids", null, true).also { Profiles.upsert(it) }
                    val a = CastHub.activity?.get() ?: throw IllegalStateException("Open TV Hub on screen first.")
                    withContext(Dispatchers.Main) { kotlinx.coroutines.delay(1500); Profiles.switchTo(a, kidsProfile) }
                    "$msg Switching to ${kidsProfile.name}'s profile now."
                }
                "status" -> j("focus" to Kids.focus.ifEmpty { "none" }, "age" to Kids.ages.firstOrNull { it.id == Kids.age }?.label, "allowed" to Kids.allowed.joinToString(),
                    "youtube_channels" to Kids.tubeChannels.joinToString { it.name }, "exit_pin_set" to Kids.exitPinSet(),
                    "kids_profiles" to Profiles.all.filter { it.kids }.joinToString { it.name })
                "activity" -> Kids.activity().takeLast(40).joinToString("\n").ifEmpty { "Nothing watched in Kid Mode yet." }
                "set_age" -> { Kids.chooseAge(v); "Kid Mode age set to $v." }
                "allow_source" -> { if (v !in Kids.allowed) Kids.toggleSource(v); "Kids can now use $v." }
                "block_source" -> { if (v in Kids.allowed) Kids.toggleSource(v); "Blocked $v in Kid Mode." }
                "approve_youtube" -> {
                    val c = withContext(Dispatchers.IO) { YouTube.search(v).second.firstOrNull() } ?: throw IllegalStateException("Channel not found.")
                    if (!Kids.isApproved(c.url)) Kids.toggleTube(c)
                    "Approved ${c.name} for Kid Mode."
                }
                else -> "Unknown action."
            }
        }

        "whats_on" -> j(
            "live_tv" to live.current?.let { live.nameOf(it) + " · " + (live.nowNext(it).first?.title ?: "") },
            "plex" to plex.playing?.displayTitle, "youtube" to tube.playing?.title,
            "music" to MusicPlayer.current?.let { it.title + " by " + it.artist },
            "continue_watching" to plex.hubContinue.take(10).joinToString { it.title + " (" + it.subtitle + ")" })

        else -> "Unknown tool $name."
    }
}
}
