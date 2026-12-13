package com.example.tvhub

import android.content.Context
import java.util.Calendar

/**
 * Smart channels TV Hub makes from what you watch (they sit in My Channels and in Live TV's 📺 My Channels group):
 * - Grown-ups: ✨ For You TV (your next episodes plus good unwatched picks), 📺 Binge Catch-Up (next episodes in order),
 *   🎭 Comfort Rewatch (shows you finished or rated 8+ on Trakt) and ✨ <AI theme> (unwatched titles from your top AI row).
 * - Kids: ✨ <Name>'s TV, a non-stop loop of their approved shows (repeats welcome), weighted to what they watch most.
 * With block scheduling on, the schedule is one day long and starts at midnight, so each part of the day gets fitting
 * shows (gentle shows in the morning, dramas at night, calm short shows before bedtime). Rebuilt every 12 hours.
 */
object SmartChannels {
    const val AUTO = "smart_channels_auto"
    const val BLOCKS = "smart_channels_blocks"
    private const val DAY = 24 * 3600_000L

    val on get() = Opt.bool(AUTO, true)
    val blocks get() = Opt.bool(BLOCKS, true)
    fun isSmart(d: MyChannels.Def) = d.sources.singleOrNull()?.kind?.startsWith("smart_") == true
    fun kidsId() = "smart_kids_" + AutoChannels.profileId()

    private fun midnight(): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    /** Makes or refreshes this profile's smart channels (blocking). [force]: rebuild the schedules now. */
    fun update(plex: PlexViewModel, force: Boolean = false) {
        val pid = AutoChannels.profileId()
        val p = Profiles.active
        if (!on) { MyChannels.all.filter { isSmart(it) && it.id.endsWith("_$pid") }.forEach { MyChannels.remove(it.id) }; return }
        if (plex.libraries.isEmpty()) return
        val day = midnight()
        val defs = if (p?.kids == true) listOf("smart_kids" to Ui.tr("✨ {0}'s TV", p.name))
        else buildList {
            add("smart_foryou" to Ui.tr("✨ For You TV"))
            add("smart_binge" to Ui.tr("📺 Binge Catch-Up"))
            add("smart_comfort" to Ui.tr("🎭 Comfort Rewatch"))
            plex.hubAi.firstOrNull()?.title?.let { add("smart_ai" to Ui.tr("✨ {0} Channel", it.replace(Regex("^\\W+"), ""))) }
        }
        defs.forEach { (kind, name) ->
            val id = kind + "_" + pid
            val old = MyChannels.all.firstOrNull { it.id == id }
            // Block-scheduled channels start at today's midnight so their one-day schedule lines up with the clock.
            val created = if (blocks && (kind == "smart_foryou" || kind == "smart_kids")) day else old?.created ?: System.currentTimeMillis()
            if (force || old == null || old.name != name || old.created != created)
                MyChannels.upsert(MyChannels.Def(id, name, listOf(MyChannels.Source(kind, pid, name)), shuffle = false, created = created))
        }
        // An AI theme channel whose row is gone goes too.
        if (p?.kids != true && plex.hubAi.isEmpty()) MyChannels.all.firstOrNull { it.id == "smart_ai_$pid" }?.let { MyChannels.remove(it.id) }
    }

    // ------------------------------------------------------------------ building the schedules
    private class Item(val slot: MyChannels.Slot, val genres: List<String>, val rating: String?, val movie: Boolean, val tag: String, val weight: Int = 1)

    private val showGenres = HashMap<String, List<String>>()
    private fun genresOf(plex: PlexViewModel, showKey: String?): List<String> {
        val k = showKey ?: return emptyList()
        synchronized(showGenres) { showGenres[k]?.let { return it } }
        val g = runCatching { plex.listing("/library/metadata/$k", 1).firstOrNull()?.genres }.getOrNull().orEmpty()
        synchronized(showGenres) { showGenres[k] = g }
        return g
    }

