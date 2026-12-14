package com.example.tvhub

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.zip.GZIPInputStream

data class Programme(
    val channelId: String,
    val title: String,
    val desc: String,
    val start: Long,
    val end: Long,
    val subTitle: String = "",   // usually the episode name
    val season: Int = 0,         // 1-based, 0 = unknown
    val episode: Int = 0,        // 1-based, 0 = unknown
    val year: Int = 0,
    val categories: List<String> = emptyList(),
    val icon: String? = null,    // picture from the guide itself, when it has one
)

/** A downloaded guide: programmes by guide channel id, and guide channel ids by (normalized) channel name. */
data class Guide(val programmes: Map<String, List<Programme>>, val idsByName: Map<String, String>)

private val chanPrefixRx = Regex("^[a-z]{2,3}\\s*[:|]\\s*")          // "US: ", "UK | "
private val chanRegionRx = Regex("\\((east|west|e|w|pacific)\\)|\\b(east|west)\\b")
private val chanTagRx = Regex("\\b(fhd|uhd|hd|sd|4k|hevc|h265|1080p?|720p?|backup|raw)\\b")
private val chanNameCache = java.util.concurrent.ConcurrentHashMap<String, String>()

/** Channel names compared loosely: "ESPN HD", "US: ESPN (East)" and "espn" all become "espn". Remembered, since the
 *  guide asks for the same names over and over while it draws. */
fun normalizeChannelName(name: String): String = chanNameCache[name] ?: name.lowercase()
    .replace(chanPrefixRx, "")
    .replace(chanRegionRx, "")
    .replace(chanTagRx, "")
    .filter { it.isLetterOrDigit() }
    .also { if (chanNameCache.size > 60_000) chanNameCache.clear(); chanNameCache[name] = it }

object XmltvParser {
    private val seRx = Regex("(?i)S(\\d+)\\s*E(\\d+)")
    /** Downloads an XMLTV guide (plain or .gz) and keeps only wanted channels within [from, to]. */
    fun fetch(url: String, wantedIds: Set<String>, wantedNames: Set<String>, from: Long, to: Long): Guide {
        Net.get(url, USER_AGENT, 120, "Guide").use { r ->
            // Gzipped guides are spotted by their first bytes, whatever the link ends with.
            var stream: InputStream = java.io.BufferedInputStream(r.body!!.byteStream(), 64 * 1024)
            stream.mark(2)
            val gz = stream.read() == 0x1f && stream.read() == 0x8b
            stream.reset()
            if (gz) stream = GZIPInputStream(stream, 64 * 1024)
            return stream.use { parse(it, wantedIds, wantedNames, from, to) }
        }
    }

    fun parse(stream: InputStream, wantedIds: Set<String>, wantedNames: Set<String>, from: Long, to: Long): Guide {
        val fmt = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US)
        val utc = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"))
        // "20261214183000 +0100": read by hand (guides have 100,000+ of these; SimpleDateFormat is slow). Odd shapes fall back.
        fun time(s: String?): Long {
            if (s == null) return 0L
            val t = s.trim()
            if (t.length >= 14 && (0 until 14).all { t[it].isDigit() }) {
                fun n(a: Int, b: Int) = t.substring(a, b).toInt()
                val rest = t.substring(14).trim()
                val off = when {
                    rest.isEmpty() -> 0
                    rest.length == 5 && (rest[0] == '+' || rest[0] == '-') && rest.substring(1).all { it.isDigit() } ->
                        (if (rest[0] == '-') -1 else 1) * (rest.substring(1, 3).toInt() * 60 + rest.substring(3, 5).toInt())
                    else -> null
                }
                if (off != null) {
                    utc.clear(); utc.set(n(0, 4), n(4, 6) - 1, n(6, 8), n(8, 10), n(10, 12), n(12, 14))
                    return utc.timeInMillis - off * 60_000L
                }
            }
            return try {
                fmt.parse(if (t.contains(' ')) t else "$t +0000")?.time ?: 0L
            } catch (e: Exception) {
                0L
            }
        }

        val out = mutableMapOf<String, MutableList<Programme>>()
        val p = Xml.newPullParser()
        p.setInput(stream, null)

        var ch: String? = null
        var start = 0L
        var stop = 0L
        var title = ""
        var desc = ""
        var sub = ""
        var season = 0
        var episode = 0
        var year = 0
        var inProg = false
        var keep = false   // the programme is for one of your channels (others are skipped without reading them)
        var cats = ArrayList<String>()
        var icon: String? = null
        // <channel id="..."><display-name>ESPN</display-name></channel>: lets channels without a
        // matching tvg-id still find their guide by name.
        val idsByName = HashMap<String, String>()
        val accepted = HashSet<String>(wantedIds)
        var chanId: String? = null

        var event = p.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                when (p.name) {
                    "channel" -> chanId = p.getAttributeValue(null, "id")
                    "display-name" -> if (!inProg) {
                        val id = chanId
                        val n = normalizeChannelName(p.nextText())
                        if (id != null && n.isNotEmpty()) {
                            idsByName.putIfAbsent(n, id)
                            if (n in wantedNames) accepted += id
                        }
                    }
                    "category" -> if (inProg && keep) cats.add(p.nextText().trim())
                    "icon" -> if (inProg && keep && icon == null) icon = p.getAttributeValue(null, "src")
                    "programme" -> {
                        inProg = true
                        ch = p.getAttributeValue(null, "channel")
                        keep = ch != null && ch in accepted
                        start = if (keep) time(p.getAttributeValue(null, "start")) else 0L
                        stop = if (keep) time(p.getAttributeValue(null, "stop")) else 0L
                        title = ""
                        desc = ""
                        sub = ""
                        season = 0
                        episode = 0
                        year = 0
                        cats = ArrayList()
                        icon = null
                    }
                    "title" -> if (inProg && keep && title.isEmpty()) title = p.nextText()
                    "desc" -> if (inProg && keep && desc.isEmpty()) desc = p.nextText()
                    "sub-title" -> if (inProg && keep && sub.isEmpty()) sub = p.nextText()
                    "date" -> if (inProg && keep) year = p.nextText().take(4).toIntOrNull() ?: 0
                    "episode-num" -> if (inProg && keep) {
                        val system = p.getAttributeValue(null, "system").orEmpty()
                        val value = p.nextText().trim()
                        if (system == "xmltv_ns") {
                            // "season.episode.part", zero-based, e.g. "2.4." = S03E05
                            val parts = value.split('.')
                            val s = parts.getOrNull(0)?.substringBefore('/')?.trim()?.toIntOrNull()
                            val e = parts.getOrNull(1)?.substringBefore('/')?.trim()?.toIntOrNull()
                            if (s != null && e != null) { season = s + 1; episode = e + 1 }
                        } else if (season == 0) {
                            // "S03E05", "S3 E5"
                            seRx.find(value)?.let {
                                season = it.groupValues[1].toInt()
                                episode = it.groupValues[2].toInt()
                            }
                        }
                    }
                }
            } else if (event == XmlPullParser.END_TAG && p.name == "programme") {
                inProg = false
                val id = ch
                if (keep && id != null && stop > from && start < to) {
                    out.getOrPut(id) { mutableListOf() }.add(Programme(id, title, desc, start, stop, sub, season, episode, year, cats, icon))
                }
            }
            event = p.next()
        }
        return Guide(out.mapValues { (_, v) -> v.sortedBy { it.start } }, idsByName)
    }
}
