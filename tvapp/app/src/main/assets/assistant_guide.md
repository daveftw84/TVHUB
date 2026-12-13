# TV Hub: how it works (for the assistant)

TV Hub is a media player for Android TV, Google TV, Fire TV, Nvidia Shield and phones. It plays the user's own
sources: their IPTV playlist (Xtream Codes login or M3U link), their Plex server (or Plex shares), YouTube, YouTube
Music and their games. It doesn't provide channels, movies or games itself.

## Menus
- TV Home spotlight (Settings > App > Appearance): the focused title's backdrop, logo, details and story fill the
  top of Home; rows glide so the focused card stays at the left. Search, language and Home rows
  are in the top bar (search, More). It starts on Continue Watching, else what's trending.
- Look: near-black, white and grey (kids profiles stay colourful). TV: a top bar (TV HUB, then Home, TV Shows, Movies,
  Live TV, Guide, Sports, YouTube, Games, Music; search, More, profile). Sections with no account are hidden. More holds Ask, Recordings, Files, Web, Apps,
  Friends, Share, Party, language, Home rows and Settings. Kids profiles keep the colourful side menu (Back or Left at
  the edge). TV Home: billboard under the bar (logo, score, year, length, age rating, Film/Series, genres, story, Play
  and More info), big posters with a score badge and a white outline when focused, no captions,
  Top 10 Movies Today row, "See All" on long rows opens the whole row as a grid. Picking a title that isn't known to be on Plex asks the Plex
  server (a "Checking your Plex" note shows for a moment): found = its Plex page opens (Play plays it); not found = a
  full title page with where to watch, Trakt buttons, add-on streams and Request. Phone Home: big poster with My List, Play and
  Info; Ask, Friends, Party and Control a TV are in the More menu (bottom bar). Live TV and the Guide with no playlist show "No channels yet" with an "Add a playlist" button.
