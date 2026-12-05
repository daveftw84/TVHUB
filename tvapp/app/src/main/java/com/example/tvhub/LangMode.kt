package com.example.tvhub

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Tracks

/**
 * Language modes: Spanish (Modo Español), Indian (Hindi, Tamil, Telugu, ...) and Asian (Korean, Chinese, Thai or
 * Japanese). Same rules for each: that language's live channels and groups first, Plex libraries and titles with
 * that audio first and played in it, its subtitles (found online or AI-translated) for everything else, live TV in
 * other languages translated automatically or on request, free public channels in that language added as a
 * backup, and the region's streaming apps first. Works with Kid Mode. Spanish mode also turns the app's menus Spanish.
 */
object LangMode {
    const val KEY = "lang_mode"            // off, es, in, asia
    const val IN_LANG = "lang_mode_in"     // hi, ta, te, ml, kn, bn, pa, mr, gu
    const val ASIA_LANG = "lang_mode_asia" // ko, zh, th, ja
    const val LIVE = "lang_live_subs"      // auto, ask
    const val FREE = "lang_free_channels"  // add free public channels in the mode's language

    data class Mode(val id: String, val label: String, val flag: String, val row: String, val words: Regex, val prefix: Regex, val lib: Regex,
                    val iptv: List<String>)

    private fun re(s: String) = Regex(s, RegexOption.IGNORE_CASE)

    val modes = listOf(
        Mode("es", "Spanish", "🇪🇸", "🇪🇸 En Español",
            re("(\\b(es|mx|latino|latin|lat|spain|españa|espana|mexico|méxico|spanish|español|espanol|castellano|hispan\\w*)\\b|univision|unimas|unimás|telemundo|" +
                "galavision|galavisión|azteca|estrella|tudn|deportes|telecinco|antena ?3|la ?sexta|movistar|caracol|rcn|televisa|imagen tv|multimedios|" +
                "cnn en español|disney (xd |junior |jr )?(latino|lat)|cartoon network (la|latino)|nick (latino|lat)|hbo latino|cine ?latino|pasiones|tlnovelas|" +
                "v-me|vme|wapa|telemicro|\\btve\\b|win sports)"),
            re("^\\s*(\\|?(ES|MX|LAT|LATAM|LATINO|AR|CO|CL|PE|VE|PR|DO|US-ES|ES-US)\\|?\\s*[:|\\-]|\\[(ES|MX|LAT)\\])"),
            re("spanish|espa[nñ]ol|latino|castellano"), listOf("spa")),
        Mode("in", "Indian", "🇮🇳", "🇮🇳 Indian",
            re("(\\b(india|indian|hindi|tamil|telugu|malayalam|kannada|bengali|bangla|punjabi|marathi|gujarati|desi|bollywood|tollywood|kollywood)\\b|" +
                "star (plus|bharat|gold|maa|vijay|jalsha|pravah|sports \\d|sports hindi)|zee ?(tv|cinema|tamil|telugu|kannada|bangla|marathi|news|anmol)?\\b|" +
                "sony (sab|max|set|ten|entertainment|marathi|aath|pal)|colors|sun (tv|music|news)|asianet|aaj tak|ndtv|abp|times now|republic|\\betv\\b|" +
                "gemini|surya|polimer|kalaignar|\\bptc\\b|b4u|9xm|dd (national|sports|news)|and ?tv|&tv|zing|mastiii|b4u|india today|news18)"),
            re("^\\s*(\\|?(IN|IND|INDIA|HINDI|TAMIL|TELUGU|DESI)\\|?\\s*[:|\\-]|\\[(IN|IND)\\])"),
            re("hindi|bollywood|indian|desi|tamil|telugu|malayalam|kannada|bengali|punjabi"), listOf("hin", "tam", "tel", "mal", "kan", "ben", "pan", "mar", "guj")),
        Mode("ko", "Korean", "🇰🇷", "🇰🇷 Korean",
            re("(\\b(korea|korean|k-drama|kdrama|kpop|k-pop)\\b|\\bkbs|\\bmbc|\\bsbs|\\btvn\\b|jtbc|arirang|mnet|\\bytn\\b|channel a|tv chosun|\\bmbn\\b|ena\\b)"),
            re("^\\s*(\\|?(KR|KOR|KOREA)\\|?\\s*[:|\\-]|\\[KR\\])"), re("korean|k-?drama|korea"), listOf("kor")),
        Mode("zh", "Chinese", "🇨🇳", "🇨🇳 Chinese",
            re("(\\b(china|chinese|mandarin|cantonese|c-drama|cdrama)\\b|cctv|\\btvb|phoenix|\\bcts\\b|\\bctv\\b|\\bttv\\b|\\bftv\\b|\\bcti\\b|hunan|dragon tv|jiangsu|zhejiang|cgtn|\\btvbs)"),
            re("^\\s*(\\|?(CN|CHN|HK|TW|CHINA)\\|?\\s*[:|\\-]|\\[(CN|HK|TW)\\])"), re("chinese|c-?drama|mandarin|cantonese"), listOf("zho")),
        Mode("th", "Thai", "🇹🇭", "🇹🇭 Thai",
            re("(\\b(thai|thailand)\\b|ch ?3\\b|ch ?7\\b|thai ?pbs|mcot|workpoint|one ?31|\\bgmm|amarin|\\bpptv|true4u|mono ?29)"),
            re("^\\s*(\\|?(TH|THA|THAI)\\|?\\s*[:|\\-]|\\[TH\\])"), re("thai"), listOf("tha")),
        Mode("ja", "Japanese", "🇯🇵", "🇯🇵 Japanese",
            re("(\\b(japan|japanese|anime)\\b|\\bnhk|\\btbs\\b|fuji ?tv|tv asahi|nippon tv|\\bntv\\b|tv tokyo|wowow|animax|at-x)"),
            re("^\\s*(\\|?(JP|JPN|JAPAN)\\|?\\s*[:|\\-]|\\[JP\\])"), re("japanese|anime|japan"), listOf("jpn")),
    )

