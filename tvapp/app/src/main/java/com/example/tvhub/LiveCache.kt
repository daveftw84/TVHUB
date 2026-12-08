package com.example.tvhub

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Saved copies of Live TV's channel list and guide. Live TV opens at once from what it had last time and checks for
 * changes in the background, instead of downloading the whole playlist and guide before anything plays. The first
 * time (or Force Update) still reads everything.
 */
object LiveCache {
    private const val VERSION = 1

    private fun dir(ctx: Context) = File(ctx.filesDir, "live_cache").apply { mkdirs() }
    private fun file(ctx: Context, kind: String, key: String) =
        File(dir(ctx), kind + "_" + Integer.toHexString(key.hashCode()) + "_" + key.length + ".bin")

    // writeUTF holds at most 65535 bytes; 20000 characters always fit.
    private fun DataOutputStream.str(s: String) = writeUTF(if (s.length > 20_000) s.take(20_000) else s)
    private fun DataOutputStream.opt(s: String?) { writeBoolean(s != null); if (s != null) str(s) }
    private fun DataInputStream.opt(): String? = if (readBoolean()) readUTF() else null

    private fun write(f: File, body: (DataOutputStream) -> Unit) {
        val tmp = File(f.path + ".tmp")
        DataOutputStream(BufferedOutputStream(GZIPOutputStream(tmp.outputStream()), 64 * 1024)).use(body)
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    private fun <T> read(f: File, key: String, body: (DataInputStream) -> T): Pair<T, Long>? = try {
        if (!f.exists()) null
        else DataInputStream(BufferedInputStream(GZIPInputStream(f.inputStream()), 64 * 1024)).use { i ->
            if (i.readInt() != VERSION || i.readUTF() != key) null
            else { val at = i.readLong(); body(i) to at }
        }
    } catch (_: Exception) { null }

    /** The channel list as Live TV last showed it (after your playlist manager changes). */
    fun saveChannels(ctx: Context, key: String, list: List<Channel>) = runCatching {
        write(file(ctx, "ch", key)) { o ->
            o.writeInt(VERSION); o.writeUTF(key); o.writeLong(System.currentTimeMillis()); o.writeInt(list.size)
            for (c in list) {
                o.str(c.name); o.str(c.url); o.str(c.group); o.opt(c.logo); o.opt(c.tvgId); o.writeInt(c.archiveDays)
                o.opt(c.catchupSource); o.opt(c.uid); o.opt(c.origGroup)
            }
        }
    }

    /** The saved channel list and when it was saved, or null. */
    fun loadChannels(ctx: Context, key: String): Pair<List<Channel>, Long>? = read(file(ctx, "ch", key), key) { i ->
        List(i.readInt()) {
            Channel(name = i.readUTF(), url = i.readUTF(), group = i.readUTF(), logo = i.opt(), tvgId = i.opt(),
                archiveDays = i.readInt(), catchupSource = i.opt(), uid = i.opt(), origGroup = i.opt())
        }
    }

    /** The guide as downloaded (only your channels, yesterday to tomorrow). */
    fun saveGuide(ctx: Context, key: String, g: Guide) = runCatching {
        write(file(ctx, "epg", key)) { o ->
            o.writeInt(VERSION); o.writeUTF(key); o.writeLong(System.currentTimeMillis())
            o.writeInt(g.idsByName.size)
            for ((k, v) in g.idsByName) { o.str(k); o.str(v) }
            o.writeInt(g.programmes.size)
            for ((id, list) in g.programmes) {
                o.str(id); o.writeInt(list.size)
                for (p in list) {
                    o.str(p.title); o.str(p.desc); o.writeLong(p.start); o.writeLong(p.end); o.str(p.subTitle)
                    o.writeInt(p.season); o.writeInt(p.episode); o.writeInt(p.year)
                    o.writeInt(p.categories.size); p.categories.forEach { o.str(it) }
                    o.opt(p.icon)
                }
            }
        }
    }

    fun loadGuide(ctx: Context, key: String): Pair<Guide, Long>? = read(file(ctx, "epg", key), key) { i ->
        val names = HashMap<String, String>()
        repeat(i.readInt()) { names[i.readUTF()] = i.readUTF() }
        val progs = HashMap<String, List<Programme>>()
        repeat(i.readInt()) {
            val id = i.readUTF()
            progs[id] = List(i.readInt()) {
                Programme(channelId = id, title = i.readUTF(), desc = i.readUTF(), start = i.readLong(), end = i.readLong(),
                    subTitle = i.readUTF(), season = i.readInt(), episode = i.readInt(), year = i.readInt(),
                    categories = List(i.readInt()) { i.readUTF() }, icon = i.opt())
            }
        }
        Guide(progs, names)
    }
}

/** Asks the panel for this channel's guide when it's on screen and the full guide doesn't have it (Xtream Codes). */
@Composable
fun GuideOnDemand(vm: LiveViewModel, ch: Channel) {
    LaunchedEffect(ch.key) { vm.wantGuide(ch) }
}
