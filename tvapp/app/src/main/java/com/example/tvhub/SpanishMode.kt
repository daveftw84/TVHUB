package com.example.tvhub

import androidx.compose.runtime.Composable
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Tracks

/**
 * Modo Español: Spanish content first everywhere. Spanish live channels and groups at the top of Live TV,
 * Spanish libraries and titles with a Spanish audio track first in Plex, Spanish audio picked by default;
 * anything without Spanish audio gets Spanish subtitles (the file's own, one found online, or AI-translated).
 * Live TV that isn't in Spanish is translated to Spanish subtitles automatically, or only when asked.
 * Works together with Kid Mode (kids content, Spanish first).
 */
object SpanishMode {
    const val KEY = "spanish_mode"
    const val LIVE = "spanish_live_subs"     // auto, ask
    val on: Boolean get() = runCatching { Opt.bool(KEY, false) }.getOrDefault(false)

    private val spanishWords = Regex(
        "(?i)(\\b(es|mx|latino|latin|lat|ar|co|cl|pe|ve|spain|españa|espana|mexico|méxico|spanish|español|espanol|castellano|hispan\\w*)\\b|" +
            "univision|unimas|unimás|telemundo|galavision|galavisión|azteca|estrella|tudn|deportes|telecinco|antena ?3|la ?sexta|cuatro\\b|movistar|" +
            "canal ?(de las estrellas|5|once|sur|13|caracol|rcn)|caracol|rcn|televisa|imagen tv|teleformula|multimedios|cnn en español|cnn espanol|" +
            "discovery en español|nat ?geo latino|disney (xd |junior |jr )?(latino|lat)|cartoon network (la|latino)|nick (latino|lat)|" +
            "hbo latino|cine ?latino|pasiones|tlnovelas|ve plus|v-me|vme|wapa|telemicro|tve\\b|la 1\\b|clan\\b|sky (mx|méxico)|izzi|win sports)"
    )
    private val prefixEs = Regex("^\\s*(\\|?(ES|MX|LAT|LATAM|LATINO|AR|CO|CL|PE|VE|PR|DO|US-ES|ES-US)\\|?\\s*[:|\\-]|\\[(ES|MX|LAT)\\])", RegexOption.IGNORE_CASE)

    fun isSpanishChannel(ch: Channel): Boolean =
        prefixEs.containsMatchIn(ch.name) || prefixEs.containsMatchIn(ch.group) || spanishWords.containsMatchIn(ch.group) || spanishWords.containsMatchIn(ch.name)

    fun isSpanishGroup(group: String) = prefixEs.containsMatchIn(group) || spanishWords.containsMatchIn(group)

    /** 0 for Spanish (first), 1 for the rest, when Spanish mode is on. */
    fun rank(ch: Channel): Int = if (on && !isSpanishChannel(ch)) 1 else 0

    /** Plex: in a Spanish library or the server catalog found a Spanish audio track. */
    fun hasSpanishAudio(vm: PlexViewModel, item: PlexItem): Boolean =
        vm.isSpanish(item) || item.ratingKey in HubServer.spanishAudio || (item.showKey != null && item.showKey in HubServer.spanishAudio)

    /** Live TV: translate captions to Spanish now? (auto, or the viewer turned it on). */
    var liveSubsAsked = false
    val liveTranslate: Boolean get() = on && (Opt.str(LIVE, "auto") == "auto" || liveSubsAsked)

    /** Is the audio that's playing Spanish? Set by the players. */
    @Volatile var audioIsSpanish = false
        private set
    @Volatile private var lastLive = false

    /** A player listener: after tracks load, picks Spanish audio; if there is none, turns on Spanish (or translated) subtitles. */
    fun listener(player: Player, live: Boolean): Player.Listener = object : Player.Listener {
        override fun onTracksChanged(tracks: Tracks) {
            if (!on) return
            lastLive = live
            val audio = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
            val selected = audio.firstNotNullOfOrNull { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it).language } }
            val hasEs = audio.any { g -> (0 until g.length).any { isEs(g.getTrackFormat(it).language) } }
            // Live streams rarely label their audio: a Spanish channel counts as Spanish.
            audioIsSpanish = isEs(selected) || (selected == null && live && liveChannelSpanish)
            if (hasEs && !isEs(selected)) {
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setPreferredAudioLanguage("es").build()
                return
            }
            if (!audioIsSpanish && (!live || liveTranslate)) {
                // Spanish subtitles: the stream's own if it has them, else any subtitles (AI-translated to Spanish on screen).
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .setPreferredTextLanguage("es").setSelectUndeterminedTextLanguage(true).build()
            }
        }
    }

    /** Set by Live TV when a channel starts. */
    @Volatile var liveChannelSpanish = false

    fun isEs(lang: String?) = lang != null && (lang.startsWith("es", true) || lang.startsWith("spa", true))

    /** The language AI translation should use now: Spanish when Spanish mode needs it, else Settings. */
    fun translateTarget(settingTarget: String): String =
        if (on && !audioIsSpanish && settingTarget == "off" && (!lastLive || liveTranslate)) "es" else settingTarget
}

@Composable
fun SpanishModeSettings() {
    SettingsHeader("Modo Español")
    SettingsCard {
        SwitchRow("Spanish mode", SpanishMode.KEY, false, "Spanish channels, movies and shows first; Spanish audio by default", onChange = { Ui.changed() },
            note = "Live TV: Spanish channels and groups at the top. Plex: Spanish libraries and titles with a Spanish audio track first, playing in Spanish. Anything without Spanish audio gets Spanish subtitles (found online or AI-translated). Works with Kid Mode.")
        SettingsDivider()
        ChoiceRow("Live TV not in Spanish", SpanishMode.LIVE, "auto", listOf("auto" to "Spanish subtitles automatically (AI translated)", "ask" to "Only when I turn on subtitles"),
            note = "Live captions are translated to Spanish on the device (or by your server's LibreTranslate on Fire TV).")
    }
}