    val indianLanguages = listOf("hi" to "Hindi", "ta" to "Tamil", "te" to "Telugu", "ml" to "Malayalam", "kn" to "Kannada", "bn" to "Bengali",
        "pa" to "Punjabi", "mr" to "Marathi", "gu" to "Gujarati")
    val asianLanguages = listOf("ko" to "Korean", "zh" to "Chinese", "th" to "Thai", "ja" to "Japanese")

    /** The mode setting (Spanish mode from older versions included). */
    val setting: String get() = runCatching {
        Opt.str(KEY, "").ifEmpty { if (Opt.bool("spanish_mode", false)) "es" else "off" }
    }.getOrDefault("off")

    /** The active mode (Asian mode resolves to the chosen language). */
    val mode: Mode? get() = when (val s = setting) {
        "off", "" -> null
        "asia" -> modes.firstOrNull { it.id == runCatching { Opt.str(ASIA_LANG, "ko") }.getOrDefault("ko") }
        else -> modes.firstOrNull { it.id == s }
    }
    val on: Boolean get() = mode != null
    val spanish: Boolean get() = mode?.id == "es"

    /** The main language code (for audio, subtitles and translation). */
    val lang: String get() = when (mode?.id) {
        null -> "en"
        "in" -> runCatching { Opt.str(IN_LANG, "hi") }.getOrDefault("hi")
        else -> mode!!.id
    }
    /** The language movie and show stories are shown in (from Trakt, no AI): the mode's, or Spanish when the app is in Spanish. */
    val storyLang: String? get() = if (on) lang.takeIf { it != "en" } else if (Ui.spanish) "es" else null
    /** Every language that counts as "in the mode" (Indian mode accepts all Indian languages, the chosen one first). */
    val langs: List<String> get() = if (mode?.id == "in") listOf(lang) + indianLanguages.map { it.first }.filter { it != lang } else listOf(lang)

    private val iso3 = mapOf("es" to "spa", "hi" to "hin", "ta" to "tam", "te" to "tel", "ml" to "mal", "kn" to "kan", "bn" to "ben", "pa" to "pan",
        "mr" to "mar", "gu" to "guj", "ko" to "kor", "zh" to "zho", "th" to "tha", "ja" to "jpn")
    fun matches(language: String?): Boolean {
        val l = language?.lowercase() ?: return false
        return langs.any { l.startsWith(it) || l.startsWith(iso3[it] ?: "~") || (it == "zh" && (l.startsWith("chi") || l.startsWith("cmn") || l.startsWith("yue"))) }
    }

    fun isModeChannel(ch: Channel): Boolean {
        val m = mode ?: return false
        if (ch.group.startsWith(FreeChannels.GROUP_PREFIX)) return true
        return m.prefix.containsMatchIn(ch.name) || m.prefix.containsMatchIn(ch.group) || m.words.containsMatchIn(ch.group) || m.words.containsMatchIn(ch.name)
    }
    fun isModeGroup(group: String): Boolean {
        val m = mode ?: return false
        return group.startsWith(FreeChannels.GROUP_PREFIX) || m.prefix.containsMatchIn(group) || m.words.containsMatchIn(group)
    }
    fun isModeLibrary(title: String) = mode?.lib?.containsMatchIn(title) == true

