# TV Hub

**[Privacy policy](PRIVACY.md) · [Terms of service](TERMS.md)** — TV Hub uses YouTube API Services; see the
[YouTube Terms of Service](https://www.youtube.com/t/terms) and [Google Privacy Policy](https://policies.google.com/privacy).


**One app for everything you watch and play on a TV.** Live TV, your Plex library, YouTube, music, sports,
retro and PC games, watch parties with friends, an AI assistant that knows all of it. It runs on Android TV,
Google TV, Fire TV, Nvidia Shield, Android phones and tablets, Windows PCs, any web browser, Roku (as a cast
receiver) and Wear OS.

[**Download for Android / Fire TV**](https://github.com/daveftw84/TVHUB/releases/latest/download/tvhub.apk) ·
[**Download for Windows**](https://github.com/daveftw84/TVHUB/releases/latest/download/tvhub-windows-setup.exe) ·
[Roku receiver](roku/README.md) · [Server bundle](server/README.md)

---

## What TV Hub was designed for

Most living rooms end up with a pile of apps: one for IPTV, one for Plex, one for YouTube, a guide app, an
emulator front-end, a launcher, a sports app, a chat app to organise movie night, a remote app on the phone.
Each has its own menus, its own search, its own idea of what you've watched. TV Hub was built to replace the pile
with **one consistent, remote-friendly app** that:

- plays **your own sources** (your IPTV playlist, your Plex server, your RomM game library, your PC) and
  ties them together;
- knows what you like across all of them (through **Trakt**) and recommends from everything at once;
- makes **watching and playing together** with friends take seconds, not a setup session;
- lets an **AI assistant** do the fiddly parts: finding where a game is on tonight, fixing buffering,
  changing settings, translating, explaining what you missed.

TV Hub doesn't sell or provide channels, movies or games. It plays what you already have access to.

## What it replaces

| Instead of… | TV Hub has |
|---|---|
| TiviMate, IPTV Smarters, Perfect Player | Live TV with a cable-box style player, a full guide, catch-up, multiview (up to 9 screens), PiP, reminders and recordings (including series recordings) |
| Plex app, Plexamp-style extras | A Netflix-style Plex library mixing Plex with Trakt, IMDb and TVDB data, downloads, trailers, Watch Together |
| Trakt apps, Letterboxd-style list browsing | Full Trakt: sign-in by code, recommendations, calendar, watchlist, history, lists, scrobbling, collection, two-way watched sync with Plex |
| NostalgiaVision / Pseudo TV | **My Channels**: your own always-on TV channels built from Plex, Trakt, MDBList, IMDb lists, Cinemeta, YouTube and live TV |
| Stremio | Stremio add-ons (Cinemeta built in), catalogs, and streams for titles you don't have on Plex (direct links) |
| SmartTube / YouTube for TV, YouTube Music | YouTube with sign-in (subscriptions, history) and a music player that keeps playing across the app |
| ESPN / sports apps | Sports with live scores, team colours, prediction-market odds and **"where to watch" picked from your own channels** |
| RetroArch front-ends, Lemuroid, Daijishō | Games from your RomM server on built-in emulators, save sync with RomM, online rooms, and a **Native ports** store for decompiled/recompiled classics |
| A launcher (Projectivy, FLauncher) | Every installed app with favourites, hiding, game detection; can be the TV's home screen |
| Discord + "press play… now" for movie night | **Watch party** that keeps everyone's video in sync, with chat and reactions |
| Separate subtitle / translation apps | Online subtitles, AI-translated subtitles and AI **dubbing** into your language |
| Remote apps | The phone app is a remote, a keyboard and a cast sender for every TV Hub in the house |

## Why it's the ultimate media centre for TV devices

- **Built for a remote first.** Every screen works with the D-pad: focus rings, a top bar like the big streaming apps, a
  full-screen player with nothing in the way, long-press menus. Phones get touch layouts of the same screens.
- **Everything talks to everything.** A Trakt list can become a TV channel that plays from Plex. A sports game
  finds the channel in your IPTV playlist. A friend's watch party opens the same movie from *your* Plex. A
  RomM game can be streamed to a friend's phone. Cinemeta fills in missing posters for any list.
- **Fast on cheap hardware.** It keeps a small database on the device of everything it looks up (Trakt, scores,
  artwork, add-on catalogs) so screens open instantly and keep working when a service is down. Buffer sizes,
  decoders and tunnelling adapt to the device (Fire TV Stick vs Shield).
- **Language-aware.** Spanish, Indian (Hindi, Tamil, Telugu, Malayalam, Kannada, Bengali, Punjabi, Marathi, Gujarati)
  and Asian (Korean, Chinese, Thai, Japanese) modes put that language first everywhere: channels, Plex titles with that
  audio (played in it), subtitles, free public channels as a backup, the region's streaming apps, and movie and show
  descriptions in that language (from Trakt's translations, no AI). The interface itself can be Spanish.
- **Kid Mode** profiles with age ratings, approved YouTube channels, a focus word (e.g. "PBS"), an exit PIN and a
  watch log for parents.
- **It updates itself.** TV Hub checks GitHub for new versions and installs them over itself, keeping your settings.

---

## Where TV Hub gets its sources

TV Hub plays from services **you** have accounts with or run yourself:

| Source | What it gives | How you connect |
|---|---|---|
| IPTV provider | Live channels and their guide (Xtream Codes or M3U + XMLTV) | Settings > Manage > Playlists |
| **Plex** (yours or shared with you) | Movies, shows, music, trailers, downloads | Sign in with a 4-letter code at plex.tv/link |
| **Trakt** | What you watch, lists, recommendations, calendar, trending. TVHUB uses Trakt but is not endorsed or certified by Trakt. | Sign in with a code at trakt.tv/activate |
| **Cinemeta** (Stremio's free catalog) | Popular / featured / genre catalogs, posters, runtimes | Built in, no account |
| Stremio add-ons | Extra catalogs and direct-link streams | Paste an add-on link |
| **MDBList** | Thousands of curated public lists | Free API key (Settings > Services) |
| IMDb lists and charts | Any public list or chart, by link | Paste the link |
| **Fanart.tv** | High-quality logos and backgrounds (used first when you add a key) | Free personal key (Settings > Services) |
| **TMDB** | Posters in your language, textless backdrops and title logos (after Fanart.tv). This product uses the TMDB API but is not endorsed or certified by TMDB. | Free key: themoviedb.org > Settings > API (Settings > Services) |
| YouTube / YouTube Music | Videos, subscriptions, music | Google sign-in (optional) |
| iptv-org free channels | Free-to-air channels per language, as a backup | Switch in Language mode |
| ESPN data, Kalshi | Live scores, play-by-play, odds | Built in |
| AniList | Anime trending, seasons, search | Built in |
| Twitch | Who's live | Your Twitch app credentials |
| OpenSubtitles, SubDL, YIFY, Addic7ed | Subtitles | Through the TV Hub server / PC |
| **RomM** | Your game library, BIOS files, saves | Your RomM server address and sign-in |
| GitHub releases | Native game ports, emulator cores, TV Hub updates | Built in |
| Overseerr / Jellyseerr, Radarr / Sonarr | Requests for things you don't have yet | Settings > Services or the PC hub |

Artwork priority: **Fanart.tv** → **TMDB** (each when you have a key) → Plex → Cinemeta. With another language on, posters of titles outside your library come from TMDB in that language.

## Why everyone should use Trakt

Trakt is the memory that ties TV Hub together. Without it each source only knows its own history; with it:

- **Home becomes personal**: "Up next", new episodes of your shows, upcoming premieres, recommendations, and rows
  from your lists, whether the title is on your Plex or not (it's marked and offers *Watch on…* or *Request*).
- **Everything you watch is scrobbled**, from Plex, add-ons or recordings, and Plex's watched marks sync both ways.
- **Lists become channels.** Your lists, liked lists, trending and popular lists, or any list you find online, can
  feed My Channels.
- **It works everywhere**: phone, TV, PC and the web app show the same history and progress.
- **Your collection grows by itself**: downloads and recordings are added, and titles you watch a lot can be too.

It's free, and signing in takes ten seconds with the code on screen.

## The phone app (and why it's worth having)

The same APK runs on phones and tablets with touch layouts, and it does things a TV can't:

- **Remote and keyboard** for any TV Hub in the house (no more typing passwords with a D-pad).
- **Cast** what's playing on the phone to a TV Hub, a Roku running the TV Hub receiver, or any DLNA TV, and send
  links from any app with Share > TV Hub.
- **Sign-ins by QR**: scan the TV's code to sign in to Plex, Trakt, RomM or the PC.
- **Watch and play anywhere**: downloads for offline viewing, live TV on the go, and joining friends' game rooms with
  the phone as a controller (or watching their stream).
- **Friends and parties in your pocket**: get invites, send invites through WhatsApp/Telegram/Discord/Messenger,
  join a watch party from the bus.
- **Wear OS** companion: control playback from your watch.
- The phone can also **host the web app** for the Wi-Fi (see below).

---

## Getting around

- On a TV, Back jumps to the top bar from anywhere, so you never have to back out screen by screen.
- One-tap language: the 🌐 button at the top of Home switches to Español (menus too), Hindi, Tamil, Korean, Chinese,
  Japanese, Thai and more. It's also on the first-start pages, the TV's More list and the top of Settings.
- Tip bubbles explain each screen's features the first time you open it. Turn them off or replay them in Settings.
- Settings are grouped by what you're doing: Live TV, Watching, Accounts, Connections and App.
- The look: near-black with white and grey, like the big streaming apps, so the posters carry the colour. On a TV,
  a bar runs across the top: Home, TV Shows, Movies, Live TV, Guide, Sports, YouTube, Games and Music, then search, More
  (Ask, Recordings, Files, Web, Apps, Friends, Share, Party, language, Home rows, Settings) and your profile. Home
  opens on a full-width billboard under the bar (logo, score, year, running time, age rating, genres, story, Play and
  More info), with big posters below: a score in the corner, a white outline on the one you're on, a Top 10 row,
  and "See All" on every long row (the whole row as a grid). Kids profiles keep their side menu. On phones, Home opens on a big poster with My List, Play and Info;
  Ask, Friends, Party and Control a TV are in More. Kids profiles keep the bright look.
- Live TV and the Guide with no playlist yet say so and offer "Add a playlist" right there.
- Home is a landing page: what's going on now, in a few rows (Continue Watching, New Episodes, On Live TV Now,
  Sports Now, YouTube, Games, Music). Home rows › "Show every row" brings back every row.
- Movies and TV Shows are separate sections, each with its own billboard, Continue Watching, Top 10 and rows.
- In the Plex player, the clock, end time and ⋯ button hide with the controls after a few seconds.
- Movies and TV Shows on a TV: the top bar and the pills slide away while you're in the rows and come back on the way up;
  row titles stay in view; Genres is a menu at the top; libraries are listed once (as pills); sharper posters and
  backdrops. Continue Watching combines Plex's On Deck and Trakt, newest first. The Holiday row fills from your own
  Christmas titles plus Trakt's list. Story Time is in the ≡ menu (and on the kids' Home).
- The app ships as a release build (not a debug build), which makes scrolling and screens much smoother.
- Home's On Live TV Now only shows events that are on right now; a live game gets a scoreboard card (both logos,
  score, LIVE). Rows picked for you (AI and custom rows) show the title under each picture. Plex titles drop
  filename tags like "[1080p]" and "(2019)".

## Made for you, automatically

- Live TV grows categories for what's happening: Olympics, election night results, breaking news, Christmas Spirit,
  built from the guide, with Claude spotting today's themes.
- Each profile gets a channel of the shows it watches most: kids get their own favorites channel.
- Your Plex library becomes themed channels by itself: UFC fight nights, a learning channel of your education
  videos, sports replays, and Claude's ideas from your titles.
- On the TV, Home has a Netflix-style spotlight: the title you're on fills the screen with its backdrop, logo and
  story, rows glide, and focus zooms with a soft glow.

## Live TV

Xtream Codes or M3U playlists with automatic guides (on a TV, scan the QR code in Settings › Manage › Playlists and type your Xtream server, username and password on your phone; the TV checks the login before saving). A full-screen player like a cable box (◀ opens the channel
list, OK shows info), a guide grid (shows you have on Plex are marked PLEX: catch-up plays your own copy, with no ads and
no provider connection used; hold OK on what's on now to start it from the beginning), favourites, hidden and reordered groups, catch-up from the provider's archive,
reminders, recordings (now, scheduled, or every airing of a series, with padding), multiview up to 9 screens,
picture-in-picture, auto frame rate, Cloudflare DNS and a network doctor that tells you whether DNS, a VPN or your
Wi-Fi is the problem. FSR 1 upscaling on the GPU, and the Shield's AI upscaler one click away.

**Watching across sources:** your provider's series play the next episode by themselves (a 10 second card, "Are you
still watching?" after three in a row), Plex movies with a scene after the credits say so on the end card, and Trakt
titles you don't have show which streaming services include them (TMDB key) and open that app; for a movie, coming back
later asks whether you finished it so Trakt can mark it watched. Kids Mode has **🎤 Say a show**: "the blue dog one"
starts Bluey, choosing only from what that child is allowed.

The channel list refreshes itself quietly at the top of every hour (1:00, 2:00...), so event channels that rename
themselves through the day ("NFL 04: Chiefs vs Bills") always show the current game, without interrupting what's playing.

The Guide's info panel shows what you stop on like a streaming app does: a widescreen backdrop, the show's title
logo, its IMDb rating, age rating and genres. Guide titles are cleaned first ("NEW: The Bear - S02E07 (HD)" becomes
"The Bear"), then found on TMDB with your free key (Settings > Services) or on Cinemeta without one; the IMDb rating
comes from Cinemeta. Answers are saved on the device (a week, misses a day), and sports and news are skipped. The
channel banner shows the rating too.

**Sports Center.** Sports is event-first:
- **Live & Marquee** across the top: today's live games as big matchup cards in the teams' colours, your teams
  first, then close games.
- **Spoiler-free** switch (🙈): scores hidden in Sports, on Home and in alerts.
- **Feeds**: every channel carrying a game (listed networks, event/PPV channels named after it, the guide, the AI pick)
  is one game with several feeds, tagged 4K, FHD, 60 FPS, country, home or away broadcast, Español, backup.
  *Watch live (4 feeds)* starts the best one; in the player ▲▼ switch feeds, and a feed that fails or freezes moves
  on to the next by itself.
- **From kickoff**: a game that started or ended plays from the opening whistle from your provider's archive
  (channels with catch-up).
- **Close-game alerts**: any live game in its last two minutes within one score, a one-goal game late, a one-run
  game from the 9th, or overtime pops up in the corner; OK jumps straight to it.
- **Your team on Home**: a favourite team's game pins to the top of Home 30 minutes before it starts.
- **Sport mixes** never open more screens than your provider allows at once. 🔥 Crunch Time Mix fills the screens
  with the most exciting live games, ⭐ My Teams Mix with yours. With 3–4 games one is big and the rest sit down the
  side: OK moves the sound to a game, OK again makes it the big picture without reconnecting anything.
- **Excitement score**: every live game is rated 0–100 from how close it is (judged per sport), how late, overtime,
  big moments (red zone, bases loaded, full count, power play), an upset in progress, and your teams. The marquee is
  sorted by it and the hottest games say 🔥 Don't miss.
- **Auto-switch** (Settings › Sports, or a game's page): when your game hits halftime or turns into a blowout, TV Hub
  gives 5 seconds' notice ("OK to stay") and moves to a game that's heating up.
- **Play-by-play on the card**: the latest play, down and distance or runners and count, and a win-chance bar in the
  teams' colours. The game page adds the betting line (LAL -4.5 · O/U 228.5) and the game's leaders.
- **Standings** (📊 on each league): every division or conference table, from ESPN.
- **Highlights**: a finished game's page has 🎬 Watch highlights (the YouTube recap with both teams in its title).
- **From your Plex**: sports films, documentaries and classic games from your library under the sport's games.
- **Feeds checked before kickoff**: ten minutes before your teams' games (and the next few), the two best feeds are
  opened for a moment, only while nothing is playing. Working feeds get ✓ Checked and go first; dead ones ✗ Down, last.
- **Skip halftime**: replays start at the scheduled start, past the pregame show; ⏩ jumps 15 minutes.
- **Matching**: channels named with team codes ("NBA 04 | LAL @ BOS") match too; both teams must be in the name, so a
  "Lakers Postgame" show or a "No event" placeholder never counts.

**One title, every source.** A title page for something that isn't on your Plex offers, in order: *Live now on
<channel>* when a channel is showing it, *Play from your provider* (your Xtream Codes movies and series, matched by
TMDB number or name and year), a reminder when a channel shows it later today, then streaming apps, add-ons and
requests. Your provider's movies and episodes are scrobbled to Trakt (history and Continue Watching) and resume where
Trakt says you stopped, on any device or source.

**On Live TV Tonight** (Home): your Trakt shows, watchlist and what you're watching, on a live channel now (Watch), in the
next 4 hours (Remind me), or aired today on a channel with catch-up (Replay).

**⭐ Top Rated On Now**: a Live TV category of movies and shows on now rated 7.5+ on IMDb, best first. Ratings fill in
over the day (a few dozen lookups every 20 minutes, saved for a week).

**Episode details for bare guides**: when the guide gives only a show's name (and maybe S/E numbers), the info panel
shows the episode's name and story from TMDB (with your key) or TVMaze. Slots marked "New" are matched by air date.

**Backup guides** (Settings > Live TV): XMLTV links (iptv-org, epgshare01, any .xml or .xml.gz) used only for channels
your provider's guide leaves empty, matched by guide id or channel name.

Live TV opens at once: the channel list and guide are kept from last time, your last channel starts playing right
away, and changes are checked in the background. Only the first load (and Force Update) reads the whole playlist.
With an Xtream Codes login, things are asked for when you look at them: opening a category refreshes just that
category's channel names, and a channel on screen that the full guide doesn't cover gets its own programmes from the
panel.

### Playlist manager

- Combine several playlists (M3U links, files, Xtream logins) into one Live TV.
- Duplicates merge into one channel with backup links, best quality first; a dead stream switches to the next link.
- Smart categories sort messy provider groups into Sports, Events & PPV, News, Movies, Kids, Music, Español and more;
  "Sort with AI" lets Claude read the group and channel names and decide.
- Rename, create, delete and arrange categories; rename channels and move them between categories.
- Groups know countries: a channel marked "UK:", "|DE|" or "[FR]" goes to International · that country (Spanish-speaking
  countries go to Español), and your own country's channels stay in Entertainment, Sports, News and the rest.
  Duplicates only merge within one country, so US CNN and Fox News are never hidden behind a UK copy.
- Dynamic categories (Olympics, breaking news, holidays...) only appear when at least 4 of your own country's channels
  share one, and sports channels never land in non-sports themes.
- A default portal for new Xtream logins can be set in Settings › Playlist updates and guide; it's filled in on the TV and
  phone forms and can always be changed.

## Library (Plex), Trakt and My Channels

My Channels appear in Live TV and the Guide, and every show, collection, genre, YouTube channel and Trakt list has a
"Make a TV channel" button. Titles, videos and channels have a "Watch party" button next to Watchlist.

- **Netflix-style Plex**: billboard with logos, rows mixing Plex with Trakt, IMDb and TVDB (new episodes, coming soon,
  trending, seasonal picks, per-service rows, AI picks). Picking any title (or Play on the billboard) asks your Plex
  server whether it has it: if so its Plex page opens (or it plays); if not, a full title page shows where to watch
  it, Trakt, add-on streams and Request. The saved library list only makes the answer quicker.
- **Library list like the Plex apps**: read in full the first time you sign in, then only what changed (new,
  updated or watched titles) at each start. While TV Hub is open it listens to Plex's live notifications, so new
  titles, removed ones and Continue Watching (from any device) update within seconds. Saved privately on the device
  and deleted when you sign out of Plex.
- **Xtream Movies & Series**: with an Xtream Codes login, your provider's VOD movies and series are browsable by
  category (menu > Movies & Series), with series grouped into seasons and episodes, like TiviMate.
- **One ID for every list**: Trakt, IMDb, Cinemeta and TVDB titles are matched to Plex by IMDb, TMDB or TVDB
  number; IMDb-only titles get their other numbers once from a permanent on-device ID crosswalk. **Play** on a show
  starts Plex's On Deck episode (partway through or up next), else the next unwatched one, skipping specials.
- **Detail pages**: resume, trailers, seasons, cast, ratings, links to IMDb/TVDB/TMDB/Trakt, *On Live TV*, Watch
  Together, Download (or "download every episode, new ones too"), rate, add to lists.
- **My Channels**: build your own TV channels from Plex libraries, genres, studios/networks, collections, a language,
  your Trakt watchlist/collection/lists, **Trakt trending and popular lists**, **MDBList top lists**, **Cinemeta
  catalogs** (popular / featured / by genre), **any list you find online** (search every public Trakt list by words,
  or paste a trakt.tv, mdblist.com or imdb.com list/chart link), YouTube channels/playlists/searches and live
  channels. They run on a schedule like real TV, so tuning in lands mid-show; ▲▼ changes channel. Titles on Plex play
  from Plex; with a Stremio add-on that gives direct links, movies that aren't on Plex play from it.
- **Anime** (AniList), **Add-ons** (Stremio), **Requests** (Overseerr/Jellyseerr or straight to Radarr/Sonarr).

**Previously on:** a show's page has 📝 Previously on (with the AI key): a three-point, spoiler-free catch-up made only
from the summaries of the episodes before the one you're about to play.

## Subtitles, translation and AI dubbing

Online subtitles are added automatically when a video has none in your language. Subtitles and live captions can
be translated on the device, by the PC, or by Claude. **AI dub** speaks a movie in another language: free voices
through the server/PC, or **ElevenLabs** on the PC for voices that sound like the original actors. Dubbed parts are
kept, so rewatching is instant.

## Sports

Live games first, sports ordered by what's on now, team colours, scores refreshing every 30 seconds, Kalshi odds
(hidden for kids), and **Where to watch**: Claude reads your playlist and guide and picks the right channels. Ask
"how did they score?" and it answers from the play-by-play.

With a TheSportsDB premium key (Settings › Sports; it uses TheSportsDB's v2 API), Sports also gets: a **Match centre** in each
game's sheet (key moments, stats bars, lineups, the preview), the official highlights clip, a **Your teams** row with each followed
team's next game and last result, and **Live around the world** with live scores from sports and leagues ESPN doesn't cover.
Scores and stats stay hidden with 🙈 on.

**Ask for something.** Movies and TV Shows have an Ask row: ready-made requests built from your own habits and
today's trends ("Find me top-rated crime shows", "More like Severance", TRENDING ones), and a mic button to say your own.
Your request becomes a row of matching titles from your Plex (needs your Anthropic key).

**Previews and full-screen art.** On a TV the billboard's artwork fills the whole screen behind the rows, and resting on
a title plays its trailer, muted: your Plex server's own trailer, or the official one from YouTube when the server has
none. Home's big picture does the same. Settings › Playback turns previews off.

**My Stuff** (★ in the TV top bar, or the My Stuff pill): Continue Watching, your Trakt watchlist, favourites, recently
watched and collection, with shortcuts to your lists and My Channels.

**AI picks learn.** TV Hub keeps a log on the TV of what you finish, drop and binge, and when you watch (Settings › AI ›
"Learn from what I watch", with "Forget my viewing habits"). Twice a day Claude also searches the web and social media for
what's trending, which adds a **Trending online now** row (titles on your Plex) and steers the other rows. Rows rebuild every 12
hours, or after 5 more plays, and are named after what you actually watch.
It reads your whole watch history: every show and movie you've watched on Trakt (shows ranked by episodes seen), your
Trakt ratings and latest 250 plays, everything watched on your Plex, and TV Hub's own log. AI rows are marked ✨ and
"AI pick", Trending online now cards say why each title is buzzing, and Settings › AI shows **What AI picks reads**,
**Buzzing online** (the last scan and why each title is trending) and **What AI did lately** (every AI request, with its result).
In December, TV Shows also gets a **Christmas episodes** row: the holiday episodes themselves from your Plex, mixed across
shows, and OK plays the episode.

**Pick 3 you like.** The setup wizard (and a ❤ button in Movies and TV Shows for each profile) shows a grid of well-known
posters from TMDB, marked "On Plex" when you have them (without a TMDB key, titles from your Plex). Pick 3 or more and your
rows are personal straight away: **Top picks for you** (titles several picks point to, watched ones left out, also on Home),
**Because you picked …** for each pick (TMDB recommendations, else Trakt's related titles) and **Because you like** the
picks' two main genres. **CouchMoney**: connect it once at couchmoney.tv to your Trakt account and its self-updating
recommendation lists show as rows (✦). With an **MDBList** key, two popular MDBList lists (trending / top rated) show as rows
too. Everything is matched to your Plex. Signed in to Trakt, the picks are rated 9/10 there; AI picks read them too. Change them with **❤ Your picks**, or in
Settings › AI with **Pick 3 again** / **Reset taste and start over**. With CouchMoney connected, its first list becomes **Top
picks for you** (the picks' blend is the fallback). Titles you've already watched on Trakt are left out of these rows, and the
**Only on my Plex** pill hides titles you don't have.

**Up Next, My List and your lists on Home.** Home's first row is now **Continue Watching & New Episodes**: paused titles
and next episodes (Trakt playback and progress, hidden shows left out, plus Plex On Deck), with shows whose next episode just
aired marked **NEW EPISODE** and moved up, new episodes of other shows you follow, and this week's episodes at the end
("Airs Tue, Dec 15 · 9:00 PM", which open the show's page). **My List** (your Trakt watchlist) and your own Trakt lists are Home
rows too, and the big picture's **+ My List** turns into **✓ In My List** (press again to remove). Playback on Plex, Live TV and
streams scrobbles to Trakt as before.

**Plex history to Trakt.** The first time Plex and Trakt are both signed in, everything you've watched on every Plex server
your account reaches (your own and shared ones) goes to your Trakt history with the real date of each play, read straight
from the servers; then it syncs daily, and Settings › Trakt › Sync watched runs it any time. Trakt plays are marked watched
on the current Plex server. Plays of titles no longer on any server you can reach can't be read.

**Free AI.** With no Anthropic key, text AI jobs (AI rows, Ask, recaps, the AI list builder, translations, playlist and
kids sorting) use free AI through the OpenAI-style chat API: your own key first (Settings › AI › Your own AI provider: Google
Gemini, Groq, OpenRouter, OpenAI, or any compatible address such as Ollama), then free Gemini, Groq and OpenRouter keys built in
from the Actions secrets `GEMINI_API_KEY`, `GROQ_API_KEY`, `OPENROUTER_API_KEY`, each taking over on a rate limit or error.
With a Claude key, Claude answers and the free ones are its backup. Web searches, screenshot game help, the assistant,
Story Time and kids' questions stay on Claude. Ask answers are kept for a day and recaps for good.
**Per-job routing.** Each job tries the free model that suits it: Ask and the AI list builder Groq Llama 3.3 70B › Gemini
2.5 Flash-Lite › OpenRouter; AI rows Gemini 2.5 Flash › OpenRouter › Groq; recaps Gemini 2.5 Flash › Gemma 3 27B (OpenRouter)
› Groq; translations Groq Llama 3.1 8B › Gemini Flash-Lite. Your own key always goes first; no Claude key is ever built in.
**Checked against real catalogs.** AI list titles must resolve on TMDB (same kind, year within one) or Trakt, the rest are
dropped; AI rows and Ask only pick from your Plex library. Recaps are four bullets and are told explicitly to stop at the last
episode you watched. **Sports and trending use live data, not AI:** event live updates come from ESPN, Kalshi and
TheSportsDB; trending is TMDB's trending-today chart (the Claude web and social media scan is opt-in in Settings › AI); and
the assistant answers "what channel is the Lakers game on?" from today's ESPN games and your channels, with ▶ Tune in buttons,
no AI key needed.
**Trailers and artwork.** Previews use the official trailer key from TMDB (`/videos`, Trailer before Teaser, official
first) before any YouTube search, so they start faster and are the studio's own. Live TV guide programmes take posters,
backdrops and logos from TMDB, and Fanart.tv (with your key) fills any missing logo or background.
**Reviews & behind the scenes.** Title pages have a row of YouTube reviews, behind-the-scenes, making-of and interview
clips (each video must name the title; no trailers, Shorts or live streams). It uses the YouTube Data API v3 with your key
(Settings › Services › YouTube Data API) or one built in from the Actions secret `YOUTUBE_API_KEY`, and TV Hub's own keyless
YouTube search without either. Answers are saved for a day (each API search costs 100 of a key's 10,000 daily units). Kids
profiles don't see the row. OK plays the clip in the YouTube player.
**Sports, 4.83.** ⭐ **My teams** (Sports top bar, Home's Followed Sport Teams, Settings › Sports › Manage favorite teams)
is one logo grid per league with each team's colour; picks drive the Sports, Home and alerts. **✨ Storylines**: AI groups
today's games into shelves ("Upset Watch", "Prime-Time Rivalries") from ESPN's list only, so it never invents a score or a
time (saved 6 hours). **Live stats** in a live MLB or NHL game's sheet come from the leagues' free services (count, runners,
pitcher vs batter, line score; shots, power play, clock, goals). **📝 Catch me up on this game** writes three bullets from
ESPN's plays (hidden with scores hidden). Highlights search the YouTube Data API for medium-length "full game highlights".
The assistant answers "What close games are on right now?" and "When do the Dodgers play next?" without AI.
**Event & PPV channels.** Channels in a category named for events or PPV get a guide even when ESPN doesn't have the event:
stream tags ("1080p", "60FPS", "4K", "Home feed") are stripped and shown as tags, placeholders ("No Event Scheduled") are
hidden, league names in the channel ("NBA 02") narrow the match, and short team codes only count as capital whole words. For
boxing, wrestling, MMA and motorsport, AI reads the names once an hour and estimates the window (marked as estimated). WWE,
AEW, NXT, UFC, PFL and boxing get 4-hour blocks and art from TheSportsDB (event poster, fanart) then TMDB (backdrop, poster,
synopsis). Sports shows **Live Events & PPV** and **Combat Sports & Wrestling** rows. A built-in TheSportsDB key can come
from the Actions secret `THESPORTSDB_API_KEY` (v2 has no free key).
**5.72.** A new TV guide for TVs: the channel you're watching keeps playing in the corner (same connection), the selected programme's artwork and details beside it, three hours of programmes below with what's on now in blue and a line at the current time, channel numbers, and more channels per screen. Hold OK (or press ≡) for options: watch from the start, record, remind me, favorite, jump to now, categories. Remotes with coloured buttons: red = now, yellow = categories, green = options, blue = favorite. ⏪ ⏩ move two hours, Channel +/- a page. OK on something that isn't on yet offers a reminder or a recording, and recordings set ahead of time can be cancelled there. The phone guide gets the colours, the time line, channel numbers and the date.

**5.71.** Women's college basketball is no longer called overtime from the 3rd quarter on (they play four quarters, not two halves). On phones, game alerts say "Tap" instead of "Press OK", have a ✕ to close them and are no longer see-through. Posters in the AI rows show one score ("★ 7.4 · RT 91%") that ✓ and TOP 10 don't cover.

**5.70.** Phone pages tidied up: the buttons under the big picture stay on one line, the "NEW EPISODE" label is readable, "Ask for something" lines up with the other rows, and the big picture uses a poster without the title on it when there is one, so the title isn't shown twice.

**5.69.** Pause and rewind live TV: press pause and carry on from the same spot, or go back with ⏪ on the remote or the "⏪ 30 s" button (up to 30 minutes, less when the device is short on space; Settings → Player Behavior). "● Go live" jumps back to what's on now. It uses the channel's one connection, so it doesn't count as a second device with your provider. Recordings no longer end when the connection drops: they connect again and carry on, work on HLS channels too, continue after Android closed the app, and tell you when something is missing. There's a Record button in the full-screen controls on TV.

**5.68.** Easier to read: on a TV, Home's artwork fades to near-black behind the posters, and title logos that are mostly black are drawn in white (Home, Movies and TV Shows).

**5.67.** Movies and TV Shows on a TV: the row above the one you're on fades out instead of leaving a cut-off strip of posters under the Play button.

**5.66.** Trailers: when a trailer is blocked, removed, age-restricted or just never starts, the app now tries the next way by itself (YouTube's own player, then the title's other official trailers, then a YouTube search) instead of giving up on the first one. 🎞 Trailer opens full screen with sound, says it's loading, and says so if none will play. Scrolling quickly no longer makes the title you stop on wait for the trailers of the ones you passed.

**5.65.** Live TV with a remote: picking Live TV from the menu always opens the channel list, with the remote on the channel that's playing (before, coming from another section went straight back to the old stream). The remote's play/pause key also works while the controls or the channel list are open, the Pause/Play button always shows the right one, and the row of controls scrolls instead of squeezing its last buttons. A channel that's down now says why on the TV's full-screen picture (it was just black) and OK tries again; "Connecting…", translated captions, voice dubbing and corner windows show there too. Search Live TV works with a remote, from Sports, Home and the controls. Slow boxes get more time to put the remote on the list, the controls and the menu. Every build now drives Live TV with a simulated remote and checks where each press lands.

**5.64.** Live TV on a TV: OK now opens player controls on the picture (play/pause, channel list, guide, favorite, audio track, subtitles, last channel), and the remote's play/pause key works. Back on the picture opens the channel list while the channel keeps playing, so you can pick another stream; Back again opens the side menu, and choosing Live TV returns to the list instead of the same stream. The channel no longer pauses behind the side menu.

**5.63.** Faster and lighter: Home no longer reloads every Trakt and Plex row each time you open it (only after 5 minutes, after watching something, or when you refresh). Score, Music and Sports refresh loops pause while the app is in the background, and the scoreboard checks every 10 minutes when no game is live or about to start. Settings changes no longer re-run the app launcher and TV home rows. The phone player listens for play/pause instead of checking twice a second.

**5.62.** Every list and row in the app now drops repeated items before drawing, so a title, channel, team, app or game that a service lists twice can no longer crash the screen (the cause of the Sports to follow crash). Search keeps two different titles with the same name, a game app with two launcher icons shows once, and the Kids picker can no longer mix up a position with a Plex ID.

**5.61.** Fixes a crash when opening Home › Sports to follow (College Football and College Football FCS were listed under the same name inside the app), and keeps a league's team list from crashing if it lists a team twice.

**5.60.** Last batch of fixes from the full app review. Live TV: moving a channel or renaming, adding or deleting a category applies straight away instead of downloading your whole playlist again, refreshing a group's event names happens in the background, and Live TV no longer keeps its old copy (and every channel) alive after the app restarts its screen. Smaller: the guide no longer opens a file for every programme's artwork, and very large saved answers are no longer written to the on-device cache when they could never be read back.

**5.59.** Third batch of fixes from the full app review. Trakt: changes (watchlist, collection, ratings, history) are sent again after TV Hub renews your sign-in instead of failing, and the watchlist and collection buttons go back if Trakt says no. Movies and TV Shows: the endless rows no longer repeat after you turn Hide watched on or off (an older load kept adding its rows), a rotating pinned row shows as soon as you pin it, and your pinned rows can't load twice over each other. Sports: teams you pick show at once, the Live Events & PPV row and fight cards are built in the background and follow renamed event channels, TheSportsDB lookups it has no answer for are not asked again for 10 minutes (they used up its 90-a-minute limit), and Stremio add-ons that fail to load once are tried again instead of vanishing until a restart. Music: Stop stops a song that is still loading, a radio's extra songs never land in an album you picked meanwhile, and the seek bar seeks once when you let go. Also: the assistant keeps answering after you close it and the remote starts in its panel on a TV, dubbed voices put the volume back where it was, online game rooms are no longer closed by the previous room's late goodbye, casting searches always release the Wi-Fi lock, live subtitle translation reuses one language detector and survives a slow line, voice commands match channels faster, and the "new channels" list no longer keeps every channel that ever existed.

**5.58.** Second batch of fixes from the full app review. Plex: switching to a different Plex server forgets the old server's AI rows, matches and artwork instead of showing them against the new library, and opening one title then quickly another no longer fills the second page with the first one's Trakt status or episodes. Smoother on slow TV boxes: Home's "Your Shows on Live TV" and "Usually Watched Around Now", Live TV search and Home's live search now scan the guide in the background instead of freezing navigation, the Guide's clock ticks once a minute without redrawing the whole grid, the top bar's slide no longer redraws the screen under it on every frame, and a Live TV refresh that finds nothing new changes nothing. Live TV remembers the group you picked by name, so a refreshed channel list never drops you into a different group. Scheduled recordings survive a restart of the device (they used to be forgotten), and one that came due while it was off starts as soon as it is back on. Ring doorbell: a second ring from another camera no longer breaks the video, and leaving the camera with Home gives the sound back and resumes your show. Fixes: recordings starting at the lead time shown in Settings, the reminder state on a title being shared between titles, the Ring doorbell popping up the moment you pair it, settings exports leaving out more private data (accounts, reminders, downloads, crash logs, device IDs), and cloud gaming pages getting camera or microphone access only on Xbox, GeForce NOW and your own TV Hub rooms.

**5.57.** First batch of fixes from a full line-by-line review of the app. Plex: when Plex no longer accepts the saved sign-in (HTTP 401), TV Hub forgets it and shows a new code instead of a dead end; only one sign-in or server connection runs at a time. Smoother on slow TV boxes: options now redraw only the screens that use them, guide and channel rows remember their event-name, sports and Plex checks instead of re-running them on every move, Home no longer redraws itself on every focus move, and the Spanish-first channel sort no longer runs its language check inside the sort. Live TV: holding ▲▼ changes one channel per press instead of starting a new stream 20 times a second, the picture can't hold focus while the channel list is open, and the Guide no longer reports a frozen picture (and switches links) when only the sound plays. Fixes: backups on Android 7, crashes from duplicate rows in Stremio, fight cards and the channel editor, old-Android crashes (game help, game setup, YouTube clips), Fire TV with no web browser, game downloads that end quickly, watch parties ending or crashing on an odd message, Trakt being told an episode was watched when a streaming app closed halfway, Trakt signing you out when several requests renewed at once, a guest's pause in Watch Together, YouTube errors leaving a black screen, a slow movie category replacing the one you picked, Kalshi fetching the same page three times, and the web app's Plex proxy accepting "../" paths.

**5.56.** Smoother Live TV on slow boxes like the Fire TV Stick. The channel list and the guide no longer redraw every row each time one channel's guide arrives (those now come in together every 1.5 seconds), channel numbers are worked out once instead of per row, rows keep the same height when selected, and moving around the guide only redraws the info panel. Opening the channel list keeps trying to put the selection on your channel, so it no longer gets stuck behind the list.

**5.55.** Fixed TV Hub crashing at start on Android 7 devices (Fire TV Stick 2nd gen and similar). The Claude library needs Android 8, so on older devices Claude is turned off and the free AI providers answer instead.

**5.54.** On a TV, opening Live TV no longer starts the last channel by itself: it opens on the channel list with your last channel highlighted, so one OK press resumes it. Back from that list goes to the side menu. Phones still start the last channel. Settings › Live TV › "Start the last channel on a TV" brings the old behavior back.

**5.53.** Live TV on a TV: Back with nothing open no longer closes the whole app; it goes to the side menu while the channel keeps playing (Right brings the picture back full screen). A live stream that keeps replaying the same stretch is caught: when the stream's own clock jumps back twice in 3 minutes (not counting your rewinds), the next link or feed takes over, else it reloads at the live edge; and jumping back to the live edge after falling behind is limited to 3 times in 5 minutes instead of every minute. The Movies studio tiles now include every big studio (Walt Disney Pictures, Paramount, Columbia, Sony Pictures Animation, Lionsgate, Neon, Legendary, New Line, Illumination, Studio Ghibli, Focus Features, Searchlight, MGM, Miramax, Summit, Toho).

**5.52.** Studio and network tiles under the billboard: Movies shows Marvel Studios, A24, Pixar, Warner Bros., Universal, Blumhouse, Lucasfilm, DreamWorks, 20th Century and DC; TV Shows shows HBO, Netflix, Apple TV+, FX, Disney+, Hulu, AMC, Showtime, Paramount+ and Peacock, with their TMDB logos drawn in white. A tile opens that brand's page: a banner from its best-rated title, an "Only on My Plex" switch, and Popular & Trending, Critically Acclaimed, New & Recent Releases and Ready on Your Plex shelves from TMDB (with_companies / with_networks), with MDBList scores and "On Plex" badges. Studio and network rows come from TMDB everywhere (Movies, TV Shows and library pages, matched to the library); original movies come from MDBList's curated Originals lists.

**5.51.** Library pages: "Originals" rows no longer use Trakt. TV shows come from TMDB by their real network (Netflix, HBO, Disney+, Prime Video, Apple TV+, Hulu); movie libraries get Originals rows from MDBList's curated Originals lists (and MDBList fills in for shows without a TMDB key). The season's row and the rotating rows on library pages read from TMDB too.

**5.50.** A clean split of where Movies and TV Shows rows come from. MDBList: Trending (Top Watched of the Week), Top Rated and New to Streaming & Digital, found by name on MDBList. TMDB: the streaming service rows (Netflix, Max, Disney+, Apple TV+, Prime Video, Hulu: movies and shows), In Theaters and Airing Today, Coming Soon to Theaters, the season's and rotating rows, and the fallback for every MDBList row when MDBList is over its limit or down. Trakt: only your own rows (Continue Watching, New Episodes, Watchlist, Collection, CouchMoney, recommendations, saved lists); the generic Trakt trending, popular and most-watched rows are gone. The airing calendar and Coming Up on Your Shows cover the next 14 days and only shows in your Watchlist or Collection, without hidden shows.

**5.49.** AI rows fill up too: the AI is asked for 25-35 titles per row instead of 10-20, and with "Hide watched" on it is only offered unwatched titles that pass the IMDb score gate, so its shelves stay full after filtering. Changing either hide-watched switch makes the AI pick again next time.

**5.48.** TV Home: moving up and down the rows no longer hides the row you are on under the picture at the top. The focused row now stops low enough that its title is always readable, and the fade at the top edge is much thinner.

**5.47.** Rows of your own history ignore "Hide watched": From Your Collection, Your Favorites, You Rated Highly, and pinned Watchlist, Collection and Favorites rows always show everything.

**5.46.** "Hide watched" now refills rows instead of just leaving them short: watched titles are taken out while a row is being built, and the row keeps fetching more (extra TMDB pages, longer Trakt and MDBList pulls) until it is full again. Turning the switch on or off rebuilds Home, Movies, TV Shows and your pinned rows straight away. AI rows follow the switch too.

**5.45.** "Hide watched" on the menus: a switch at the top of Movies and TV Shows (and in Settings) that hides every movie you have seen and every show you have finished, on Plex or Trakt, from all rows on Home, Movies and TV Shows. Continue Watching, New Episodes, Coming Up, the calendar, your history lists and search still show them. Off by default.

**5.44.** "Save as Trakt list" on an AI row no longer makes a second list with the same name when pressed again: the titles go into the list you saved before.

**5.43.** Fixes a crash on Home (and possible ones on Movies and TV Shows) when two of your rows have the same name, for example the same AI row saved as a Trakt list twice.

**5.42.** The first build with TV Hub's own Google sign-in inside: "Sign in to YouTube" shows a code to enter at google.com/device, with no Client ID or secret to paste. Until Google verifies the app, Google shows an "unverified app" screen: tap Advanced, then Go to TV Hub.

**5.41.** YouTube sign-in like other apps: the release build now carries TV Hub's own Google sign-in (from the repository's GOOGLE_CLIENT_ID and GOOGLE_CLIENT_SECRET secrets), so "Sign in to YouTube" just shows a code to enter at google.com/device, with no Client ID or secret to paste.

**5.40.** A much more varied "Select 3 or more you like" grid: titles now come from eight genre groups in turn (action & adventure, comedy, sci-fi & fantasy, crime & thrillers, drama, horror, adult animation, documentaries & true crime), so any 8 posters in a row cover all eight. Only well-known, already released titles; no talk shows, news or reality; at most one title from any franchise (TMDB collections, plus one Marvel, one DC and one Star Wars/Lucasfilm title) and no title twice. A new "🔄 Show different titles" button loads a fresh batch without losing what you've already picked.

**5.39.** Fixes a build error from 5.31 (the "Drop show" menu line) that stopped 5.31–5.38 from being released. This version brings all of them out at once.

**5.38.** No more "Because you picked …" rows: one per pick took a lot of room and repeated the same titles. Your picks still shape everything behind the scenes: they're blended into "Top picks for you" (when CouchMoney isn't connected), they're part of what the ✨ AI rows learn from alongside your Plex and Trakt history, and they're rated 9/10 on Trakt so CouchMoney learns them too.

**5.37.** The TV's top bar slides out of the way on every screen while you're browsing (it used to do this only on Movies and TV Shows), so the screen gets the full height. Press Up from the top of a screen, or Back, to bring it back.

**5.36.** Live TV fixes: a programme from the archive that fails to play now says so, instead of quietly switching to the live channel while still showing it as from the archive; the TV guide grid stops at the edge of the screen instead of going through a whole week of programmes for every row (smoother scrolling); the event-channel name check works out which channels are event channels once per lineup instead of every few minutes; and a background callback no longer holds on to Live TV after it closes.

**5.35.** Player fixes: the player's options no longer lose focus when the controls hide; turning the rotation lock on no longer keeps the next screens locked after you leave the player; "ends at" now allows for playback speed; and the sleep timer label counts down instead of standing still.

**5.34.** AI picks explain themselves: each title in an AI row (and in Ask answers) gets its own one-line reason, shown under the big picture when you rest on it and as "Why it fits you" on its title page. Kids Home gets "❤ Pick favorites" (tap 3 or more of the shows and movies the child is allowed to watch; saved for that child on this device only, never sent to Trakt) and ✨ AI rows made just for that child from their favorites, what they watch on this device and the grown-up's Kid Rules, picked only from titles on Plex that their age rating and the kids' checks allow.

**5.33.** Deeper taste signals for AI picks: shows binged (2+ episodes within a day), movies rewatched, shows tried for 1-2 episodes and never returned to, and which lengths you finish (short episodes, hour-long episodes, films). The AI is asked to find the hooks, tone and pacing your favorites share and name rows after that, and to stay away from what you dropped. Binged shows go into your Trakt Collection and your Watchlist. Kids profiles never send anything to Trakt.

**5.32.** Trakt → AI → MDBList loop. AI picks now also learn what you dislike: titles you rated 1-4 on Trakt and shows you dropped are sent as "avoid titles like these", and those exact titles are never offered. Every ✨ AI row (Home, Movies, TV Shows, and the endless rows) has "Save as Trakt list", which saves it as a private Trakt list; connect that list in MDBList as a source and MDBList keeps it up to date (drops what you've watched, sorts by score).

**5.31.** New Episodes (in Continue Watching & New Episodes, and on the Trakt page) only come from shows on your Trakt Watchlist or in your Trakt Collection, never from shows you only watched once or that came from Plex history, and never from shows hidden on Trakt (from progress or the calendar). Dropping a show (long-press menu, title page, Trakt page) hides it on Trakt from both, and the binge tracker never adds it back. A show you binge (2 episodes in 7 days, or 3 episodes, from Plex only, never Live TV) now goes into your Trakt Collection, where it stays for future seasons (Trakt takes shows off the Watchlist as soon as you watch one). A show you remove yourself is never added again.

**5.30.** Movies and TV Shows follow the personal-first layout: Continue Watching, 3 ✨ AI shelves, CouchMoney Top picks, Because you picked, your own MDBList lists, My List and pinned rows. Public MDBList lists only appear in the endless rows further down, and only well-liked ones (20+ likes, or big lists when MDBList doesn't say). AI shelves beyond the first 3 move into the endless rows, still with the watched filter and the IMDb score gate. Kids profiles learn what each child watches (2+ minutes), kept separately per kid, and put those shows and movies first.

**5.29.** MDBList the right way on Home and Kids. Home only shows your own MDBList lists (with your own MDBList key) and lists you pinned, never random public ones. Kids profiles get family, animation, Disney and Pixar lists from MDBList, cut down to titles on your Plex that the child's age rating and kids' checks allow; a list with fewer than 4 left is skipped. Parents can pin any MDBList list to a child's profile with "🧸 Pin for kids" on the list's page.

**5.28.** Long lists (MDBList, Trakt) now show every title that's on your Plex as playable: titles past the first 200 were marked "not on Plex" even when they were.

**5.27.** More MDBList lists on Movies and TV Shows: instead of the same two "top" lists every day, the app picks from MDBList's top lists plus lists found by your favorite genres and general themes (hidden gems, cult classics, binge shows…), keeps only movie lists on Movies and show lists on TV Shows, and mixes a different set in each day.

**5.26.** The Plex player looks like Plex's own. When the controls appear, a dark bar across the top shows the title (and the season, episode and episode name for TV) on the left, and "Ends at 7:57 PM" on the right. It all hides with the controls. The extra options (speed, sleep timer, subtitles online, lock, picture-in-picture, other player) open from a button in the bottom control bar, next to subtitles and settings, instead of a ⋯ button floating on top of the video.

**5.25.** Continue Watching shows each movie or show once. A title you have in more than one library or on more than one server (4K and HD copies, say), or that Trakt has paused more than once, used to fill the row with the same card; now only the most recent one stays.

**5.24.** Live TV no longer lumps every sports channel into one big group. With Smart categories on, your provider's own sports and event groups (NFL, NBA, NHL, ESPN+, PPV and the rest) stay as they are; only channels in vague groups are sorted into Sports. The Sports shortcut at the top of Live TV keeps channels from the same group together instead of mixing them.

**5.23.** Trailers have a fallback. When YouTube won't hand out a trailer's video file, or the file won't play, the trailer plays in YouTube's own player instead (muted behind the big picture, with sound on title pages). A Plex trailer that won't play is skipped from then on, so the YouTube trailer is used instead of retrying the broken one. Only a real trailer or teaser from Plex is used, not an interview or other extra.

**5.22.** Search on the Movies and TV Shows pages is quicker and steadier. It answers from the copy of your library saved on the device as you type, and only asks the Plex server when that finds little, or when you press the keyboard's Search key (which also finds episodes by name). Results from the server are added after the ones already shown instead of reshuffling them. Searching from Movies shows only movies, and from TV Shows only shows and episodes. There's an ✕ to clear the box.

**5.21.** When Trakt stops accepting the app's saved sign-in (the "Trakt returned HTTP 401" message), TV Hub renews it on its own and loads the page again. If Trakt won't renew it, for example after a sign-in made with an older Trakt app, it says so plainly and asks you to sign in again in Settings › Trakt, instead of staying "Signed in" with every Trakt page empty.

**5.20.** Plex → Trakt history sync sends your whole history. On servers you own it also reads Plex's own play history, so plays of titles you've since deleted, or whose watch mark was reset, reach Trakt too (deleted titles are matched on TMDB by name and year). It sends smaller batches with a longer wait, so a slow Trakt answer no longer stops the whole sync: a part that fails is retried about an hour later. Each episode or movie is sent once, dated the first time you watched it. The result line says how many plays Trakt really added and how many titles it couldn't find. A full sync runs once after you update.

**5.19.** The TV Shows page starts with Continue Watching & New Episodes, like Home: shows with a new episode first (with a NEW EPISODE label), then new episodes of other shows you follow, then this week's ("Airs Tue 9 PM"). The New Episodes row lower down now only has the ones not on your Plex yet. Settings › AI › Where your rows come from lists each source behind the Movies and TV Shows rows (Plex, your picks, Trakt and the Plex history sync, CouchMoney, MDBList, TMDB, AI) with a ✓ when it's working and what to do when it isn't. Includes 5.18 (Live TV categories), whose test run failed to download a test tool.

**5.18.** Live TV categories are your provider's own groups again. AI sorting of groups is gone (the "Sort with AI" button, and the groups it had already sorted go back to how your provider named them), and so are the AI-made and everyday guide categories (Christmas, Halloween, Breaking News, Storm Watch, Top Rated On Now). Only big-event categories remain: 🏅 Olympics, 🏆 World Cup, 🏈 Super Bowl, 🗳 Election Results and 🎬 Awards Night, shown only while 4 or more of your own country's channels are carrying one. The rule-based "Smart categories" switch is still in Settings, off by default.

**5.17.** Trailers fixed. YouTube trailer addresses expire after a few hours, but the app kept the first one it found for the whole session, so previews went blank after a while; a trailer that wouldn't play, or a lookup that failed once (no network, a slow answer), was also remembered as "no trailer" until the app restarted. Found trailers are now kept 4 hours, failed lookups are tried again after 15 minutes, and a trailer that won't play is looked up fresh next time. The big picture on Movies and TV Shows now plays the muted trailer on phones too, not only on TVs.

**5.16.** Movies and TV Shows follow the flow Continue Watching, then AI shelves, then your personal rows (CouchMoney Top picks, Because you picked, MDBList), then My List: the ✨ AI rows moved up to just under Continue Watching and Ask, and My List (your Trakt watchlist) now has a row on both pages. The endless rows at the bottom also skip titles already shown higher up.

**5.15.** The big picture at the top of Movies and TV Shows gets the title logo from TMDB when Fanart.tv has none, shows IMDb, Rotten Tomatoes and Metacritic scores, and has a + My List button (your Trakt watchlist) next to Play and More Info. Rows no longer repeat titles shown above them: your personal, MDBList and AI rows skip anything already in Continue Watching or an earlier row (a row keeps its titles if removing repeats would leave it too short), and titles on your Plex come first in personal and list rows.

**5.14.** Your own MDBList lists (with your key in Settings › Services › MDBList) show on Movies and TV Shows more reliably: up to 10 of your lists instead of 3, dynamic lists that report 0 items are no longer skipped, and a list row needs 3 titles instead of 4 after watched titles are hidden.

**5.13.** AI picks on Movies and TV Shows no longer vanish. Your last picks stay on screen while new ones are made, and stay if making them fails, which used to leave the page with no AI rows and no message. When there are none yet, a line says what's happening or what went wrong, with a Try again button. A row now needs 3 titles instead of 4 after watched and low-scored titles are taken out, so rows split between Movies and TV Shows aren't dropped as often.

**5.12.** Player fixes. Leaving TV Hub (Home button, another app, screen off) now pauses the video and carries on when you come back, instead of playing on unseen; music, casting and picture-in-picture keep going. Sport Mix resumes the Live TV channel when you close it. Corner windows, My Channels and web/add-on videos now use the app's own connection settings (DNS and user agent) like the other players. Trailers behind the artwork no longer stop for good after a screen change.

**5.11.** Event pictures and descriptions come from TMDB first (cleaner posters, widescreen backdrops, better-written descriptions), with TheSportsDB filling only what TMDB doesn't have; TheSportsDB still decides which event a channel is showing and when. For weekly shows such as WWE Raw, SmackDown, NXT and AEW Dynamite, the guide shows tonight's episode from TMDB when it's listed: its title, description and still, refreshed each day.

**5.10.** Guide info for events nobody lists. When an event channel can't be matched to ESPN or TheSportsDB, the AI now also writes a short guide description of what the event is (the league or promotion, the kind of event, who's in it when the name says so), never results or predictions. Recognized events that aren't fights or wrestling now get pictures too (TheSportsDB's event art, then TMDB), and a TMDB result is only used when its name shares a real word with the event, so an unrelated film never becomes an event's picture.

**5.09.** Event and PPV channels are recognized much more reliably. Channels ESPN doesn't cover (UFC, boxing, WWE/AEW, racing) are first matched against TheSportsDB's schedule for yesterday, today and tomorrow, with no AI: two real words in common ("UFC" and "312", or both fighters) and a start time that fits. The rest go to AI with today's real events from ESPN and TheSportsDB as a numbered list, so it picks the actual event and its real start time instead of guessing from the name; it only reads the name itself when nothing on the schedule fits, and never invents fighters or teams. Event channels are looked up right away, 40 at a time back to back, instead of 40 an hour. A lookup that fails (no network, a limit, a garbled answer) is tried again after 10 minutes instead of being given up on until the app restarts. An AI-read time with no date that's already long past ("1:00" late at night) now means tonight, not this morning.

**5.08.** Sports review. Finding the channels that show a game is much lighter: your lineup is indexed once (by network name, by affiliate prefix, and its event channels) instead of being scanned several times for every game, and each event channel's game match is remembered until today's scores refresh, instead of being worked out again for every game on every screen. The automatic game switching and the pre-game feed check do this matching in the background instead of on the main thread every 45 seconds. Searching the guide for a game no longer makes a lowercase copy of every programme title. Feed labels (4K, FHD, 60 FPS, Home/Away, Español, Backup) are worked out once per channel name, and other sports name patterns are built once.

**5.07.** Home, Movies and TV Shows review. Saving your Plex library copy is quicker: a pattern used for every title's search name was being rebuilt for each of thousands of titles. Search, matching guide shows to your Plex, and finding titles on your server or TMDB reuse their patterns too. IMDb and Rotten Tomatoes scores for AI rows are fetched six at a time instead of one by one, so those rows fill in sooner, and the score filter reads its setting once per row instead of once per poster.

**5.06.** Live TV review. Loading a big playlist and guide is lighter: the playlist is read as it downloads instead of as one huge block of text, guide programmes for channels you don't have are skipped before their times and text are read, guide times are read without the slow date parser, and channel-name and sports-league patterns are built once instead of thousands of times. Channel names that contain a comma keep their full name. Reconnecting a channel that won't play now waits longer each time (1, 2, 4… up to 30 seconds) and stops after six tries with a message, instead of retrying every second forever. Working out new channels runs in the background. The "Trying backup link" and "Playing a free backup" messages are now translated.

**5.05.** Fixes. The endless Movies and TV Shows rows keep their own rows for each section: before, switching between them could show the other section's rows, or stop loading more on the second one. A title can no longer appear twice in those rows (on your Plex in one, not on Plex in another), and two rows with the same name can't crash the page. Hidden titles stay hidden from the first frame. The title menu on an episode now acts on its show (My List, playlists, more like this, your picks), finding the show's numbers on your Plex or TMDB; watched and rating on an episode stay on Plex. "Your Shows on Live TV" is worked out in the background instead of on the main thread, which could stutter Home on big playlists.

**5.04.** A menu on every poster: long press on a phone, or hold OK (or press ☰ Menu) on a remote. Play or resume, details, watch party, download, add to or remove from My List (Trakt watchlist), add to a playlist or make a new one (with AI), Plex Watchlist, pin to Home, make a smart playlist like it, make a TV channel or a smart TV channel (this title plus more of its genre), more like this, add to your picks, mark watched or unwatched (Plex and Trakt), rate 1-10 (Plex and Trakt), and hide. Live show cards get their own menu: watch, record until it ends, watch party, catch-up or a reminder. Pinned titles get a 📌 Pinned row on Home, Movies and TV Shows. "Pick 3" is now "3 or more". Settings › AI › Show hidden titles again brings hidden ones back.

**5.03.** Movies and TV Shows scroll on and on: when you reach the bottom, more rows load, four at a time. Because you watched (TMDB recommendations for what you're watching and saved), Recommended for you (Trakt), Popular right now, Top rated, In theaters / Coming soon or On the air / Airing today, Trakt's charts (most watched, played, collected, favorited, anticipated, box office), Popular on Netflix, Prime Video, Disney+, Max, Hulu, Apple TV+, Paramount+ and Peacock, popular and acclaimed rows for every genre, the best of each decade, and MDBList's top lists. Titles on your Plex come first in each row, a title appears only once, and the order after your personal rows changes every day.

**5.02.** IMDb · RT score badges on AI pick posters sit in the top corner, so they no longer cover the rating strip many Plex posters have along the bottom. An AI row that is mostly the same titles as "Trending online now" is dropped instead of showing the same shows twice.

**5.01.** Streaming Apps (Netflix, Hulu, Prime Video…) and the New & Popular on each service rows are now also on the Movies and TV Shows pages (they stay on Home too); each page shows only its own kind of title. Titles on your Plex still play here; others open in that service's app.

**5.00.** Plex → Trakt history sync now sends everything you've watched. It was asking Plex only for titles watched more than once, so anything watched a single time was skipped. Trakt's write limit is respected (waits and retries instead of stopping half way), the full sync runs again once after updating, and the result says how many watched items Trakt can't match because Plex has no IMDb/TMDB number for them.

**4.99.** Your shows on Live TV get artwork: "On Live TV Tonight" and "Your Shows on Live TV" cards show the show's picture (from the guide, TMDB or Fanart.tv) with the channel's logo, or its name when it has no logo, a LIVE tag and a progress bar. Channels without a logo show what's on now instead of plain text. On phones, the Live TV list now starts with those two rows plus Last Watched and Top 10 Watched Channels, and the TV Shows page has the two show rows. Row notes like "from Trakt" stay on one line beside the title instead of a tall column of letters that left a big gap between rows.

**4.98.** Sports: picking a sport (American Football, say) no longer shows the Live Events & PPV and Combat rows; those stay in All sports (combat also under Fighting). Event cards show a clean title ("SORO V LIDDARD" instead of "11:15AM SORO V LIDDARD (DEC 12)") and events from past days are hidden. Times like 11:15AM no longer split a name, dates like "DEC 12" are read, and "Red Bull Rampage" or a comedy special with "Figuring" in its name is no longer counted as combat sports. The Sports title no longer gets squeezed by the buttons beside it.

**4.97.** When you're signed in to Trakt, Continue Watching comes from Trakt only (your Plex history is synced to it); Plex's On Deck is used without Trakt or when Trakt has nothing. Movies and TV Shows no longer have a Recently Added row (it took space and repeated other rows); new titles still carry a "Recently Added" or "New Season" label.

**4.96.** More posters from TMDB: lists that come from Plex without TMDB/IMDb numbers (Home, Recently Added, Continue Watching) take them from the library copy, and episode cards use their show's TMDB poster.

**4.95.** Posters and big backgrounds for movies and shows come from TMDB's fast image network (Fanart.tv still first for backgrounds and logos); the Plex server's picture is only the fallback. Pictures load up to 16 at a time per server (it was 5). A Fanart.tv key can be built in with the Actions secret `FANART_API_KEY`. "Trending online now" can fill up to 40 titles: it uses TMDB's day and week charts for movies and TV (up to 200 titles) and matches them to your Plex by TMDB number. AI cards no longer add a second score badge over the ratings bar. A title's page plays its trailer, with sound, in the big artwork at the top (your server's trailer, else TMDB's official one, else YouTube). The 🎞 button replays it. It stops when you start playing or leave the app.

**4.94.** Trending Movies and Trending TV Shows come from TMDB's trending-today chart (Trakt only without a TMDB key).

**4.93.** Fixes a crash on Sports when AI couldn't identify an event channel, and the same crash when TheSportsDB had no match for a team.

**4.92.** Trakt sign-in uses TV Hub's Production Trakt app, so anyone with a Trakt account can sign in with a code at trakt.tv/activate.

**4.90.** Trakt sign-in uses the new TV Hub Trakt app (its Client ID can come from a `TRAKT_CLIENT_ID` repository secret). New Trakt apps have no Client Secret; sign-in with a code works with the Client ID alone.

**4.89.** Built-in keys: TMDB, MDBList, the Trakt Client Secret, Gemini, Groq, OpenRouter, YouTube and TheSportsDB are now built into the app, so posters, ratings, Trakt sign-in, free AI, the reviews row and live sports data work without typing keys. A key typed in Settings still wins.

**4.88.** Smart channels (Settings › Live TV, on by default, with "Regenerate Smart Channels"): ✨ For You TV (your next
episodes plus good unwatched AI picks, IMDb 6.5+), 📺 Binge Catch-Up (next episodes in order), 🎭 Comfort Rewatch (shows
you finished or rated 8+ on Trakt) and a channel from your top AI row. Kids get "✨ <Name>'s TV": their approved shows and
YouTube channels non-stop, repeats welcome, weighted to what they watch most, skipping shows they turned off twice; it's
first in Cartoons On Now and the kids TV guide. With time-of-day block scheduling (on by default) the schedule is one day
from midnight: light shows mornings, sitcoms afternoons, dramas and next episodes at night (good movies Fri–Sun), calm
short shows in a kid's last 45 minutes before bedtime. Binged shows (2 episodes in 7 days, or 3 episodes, watched on Plex,
never Live TV) are added to your Trakt watchlist once; remove one and it stays removed. With an MDBList key, AI rows and
Ask drop titles under your chosen IMDb score (6.0 default) unless you ask for guilty pleasures, and AI cards show IMDb and
Rotten Tomatoes scores (kept 7 days).

**4.87.** Championship cards count down to kickoff (days, hours, minutes, seconds). Kids Mode: "📺 Cartoons On Now"
starts with the kid's own channel; a picture-first "What's on TV" guide (big channel logo, the show's picture and
title logo, a progress bar, Up Next picture; pills for All, Favorites, Cartoons, Animals & Learning, Spanish; channels
showing something above the kid's age are hidden until a kid-rated show starts); a kids channel that switches to a
grown-up block pauses with "This channel is taking a break — pick another cartoon!" and safe channels to pick (checked
every 15 s). YouTube Kids hub: approved channels grouped by topic (Songs & Rhymes, Science & Animals, Stories,
Cartoons) and by channel, a starter set (PBS KIDS, Sesame Street, Super Simple Songs, National Geographic Kids, SciShow
Kids, Cosmic Kids Yoga, Disney Junior, Nick Jr.) added once, Shorts never shown. Settings › Kid Mode: daily screen time
(30 min to 4 h, counted per kids profile while anything plays; a "That's all the TV for today" screen, PIN for 30 more
minutes) and "Allow kid-safe YouTube search" (off by default; on adds strictly filtered results, no Shorts or live).

**4.86.** Fight nights: a provider's separate channels for one UFC, boxing, WWE, AEW or PFL card (early prelims, prelims,
main card, Español, 4K, backup) are one card with a pill per feed; headliners (Fury, Canelo, Usyk, Paul…) count next to
"vs" or fight words. A live fight night (or one starting within 3 hours) takes the top of Sports when none of your teams
is playing, with the card's start, an estimated main-event time and 🔔 Alert before main event. Results (KO, TKO,
submission, decision) are hidden when scores are; once over, 🎬 Watch highlights (TheSportsDB's clip, then YouTube).
Championships (Super Bowl, NBA/WNBA Finals, World Series, Stanley Cup Final, Champions League and World Cup finals, MLS
Cup, CFP title game) live or later today take the top of Sports and Home: stadium photo with the slow zoom, ▶ Watch live,
👥 Watch party, a pill per matched broadcast (✓ checked feeds first; they're checked before kickoff first), and game
switching never leaves one at halftime (🎤 Halftime Show).

**4.85.** Game switching has three modes (Off, Ask before switching — the default, Auto-switch) in Settings › Sports,
a game's page and the player's options. While a channel plays: a 10-second banner when one of your teams' games kicks
off; halftime or blowout handoff to a game that's heating up; and at the final whistle, the best live game with your
channels, else highlights, else Sports. Game cards with a stadium photo slowly zoom and pan while selected (GPU-only);
Settings › Playback › Background motion turns it off.

**4.84.** Continue Watching & New Episodes on Home uses 16:9 cards with each episode's still (from Plex; TMDB backdrop
for titles not on your Plex). Big game cards show the home team's stadium or arena photo (TheSportsDB stadium picture or
team fanart, else ESPN's venue photo; saved per team) under a 42% tint in both team colours and a dark scrim, falling back
to the team-colour gradient. A game's "Your channels showing it" puts channels from TheSportsDB's official TV listing for
that event (`lookup/event_tv`) first.
**✨ New list with AI** (Movies / TV Shows, and the Add to list dialog) turns "90s nostalgic action movies" into a new Trakt
list. **Hide watched in AI rows** (on by default; Movies / TV Shows and Settings › AI) leaves out what you've seen on Plex or
Trakt; off, those cards say ✓ Watched. Hold OK on an episode in Continue Watching for **Catch me up (no spoilers)**.

**Built-in keys.** The release build can carry app-wide TMDB and MDBList keys and the Trakt Client Secret, written at build
time from the repository's Actions secrets `TMDB_API_KEY`, `MDBLIST_API_KEY` and `TRAKT_CLIENT_SECRET` (never committed).
A key typed in Settings always wins. MDBList answers are kept on the device for a day (your own lists for an hour), and your
own MDBList key adds your personal MDBList lists as rows. Each person still signs in to their own Trakt.

**Kids Home** has many more themed shelves from your Plex, in a new order each day: Heroes vs. villains, All the animals,
Prehistoric playground, Aliens, robots & strange worlds, Secrets & mysteries, Turn up the music!, Besties & buddies, Laugh out
loud, Adventure calls!, Fun for the whole family, Animation, plus **20 minutes or less**, **Movie night: 90 minutes or less**,
**Your Top 10** (what they watch most) and, in season, **Christmas fun**. Episode rows play the exact episode: Christmas,
Halloween, snow days, summer, birthdays, pranks and pets (only shows the kid is allowed). New titles say "Recently added".

**Who's watching?** shows a full-screen picture behind the profiles: your team's next game (TheSportsDB), a new episode of
a show you follow, or something new on your Plex (never adults-only art, since kids pick here too).

**Card labels:** posters say **Recently Added**, **New Episodes** or **New Season**, and today's top 10 on your server get a
red TOP 10 tag.

**Sports.** An **All sports** pill lists every sport's games for the day in one list. More leagues: Conference League,
Championship, Carabao Cup, Eredivisie, Primeira Liga, Scottish Premiership, Saudi Pro League, Brasileirão, Argentina,
Libertadores, Club World Cup, World Cup qualifying, friendlies, FCS college football, G League, college hockey, rugby
and college volleyball. With a TheSportsDB key, the Sports page shows a green "TheSportsDB ✓" line with what it found
(or the problem in red), its rows say "from TheSportsDB", and Settings › Sports has **Test TheSportsDB key**.
A game's feed that freezes (the picture stops even if the sound goes on) switches to the game's next feed within about
10 seconds; a game with one feed also gets the other copies of the same channel as backups.

With a TheSportsDB key (Settings › Sports), the channels that TV listings say carry a game come first in its
Where to watch, and Settings shows how many games the key found. Plex libraries named for sports (UFC, WWE, NFL,
Racing...) show under "Sports on your Plex" in Sports instead of in Movies and TV Shows.

### Event channels and sport mixes

Event channel names refresh about 3 minutes after a game ends, and dates in names are read, so last week's
event isn't shown as on now. Event channels get a real guide from their names (start time, the matched game, logos, score), an Event info card with
Kalshi odds and live updates ("Round 5: Tyson knocks out Paul"), and Sports' Where to watch includes them. Sport
mixes (NFL Mix, Soccer Mix...) play up to 4 games at once: pick a frame for its sound or swap its game.

## The AI assistant

**Ask** (side menu, or ✨ on phones) is Claude with tools for the whole app. It can:

- find and play things ("put on the Lakers game", "play the next episode of Severance");
- answer questions about what's on screen (who's that actor, what did I miss, what's this song);
- fix problems: run playback diagnostics, change buffer/decoder/DNS settings, restart the player;
- change any setting by name, build a channel, start a watch party, invite a friend, open an app;
- help in games: send a picture of the game and ask "where do I go now?", or ask about controllers, cores and graphics.

Use your own Anthropic key, or pair with **TV Hub for Windows** and every TV uses the PC's key (no key on the TVs).

---

### A Home that kids love

Kids get their own Home: a hello for the time of day, giant wiggly buttons, their own favorites channel, cartoons on
now with what's next, and shelves made from your Plex shows (Superheroes, Animal friends, Things that go, Princesses &
magic, Learn & explore). Even the TV side menu turns rainbow.

### Safer live TV, bedtime and grown-up rules

- **Live channels by age:** IPTV lists carry no ratings, so with the AI key Claude sorts the playlist's channels by the
  youngest age each suits, once per channel name. It finds kids channels the name rules miss and keeps grown-up
  look-alikes out.
- **What's on now:** a kids channel disappears while it shows something grown-up (Adult Swim at night, a late movie
  rated above the kids' age) and comes back when it ends. If kids are watching when it starts, it pauses.
- **Bedtime** (Settings › Kid Mode): 30 minutes before, no next episode starts by itself ("That's the last one for
  tonight") and calm shows come first. At bedtime everything pauses and a goodnight screen stays until wake-up time;
  the Kid Mode PIN gives 30 more minutes.
- **Rules for Claude:** "No loud, hyper shows", "More science and nature". Claude follows them when it checks shows,
  movies and channels: it hides what they rule out and puts what they ask for first. Rules never unlock anything the
  age level hides.
- **Favourite characters:** the shows a kid watches most become big round buttons. Each opens the show, every movie
  with that character, and any channel showing them right now.

### Story Time and Ask me anything (for kids)

Kids ask for a story about anything ("a dinosaur who loves pancakes") and get an illustrated picture book, written and
drawn by Claude, read aloud, where they choose what happens next. "Ask me anything" answers their questions in a few
kid-safe sentences, out loud; they can ask by voice.

## Games

- **Your RomM library** on built-in emulators (NES through GameCube/Wii, PlayStation, PSP, Dreamcast, Saturn, DS,
  arcade), BIOS from RomM, **save sync** with RomM before and after playing, achievements, collections, random pick.
- **Graphics that fit the device**: power tiers, FSR-style upscaling, CRT/LCD filters.
- **Any controller**: Xbox, PlayStation, Switch Pro, Shield, 8BitDo, with remapping; touch controls on phones.
- **Native ports** (Games > Native ports): classics rebuilt from decompilations and recompilations so they run as
  real Android apps with widescreen, high frame rates and mods, sorted by Nintendo 64, Sega, PC classics, and
  Strategy & sim: Super Mario 64 Co-op Deluxe, Ship of Harkinian (Ocarina of Time), 2 Ship 2 Harkinian (Majora's
  Mask), Starship (Star Fox 64), Goemon 64, Perfect Dark, Sonic 1 & 2 / CD / Mania, DevilutionX (Diablo), Xash3D
  (Half-Life), OpenLara (Tomb Raider), VCMI (Heroes III), fheroes2, Augustus (Caesar III), OpenRCT2. Pick a game:
  **Install app** fetches the newest APK from the project's GitHub releases, **Get my game from RomM** downloads your
  own ROM or data files, and each game lists optional mods and texture packs (co-op ones marked 👥).
- **Android games and apps** on the device appear in Games automatically.
- **PC games (Steam)**: launch them on your PC from the TV and stream them with Moonlight.

### Share play: game sharing with nothing to install

Like a console's game share: in any game press the menu, **📲 Share this game**, and TV Hub makes a private link
with a **QR code**, a **text message** button and a share button for WhatsApp, Discord, Messenger and the rest.
Whoever opens it plays **in their web browser** (phone, tablet, laptop, even a smart TV's browser): no app, no
account, no ROM. They see your game live, with sound if you turn it on, and play with on-screen buttons, a keyboard
or their own Bluetooth controller. Split screen gives each player their own part of the picture, and anyone past the
free controller slots watches (up to 8 people). **📲 Share TV Hub** (side menu, Games or Apps) shares *everything*
inside TV Hub: the Games hub, Live TV, Plex, YouTube, music. Guests use it like a remote from their browser (arrows,
OK, Back, play/pause), pick a game together, and become players 2, 3 and 4 the moment it starts, all on the same
link. Anything outside TV Hub (an Android game, a native port) can be shared to watch.

### Playing with friends, made as easy as we could

1. **Open a room.** Any game you start can be opened as an online room in TV Hub's lobby, with an optional password.
2. **Friends see it.** Your friends list shows "playing *game*" with a **Join** button. Anyone else finds it in
   *Online games*.
3. **Join from anything.** A friend on a TV, phone or plain web browser joins with one tap or a link. For emulated
   games they **don't need the ROM**: they get the picture from you and their buttons come back to your game (split
   screen supported).
4. **Native ports with real netcode** (Super Mario 64 Co-op Deluxe for up to 16, DevilutionX, Xash3D, VCMI, OpenRCT2)
   open a room in the same lobby; joining hands you the address to type in the game (the right one for the same
   Wi-Fi, a Tailscale VPN, or the internet).
5. **Invite with whatever you use**: WhatsApp, Telegram, Discord, Messenger, Signal, SMS, a QR code. The link opens
   TV Hub (or downloads it) and drops them into your room.
6. **People you meet become friends** in one tap: hosts and players from online rooms can be added right there.
7. **Share your RomM**: one button makes a sign-up link for a friend.
8. **Minecraft Bedrock** server included in the server bundle, added to Minecraft's server list in one tap.

### Second screen

For DS games a phone or tablet becomes the bottom screen, styled like the console, with touch: the TV shows the top
screen. Every guest can touch the picture on their phone like a Wii U GamePad, and "Auto" split finds a split-screen
game's dividing line so each player sees their own part.


## Ring doorbell

Someone at the door? Every TV and phone with TV Hub pauses what's playing, even Netflix or Spotify, and shows the
Ring camera live on top. Your PC does the same. Close it and everything picks up where it was. Sign in to Ring once
in TV Hub for Windows.

## Watch party

Start a party (side menu on TV, 👥 on phones), invite up to two people, and TV Hub keeps **play, pause and position
in sync** while everyone plays from their own source (shared Plex, their own channel list, YouTube or a link). Chat
and reactions float over the video. Friends see your party and can join it from their list.

## Friends

One friends list across TVs, phones, the Windows app and the web, kept by the lobby server. Add people by **friend
code**, **QR code**, an **invite link** sent through any messenger, **TV Hubs on the same Wi-Fi**, or **players you met
in online games**. Friends see what you're watching, playing or partying in, with a Join button, and you can invite
them to a party or a game with a pop-up on their screen. (TV Hub can't read contacts from other apps: "add from
social apps" means sending your link through them.)

---

## TV Hub for Windows

A full TV Hub on the PC, and a **hub for every TV in the house**:

- **AI for every TV**: Claude, translation and dubbing run on the PC with the PC's keys; ElevenLabs voices.
- **Steam support**, like the Xbox app: your library (installed and owned), downloads with progress, the store
  (featured, specials, search), friends and what they're playing, and a controller-friendly **Big Picture**-style
  view. From a TV, Games > PC games starts a Steam game on the PC and opens Moonlight to stream it.
- **Media server helpers**: installs and connects Plex, Sonarr, Radarr, Prowlarr, NZBGet, Jellyseerr, RomM and Apollo
  (Moonlight streaming with a virtual display).
- **Emulator cores for the house**: serves every libretro core to all TVs (and RetroArch) on your network, including
  your own custom builds.
- **Shared folders**, **daily encrypted backups** of every TV's settings, and **settings/menus edited from the PC**.
- **VPN**: installs Tailscale, ZeroTier, WireGuard and others, for playing with friends and reaching home from outside.
- **Video upscaling** on the PC (FSR 1, RTX Video Super Resolution, AMD upscaling, Real-ESRGAN, RIFE).
- **Runs as a Windows service**: the hub starts with the PC before anyone signs in and restarts itself.

## TV Hub Discover (its own app)

A separate small app for Android TV, Fire TV and phones: **tvhub-discover.apk**
(`https://github.com/daveftw84/TVHUB/releases/latest/download/tvhub-discover.apk`). Sign in to Plex with a code at
plex.tv/link, pick the server to check (yours or one shared with you), paste a free TMDB key once, and browse trending
and top rated movies and shows, overall and per streaming service. Every title is marked **On Plex · Spanish**,
**On Plex · no Spanish** or **Not on Plex**; filter to what's missing, open what you have in Plex, or copy your request
bot's command (editable, e.g. `/movie category:Spanish name:tmdb:155`) and open its Discord channel. The same page is
the 🔥 Discover tab of the web app below. Everything (keys, links, the Plex sign-in) stays on that device.

## The web app (TV Hub for your Wi-Fi)

Turn on the web app on the PC, or on any Android TV/phone (Settings > Network > Web app), and **anyone on your Wi-Fi
can watch in a browser** at `http://<device>/app` (a QR code is shown):

- **No installs, no accounts for guests**: it uses the host's Plex, live TV and requests. Great for visitors,
  laptops, iPads, game consoles' browsers and smart TVs that can't run Android apps.
- **Your passwords stay home**: the Plex token never leaves the host; streams pass through it. An optional PIN
  keeps it to your household.
- **Live TV in any browser**, with channels re-packaged so browsers can play them.
- **🔥 Discover**: trending and top rated movies and shows, overall and on Netflix, Disney+, Max, Prime Video, Hulu,
  Apple TV+, Peacock, Paramount+ and Crunchyroll (TMDB, your country), each marked **On Plex · Spanish**, **On Plex ·
  no Spanish** or **Not on Plex** (the audio language is your choice). Filter to what's missing, open what you have,
  request through the PC's Radarr/Sonarr, or copy your request bot's command (e.g. `/movie category:Spanish
  name:tmdb:155`, editable) and open its channel. A TV host uses its own TMDB key; otherwise paste one in Discover ›
  Settings (kept in that browser).
- The **server bundle** also has a web version for outside your home, where each viewer signs in with their own Plex.

## Binge like the big streaming apps

- **Autoplay next episode** with a 10-second countdown card while the video shrinks into the corner ("Watch credits"
  keeps watching). After 3 episodes in a row or 90 minutes without a button press it asks **"Are you still watching?"**
  instead.
- **What to watch next**: after a movie or a show's last episode, an unwatched title from Plex's related titles
  starts after 15 seconds unless you press Back.
- **Autoplay previews**: rest on a title in the Library home for about a second and its trailer plays (muted) in
  the billboard.
- Each one has a switch in Settings › Player Behavior.

## Messages, calls and voice

- **Private messages** with friends (each profile has its own friends and chats), shown as **chat bubbles** in the
  corner even during a video. Messages wait on the lobby until your friend comes online.
- **Video calls**: Google Meet, Zoom, WhatsApp, Messenger, Teams, Discord, Telegram, Signal and more from Friends, or
  join any call link (FaceTime links open in the browser). TVs need a USB webcam.
- **Your phone's notifications on the TV**: pick apps (WhatsApp, Messages, calls…) on the phone; the TV shows who
  it's from (and the text, if you allow it).
- **"Hey Google" and Alexa**: pause, resume and skip in any TV Hub video; "Hey Google, play ESPN on TV Hub" where the
  Assistant passes requests to apps.
- **Picture-in-picture for every video**, including web and add-on videos.
- **Stream finder** in the web browser: it spots the video a page plays and offers Play full screen and Save.

## Stream failover, 4K and pop-ups

- **Your language by default**: audio and subtitles follow the language your TV or phone is set to (Settings ›
  Playback › Device language); pick another language or the file's own default there.
- **Stats for nerds** (Settings › Player Behavior): resolution, frame rate, codecs, HDR, bitrate, network speed, buffer
  and dropped frames over the video.
- A live stream that falls behind the provider's live edge snaps back to live quietly instead of erroring.
- **🎲 Surprise me** on Home: a well-rated movie or show from your Plex you haven't watched.

- **Auto-tune playback** (on by default): the first run on a device measures your internet and sets the best buffer
  size for that device by itself — no AI key needed. "Re-tune now" and a manual buffer control are in Settings › Media
  Player.
- **Auto failover** (on by default): a live channel that buffers over 7 s or freezes switches to its next link
  (merged duplicates) or reloads; links that failed today are tried last.
- **Down channels hidden** when your own TV Hub server tests your own Xtream Codes / XUI panel: every channel daily
  (10:00 UTC by default, the middle of the night in the Americas), broken ones every 6 hours, never event categories;
  they come back once they work. Missing guide links and categories are filled in.
- **Plex never transcodes**: files play directly, and when a title has several versions the best one this TV can
  show is picked (4K only on 4K screens, Dolby Vision only where supported). Settings › Player Behavior shows what
  the TV supports.
- **Corner pop-ups**: the doorbell camera as a small corner picture (no pause), and score alerts for your teams.
- **Prompt caching** on every Claude request (Android and the PC hub).
- **The right model for each AI feature**: Haiku 5.5 for sorting and translating, Sonnet 5.5 for the assistant and
  anything that searches the web, Opus 5.5 only for the kids safety check; changeable per feature (Settings › App
  Behavior › AI models). Menus come pre-translated (all 3,000+ texts are in Spanish in the app), so they need no AI.
  The PC hub shows the month's AI spending and can stop at a cap.

## Server bundle

`server/docker-compose.yml` runs the online pieces on any Linux box: the game/party/friends **lobby** (8790), the
**web app** (8080), the **Plex catalog** with IDs, audio languages and subtitles, plus the **live channel check** for
your own panel (8792), **Minecraft Bedrock**
(19132/udp) and, optionally, LibreTranslate and the AI dubber. See [server/README.md](server/README.md).

## Apps and launcher

Every installed Android app in one place, with search, favourites, hiding, "this is a game", app info and uninstall.
TV Hub can be the TV's home screen. Fire TV and Google TV don't let another app replace their home screen, so
there TV Hub uses an accessibility shortcut on the Home button (Settings > Launcher > Use TV Hub as the home screen,
then turn on "TV Hub Home button"). Home then lands on TV Hub's Home: your playlist's channels, Continue Watching,
trending rows and an Apps row, all kept up to date. 
**Rows on the TV's own home screen.** Without replacing anything, TV Hub adds its own rows to the Google TV /
Android TV home screen, like Kodi and Plex do: Continue Watching, Live TV (your favourite and recent channels from
your playlist), Trending Movies and Trending TV Shows. A card plays the movie or episode, tunes the channel, or opens
the title's page in TV Hub. Continue Watching also goes to Play Next. The rows refresh whenever TV Hub has new data.
Pick which ones show in the TV's Settings > Customize channels (Home screen channels); turn them all off in
Settings > Launcher. (Google TV's Live tab only takes Google's partners.)

## Updates

TV Hub checks GitHub when it opens, every 6 hours, and when you come back to it after an hour. With **Update
automatically** on (the default) it downloads the new version in the background (resuming if the connection drops)
and checks its SHA-256. Then:

- **Android 12 and newer:** it installs by itself, with no prompt, once TV Hub hasn't been on screen or busy (music,
  downloads, recordings, the VPN, screen sharing) for 5 minutes.
- **Older Android (Fire TV, Shield) or while you're using it:** "TV Hub X is ready" pops up (never over a video), and
  **Update now** opens Android's installer, which asks once.

Settings, sign-ins and downloads are kept. Allow "Install unknown apps" for TV Hub once (Fire TV: Settings > My Fire
TV > Developer options > Install unknown apps). Settings > Updates shows the last check, what's new, where that switch
is on your device, and why an update failed (no internet, not enough space, or a build with a different signing key).

Versions 4.24 to 4.41 downloaded updates but couldn't open Android's installer (a bug). Install 4.42 or newer by hand
once, for example with Downloader and `https://github.com/daveftw84/TVHUB/releases/latest/download/tvhub.apk`. After
that, updates install by themselves. Versions before 4.24 had no updater.

## Setup wizard

After the welcome tips, a **setup wizard** walks through every sign-in, one step each, explaining what it adds and
what you need: **Live TV** (Xtream Codes or M3U, typed on the TV or on your phone via QR), **Plex** (movies and TV
shows, 4-letter code at plex.tv/link), **Trakt**, **RomM** (games), **YouTube**, **Claude AI** (Anthropic API key) and
**Requests & ratings** (Seerr, MDBList, Fanart.tv, TMDB, Twitch). Every step can be skipped.

Leave the wizard with neither Live TV nor Plex added and you land on the **Setup page** (also on each start until one
is added, and from Settings › Accounts › Setup). It lists every account with ✓ Connected or Set up ›, and has two
optional PayPal tip buttons, **Movies** and **TV Shows** (QR codes on a TV). Each tip is tagged with its button's
name in your PayPal activity. Set where donations go in Settings › About › Support TV Hub. Tips unlock nothing; kids'
profiles never see setup.

Sections follow what's set up: no playlist hides Live TV, the Guide and Sports; no Plex hides Library (movies and TV
shows) and Home's movie and show rows. Opening a hidden section takes you to the setup step that adds it.


---

## Privacy and keys

Everything is your own accounts and keys: Plex, Trakt, Anthropic, ElevenLabs, MDBList, Fanart.tv, TMDB, Twitch. Keys
stay on your devices (encrypted on the PC). The lobby server only knows room names, friend codes and presence, and
holds a private message only until your friend's TV Hub is online to receive it.

## Honest limits

- TV Hub provides no content: channels, movies and games come from your own sources.
- Add-on streams play only from direct links (no torrents).
- Native ports are community projects; TV Hub installs them from their GitHub releases and can't promise every one
  has an Android build at every moment (it opens the project page when there isn't). Their mod folders are private to
  each port on modern Android, so mods are downloaded for you to add from the port's own menu.
- Online play for native ports uses the games' own netcode: over the internet the host forwards the game's port, or
  everyone uses a VPN like Tailscale.
- DLSS / FSR 4 don't exist on Android TV hardware; TV Hub uses FSR 1-style upscaling, or streams PC games that use them.

## Building

- Android: `cd tvapp && gradle assembleDebug` (JDK 17). GitHub Actions builds every push to `main` and publishes
  `tvhub.apk`, `version.json`, the Wear and Roku packages and the Windows installer to the
  [latest release](https://github.com/daveftw84/TVHUB/releases/tag/latest).
- Windows: `cd desktop && npm install && npx electron-builder --win nsis`.
- Server: `cd server && docker compose up -d`.