    private fun epSlot(plex: PlexViewModel, show: PlexItem?, e: PlexItem) = MyChannels.Slot(show?.title ?: e.displayTitle,
        "S${e.season} E${e.index} · ${e.title}", e.duration, "plex", e.ratingKey ?: "", show?.let { plex.poster(it) } ?: plex.poster(e), "s:" + (show?.ratingKey ?: e.showKey))
    private fun movieSlot(plex: PlexViewModel, m: PlexItem) = MyChannels.Slot(m.title, m.year.takeIf { it > 0 }?.toString() ?: "Movie", m.duration, "plex",
        m.ratingKey ?: "", plex.poster(m), "m:" + m.ratingKey)

    /** Next unwatched episodes of the shows you're watching, up to [per] each, in order. */
    private fun nextEpisodes(plex: PlexViewModel, per: Int): List<Item> =
        plex.listing("/library/onDeck", 40).filter { it.type == "episode" && it.showKey != null }.distinctBy { it.showKey }.take(20).flatMap { d ->
            val leaves = plex.listing("/library/metadata/${d.showKey}/allLeaves", 400)
            val from = leaves.indexOfFirst { it.ratingKey == d.ratingKey }.coerceAtLeast(0)
            val g = genresOf(plex, d.showKey)
            leaves.drop(from).filter { it.viewCount == 0 }.take(per).map { e -> Item(epSlot(plex, null, e).copy(title = d.displayTitle), g, null, false, "next") }
        }

    private fun libraryItems(plex: PlexViewModel, type: String) =
        plex.libraries.filter { it.type == type }.flatMap { plex.listing("/library/sections/${it.id}/all", 3000) }

    /** Shows you finished or rated 8+ on Trakt: random episodes from each. */
    private fun comfort(ctx: Context, plex: PlexViewModel): List<Item> {
        val done = libraryItems(plex, "show").filter { it.leafCount > 0 && it.viewedLeafCount >= it.leafCount }
        val rated = runCatching {
            val t = TraktAccount.token(ctx) ?: return@runCatching emptyList()
            plex.onPlexEach(TraktApi.ratedHigh(TraktAccount.clientId(ctx), t, "shows").map { it.id }.take(40)).filterNotNull()
        }.getOrDefault(emptyList())
        val rnd = java.util.Random()
        return (rated + done).distinctBy { it.ratingKey }.shuffled(rnd).take(25).flatMap { s ->
            plex.listing("/library/metadata/${s.ratingKey}/allLeaves", 400).shuffled(rnd).take(6).map { Item(epSlot(plex, s, it), s.genres, s.contentRating, false, "comfort") }
        }
    }

    /** Unwatched titles from the AI rows (movies, and each show's first episode), dropping low IMDb scores. */
    private fun aiPicks(plex: PlexViewModel, rows: List<PlexViewModel.AiRow>, minImdb: Double): List<Item> =
        rows.flatMap { it.cards }.mapNotNull { it.item }.distinctBy { it.ratingKey }.filter { i ->
            val score = i.ratingKey?.let { plex.aiScores[it]?.first }
            score == null || score >= minImdb
        }.take(40).mapNotNull { i ->
            when (i.type) {
                "movie" -> if (i.viewCount > 0) null else Item(movieSlot(plex, i), i.genres, i.contentRating, true, "pick")
                "show" -> if (i.viewedLeafCount > 0) null else plex.listing("/library/metadata/${i.ratingKey}/allLeaves", 1).firstOrNull()
                    ?.let { Item(epSlot(plex, i, it), i.genres, i.contentRating, false, "pick") }
                else -> null
            }
        }

