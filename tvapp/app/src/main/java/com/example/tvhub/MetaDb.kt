package com.example.tvhub

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * TV Hub's own database on the device for everything it looks up (Trakt, sports, AniList, Fanart.tv, add-ons, guides):
 * answers come from here while fresh, so screens open instantly, and the last copy is used when a service is down
 * or the internet drops. Your Plex library isn't stored here (that comes from Plex / the TV Hub server).
 * Old entries are cleared after 30 days.
 */
object MetaDb {
    private var db: SQLiteDatabase? = null

    private class Helper(ctx: Context) : SQLiteOpenHelper(ctx, "tvhub_meta.db", null, 1) {
        override fun onCreate(d: SQLiteDatabase) { d.execSQL("CREATE TABLE kv(k TEXT PRIMARY KEY, v TEXT NOT NULL, at INTEGER NOT NULL)") }
        override fun onUpgrade(d: SQLiteDatabase, o: Int, n: Int) { d.execSQL("DROP TABLE IF EXISTS kv"); onCreate(d) }
    }

    fun init(ctx: Context) {
        if (db != null) return
        db = runCatching { Helper(ctx.applicationContext).writableDatabase }.getOrNull()
        Thread { runCatching { db?.delete("kv", "at < ?", arrayOf((System.currentTimeMillis() - 30L * 86_400_000L).toString())) } }.start()
    }

    private fun read(k: String): Pair<String, Long>? = runCatching {
        db?.rawQuery("SELECT v, at FROM kv WHERE k = ?", arrayOf(k))?.use { c -> if (c.moveToFirst()) c.getString(0) to c.getLong(1) else null }
    }.getOrNull()

    private fun write(k: String, v: String) {
        // Android reads a row through a 2 MB window: bigger rows were saved but could never be read back.
        if (v.length > 1_900_000 || (v.length > 600_000 && v.toByteArray(Charsets.UTF_8).size > 1_900_000)) return
        runCatching { db?.insertWithOnConflict("kv", null, ContentValues().apply { put("k", k); put("v", v); put("at", System.currentTimeMillis()) }, SQLiteDatabase.CONFLICT_REPLACE) }
    }

    /** The saved answer for [key] if younger than [ttlMs], else [fetch] (saved); the old answer when fetching fails. */
    fun cached(key: String, ttlMs: Long, fetch: () -> String): String {
        val hit = read(key)
        if (hit != null && System.currentTimeMillis() - hit.second < ttlMs) return hit.first
        return try { fetch().also { write(key, it) } } catch (e: Exception) { hit?.first ?: throw e }
    }

    /** The saved answer for [key] and when it was saved, without fetching. */
    fun peek(key: String): Pair<String, Long>? = read(key)
    /** Saves an answer now. */
    fun put(key: String, value: String) = write(key, value)

    /** Always asks the service (for your own lists, which change), keeps the answer for when it can't be reached. */
    fun fallback(key: String, fetch: () -> String): String = cached(key, 0L, fetch)

    fun clear() = runCatching { db?.delete("kv", null, null) }
}
