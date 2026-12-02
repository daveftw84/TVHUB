# TV Hub server

Runs on any Linux server with Docker. Two things:

| Service | Port | What it does |
|---|---|---|
| `lobby` | 8790 (TCP) | Online game lobbies: anyone with TV Hub (or a browser) sees games being played and joins, with optional room passwords |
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

## Minecraft settings

PvP is on in survival by default. Change world settings in `docker-compose.yml` (environment) or in
`data/minecraft/server.properties`, then `docker compose restart minecraft`. Make yourself an operator:
`docker compose exec minecraft send-command op YourGamertag`.

## Notes

- The lobby keeps nothing on disk: rooms disappear when the host closes the game. Passwords are hashed in memory.
- Game pictures are relayed through the lobby at about 10 frames a second, so it suits turn-based, puzzle,
  party and slower action games best; for fast games, play on the same Wi-Fi (direct, no lag added).