    /** The channel's programmes (blocking). Called by My Channels for smart channels. */
    fun slots(ctx: Context, plex: PlexViewModel, d: MyChannels.Def): List<MyChannels.Slot> {
        val kind = d.sources.single().kind
        val list = when (kind) {
            "smart_binge" -> {
                // Shows take turns, each in episode order.
                val q = nextEpisodes(plex, 6).groupBy { it.slot.group }.values.map { ArrayDeque(it) }
                buildList { while (q.any { it.isNotEmpty() }) q.forEach { it.removeFirstOrNull()?.let { x -> add(x.slot) } } }
            }
            "smart_comfort" -> spread(comfort(ctx, plex).map { it.slot })
            "smart_ai" -> aiPicks(plex, plex.hubAi.take(1), plex.aiMinImdb()).map { it.slot }.shuffled()
            "smart_foryou" -> forYou(ctx, plex)
            "smart_kids" -> kids(plex)
            else -> emptyList()
        }
        return list.filter { it.key.isNotEmpty() && it.durationMs > 60_000 }
    }

    /** Shuffled, with no show twice in a row when it can be helped. */
    private fun spread(l: List<MyChannels.Slot>): List<MyChannels.Slot> {
        val left = l.shuffled().toMutableList()
        val out = ArrayList<MyChannels.Slot>()
        while (left.isNotEmpty()) {
            val i = left.indexOfFirst { it.group != out.lastOrNull()?.group }.takeIf { it >= 0 } ?: 0
            out += left.removeAt(i)
        }
        return out
    }

    private fun has(i: Item, vararg words: String) = i.genres.any { g -> words.any { g.contains(it, true) } }

    // ---- ✨ For You TV
    private fun forYou(ctx: Context, plex: PlexViewModel): List<MyChannels.Slot> {
        val next = nextEpisodes(plex, 3)
        val picks = aiPicks(plex, plex.hubAi, maxOf(6.5, plex.aiMinImdb()))
        val comfort = comfort(ctx, plex).filter { i -> i.slot.group !in next.map { it.slot.group } }
        val pool = next + picks
        if (!blocks) {
            // Next episodes and picks take turns.
            val a = ArrayDeque(next); val b = ArrayDeque(picks.shuffled())
            return buildList { while (a.isNotEmpty() || b.isNotEmpty()) { a.removeFirstOrNull()?.let { add(it.slot) }; b.removeFirstOrNull()?.let { add(it.slot) } } }
        }
        val dow = Calendar.getInstance().get(Calendar.DAY_OF_WEEK)
        val weekend = dow == Calendar.FRIDAY || dow == Calendar.SATURDAY || dow == Calendar.SUNDAY
        fun short(i: Item) = i.slot.durationMs in 1..35 * 60_000L
        val parts = listOf(
            // 00:00–06:00 late night: comfort rewatches and comedies.
            Part(0, 6 * 60) { i -> i.tag == "comfort" || has(i, "comedy") },
            // 06:00–12:00 morning: light shows, docuseries, under 35 minutes.
            Part(6 * 60, 12 * 60) { i -> !i.movie && (short(i) || has(i, "documentary", "family", "animation", "reality", "food", "travel")) },
            // 12:00–17:00 afternoon: half-hour sitcoms and comedies.
            Part(12 * 60, 17 * 60) { i -> !i.movie && (has(i, "comedy", "sitcom") || short(i)) },
            // 17:00–20:00 early evening: easy adventures and catching up.
            Part(17 * 60, 20 * 60) { i -> !i.movie && (i.tag == "next" || has(i, "adventure", "action", "family", "animation")) },
            // 20:00–23:30 prime time: dramas, thrillers, sci-fi, next episodes; good movies Fri–Sun.
            Part(20 * 60, 23 * 60 + 30) { i ->
                if (i.movie) weekend && (plex.aiScores[i.slot.key]?.first ?: 0.0) >= 7.0
                else i.tag == "next" || has(i, "drama", "thriller", "crime", "science fiction", "sci-fi", "mystery", "horror")
            },
            // 23:30–24:00 late night again.
            Part(23 * 60 + 30, 24 * 60) { i -> i.tag == "comfort" || has(i, "comedy") },
        )
        return day(parts, pool + comfort, weights = false)
    }