    /** 0 for the mode's language (first), 1 for the rest. */
    fun rank(ch: Channel): Int = if (on && !isModeChannel(ch)) 1 else 0

    /** Plex: in a library for the language, or the server catalog found an audio track in it. */
    fun hasModeAudio(vm: PlexViewModel, item: PlexItem): Boolean =
        vm.isModeLib(item) || HubServer.langsOf(item.ratingKey).any { matches(it) } || HubServer.langsOf(item.showKey).any { matches(it) }

    var liveSubsAsked = false
    val liveTranslate: Boolean get() = on && (Opt.str(LIVE, "auto") == "auto" || liveSubsAsked)

    @Volatile var audioInMode = false
        private set
    @Volatile private var lastLive = false
    /** Set by Live TV when a channel starts. */
    @Volatile var liveChannelInMode = false

    /** Words in a track's name that mean the mode's language (files often tag Spanish tracks "und" but call them "Latino"). */
    private val labelWords = mapOf("es" to Regex("espa[nñ]ol|spanish|latino|castellano|lat\\b|\\bspa\\b", RegexOption.IGNORE_CASE),
        "hi" to Regex("hindi", RegexOption.IGNORE_CASE), "ta" to Regex("tamil", RegexOption.IGNORE_CASE), "te" to Regex("telugu", RegexOption.IGNORE_CASE),
        "ko" to Regex("korean|한국어", RegexOption.IGNORE_CASE), "ja" to Regex("japanese|日本語", RegexOption.IGNORE_CASE),
        "zh" to Regex("chinese|mandarin|cantonese|中文", RegexOption.IGNORE_CASE), "th" to Regex("thai", RegexOption.IGNORE_CASE))
    private fun isMode(f: androidx.media3.common.Format): Boolean {
        val l = f.language?.lowercase()
        if (l != null && l != "und" && matches(l) && !(l.startsWith("est"))) return true
        val label = f.label ?: return false
        return langs.any { labelWords[it]?.containsMatchIn(label) == true }
    }
    /** Set when the mode's audio is in the file but this device can't decode it (e.g. DTS on many phones). */
    @Volatile var unsupportedAudio: String? = null

    /** After tracks load: picks the mode's audio track itself (by language or by its name); if there is none, turns on its subtitles (or AI-translated ones). */
    fun listener(player: Player, live: Boolean): Player.Listener = object : Player.Listener {
        override fun onTracksChanged(tracks: Tracks) {
            if (!on) return
            lastLive = live
            val audio = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
            val selectedFmt = audio.firstNotNullOfOrNull { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it) } }
            // Candidates in the mode's language, in order of the languages the mode wants; playable ones first.
            val cands = audio.flatMap { g -> (0 until g.length).filter { isMode(g.getTrackFormat(it)) }.map { g to it } }
            val playable = cands.firstOrNull { (g, i) -> g.isTrackSupported(i) }
            unsupportedAudio = if (playable == null && cands.isNotEmpty()) cands.first().let { (g, i) -> g.getTrackFormat(i).sampleMimeType } else null
            audioInMode = (selectedFmt != null && isMode(selectedFmt)) || (selectedFmt == null && live && liveChannelInMode)
            if (playable != null && !audioInMode) {
                val (g, i) = playable
                // An explicit choice: works even when the file's language tags are missing or wrong.
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setOverrideForType(androidx.media3.common.TrackSelectionOverride(g.mediaTrackGroup, i))
                    .setPreferredAudioLanguage(g.getTrackFormat(i).language ?: lang).build()
                return
            }
            if (!audioInMode && (!live || liveTranslate)) {
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .setPreferredTextLanguage(lang).setSelectUndeterminedTextLanguage(true).build()
            }
        }
    }

    /** The language AI translation should use now: the mode's when it needs it, else Settings. */
    fun translateTarget(settingTarget: String): String =
        if (on && !audioInMode && settingTarget == "off" && (!lastLive || liveTranslate)) lang else settingTarget
}

