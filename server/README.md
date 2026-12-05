# TV Hub server

Runs on any Linux server with Docker. By default it's the database feed (the Plex catalog) plus the web app,
game lobbies and Minecraft. The AI work (translation, dubbing, Claude) is done by **TV Hub for Windows** on a PC
(see `desktop/`); to run the old AI containers here instead, start with `docker compose --profile ai up -d`.

| Service | Port | What it does |
|---|---|---|
| `lobby` | 8790 (TCP) | Online game lobbies: anyone with TV Hub (or a browser) sees games being played and joins, with optional room passwords |
| `web` | 8080 (TCP) | TV Hub for the web: Plex in any browser (iPhone, iPad, Mac, PC, Samsung / LG TVs). Each viewer signs in with their own Plex account |
| `translate` | 5000 (TCP) | LibreTranslate: AI subtitle translation for TV Hub on Fire TV and other devices without Google services |
| `dubber` | 8791 (TCP) | AI dubbing: Plex movies and shows spoken in another language as you watch |
| `catalog` | 8792 (TCP) | Your Plex library with IDs and audio languages for every TV Hub, subtitles, and the live channel check for your own Xtream Codes / XUI panel |
| `minecraft` | 19132 (UDP) | Minecraft Bedrock, survival, hard, PvP on (players need their own Minecraft) |

## Start it

```sh
git clone https://github.com/daveftw84/TVHUB && cd TVHUB/server
docker compose up -d
```

Open the ports above in your firewall / router. Then in TV Hub: **Settings > App Behavior > Game server** enter
your server's address (for example `myserver.example.com`). To ship it as the default for everyone, put
the address in `tvapp/app/src/main/assets/game_server.txt` and rebuild.

For HTTPS (recommended on the open internet) put the lobby behind Caddy or nginx and use `https://` in TV Hub.

## TV Hub for the web

Open `http://your-server:8080` (or your HTTPS address) in any browser and sign in with Plex.
On iPhone / iPad: Share > **Add to Home Screen** for an app icon. On Samsung / LG TVs: open the address in the
TV's browser (arrow keys and OK work), or bookmark it. HTTPS is strongly recommended (Apple devices need it to
reach Plex reliably); Caddy does it in one line: `your.domain { reverse_proxy localhost:8080 }`.

## AI dubbing

TV Hub: Settings > Player Behavior > **AI dub (voice) to** Spanish (or English, French, Portuguese, German, Italian).
When you play from Plex, the server takes the soundtrack, writes down what's said (Whisper), translates it
(LibreTranslate) and speaks it with an AI voice (Piper), mixed over the original music and effects. TV Hub
starts the video once about a minute is ready and keeps the voice in sync.

- Speed: on a modern 4–8 core CPU the `base` model keeps ahead of playback. `small` sounds better but needs
  a fast CPU or a GPU. For an NVIDIA GPU, install the NVIDIA container toolkit, then add to the `dubber`
  service: `deploy: { resources: { reservations: { devices: [ { capabilities: [gpu] } ] } } }` and set
  `DEVICE=cuda`, `COMPUTE=float16`, `WHISPER_MODEL=small`.
- It only accepts Plex links carrying the viewer's own Plex token, so Plex still decides who can play what.
- Voices and the speech model download on first use (a few hundred MB, kept in `data/`).

## Catalog (your Plex library for every TV Hub)

The `catalog` service reads your Plex libraries with your own Plex token, adds IMDb, TVDB, TMDB and Trakt IDs,
genres, studio / network and each title's audio languages, and refreshes every 30 minutes. TV Hub apps download
this list instead of each device crawling Plex and saving a copy.

- Set `PLEX_URL` and `PLEX_TOKEN` (the owner's token: plex.tv > open any item > Get Info > View XML, `X-Plex-Token=` in the address).
- Only people whose own Plex account can reach your server get the list (checked with plex.tv, cached for an hour).
  Playing still uses each person's own Plex sign-in, so nobody gets more than their Plex share allows.
- Subtitles: YIFY (movies) and Addic7ed (TV) need no key. Add `OPENSUBTITLES_API_KEY` (and a user / password for
  more downloads a day) and `SUBDL_API_KEY` for those two.
- In TV Hub: Settings > Network > TV Hub server, type this machine's address (e.g. `192.168.1.20:8792` or your domain).
- First run: the list is ready in a minute or two; audio languages and Trakt IDs fill in over the next hour.

## Live channel check (your own Xtream Codes / XUI panel)

The `catalog` service can test every live channel on your panel and tell TV Hub apps which ones to hide until they
work again. Set `XC_URL`, `XC_USER` and `XC_PASS` (a test line that has every bouquet) in `docker-compose.yml`.

- Every channel is tested like a viewer would watch it (one connection at a time unless you raise
  `CHECK_CONNECTIONS`) **every day**, starting at `CHECK_HOUR_UTC` (10:00 UTC, which is 2–3 AM Pacific and 5–6 AM
  Eastern; `CHECK_DAYS` spaces the full tests further apart, up to 30 days). The first test starts a minute after the
  server does. Channels found down are tried again every `RECHECK_HOURS` (6), and come back in the apps as soon as a
  test finds them working.
- A big lineup takes a while with one connection: roughly 1–5 seconds per working channel and about 40 seconds per
  broken one (it's tried twice). `/live/status` shows `fullTestHours`; if a full test takes most of a day, raise
  `CHECK_CONNECTIONS` up to your test line's connection limit.
- Event categories (PPV, UFC, "NFL 04: …" placeholders) are never tested or hidden. Change what counts as an event
  category with `EVENT_WORDS` (a regular expression).
- A failing channel gets a second try before it's called down. If more than half of a full test fails, the panel or
  the test line is the problem (connection limit, expired line): nothing changes and it tries again the next day.
- Channels with no guide id get one from your XMLTV guide (`EPG_URL`, else the panel's `xmltv.php`) when the name
  matches; channels with no category get the category of the same channel elsewhere in your lineup, else your
  existing category for its country and kind ("US| SPORTS"), else the kind.
- TV Hub apps with **Settings > Network > TV Hub server** set to this server read `/live/report` (stream ids only,
  your panel's addresses as hashes) when the playlist loads. If your playlists use other addresses for the panel,
  list them in `PANEL_HOSTS`. Viewers can turn it off: Settings > General > Hide channels that are down.
- See progress at `http://your-server:8792/live/status` (add `?key=ADMIN_KEY` to list the down channels by name).
  Start a test now: `curl -X POST "http://your-server:8792/live/check?key=ADMIN_KEY"` (`&kind=recheck` for only
  the down ones).
- It never looks for replacement streams anywhere else. A hidden channel comes back when its own stream works again,
  and the apps switch to another copy of the same channel in your lineup when one fails (Playlist manager backups).

## Minecraft settings

PvP is on in survival by default. Change world settings in `docker-compose.yml` (environment) or in
`data/minecraft/server.properties`, then `docker compose restart minecraft`. Make yourself an operator:
`docker compose exec minecraft send-command op YourGamertag`.

## Notes

- Rooms live in memory only: they disappear when the host closes the game. Passwords are hashed in memory.
- Friends (codes and lists) are saved in `data/lobby`. A private message is kept there only until the friend's TV Hub
  is online to receive it (200 per person at most), then deleted.
- Game pictures are relayed through the lobby at about 10 frames a second, so it suits turn-based, puzzle,
  party and slower action games best; for fast games, play on the same Wi-Fi (direct, no lag added).
