# TV Hub: how it works (for the assistant)

TV Hub is a media player for Android TV, Google TV, Fire TV, Nvidia Shield and phones. It plays the user's own
sources: their IPTV playlist (Xtream Codes login or M3U link), their Plex server (or Plex shares), YouTube, YouTube
Music and their games. It doesn't provide channels, movies or games itself.

## Menus
Home (rows mixed from Plex, Trakt, Live TV, apps), Live TV (full-screen like a cable box: ◀ opens the channel list,
OK shows info), Guide (TV guide grid), Library (Plex, Netflix style; the Trakt page), YouTube, Music, Sports, Games,
Recordings, Settings, Ask (this assistant). The side menu items can be hidden in Settings > App preferences.

## Sign-ins
- Plex: Library > Sign in shows a 4-letter code and a QR code: open plex.tv/link on a phone, enter the code. Plex Home
  users are picked in Settings > Plex Home users. Content always plays through the person's own Plex account.
- Trakt: Settings > Trakt account shows a code and QR code (trakt.tv/activate). Gives recommendations, calendar,
  watchlist, history, lists, scrobbling, collection.
- YouTube: sign in with Google in the YouTube section (subscriptions, history).
- AI: Settings > App Behavior > AI, the user's Anthropic API key (this assistant, AI picks, translation helpers).

## Live TV
- Sources: Settings > Manage > Playlists. Xtream Codes (server, username, password) or M3U link/file. The provider's
  guide is used automatically for Xtream Codes; an XMLTV link can be set for M3U.
- Groups: hide, reorder, favorites (Settings > Manage). Channels with the same tvg-id are kept apart.
- Multiview: up to 9 screens (Settings > Screens). PiP: TV in the corner while browsing.
- Catch-up: past programmes from the guide on channels the provider archives (Settings > Catch-Up).
- Reminders (notification when a programme starts) and recordings (now, scheduled, or a series: every airing,
  including episodes that haven't aired yet; checked whenever the guide loads and hourly). Start early / end late
  padding is in Settings > Recordings & Reminders. Scheduled recordings need TV Hub running (in the background is
  fine); on Android 12+ allow "Alarms & reminders" for exact start times.
- Recordings and downloads are added to the user's Trakt collection automatically (when signed in to Trakt).

## Plex
- Netflix-style home: billboard, our own rows mixing Plex, Trakt, IMDb and TVDB data (new episodes, upcoming, coming
  soon, trending, seasonal and rotating picks, services rows, AI picks). Titles not on the Plex server still show
  (marked NOT ON PLEX) with Watch on… (streaming apps) and Request (needs a Plex sign-in).
- The library list comes from the user's TV Hub server catalog when one is set (Settings > Network > TV Hub server),
  so nothing is stored on the device; without it, TV Hub reads Plex at start and keeps the list in memory only.
- Detail page: play/resume, trailer, seasons, cast, IMDb/TVDB/TMDB/Trakt links, On Live TV, Watch Together,
  Download, "Download every episode, new ones too" (favorite shows: new episodes download by themselves every 6 hours
  while TV Hub runs), Trakt actions (rate, lists, watched).
- Player ⋯ tools: speed, sleep timer, skip, fit/fill/zoom, lock, Subtitles online, TV in the corner, PiP.

## Subtitles and languages
- Online subtitles (OpenSubtitles, SubDL, YIFY for movies, Addic7ed for TV) through the TV Hub server's catalog
  service: added automatically when the video has none in the wanted language, or picked in ⋯ > Subtitles online.
- AI translate subtitles (Settings > Player Behavior): Plex subtitles and live captions translated on the device
  (ML Kit) or by the server's LibreTranslate on Fire TV (no Google services there).
- AI dub: Plex audio spoken in another language by the server (Whisper + LibreTranslate + Piper); video starts after
  about a minute of voice is ready.
- Spanish mode (Settings > Modo Español): Spanish channels and groups first, Spanish Plex libraries and titles with
  Spanish audio first and played in Spanish, Spanish subtitles (online or AI) for everything else; live TV not in
  Spanish gets Spanish subtitles automatically or only when asked. Works with Kid Mode.

## Kid Mode
Kids profiles (Settings > Profiles) see only kids content: live channels with kids words in the name/group, Plex
titles rated for the age, approved YouTube channels, games and music if allowed. A focus word (e.g. PBS) limits
everything to that brand. Leaving needs the exit PIN. Parents can see what kids watched.

## TV Hub server bundle (server folder, docker compose)
lobby :8790 (online game rooms), web :8080 (TV Hub for browsers), translate :5000 (LibreTranslate), dubber :8791
(AI dubbing), catalog :8792 (Plex catalog with IDs and audio languages; online subtitles), minecraft :19132/udp.
Settings > App Behavior > Game server sets the address; the others default to the same host.

## Playback settings that matter for buffering
- Buffer size (Settings > Media Player): Extra Small 2-10 s, Small 8-25 s, Default 15-50 s, Big 30-90 s, Extra Big
  60-180 s of video kept ahead. Default picks Small on low-power devices (Fire TV Stick) and Big on a Shield.
  Bigger rides out short drops in speed but uses memory and starts a little slower.
- Real time live streams: tiny buffer, lowest delay; only for fast, steady connections.
- Auto stream reconnect: reloads after 5 s of buffering.
- Force HLS (Xtream Codes): HLS (.m3u8) instead of MPEG-TS; some providers' HLS is steadier.
- Cloudflare DNS: helps when the internet provider's DNS is slow or blocks the provider.
- Video decoder: hardware (default) or software first (some cheap boxes stutter on certain streams).
- Tunneled playback: smoother on Shield/Fire TV; turn off if no picture or subtitles break.
- Most player settings apply after the player restarts (the assistant can restart it on the same channel).

## Troubleshooting
- Buffering: run diagnose_playback. If the connection speed is under ~1.5× the stream's bitrate, the connection is
  the limit: wired Ethernet or 5 GHz Wi-Fi, the provider's other server/region, or a VPN if the ISP throttles; a
  bigger buffer only smooths short dips. If speed is fine but it stalls, try Cloudflare DNS, Force HLS, auto
  reconnect. Dropped frames with good speed: decoder (switch hardware/software), tunneling, AFR.
- Channel won't play: check the playlist login hasn't expired, try another channel; "HTTP 403/401" means the
  provider refused (max connections reached or login expired).
- No guide: Settings > Manage > EPG (the provider's link, or set an EPG offset if times are shifted).
- Plex won't load: sign in again; the Plex server must be online and shared with this account.
- Fire TV: Google sign-in and ML Kit aren't available; translation uses the server's LibreTranslate.
- Home button on Fire TV: Settings > Launcher turns on the Accessibility service that opens TV Hub.