@Composable
fun LangModeSettings() {
    SettingsHeader("Language mode")
    SettingsCard {
        ChoiceRow("Language mode", LangMode.KEY, LangMode.setting, listOf("off" to "Off", "es" to "Spanish (Modo Español)", "in" to "Indian", "asia" to "Asian"),
            note = "That language's live channels and groups first, Plex titles with that audio first and played in it, its subtitles (online or AI-translated) for everything else, free public channels in that language as a backup, and the region's streaming apps first. Spanish mode also shows the app in Spanish.") {
            Opt.set("spanish_mode", it == "es"); Ui.changed(); FreeChannels.changed()
        }
        SettingsDivider()
        ChoiceRow("Indian mode language", LangMode.IN_LANG, "hi", LangMode.indianLanguages) { FreeChannels.changed() }
        SettingsDivider()
        ChoiceRow("Asian mode language", LangMode.ASIA_LANG, "ko", LangMode.asianLanguages) { FreeChannels.changed() }
        SettingsDivider()
        ChoiceRow("Live TV in other languages", LangMode.LIVE, "auto", listOf("auto" to "Subtitles in my language automatically (AI translated)", "ask" to "Only when I turn on subtitles"),
            note = "Live captions are translated on the device (Google), with your Claude key, or by your server's LibreTranslate.")
        SettingsDivider()
        SwitchRow("Free public channels as a backup", LangMode.FREE, true, "Public, free-to-air channels in the mode's language (iptv-org), and a stand-in when a channel is missing or down") { FreeChannels.changed() }
    }
}

/** One tap to switch language mode (no digging through settings): the big buttons are in each language itself. */
object LangQuick {
    var open by mutableStateOf(false)
    /** (mode, sub-language, label shown in that language) */
    val choices = listOf(
        Triple("off", "", "🇺🇸 English"), Triple("es", "", "🇪🇸 Español"),
        Triple("in", "hi", "🇮🇳 हिन्दी (Hindi)"), Triple("in", "ta", "🇮🇳 தமிழ் (Tamil)"), Triple("in", "te", "🇮🇳 తెలుగు (Telugu)"),
        Triple("in", "ml", "🇮🇳 മലയാളം (Malayalam)"), Triple("in", "bn", "🇮🇳 বাংলা (Bengali)"), Triple("in", "pa", "🇮🇳 ਪੰਜਾਬੀ (Punjabi)"),
        Triple("asia", "ko", "🇰🇷 한국어 (Korean)"), Triple("asia", "zh", "🇨🇳 中文 (Chinese)"), Triple("asia", "ja", "🇯🇵 日本語 (Japanese)"), Triple("asia", "th", "🇹🇭 ไทย (Thai)"),
    )
    fun set(mode: String, sub: String) {
        if (mode == "in" && sub.isNotEmpty()) Opt.set(LangMode.IN_LANG, sub)
        if (mode == "asia" && sub.isNotEmpty()) Opt.set(LangMode.ASIA_LANG, sub)
        Opt.set(LangMode.KEY, mode)
        Opt.set("spanish_mode", mode == "es")
        Ui.changed(); FreeChannels.changed()
    }
    fun current(): String = when (LangMode.setting) {
        "off", "" -> "🌐 English"
        "es" -> "🇪🇸 Español"
        else -> (LangMode.mode?.flag ?: "🌐") + " " + (LangMode.mode?.label ?: "")
    }
    fun isCurrent(mode: String, sub: String) = LangMode.setting == mode &&
        (sub.isEmpty() || (mode == "in" && Opt.str(LangMode.IN_LANG, "hi") == sub) || (mode == "asia" && Opt.str(LangMode.ASIA_LANG, "ko") == sub))
}

/** The language picker pop-up (Home's 🌐 button, first start, the assistant). */
@Composable
fun LangQuickDialog() {
    if (!LangQuick.open) return
    androidx.compose.material3.AlertDialog(onDismissRequest = { LangQuick.open = false },
        title = { androidx.compose.material3.Text("🌐 Language · Idioma") },
        text = {
            androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                androidx.compose.material3.Text("Channels, movies, audio and subtitles in your language first. Español también cambia los menús.",
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
                LangQuick.choices.forEach { (m, sub, label) ->
                    val on = LangQuick.isCurrent(m, sub)
                    androidx.compose.material3.TextButton(onClick = { LangQuick.set(m, sub); LangQuick.open = false },
                        modifier = androidx.compose.ui.Modifier.fillMaxWidth().focusRing(ButtonShape)) {
                        androidx.compose.material3.Text((if (on) "✓ " else "") + label, style = androidx.compose.material3.MaterialTheme.typography.titleMedium,
                            modifier = androidx.compose.ui.Modifier.fillMaxWidth())
                    }
                }
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = { LangQuick.open = false }, modifier = androidx.compose.ui.Modifier.focusRing(ButtonShape)) { androidx.compose.material3.Text("OK") } })
}
