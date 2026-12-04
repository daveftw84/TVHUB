# TV Hub for Windows

The full TV Hub on your PC, and the hub that serves every TV Hub at home. Download:
https://github.com/daveftw84/TVHUB/releases/latest/download/tvhub-windows-setup.exe

It runs by the clock (tray) and starts with Windows. Allow it through the Windows firewall when asked (private
networks), so TVs can reach it on port 8793.

| On the PC | For your TVs |
|---|---|
| Watch Plex (Netflix style), Live TV from your playlists, PC folders and network shares, Sports, Assistant | Claude with the PC's key (TVs need no key): assistant, sports picks, game help |
| Requests straight to Radarr / Sonarr, download progress | Subtitle and caption translation (Claude or LibreTranslate) |
| Dubbing: ElevenLabs (original voices) or free voices on the PC; dub ahead | AI dubbing as you watch (ElevenLabs or free), pieces kept for rewatching |
| Video: FSR 1 in the player, RTX Video Super Resolution / AMD Video Upscale, AI enhanced copies (Real-ESRGAN upscaling, RIFE frame generation) | PC folders and shares in Files › PC |
| Playlists: import, rename, hide, regroup, reorder | Edited playlists at `http://PC:8793/playlist/<name>.m3u` |
| TVs: pairing, each TV's settings and menus (change them from the PC), copy settings between TVs, backups | Daily encrypted backups to the PC, restore on any TV |
| Servers: install and connect Plex, Sonarr, Radarr, Prowlarr, NZBGet; Jellyseerr and RomM (Docker); Apollo for Moonlight | Catalog (8792) and game lobbies (8790) run inside the app |

Doorbell: sign in to Ring on the Doorbell page. When someone rings, every TV Hub pauses and shows the camera live, and
the PC pops it up on top and pauses whatever is playing (Spotify, browsers, Netflix...) until you close it.

Pair a TV: TV Hub on the TV › Settings › Network › PC hub › Find my PC, then type the code from TVs & backups.

Notes
- DLSS and FSR 4 only exist inside PC games that include them; stream those games to the TV with Apollo + Moonlight.
  For video, RTX Video Super Resolution is NVIDIA's AI upscaler and works in this app's players.
- Real-ESRGAN, RIFE, whisper.cpp and Piper are downloaded the first time they're used (data folder: tray › Data folder).
- Run the hub without a window: `npm run hub` (Node 22).