    // ---- ✨ <Kid>'s TV
    private fun kids(plex: PlexViewModel): List<MyChannels.Slot> {
        val plays = AutoChannels.playCounts()
        val seeds = Taste.seeds().map { it.title.lowercase() }.toSet()
        // Shows skipped in under a minute twice lately are left out.
        val skipped = Habits.plays().filter { it.minutes < 1 }.groupingBy { (it.show.ifBlank { it.title }).lowercase() }.eachCount().filter { it.value >= 2 }.keys
        val rnd = java.util.Random()
        val shows = plex.kidsShows.filter { it.title.lowercase() !in skipped }
        val items = shows.shuffled(rnd).take(40).flatMap { s ->
            val w = 1 + 2 * (plays[s.ratingKey] ?: 0).coerceAtMost(10) + (if (s.title.lowercase() in seeds) 6 else 0)
            // Repeats welcome: watched episodes count too.
            plex.listing("/library/metadata/${s.ratingKey}/allLeaves", 400).shuffled(rnd).take(12)
                .map { Item(epSlot(plex, s, it), s.genres, s.contentRating, false, "ep", w) }
        } + plex.kidsMovies.filter { it.title.lowercase() !in skipped }.shuffled(rnd).take(15)
            .map { Item(movieSlot(plex, it), it.genres, it.contentRating, true, "movie", 1 + (if (it.title.lowercase() in seeds) 4 else 0)) }
        // Approved YouTube channels.
        val tube = Kids.activeTube.take(8).flatMap { c ->
            runCatching { YouTube.feed(c.url) }.getOrDefault(emptyList()).filter { KidsTv.searchOk(it) && it.durationSec > 90 }.take(8)
                .map { v -> Item(MyChannels.Slot(v.title, v.channel, v.durationSec * 1000L, "yt", v.url, v.thumb, "y:" + c.url), emptyList(), null, false, "yt") }
        }
        val pool = items + tube
        if (pool.isEmpty()) return emptyList()
        if (!blocks) return weighted(pool, 120)
        val calm = Regex("sleep|bedtime|night|calm|lullab|yoga|gentle|quiet|story|relax|dream|moon", RegexOption.IGNORE_CASE)
        val learn = Regex("abc|alphabet|number|count|song|rhyme|learn|sesame|science|word|letter|phonics|music|sing", RegexOption.IGNORE_CASE)
        fun text(i: Item) = i.slot.title + " " + i.slot.sub + " " + i.genres.joinToString(" ")
        val weekend = Calendar.getInstance().get(Calendar.DAY_OF_WEEK).let { it == Calendar.SATURDAY || it == Calendar.SUNDAY }
        val bed = Opt.str(KidsGuard.BEDTIME, "").split(":").takeIf { it.size == 2 }?.let { (h, m) -> (h.toIntOrNull() ?: 20) * 60 + (m.toIntOrNull() ?: 0) } ?: (20 * 60)
        val wind = (bed - 45).coerceAtLeast(17 * 60)
        val calmPick: (Item) -> Boolean = { i -> !i.movie && (calm.containsMatchIn(text(i)) || i.slot.durationMs <= 15 * 60_000L) }
        val parts = listOf(
            // Overnight (TV is locked at bedtime anyway): calm shows.
            Part(0, 6 * 60, calmPick),
            // 06:00–11:30 morning: learning, songs, gentle preschool shows.
            Part(6 * 60, 11 * 60 + 30) { i -> !i.movie && (learn.containsMatchIn(text(i)) || has(i, "educat", "music", "documentary") || i.rating?.contains("Y") == true) },
            // 11:30–17:00 afternoon: high-energy cartoons, animals, adventures.
            Part(11 * 60 + 30, 17 * 60) { i -> !i.movie && (has(i, "action", "adventure", "animation", "comedy", "animal") || Regex("animal|dino|pup|cat|dog|zoo", RegexOption.IGNORE_CASE).containsMatchIn(text(i))) },
            // 17:00 to 45 minutes before bed: favorite shows, and G/PG movies on weekends.
            Part(17 * 60, wind) { i -> if (i.movie) weekend && (i.rating == null || i.rating.matches(Regex("G|PG|TV-G|TV-Y.*"))) else i.weight >= 3 },
            // The last 45 minutes before bed: calm, short shows.
            Part(wind, bed.coerceAtLeast(wind), calmPick),
            Part(bed.coerceAtLeast(wind), 24 * 60, calmPick),
        ).filter { it.to > it.from }
        return day(parts, pool, weights = true)
    }