Home (a landing page: Continue Watching, New Episodes, On Live TV Now, Sports Now, YouTube, Games, Music; Settings >
Home rows > "Show every row" brings back the old long Home), TV Shows and Movies (Plex, Netflix style; each shows only
its own kind: billboard, Continue Watching, Top 10, Recently Added, trending, genres; the section name, library pills,
My List, Genres ▾, Search and More › (Trakt, My files, My Channels, Anime, Add-ons) sit at the top; on a TV the top bar
and pills hide while you're in the rows; Continue Watching merges Plex On Deck and Trakt; Story Time is in the ≡ menu), Live TV (full-screen like a cable box: ◀ opens the channel list,
OK shows info), Guide (TV guide grid), YouTube, Music, Sports, Games,
Recordings, Files, Web, Settings, Ask (this assistant). The menu items can be hidden in Settings > App Behavior.
- Home's On Live TV Now shows only events on right now (live games get a scoreboard card). Plex sports libraries
  (UFC, WWE, NFL...) are in Sports > Sports on your Plex, not in Movies/TV Shows. Live TV groups are country-aware:
  foreign channels (UK:, |DE|, [FR]) go to International > that country or Español; your own country's stay in
  Entertainment, Sports, News. Duplicates merge only within a country (US CNN isn't hidden behind UK CNN). Dynamic
  categories need 4+ of your own country's channels. Default portal for new Xtream logins: Settings > Playlist
  updates and guide. TheSportsDB premium key (Settings > Sports, v2 API): listed channels come first in Where to watch; a game's sheet has a
  Match centre (key moments, stats, lineups, preview) and official highlights; Sports adds "Your teams" (next game, last
  result) and "Live around the world" (live scores ESPN doesn't cover). Settings shows what it found or TheSportsDB's error.
- Back retraces your steps: on a TV the first Back jumps to the top bar (kids: the side menu), then each Back goes to the section you
  were in before (Movies -> Live TV -> Home). On Home, press Back twice to leave TV Hub.
- Scrolling on TV glides (a smooth spring) and keeps room around the focused item; Home rows keep the focused card
  at the left. Full-screen players (My Channels, sport mixes, recordings, files) hide the top bar.
- Language: the language item in the TV's More list or the 🌐 button on phone Home (also first-start pages and the top of Settings)
  switches to English, Español, Hindi, Tamil, Telugu, Malayalam, Bengali, Punjabi, Korean, Chinese, Japanese or Thai
  in one tap. Español also changes the menus.
- Tip bubbles: the first time a screen opens a bubble explains its features (Next / Got it / Hide tips).
  Settings > App Behavior > Tips turns them on or off and "Show all tips again" replays them.
- Settings groups: Live TV (playlists, modifications, recordings and reminders, sports, playlist updates and guide),
  Watching (playback, V.O.D, language modes, MultiView), Accounts (profiles, kids, Plex server, libraries, Trakt,
  services), Connections (network & PC hub, VPN, casting, companion remote), App (behavior and tips, appearance,
  button mapper, app updates, advanced & backup, about).

## Sign-ins
- Plex: Library > Sign in shows a 4-letter code and a QR code: open plex.tv/link on a phone, enter the code. Plex Home
  users are picked in Settings > Plex Home users. Content always plays through the person's own Plex account.
- Trakt: Settings > Trakt account shows a code and QR code (trakt.tv/activate). Gives recommendations, calendar,
  watchlist, history, lists, scrobbling, collection.
- YouTube: sign in with Google in the YouTube section (subscriptions, history).
- Movies / TV Shows: an "Ask for something" row (suggested requests and a mic button) turns a request into a row from the
  user's Plex. Previews: resting on a title plays its trailer (Plex extra, else YouTube), art fills the screen on TVs.
  My Stuff (★ in the TV top bar, or the My Stuff pill): Continue Watching, Trakt watchlist, favourites, history, collection.
- AI picks learn from an on-device habit log (Settings > AI > "Learn from what I watch", "Forget my viewing habits") and a
  twice-daily web/social trend search ("Trending online now" row); rows rebuild after 12 hours or 5 more plays.
  They read the whole watch history: all Trakt watched shows/movies, Trakt ratings and last 250 plays, Plex watched titles,
  and TV Hub's log. Settings > AI shows "What AI picks reads", "Buzzing online" and "What AI did lately" (each AI request).
  AI rows are marked ✨ / "AI pick". December: a "Christmas episodes" row in TV Shows plays the holiday episodes themselves.
- "Pick 3 you like": setup wizard step and ❤ in Movies/TV Shows (per profile). TMDB poster grid (or Plex titles without a key);
  CouchMoney lists on the user's Trakt (connect at couchmoney.tv) and popular MDBList lists (MDBList key) show as rows; makes "Top picks for you" (also on Home), "Because you picked …" and "Because you like <genres>" rows; rated 9 on Trakt. With CouchMoney lists, the first is "Top picks for you". Trakt-watched titles are left out; "Only on my Plex" pill filters; Settings › AI › Pick 3 again / Reset taste.
- Home: "Continue Watching & New Episodes" merges paused titles, Trakt next episodes, Plex On Deck, NEW EPISODE shows first and this week's "Airs …" episodes; My List (Trakt watchlist) and the user's own Trakt lists are rows (Home rows menu: My List, Your Trakt Lists); billboard "+ My List" / "✓ In My List".
- AI providers: Claude with a key; otherwise free AI (own key in Settings › AI › Your own AI provider, then built-in Gemini › Groq › OpenRouter). Web search, screenshots, assistant, Story Time, kids' questions need Claude. "New list with AI" builds a Trakt list; "Hide watched in AI rows" toggle; hold OK on a Continue Watching episode → "Catch me up". Free AI is routed per job (Ask/lists Groq first, AI rows and recaps Gemini Flash first, translations Groq 8B). Event live updates use ESPN/Kalshi/TheSportsDB, trending uses TMDB today (Claude web/social scan opt-in in Settings › AI). Game-channel questions are answered from ESPN and the playlist without AI. Previews use TMDB's official trailer first; guide artwork falls back to Fanart.tv when TMDB has no logo or background. Title pages have a "Reviews & behind the scenes" row of YouTube clips (YouTube Data API key in Settings › Services, or built in; keyless search otherwise). Sports: ⭐ My teams (logo grid, also Settings › Sports › Manage favorite teams), ✨ AI Storylines shelves, MLB/NHL live stats and "📝 Catch me up on this game" in a game's sheet, Live Events & PPV and Combat Sports & Wrestling rows. Event/PPV channels get guide blocks (AI-estimated for fights and wrestling).
- Kids Home: many themed shelves (daily order), 20 minutes or less, 90-minute movies, Your Top 10, Christmas fun, and episode
  rows that play the exact episode (Christmas, Halloween, snow, summer, birthdays, pranks, pets). Profile picker shows today's
  art (next game, new episode, new on Plex). Posters: Recently Added / New Episodes / New Season labels and a TOP 10 tag.
- Sports: "All sports" pill lists every sport's games for the day. With a TheSportsDB key the Sports page shows
  "TheSportsDB ✓ N live · N TV listings" (or the error); Settings > Sports > "Test TheSportsDB key". Frozen game feeds
  (picture stuck) switch to the next feed in about 10 seconds; one-feed games use other copies of the channel as backups.
- AI: Settings > App Behavior > AI, the user's Anthropic API key (this assistant, AI picks, translation helpers), or
  none when paired with TV Hub for Windows (the PC's key is used). Settings > App Behavior > AI models picks the model and
  effort per feature. Defaults: Sonnet 5.5 at low effort for this assistant, Game help, Event live updates, Kids
  questions and Story Time; Opus 5.5 at medium effort for the Kids safety check; Haiku 5.5 (cheapest) for AI picks,
  Sports channel matching (medium), Auto channels, Live TV themes, Playlist categories, Subtitle and Menu translation
  (low). Features that search the web need Sonnet or Opus. Requests use prompt caching. Effort is how long Claude
  thinks before answering; it's billed like the answer, so lower is cheaper. The PC hub shows this month's AI spending
  and can stop at a monthly cap (TV Hub for Windows › AI).
- Menus come translated in the app: every menu, setting and message (over 3,000 texts) is already in Spanish, with no
  AI and no download. Text added in a later version is translated when the app is built; until then the device's own
  translator fills it in ("AI for untranslated menu text", off by default, uses Claude for that instead).

## Live TV
- Sources: Settings > Manage > Playlists. Xtream Codes (server, username, password) or M3U link/file. The provider's
  guide is used automatically for Xtream Codes; an XMLTV link can be set for M3U.
- Typing on a phone instead of the remote (TV only): Settings > Manage > Playlists shows a QR code, an address and a
  4-digit code. The phone page has Xtream Codes (server, username, password) or M3U link, plus optional name, guide
  link and Trakt Client ID. The TV checks the Xtream login before saving (a wrong password shows on the phone), then
  switches to it. Sending the same server and username again updates that playlist instead of adding a copy.
- Your provider's series (Movies & Series): the episodes after the one you open play next. In the last 25 seconds the video shrinks
  into the corner and the next episode (picture, title, summary) shows with a 10 second countdown (Watch credits stops it); "Are you still watching?" after 3 in a row
  or 90 minutes without a button press; kids near bedtime get "That's the last one for tonight".
- Movies with a scene after the credits (Plex found two credits sections, or the credits end well before the movie):
  the end card's button says "Watch credits ✨ scene after".
- Kids Mode "🎤 Say a show" (top of the kids home): the child says a show ("the blue dog one", "Mario movie"); a title
  match starts it right away, else Claude picks from only the shows, movies and channels that child is allowed (Kids say
  a show task). Nothing outside the allowed list can be chosen.
- Trakt titles not on Plex: with a TMDB key, the detail lists the services that include it ("Streaming on Netflix,
  Hulu", from TMDB's where-to-watch data for your country) first, marked ✓, then your other installed apps. TV Hub opens
  that app searching for the title (the app plays it). For a movie, coming back 45 minutes or more later asks
  "Did you finish it?" with Mark watched (Trakt).
- Plex Skip intro / Skip credits: uses Plex's markers; files without them use chapters named Intro / Credits. On a TV
  the button takes focus when it appears, so one press of OK skips.
- Guide info panel (top of the Guide) and the channel banner: for films and shows, the IMDb rating, age rating,
  genres, and on TV a backdrop and title logo. Looked up after a short pause on a programme: TMDB with the user's key
  (Settings > Services), else Cinemeta (no key); IMDb rating from Cinemeta. Saved on the device for a week (misses a
  day). Sports, news and "vs" matchups aren't looked up.
- Sports: "Live & Marquee" row (live games, favourite teams first, close games next); 🙈 spoiler-free pill in the Sports
  header hides scores everywhere; a game's sheet lists its feeds with tags and "Watch live (N feeds)"; ▲▼ in the TV
  player switch feeds of that game (banner shows "Feed 2 of 4"), failing feeds switch automatically; "From kickoff on
  <channel>" plays a started/ended game from the archive; close-game alerts (OK to watch, toggle: Settings key
  alerts_close_games); favourite teams pin to Home ("Your Team") 30 min before start; sport mixes respect the
  provider's max connections.
- Title pages for titles not on Plex: "Live now on <channel>" (plays it), "Play from your provider" / "Episodes from your
  provider" (Xtream Codes movies and series, matched by TMDB number or name + year), "<channel> at <time> · Remind me".
  Provider movies and episodes scrobble to Trakt and resume from Trakt's saved spot (signed in, not kids profiles).
- Home "On Live TV Tonight": Trakt calendar shows, watchlist and Continue Watching titles airing now (Watch), within 4
  hours (Remind me) or in the last 6 hours on catch-up channels (Replay). Hidden for kids.
- Live TV category "⭐ Top Rated On Now": channels showing something rated 7.5+ on IMDb now (needs Live TV themes on).
- Guide info panel shows the episode name and story from TMDB (key) or TVMaze when the guide lacks them.
- Settings > Live TV > Backup guides: extra XMLTV links (one per line) for channels the main guide doesn't cover.
- Live TV starts from the channel list and guide saved last time (the last channel plays at once) and checks for
  changes in the background; only the first load and Force Update (Settings > Manage > Playlists) read everything.
  The guide is downloaded again when it's over 4 hours old. With Xtream Codes, opening a category refreshes that
  category's channel names, and channels on screen with no guide data get their programmes from the panel one by one.
- Groups: hide, reorder, favorites (Settings > Manage). Channels with the same tvg-id are kept apart.
- Multiview: up to 9 screens (Settings > Screens). PiP: TV in the corner while browsing.
- Auto stream failover (on by default, Settings › Player Behavior): if a channel buffers for over 7 seconds or the
  picture freezes for 12 seconds, it switches to the channel's next link (duplicates merged by the playlist manager) or
  reloads it. Links that failed today are tried last.
- Hide channels that are down (Settings › General, shown when a TV Hub server is set): when the user's own TV Hub
  server tests their own Xtream Codes / XUI panel (catalog service, daily and the broken ones every 6 hours), channels
  that don't work are left out until a test finds them working; event categories are never hidden. It also fills in
  missing guide links and categories. TV Hub never looks for streams from other sources.
- Catch-up: past programmes from the guide on channels the provider archives (Settings > Catch-Up). Guide cells for
  shows or movies in the Plex library show a PLEX mark; with the Automatic source, catch-up plays the Plex copy first
  (no ads, no provider connection), then the archive. Hold OK on a programme that's on now to start it from the
  beginning (Plex copy or archive).
- Reminders (notification when a programme starts) and recordings (now, scheduled, or a series: every airing,
  including episodes that haven't aired yet; checked whenever the guide loads and hourly). Start early / end late
  padding is in Settings > Recordings & Reminders. Scheduled recordings need TV Hub running (in the background is
  fine); on Android 12+ allow "Alarms & reminders" for exact start times.
- Recordings and downloads are added to the user's Trakt collection automatically (when signed in to Trakt).

## Plex
- Netflix-style home: billboard, our own rows mixing Plex, Trakt, IMDb and TVDB data (new episodes, upcoming, coming
  soon, trending, seasonal and rotating picks, services rows, AI picks). Titles not on the Plex server still show
  (marked NOT ON PLEX) with Watch on… (streaming apps) and Request (needs a Plex sign-in).
- The library list is saved on the device (app-private; deleted when signing out of Plex). It is read in full once
  (from the TV Hub server catalog when one is set, Settings > Network > TV Hub server, else from Plex), then only
  changes are fetched at each start (Plex's updatedAt / lastViewedAt). While TV Hub is open it listens to Plex's live
  notifications: new or removed titles update the list, and play / pause / stop on any device refreshes Continue
  Watching within seconds. The list only speeds things up: titles not in it are still looked up on the server.
  The list keeps only light fields (title, year, poster path, rating, watched counts, IMDb/TMDB/TVDB IDs) and is read
  in pages of 1,000 without file, cast or summary details, so even an 80,000+ title library is a few MB. Library
  browsing never uses it: those grids load 60 at a time from the server, sorted and filtered by the server (A-Z too).
- Matching any list to Plex (Trakt, IMDb lists, Cinemeta, TVDB): by IMDb, TMDB or TVDB number. Titles that arrive
  with only an IMDb number get their TMDB / TVDB numbers from an ID crosswalk (Trakt's ID search) kept on the device
  for good, so each title is looked up once ever. Play on a show: Plex's own On Deck episode (in progress, from
  where it stopped, or up next), else the next unwatched one, specials (season 0) skipped; all watched or never
  started: the first episode. Trakt Up Next / Continue Watching cards play their exact season and episode.
- Movies & Series (menu ☰ on TV, side menu on phones; shown when the active playlist is an Xtream Codes login): the
  provider's VOD movies and series from player_api.php, by its categories (loaded one at a time), posters, plots and
  ratings; a series opens with seasons and episodes. Plays /movie/... and /series/... links in the video player. Lists
  are kept 6 hours. M3U links have no movie or series lists, so the entry doesn't show for them.
- Detail page (TV): picture on the right, and on the left the logo, year / length / genres / age rating, rating
  badges (IMDb, Rotten Tomatoes critics and audience, TMDB, from what the Plex server has), the story and "Directed by";
  a "Resume · 79m left" button; Cast & Crew as round photos (cast, then director and writers).
- Detail page: play/resume, trailer, seasons, cast, IMDb/TVDB/TMDB/Trakt links, On Live TV, Watch Together,
  Download, "Download every episode, new ones too" (favorite shows: new episodes download by themselves every 6 hours
  while TV Hub runs), Trakt actions (rate, lists, watched).
- Player ⋯ tools: speed, sleep timer, skip, fit/fill/zoom, lock, Subtitles online, TV in the corner, PiP.
- When Plex is down: the list, search and rows still show from the TV Hub server's catalog (it keeps its own copy and
  refreshes every 30 minutes); playing needs the Plex server. Without a TV Hub server, search and matching use the
  list saved on the device until Plex answers.
- Plays files directly (no transcoding) and picks the best version this TV handles: 4K only on a 4K screen, Dolby
  Vision only where supported. Settings › Player Behavior › Prefer 4K versions, with what the TV supports listed.
- Like the big streaming apps (Settings › Player Behavior): Autoplay next episode (10-second countdown on a card while
  the video shrinks into the corner; "Watch credits" keeps watching, Back to browse leaves). After 3 episodes in a row,
  or 90 minutes without pressing anything, it asks "Are you still watching?" instead (switch: Ask "Are you still
  watching?"). After a movie or a show's last episode, "Recommend what to watch next" suggests an unwatched title from
  Plex's related titles with a 15-second countdown (Back cancels). Autoplay previews: resting on a title in Library
  home for about a second plays its trailer from Plex in the billboard, muted unless Preview sound is on.

- 📝 Previously on (show pages, AI key, not for kids): a spoiler-free three-point recap built only from the summaries of
  the episodes before the next one. Saved per episode. Model: Settings > App Behavior > AI models > Previously on recaps.

## Subtitles and languages
- Online subtitles (OpenSubtitles, SubDL, YIFY for movies, Addic7ed for TV) through the TV Hub server's catalog
  service: added automatically when the video has none in the wanted language, or picked in ⋯ > Subtitles online.
- AI translate subtitles (Settings > Player Behavior): Plex subtitles and live captions translated on the device
  (ML Kit) or by the server's LibreTranslate on Fire TV (no Google services there).
- AI dub (voice translator): with the server's dubbing service, Plex audio is spoken in another language (Whisper +
  LibreTranslate + Piper; video starts after about a minute of voice is ready). Without a server, or with "AI voice
  made by" = This device, the TV's text-to-speech voice reads the subtitles/captions translated into that language
  (Claude or on-device translator), lowering the original sound while it speaks; works on Plex and Live TV and needs
  a subtitle or caption track (turned on automatically) and the language's TTS voice installed in Android settings.
- Language modes (Settings > Player Behavior > Language mode): Spanish, Indian (pick Hindi, Tamil, Telugu, Malayalam,
  Kannada, Bengali, Punjabi, Marathi, Gujarati) or Asian (Korean, Chinese, Thai, Japanese). The mode's channels and
  groups first, its Plex libraries and titles with that audio first and played in that language, subtitles in that
  language (online, or translated) for everything else; live TV in other languages gets subtitles automatically or
  when asked. The mode's streaming apps (ViX; YuppTV, JioHotstar, ZEE5, Sony LIV; Viki, iQIYI, WeTV) lead the
  Streaming Apps row. Works with Kid Mode. The whole interface is in Spanish when App language is Spanish or Auto
  with Spanish mode. Movie and show descriptions (title page, Home spotlight, Library billboard) come in the mode's
  language (Spanish: Latin American first) from Trakt's translations when Trakt has one; no AI.
- Free public channels (iptv-org, the same open list Famelack shows): with a language mode on, free-to-air channels
  in that language are added as "Free · <language>" groups; when a playlist channel is down, TV Hub tries the same
  channel from the free list. Switch: "Free public channels as a backup".
- Translation engine (Settings > Player Behavior): Automatic, On the device, or Claude. Claude uses the user's
  Anthropic key directly from the device (no server): when no subtitle exists in the wanted language, an English one
  is translated whole; with "Claude" live captions are translated line by line too (slower than on-device).

## More sources
- Video player (Settings > Player Behavior): TV Hub's own, Ask each time, VLC, Nova Video Player, Just (Video) Player,
  MX Player. Used for Plex, add-on streams and files; "Use that player for Live TV too" for channels.
- Files (side menu): Recordings, Downloads and folders the user adds (USB, device storage). Play, play in another
  player, open with, rename, delete, folder sizes, free space.
- Web (side menu): a browser with bookmarks (Famelack TV, Pluto TV, Tubi, Plex free, Twitch, Google), full-screen video.
  It spots the videos and live streams a page plays (HLS, DASH, MP4): a bar offers "▶ Play full screen" (TV Hub's
  player, or the chosen external player), "+ Save" (Saved videos on the browser's start page) and Next for other
  videos found. It only looks at the page you open; it doesn't search other sites.
- Add-ons (Library > 🧩 Add-ons): Stremio add-ons by link (…/manifest.json or stremio://). Catalog rows, search, and
  streams for titles not on Plex ("Streams from add-ons" on Home cards). Only direct web streams play, no torrents.
- Twitch: Settings > Services > Twitch (Client ID + Secret from dev.twitch.tv/console). "Live on Twitch" row on Home;
  streams open in the Twitch app or twitch.tv.
- Anime (Library > 🎌 Anime): AniList trending, this season, popular, top rated, search; Find on Plex, Crunchyroll.
- Fanart.tv: Settings > Services, personal API key; with a key its logos and backgrounds come FIRST (TMDB's, then
  Plex's art, then Cinemeta's, fill in).
- TMDB: Settings > Services, free key from themoviedb.org > Settings > API (the short API key or the long Read Access
  Token both work). Gives textless backdrops and title logos after Fanart.tv, and posters in the app's language for
  titles not in the library. "This product uses the TMDB API but is not endorsed or certified by TMDB."
- Cinemeta (Stremio's free catalog, built in, no key): popular / featured / genre catalogs as My Channels sources,
  posters for Trakt / MDBList titles that have none, runtimes for add-on streams.
- My Channels (Library > 📺 My Channels, Home row): the user's own TV channels from Plex libraries, genres,
  studios/networks, collections, a language, Trakt watchlist/collection/lists, Trakt trending and popular lists,
  MDBList top lists and your lists (key in Settings > Services), Cinemeta catalogs, 🔎 Find or paste a list (search
  every public Trakt list by words, or paste a trakt.tv / mdblist.com / imdb.com list or chart link; Letterboxd lists
  must be imported into MDBList first), YouTube channels/playlists/searches, and live channels. Titles on Plex play
  from Plex; with a Stremio add-on that gives direct links, movies not on Plex play from it. They play on a schedule like real TV (tuning in lands mid-show); ▲▼ changes channel.
- Trakt collection (Settings > Trakt): "Collection first" puts collected titles first (and a From Your Collection
  row); "Add what I watch often" adds a movie watched twice or a show after 3 episodes; titles the user removes are
  never added again. Titles not on Plex still show, with add-to-watchlist/collection, Request and Watch on….
- Without the TV Hub server, TV Hub reads the Plex library the first time (then only changes) and asks the Plex
  server directly when a title isn't matched.

## My Channels, watch parties and the playlist manager
- My Channels show in Live TV and the Guide as the group "📺 My Channels", with guide entries from each channel's schedule.
  Picking one there opens the channel player.
- "📺 Make a TV channel" is on Plex title pages (a show's episodes, a collection, or a movie's genre), YouTube channel
  pages and open Trakt lists. "Live TV channels" is no longer a source (Live TV already has them).
- "🎉 Watch party" is on Plex title pages, YouTube videos and the Live TV channel bar: it plays the item, starts a party
  (or puts it on for the current one) and shows the invite.
- Settings > Live TV > Manage Playlists > Combine & organize: add other playlists to Live TV, merge duplicate channels
  (one channel, the others become backup links tried automatically when a stream fails), smart categories (Sports,
  Events & PPV, News, Movies, Kids, Español...), and "✨ Sort with AI" (Claude picks each group's category).
- Playlists Modifications > Groups Customizations: ✎ rename groups and channels, ＋ New category, Move a channel to
  another category, Delete a category you made, ▲▼ arrange, Hide.

## Sports
- Pills along the top: "🔴 Live now (n)" first, then sports ordered by how many games are live. Rows show team
  colours, the score, and Kalshi prediction-market odds ("KC 68% · LV 32%"; Settings > Sports > Show Kalshi odds,
  hidden in Kid Mode). Scores refresh every 30 seconds.
- A game's page has a banner (logos, score, odds, venue) and "Where to watch": Claude picks the right channels from
  the user's playlist and guide (falls back to name matching without an Anthropic key).
- The scene tool answers "how did they score?" / "what did I miss?" from ESPN's play-by-play for the game on screen.
- Excitement score (0–100, live games): closeness per sport, late game, overtime, leverage (red zone, bases loaded,
  full count, power play), an underdog leading in the second half, +25 for the user's teams; halftime caps it at 15.
  The Live & Marquee row sorts by it; 50+ shows 🔥 and the number, 75+ "🔥 Don't miss".
- Game switching (Settings > Sports > Game switching, 🔁 on a live game's page, or the player's options): Off, Ask
  before switching (default) or Auto-switch. Checked every 45 s while a Live TV channel plays. Kickoff of one of the
  user's teams' games: a 10 s banner, OK switches. Halftime or below 25 while another live game on their channels is
  75+ and 30 higher: Ask shows a 10 s banner (OK switches), Auto a 5 s countdown (OK stays); at most once every 4
  minutes. Final whistle on the game being watched: switch to the best live game (Auto after 10 s unless OK), or
  highlights, or Sports when nothing else is live. The banner shows 🔁 AUTO-SWITCH in Auto mode.
- Championship cards show a countdown clock before kickoff.
- Kids Mode TV: Kids Home's "📺 Cartoons On Now" row (the kid's own channel first, then "See all" = the picture guide);
  the 🗺 "What's on TV" tile opens the guide (filters All, Favorites, Cartoons, Animals & Learning, Spanish; grown-up
  shows hide the channel until they end). A kids channel that starts a grown-up block pauses and offers safe channels.
  The ▶️ Videos tile opens the YouTube Kids hub (approved channels only, by topic and by channel). Settings > Kid Mode
  has Daily screen time (per kids profile; PIN gives 30 more minutes) and Allow kid-safe YouTube search (off by default).
- Fight nights (UFC, boxing, WWE, AEW, PFL): one card per night in Combat Sports & Wrestling, its feeds (prelims, main
  card, Español, 4K, backup) as pills. A live one, or one within 3 hours, is the big card at the top of Sports when
  none of the user's teams is playing: card start, estimated main event (about 2 h into the main card), 🔔 Alert
  before main event. KO/TKO/submission/decision text is hidden in spoiler-free mode; after it ends, 🎬 Watch highlights.
- Championships (Super Bowl, Finals, World Series, Stanley Cup Final, Champions League/World Cup final): live or later
  today, a big card at the top of Sports and Home with ▶ Watch live, 👥 Watch party and a pill per broadcast (✓ =
  checked). Game switching never moves away from one (halftime shows 🎤 Halftime Show).
- Game cards with a stadium photo slowly zoom and pan while selected; Settings > Playback > Background motion turns it off.
- Marquee cards show the latest play and situation and a win-chance bar (hidden when scores are hidden). A game's
  page shows the betting line and leaders; finished games have 🎬 Watch highlights (YouTube, 3–25 minutes, both teams
  in the title). League headers have 📊 Standings.
- "From your Plex" under the sport's games: library titles matching the sport's well-known films and series and the
  user's teams.
- Sport mixes: 🔥 Crunch Time Mix (most exciting live games) and ⭐ My Teams Mix. 3–4 frames: one big, the rest on the
  side; OK moves sound, OK again on the frame with sound makes it the big one (no reconnect).
- Feed check: 10 minutes before kickoff of favourite games (and up to 4 games), the top 2 feeds each are opened briefly,
  only when nothing plays in TV Hub. ✓ Checked / ✗ Down tags; dead feeds are ranked last.
- Replays from a game's page start at the scheduled start. ⏩ (fast-forward) on a replay jumps 15 minutes (halftime);
  phones: the player menu's "Skip 15 minutes".

## Event channel names stay current
- Settings > Live TV > Playlist updates and guide > Sync event channel names (on): every 5 minutes TV Hub asks the
  provider for just the event categories' channel names (Xtream Codes), so event channels ("NFL 04: Chiefs vs Bills")
  show today's game in the guide, Sports and Live TV. M3U playlists get a quiet full refresh every 30 minutes instead.
  Playback isn't interrupted. When an event channel's game ends (the ESPN final, or the end time in its name), TV Hub
  re-reads the names about 3 minutes later (again at 6 and 12 minutes), so "ends at 6" updates around 6:03. Dates in
  names ("03/03-06:00PM") are read, so an old event isn't shown as on today, and the game list loads by itself.
  Playback isn't interrupted. "Also refresh the whole list every hour" (off) re-downloads everything on the hour.

## Channels and categories TV Hub makes by itself
- Dynamic categories in Live TV (Settings > Live TV > Playlist updates and guide > ✨ Dynamic categories, on by
  default): made from the guide for what's on now and the next hours: 🏅 Olympics, 🗳 Election Results, 🚨 Breaking
  News, 🎄 Christmas Spirit (December), Halloween, Thanksgiving, World Cup, Awards Night, Storm Watch; with the AI key
  Claude reads the guide every few hours and adds today's themes. Shown when 2+ channels have it; rebuilt every 20 min.
- Favorites channels: each profile gets a My Channels channel of the shows it watches most on Plex (kids:
  "<Name>'s Favorites"; grown-ups: "Your Favorite Shows") once 3+ shows were watched at least twice. It updates itself.
- Library theme channels: once Plex is connected, TV Hub makes channels for themes your library has 5+ videos of:
  🥊 Fight Night (UFC, MMA, boxing, WWE), 🎓 Learning Channel (courses, lectures, documentaries), 🏆 Sports Replays,
  plus Claude's ideas with the AI key. My Channels > "✨ Make channels for me" suggests them again.

## Event channels and sport mixes
- Event channels ("NFL 04: Chiefs vs Bills 8:20 PM ET", "PPV 3 | Tyson vs Paul") get a guide made from their name:
  "Up next" until the start time in the name, the event (real game title, league, score, team logo when it matches
  today's ESPN games), then "Event over".
- 🏟 Event info (Live TV channel bar, on event channels): logos, score, status, TV networks, Kalshi odds, and
  📰 Live updates (ESPN play-by-play, or Claude searching the web for fights, PPV and other events; needs the AI key).
- Sports > Where to watch now also lists your event channels matched to the game.
- Sport mixes (Sports tab row, and the "⊞ Sport Mixes" group in Live TV and the Guide): NFL, College Football, NBA,
  College Hoops, Baseball, NHL, Soccer or all sports: up to 4 live games at once. OK on a frame gives it the sound;
  Menu (or ⇄) changes that frame's game or removes it. Each game uses the best channel from your playlist.

## Games
- Moonlight (Games > Cloud gaming) is a separate free app: pressing it downloads and installs it. Your PC also needs a
  streaming host (Apollo or Sunshine); TV Hub for Windows › Servers › Apollo sets it up.
- Second screen (DS games): game menu > "📱 Phone as the bottom screen". The TV shows the top screen big; the phone that
  opens the link shows the bottom screen styled like the console, with touch, plus the buttons. Share play's split
  options also have "✨ Auto" (finds a split-screen game's dividing line and gives each player their part).
- Guests can touch the game picture on their phone (touch games); it acts like a Wii U GamePad screen.
- Games come from the user's RomM server or files and run on built-in libretro cores (Lemuroid builds): NES, SNES,
  Game Boy/Color/Advance, Genesis/Mega Drive, Master System, Game Gear, PlayStation (pcsx_rearmed), N64
  (mupen64plus_next_gles3), PSP (ppsspp), Dreamcast (flycast), GameCube/Wii (dolphin), Saturn (yabasanshiro),
  DS (melonds), arcade. Some systems need BIOS files (copied from RomM's firmware).
- Graphics: Settings > App preferences > Library: "Device power for games" (auto/high/mid/low: internal resolution of
  3D cores), "Upscale games", "Game picture" (Auto, Upscale = FSR-style edge-aware upscaler, Sharp, Original, CRT,
  LCD). Slow game: lower the power tier or turn off Upscale games. Blurry on a 4K TV: Upscale picture, high tier.
- Controllers: any Bluetooth/USB gamepad works (Xbox, PlayStation, Switch Pro, Shield controller, 8BitDo). Settings >
  Buttons remaps game buttons and the remote; touch controls on phones. Game menu: Back/Select+Start or the
  controller's menu button. Multiplayer: the game menu's invite (phones join with a code), online rooms.
- Native ports (Games > Native ports): classic games rebuilt as real Android apps (no emulator): Super Mario 64 Co-op
  Deluxe, Ship of Harkinian (Ocarina of Time), 2 Ship 2 Harkinian (Majora's Mask), Starship (Star Fox 64), Goemon 64,
  Perfect Dark, Sonic 1 & 2 / CD / Mania, DevilutionX (Diablo), Xash3D (Half-Life), OpenLara, VCMI (Heroes III),
  fheroes2, Augustus, OpenRCT2. 1 · Install app downloads the newest APK from the project's GitHub releases; 2 · Get my
  game from RomM saves the user's own ROM / data into Download/TVHub/Ports/<game> (pick it in the game). Mods and
  texture packs are listed per game (👥 = co-op); they open in the browser. Games with their own online play
  (sm64coopdx 7777, DevilutionX 6112, Xash3D 27015, VCMI 3030, OpenRCT2 11753) can open a room in TV Hub's lobby:
  friends see it and Join gives them the address to type in the game (same Wi-Fi works; over the internet the host
  forwards the port or both use Tailscale). Local multiplayer ones need controllers on one screen.
- Share play (like a console's game share): in a game, menu > 📲 Share this game makes a private link with a QR
  code, a text message button, a share button (WhatsApp, Discord…) and Copy link. Friends open it in any web browser
  (phone, tablet, computer, smart TV) with nothing to install, tap Join and play with on-screen buttons, a keyboard
  or their own controller; players after the free controller slots watch (up to 8 in a room). "Share the sound too"
  asks Android once (it counts as recording audio; the mic isn't used). Split screen gives each player their part.
  📲 Share TV Hub (TV side menu > Share, Games home, Apps) shares ALL of TV Hub: the Games hub, Live TV, Plex,
  YouTube, music, anything playing inside, with sound. With "Guests can use it too", guests' buttons work TV Hub
  like a remote (arrows, A = OK, B = Back, X = play/pause, Y = menu, L/R = rewind/forward); when a game starts they
  become players 2, 3, 4 on the same link, and remotes again when it ends. Other apps are shared to watch only
  (protected video apps show black). Needs the lobby/game server; the link only works while sharing.
- Game menu > 💡 Stuck? Ask AI: sends a picture of the game with the question ("where do I go from here?").
- Drivers: the GPU driver is part of the device's system update; custom drivers (Turnip) only apply to Snapdragon
  phones with standalone emulators. DLSS and FSR 4 don't exist on Android TV hardware; FSR 1-style upscaling and the
  Shield's AI-enhanced upscaling (Shield settings > Display & Sound) are what's available.

## Kid Mode
- Live channels for kids: with the AI key, Claude sorts the playlist's channels by the youngest age each suits (once
  per channel name, saved). Its answer decides over the name rules. A kids channel is hidden while the guide shows
  something grown-up (Adult Swim, late-night or R-rated blocks, a title rated above the kids' age) and comes back
  after; a channel that turns grown-up while kids watch pauses with a message.
- Bedtime (Settings > Kid Mode > Bedtime, Wake-up time): 30 minutes before, kids' Home says how long is left, shows
  🌙 Calm shows before bed, and the next episode doesn't start by itself ("That's the last one for tonight"). At
  bedtime every player pauses and a goodnight screen covers the app until wake-up; "Grown-ups: 30 more minutes" asks
  for the Kid Mode PIN (no PIN set: anyone can tap it).
- Rules for Claude (Settings > Kid Mode): plain-language rules for the kids checks. They can hide more and put
  asked-for titles first, never unlock anything. Saving rules makes Claude check everything again.
- ⭐ Your favorite characters on kids' Home: their most-watched shows as round buttons; each opens a hub with the show,
  movies with that name, and kids channels showing it now.
- Kids' Plex titles pass every check: the age rating, a kids library (automatic: libraries named Kids / Family /
  Cartoons / Animation when you have them; pick them in Settings > Kid Mode), no grown-up words in the title or story,
  no grown-up genres (romance, horror, thriller, crime, erotic), a kids genre for ages up to 8, and with the AI key
  Claude double-checks new titles (mis-rated adult web series are caught). Grown-ups can press 🚫 Hide from kids on any
  title's page; Settings > Kid Mode shows how many are hidden.
- Kids' Home: a greeting for the time of day, giant wiggly buttons (Cartoons on TV, Shows, Movies, Videos, Games,
  Music, Story Time, Ask me anything) with how much is in each, their own ⭐ favorites channel (the shows they watch
  most, playing like TV), cartoons on now with what's next, themed shelves made from their Plex shows (Superheroes,
  Animal friends, Things that go, Princesses & magic, Learn & explore, Silly & funny, Big adventures), movies, their
  Story Time books and approved videos. The TV side menu turns rainbow coloured for kids.
- With the AI key, kids' Home has 📚 Story Time (an illustrated picture book about anything they ask for, drawn by
  Claude, read aloud, where they choose what happens next; finished books stay on "My books") and 🦉 Ask me anything
  (kid-safe short answers, read aloud; 🎤 to ask by voice). Grown-ups find Story Time in Library's pill row.
Kids profiles (Settings > Profiles) see only kids content: live channels with kids words in the name/group, Plex
titles rated for the age, approved YouTube channels, games and music if allowed. A focus word (e.g. PBS) limits
everything to that brand. Leaving needs the exit PIN. Parents can see what kids watched.

## Ring doorbell
- Sign in to Ring once in TV Hub for Windows (Doorbell page; Ring sends a code the first time). When someone rings,
  every paired TV and phone pauses what's playing (TV Hub, and other apps like Netflix or Spotify through audio
  focus) and shows the door camera live on top (a snapshot first while the live picture starts); the PC pops up the
  camera always-on-top and pauses Spotify, browsers and other players through Windows' media controls. Closing it
  (or after 90 s; Keep open stops that) resumes everything.
- Settings > Connections > Network & PC hub > Doorbell: on/off, also for motion, resume after closing, how long the
  camera stays, "Allow showing over other apps" (so it opens over other apps; otherwise a notification), Test.
- Needs the PC hub (Ring has no public API; the PC uses the same library Home Assistant uses). Live view uses the
  doorbell's battery, so it hangs up 45 s after nobody is watching.

## PC hub (TV Hub for Windows)
- A Windows app (download tvhub-windows-setup.exe from the TV Hub releases) that is the full TV Hub on a PC and a hub
  for every TV: pair in Settings > Network > PC hub (Find my PC, then the 6-digit code from the PC's TVs & backups page).
- Once paired: Claude runs with the PC's key (TVs need no Anthropic key; switch "Use the PC for AI"), subtitles and
  captions are translated by the PC, AI dub goes to the PC: "AI voice made by" = ElevenLabs on the PC (original actors'
  voices, many languages, paid per minute by ElevenLabs) or TV Hub server / PC (free voices: Spanish, English, French,
  Portuguese, German, Italian). Dubbed pieces are kept, so rewatching is free and instant.
- Files > PC: folders and network shares the PC shares. Requests go straight to Radarr / Sonarr on the PC when no
  Overseerr/Jellyseerr is set. Daily encrypted backups to the PC (Restore… on any TV); settings and menus can be
  changed from the PC and are applied within a minute. The PC can install and connect Plex, Sonarr, Radarr,
  Prowlarr, NZBGet, Jellyseerr, RomM and Apollo (Moonlight with a virtual display), and edit playlists.
- Video on the PC: FSR 1, NVIDIA RTX Video Super Resolution / AMD Video Upscale, and AI enhanced copies (Real-ESRGAN
  upscaling, RIFE frame generation). DLSS / FSR 4 / frame generation for games: in the PC game, streamed with Moonlight.
- Steam on the PC (like the Xbox app): the PC's Steam page has Library (installed, owned with a Steam Web API key),
  Downloads with progress, Store (featured, specials, search, details) and Friends (who's playing what); Play,
  Install, Uninstall and chat open in the Steam app itself, and it works with a controller (D-pad, A, B, Start =
  full screen) or "Steam Big Picture". On the TV: Games > PC games (Steam) lists them; picking one starts it on the PC
  and opens Moonlight to stream it.
- Cores: the PC serves every libretro core to the house at http://<pc>:8793/buildbot (also a RetroArch "Buildbot
  Cores URL"), with your own custom cores replacing official ones. Paired TVs get cores from the PC first (setting
  cores_from_pc). The PC can download all Windows cores into RetroArch.
- VPN: the PC can install Tailscale, ZeroTier, WireGuard, Proton, Mullvad, Nord, Surfshark, WARP or OpenVPN and shows
  its VPN address (pair with the Tailscale 100.x address from outside). On the TV: Settings > VPN lists VPN apps to
  open or install.

## Apps and games on this device
- Every installed Android app: TV side menu > Apps, Home > Apps row > All apps (turn on Settings > Launcher > "Show my
  apps on Home" if TV Hub isn't the home screen). Search, filters (All, Games, TV apps, Favorites, New, Hidden); hold
  OK or press ⋮ on an app to favorite it, hide it, mark it as a game or not, open App info, or uninstall.
- Home screen on Google TV / Fire TV: Settings > Launcher > Use TV Hub as the home screen opens Accessibility; turn on
  "TV Hub Home button" and the remote's Home button opens TV Hub's Home. Without that, TV Hub still puts rows on the TV's
  home screen (Google TV / Android TV, not Fire TV): Continue Watching (also in Play Next), Live TV (favourite and
  recent playlist channels), Trending Movies, Trending TV Shows. Cards play from Plex, tune the channel, or open the
  title. Choose rows in the TV's Settings > Customize channels; all off: Settings > Launcher > Rows on the TV's home
  screen. Kids profiles don't change them. The Google TV Live tab only takes Google's partners.
- Games > "Games on this device" row and the "Android games" tab list game apps: apps that say they're games
  (Android's game category), well-known emulators and game-streaming apps, and anything marked as a game.
- The assistant's apps tool lists apps or games and opens one by name.

## Friends
- Friends (TV side menu, the 🧑‍🤝‍🧑 button on phones, Friends on the PC): one list across TVs, phones and TV Hub for
  Windows, kept by the lobby / game server. Add people by friend code (like K7QX-2MPD), a QR code or an invite link
  sent with WhatsApp, Telegram, Discord, Messenger, SMS etc. (opening the link makes you friends at once), TV Hubs on
  the same Wi-Fi ("On your Wi-Fi"), or people from online games (the host's card in Games > Online games, and players
  who joined your room). Requests need accepting.
- Friends see what you're doing: watching (title), playing (game, and a Join button when you host an online room),
  or in a watch party (Join). Invite an online friend to your party or game from Friends; they get a pop-up.
  The assistant's friends tool lists them, adds codes, shares the invite, invites by name or joins them.
- TV Hub can't read contacts or friend lists from WhatsApp, Discord, Instagram etc.; "add from other apps" means
  sending your invite link through them.
- Each profile has its own friend code, friends and messages (switching profile switches them).
- 💬 Message on a friend: a private chat between the two of you (quick replies, typing). Messages wait on the lobby
  server until the friend comes online (up to 200). A new message pops up in the corner as a chat bubble, even during a
  video (Settings › App Behavior › Pop-ups › Chat bubbles from friends; never in Kid Mode).
- 📞 Video calls (in Friends): opens Google Meet, Zoom, WhatsApp, Messenger, Instagram, Teams, Discord, Telegram,
  Signal, Snapchat, Viber, LINE, KakaoTalk, imo or Webex (or their store page), or joins a call link. FaceTime is
  Apple-only, but a FaceTime link from an iPhone opens in the browser. TVs need a USB webcam (Google TV, Shield, Fire TV
  Cube). Calls keep going in a small window where the app supports picture-in-picture.

## Web app for your Wi-Fi
- TV Hub for Windows › Web app, or on a TV/phone Settings > Network > Web app: anyone on the Wi-Fi opens
  http://<device>/app (QR shown) in a browser and watches without signing in, using that device's Plex and live TV
  (and requests, from the PC). Optional PIN. The Plex token stays on the hosting device; streams pass through it.
- TV Hub Discover is also its own app (tvhub-discover.apk on the latest release, installs beside TV Hub): Plex sign-in
  with a plex.tv/link code, choose the server (own or shared), TMDB key in its Settings, then the same Discover lists.
  Open on Plex opens the title in Plex; Open request channel opens Discord.
- Web app 🔥 Discover tab: trending / top rated / now playing / airing / coming soon lists, and trending and top rated
  per streaming service (TMDB, country set in Discover › Settings). Each title is searched on the Plex server and marked
  "On Plex · Spanish", "On Plex · no Spanish" or "Not on Plex" (audio language selectable; shows check their first
  episode). Filters: Not on Plex, No Spanish, Missing or no Spanish. A title's sheet: Open on Plex, Request (PC hub with
  Radarr/Sonarr), Copy request command (a request bot's slash command, templates with {tmdb} {title} {year}; it can't
  send to Discord itself, you paste it) and Open request channel (link set in Discover settings). TMDB: the TV host's
  key, or one pasted in Discover › Settings; settings stay in that browser.
- TV Hub for Windows can run as a Windows service (Settings › Run as a Windows service): the hub starts with the PC
  before anyone signs in and restarts by itself; starting Steam games still needs the user signed in with TV Hub in the tray.

## Watch party and invites
- Watch party (up to 3 people, including you): Party in the side menu (TV) or the 👥 button (phone); Start, then
  Invite. Everyone plays it from their own source (shared Plex, their channel list, YouTube, a link) and TV Hub keeps
  play/pause/position in step, with chat and reactions. Needs the lobby server (Online rooms server, or the PC hub's).
  The assistant can start, invite, share what's on, join a code, or leave (watch_party tool).
- Invites go through WhatsApp, Telegram, Discord, Messenger, Signal, Messages, Instagram, Snapchat, X, Viber, LINE,
  WeChat, Slack, Teams and more: TV Hub opens the app with the message ready (you press send) or shows a QR code for
  your phone. It can't send messages for you. The link opens TV Hub on their device (or the APK download).
- Game invites: when hosting a game room, "Invite friends to play" sends a link that joins the room with the right
  game; friends stream it from you, so they don't need the ROM. RomM: Games > RomM > "Invite a friend to my RomM"
  makes a sign-up link (needs a RomM admin account, or the PC hub's RomM).

## TV Hub server bundle (server folder, docker compose)
lobby :8790 (online game rooms), web :8080 (TV Hub for browsers), translate :5000 (LibreTranslate), dubber :8791
(AI dubbing), catalog :8792 (Plex catalog with IDs and audio languages; online subtitles), minecraft :19132/udp.
Settings > App Behavior > Your TV Hub server sets the address; AI dubbing (8791), LibreTranslate (5000) and the catalog
(8792) default to the same host (their fields show the address they'll use when left empty). The catalog can also
test the user's own Xtream Codes / XUI panel's live channels (XC_URL, XC_USER, XC_PASS): every channel daily
(CHECK_HOUR_UTC, default 10:00 UTC), broken ones every 6 hours, event categories never; apps hide down channels until
they work again. If a full test takes most of a day, raise CHECK_CONNECTIONS (up to the test line's connection limit).

## Playback settings that matter for buffering
- Audio and subtitle language (Settings > Playback): "Device language" is the default and follows the language the
  TV or phone is set to; English, Spanish and others can be picked, and audio can also be "File default". Live TV and
  provider movies follow the audio language too.
- Stats for nerds (Settings > Player Behavior): a corner box over Live TV and Plex video with resolution, frame rate,
  codecs, HDR, bitrate, network speed, buffer and dropped frames. Use it to tell a bad stream from slow Wi-Fi.
- A live stream that falls behind the provider's live window jumps back to live by itself (up to 3 times a minute)
  before any backup is tried.
- 🎲 on Home (next to search): a random unwatched movie or show from the Plex library, rated 7+ when there are some.
- Auto-tune playback (Settings > Media Player, on by default): the first time TV Hub runs on a device it measures the
  internet speed and sets the best buffer size for this device by itself (bigger on a slow line, capped on a low-memory
  stick) — no AI key needed. "Re-tune now" runs it again. This plus auto stream failover is how buffering/freezing is
  handled automatically; the AI assistant can still diagnose and fine-tune on request (diagnose_playback / network_check).
- Buffer size (Settings > Media Player): Extra Small 2-10 s, Small 8-25 s, Default 15-50 s, Big 30-90 s, Extra Big
  60-180 s of video kept ahead. Auto-tune sets this; you can still change it yourself.
  Bigger rides out short drops in speed but uses memory and starts a little slower.
- Real time live streams: tiny buffer, lowest delay; only for fast, steady connections.
- Auto stream reconnect: reloads after 5 s of buffering.
- Force HLS (Xtream Codes): HLS (.m3u8) instead of MPEG-TS; some providers' HLS is steadier.
- Cloudflare DNS (1.1.1.1): helps when the internet provider's DNS is slow or blocks the provider. network_check
  tells whether it will fix a problem, or whether a VPN is needed (the provider cuts connections to the server, or
  throttles it), or neither (slow Wi-Fi: DNS and VPN don't add speed).
- Video upscaling (Settings > Media Player): FSR 1 (AMD FidelityFX Super Resolution 1: EASU edge-aware upscale plus
  RCAS sharpening) on the GPU for Plex and Live TV, with "Upscaling sharpness". Turns off tunneled playback while on,
  and switches itself off if the GPU can't keep up. DLSS and FSR 4 need NVIDIA RTX / AMD RDNA 4 PC graphics cards and
  don't exist on Android TV, Fire TV, Shield or phones. On a Shield, "Shield AI-enhanced upscaling" opens the Shield's
  own AI upscaler (Display & Sound > AI-enhanced upscaling), best for 1080p video on a 4K TV.
- Saved info: TV Hub keeps a database on the device of everything it looks up (Trakt lists, sports scores and teams,
  AniList, Fanart.tv art, add-on catalogs, Kalshi markets) so screens open fast and still work when a service is
  down; old entries are cleared after 30 days. The Plex library itself comes from Plex / the TV Hub server; TV Hub
  no longer searches the Plex server for every Trakt title (only the catalog list is used).
- Video decoder: hardware (default) or software first (some cheap boxes stutter on certain streams).
- Tunneled playback: smoother on Shield/Fire TV; turn off if no picture or subtitles break.
- Most player settings apply after the player restarts (the assistant can restart it on the same channel).

## Updates
TV Hub checks GitHub for a new version when it opens, every 6 hours, and when you come back to it after an hour
(Settings > Updates: Check for updates; "Update automatically", on by default). It downloads the new APK in the
background and checks it. Android 12 and newer: it installs by itself, no prompt, once TV Hub hasn't been on screen or
busy (music, downloads, recordings, VPN, sharing) for 5 minutes. Older Android (Fire TV, Shield): "TV Hub X is ready"
pops up (never over a video); Update now opens Android's installer, which asks once. Settings, sign-ins and downloads
are kept. "Install unknown apps" must be allowed for TV Hub once. Fire TV: Settings > My Fire TV > Developer options >
Install unknown apps (no Developer options: My Fire TV > About, press OK on the device name 7 times). Android TV and
Google TV: Settings > Apps > Security & restrictions > Unknown sources. Shield: Settings > Device Preferences >
Security & restrictions. Phones: Settings > Apps > Special app access > Install unknown apps.
Settings > Updates shows the last check, what's new, and why an update failed: no internet, not enough space, or "a
different signing key" (uninstall TV Hub once and install the newest tvhub.apk from the releases page). Versions
4.24-4.41 couldn't open the installer (a bug): install 4.42 or newer by hand once from
https://github.com/daveftw84/TVHUB/releases/latest/download/tvhub.apk (for example with Downloader). Before 4.24
there was no updater.

## Setup wizard and Setup page
After the welcome tips, a setup wizard walks through every account TV Hub can use, one step each, saying what it
adds and what you need: Live TV (Xtream Codes login or M3U link, typed on the TV or on a phone with the QR code),
Plex (movies and TV shows; a 4-letter code at plex.tv/link), Trakt, RomM (games), YouTube (Google sign-in), Claude AI
(an Anthropic API key) and Requests & ratings (Seerr, MDBList, Fanart.tv, TMDB, Twitch). Every step can be skipped;
"Exit setup" or Back on the first step leaves it. Leaving it with neither Live TV nor Plex added opens the Setup page,
and so does every start until one of them is added. The Setup page lists each account with ✓ Connected or Set up ›,
reopens the wizard at any step, and has two optional PayPal tip buttons (Movies, TV Shows; on a TV they show a QR
code). Tips unlock nothing and kids' profiles never see setup. Settings > Accounts > Setup opens it any time.

Sections that need an account stay hidden until it's added: with no playlist, Live TV, the Guide and Sports (and
Home's live and sports rows) are hidden; with no Plex, Library (movies and TV shows) and Home's movie and show rows
are hidden. Going to a hidden section (a remote button, "Sign in to Plex") opens the setup step that adds it.

All pop-up sheets (Add Playlist, Edit Playlist, title menus) open full height and scroll with the remote.


## Pop-ups
- Corner pop-ups show for a few seconds without pausing; Back closes the one showing. Kinds: the doorbell as a small
  corner camera (Settings › Network › Doorbell › How it shows: Corner), Score pop-ups for favorite teams (Settings ›
  Sports), friends' chat bubbles, and phone notifications.
- Phone notifications on the TV: on the phone, Settings › App Behavior › Pop-ups › Send my notifications to the TV,
  allow notification access, and pick apps (WhatsApp, Messages, phone calls, Messenger, Telegram, Signal...). The TV
  running TV Hub on the same Wi-Fi shows who it's from; the message text only if "Include the message text" is on.
  The TV can turn them off (Notifications from phones).

## Voice: Google Assistant, Alexa, watches
- "Hey Google, pause / resume / stop / skip forward 30 seconds" (Google TV, Android TV, phones) and "Alexa, pause /
  resume / rewind" (Fire TV) control the video playing in TV Hub (Live TV, Plex, YouTube, recordings, casts).
- "Hey Google, play ESPN on TV Hub" or "search for Dune on TV Hub" works where the Assistant hands the request to apps:
  an exact channel name plays it, then a Plex title with that exact name (movies resume), then a show on a channel now,
  then the closest channel; otherwise the search opens with the words. "... on YouTube" plays a YouTube video. A watch
  (Wear OS) uses the same matching. "Alexa, play ... on TV Hub" isn't supported (it needs Amazon's Video Skill
  service); say "Alexa, open TV Hub" and use the microphone in TV Hub's search.

## Picture-in-picture
- Pressing Home while a video plays (Live TV, Plex, YouTube, recordings, files, web and add-on videos) keeps it in a
  small window (Settings › App Behavior › On app minimize). Games keep running in it too. Video call apps use their own.

## Troubleshooting
- Buffering: run diagnose_playback. If the connection speed is under ~1.5× the stream's bitrate, the connection is
  the limit: wired Ethernet or 5 GHz Wi-Fi, the provider's other server/region, or a VPN if the ISP throttles; a
  bigger buffer only smooths short dips. If speed is fine but it stalls, try Cloudflare DNS, Force HLS, auto
  reconnect. Dropped frames with good speed: decoder (switch hardware/software), tunneling, AFR.
- Video not full screen / side menu showing: the TV side menu hides while a video plays (4.24+); Back shows it again.
- Wrong audio language in a language mode: TV Hub picks the mode's track by language tag or track name (Latino,
  Castellano); if the file's only Spanish track can't be decoded by the device (often DTS), it plays another and turns
  on Spanish subtitles: use an external player (VLC) or ask the Plex server to convert it.
- Channel won't play: check the playlist login hasn't expired, try another channel; "HTTP 403/401" means the
  provider refused (max connections reached or login expired).
- No guide: Settings > Manage > EPG (the provider's link, or set an EPG offset if times are shifted).
- Plex won't load: sign in again; the Plex server must be online and shared with this account.
- Fire TV: Google sign-in and ML Kit aren't available; translation uses the server's LibreTranslate.
- Home button on Fire TV: Settings > Launcher turns on the Accessibility service that opens TV Hub.

## Smart channels and auto watchlist (4.88)
- Smart channels: Settings › Live TV › "Auto-create Smart TV Channels from AI & Watch History" (on by default) makes ✨ For You TV, 📺 Binge Catch-Up, 🎭 Comfort Rewatch and a channel from the top AI row. They're in My Channels and Live TV › 📺 My Channels. "Regenerate Smart Channels" rebuilds them.
- "Use time-of-day block scheduling on Smart Channels": For You TV and kids' channels follow the clock (mornings light, afternoons sitcoms, prime time dramas, late night comfort; kids: learning in the morning, high-energy afternoons, favorites in the evening, calm short shows 45 minutes before bedtime). Times are approximate because programmes run to the end before the next starts.
- Kids: "✨ <Name>'s TV" plays their approved shows non-stop (repeats welcome), first in Cartoons On Now and the TV guide.
- Settings › Trakt › "Auto-add binged shows to Trakt Watchlist" (on by default): after 2 episodes in 7 days (or 3 episodes) watched on Plex, the show joins the Trakt watchlist once. Live TV never counts. Removing it keeps it removed.
- Settings › AI › "Filter low-rated AI picks" and "Minimum IMDb score" (needs an MDBList key): AI rows and Ask skip titles under the score; ask for "guilty pleasures" to get them anyway.