    private class Part(val from: Int, val to: Int, val fits: (Item) -> Boolean)

    /** A weighted random run of [n] programmes, never the same one twice in a row. */
    private fun weighted(pool: List<Item>, n: Int): List<MyChannels.Slot> {
        val rnd = java.util.Random()
        val total = pool.sumOf { it.weight }
        return buildList {
            repeat(n) {
                var pick: Item
                var tries = 0
                do {
                    var r = rnd.nextInt(total.coerceAtLeast(1)); pick = pool.first { r -= it.weight; r < 0 }
                } while (pool.size > 1 && pick.slot.key == lastOrNull()?.key && ++tries < 8)
                add(pick.slot)
            }
        }
    }

    /**
     * One day of programmes starting at midnight (the channel starts at midnight too), each part of the day filled from
     * the items that fit it (or everything when nothing fits). Exactly 24 hours long: the last programme is cut to fit.
     */
    private fun day(parts: List<Part>, pool: List<Item>, weights: Boolean): List<MyChannels.Slot> {
        if (pool.isEmpty()) return emptyList()
        val rnd = java.util.Random()
        val out = ArrayList<MyChannels.Slot>()
        var t = 0L
        val used = HashMap<String, Int>()
        // Next episodes stay in order within a show, across the whole day.
        val queues = pool.filter { it.tag == "next" }.groupBy { it.slot.group }.mapValues { ArrayDeque(it.value) }
        for (p in parts) {
            val fit = pool.filter(p.fits).ifEmpty { pool }
            val groups = fit.filter { it.tag == "next" }.map { it.slot.group }.toSet()
            val others = fit.filter { it.tag != "next" }
            val end = p.to * 60_000L
            var guard = 0
            while (t < end && guard++ < 400) {
                val fromQueue = queues.filter { it.key in groups && it.value.isNotEmpty() }.values.toList().takeIf { it.isNotEmpty() && (others.isEmpty() || rnd.nextBoolean()) }
                val pick: Item = if (fromQueue != null) fromQueue[rnd.nextInt(fromQueue.size)].removeFirst() else {
                    val cands = others.ifEmpty { fit }.filter { it.slot.key != out.lastOrNull()?.key }.ifEmpty { others.ifEmpty { fit } }
                    if (weights) {
                        val tot = cands.sumOf { it.weight }
                        var r = rnd.nextInt(tot.coerceAtLeast(1)); cands.first { r -= it.weight; r < 0 }
                    } else cands.minByOrNull { (used[it.slot.key] ?: 0) * 1000 + rnd.nextInt(1000) }!!
                }
                used[pick.slot.key] = (used[pick.slot.key] ?: 0) + 1
                out += pick.slot
                t += pick.slot.durationMs
            }
        }
        // Trim to exactly one day so the schedule repeats in step with the clock.
        while (out.isNotEmpty() && t - out.last().durationMs >= DAY) { t -= out.last().durationMs; out.removeAt(out.size - 1) }
        if (out.isNotEmpty() && t > DAY) out[out.size - 1] = out.last().copy(durationMs = out.last().durationMs - (t - DAY))
        return out
    }
}
