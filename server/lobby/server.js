// TV Hub online lobbies.
// A TV Hub that's playing a game opens a room here (optionally with a password). Its picture is relayed to
// players, and their buttons are relayed back. Anyone can see the room list and join from TV Hub or any
// browser (the /play page is a controller with the game's picture on top).
//   GET  /rooms            open rooms (no passwords, no addresses)
//   WS   /host?...         a TV Hub hosting: sends JPEG frames (binary) and info, gets players' buttons
//   WS   /join?...         a player: gets frames and their player number, sends buttons
//   GET  /play?room=ID     the browser controller
const http = require("http");
const crypto = require("crypto");
const fs = require("fs");
const { WebSocketServer } = require("ws");

const PORT = Number(process.env.PORT || 8790);
const MAX_ROOMS = Number(process.env.MAX_ROOMS || 200);
const page = fs.readFileSync(__dirname + "/play.html");
const rooms = new Map(); // id -> room

function hash(pw, salt) { return crypto.scryptSync(pw, salt, 32).toString("hex"); }
function newId() { return crypto.randomBytes(4).toString("hex").toUpperCase(); }
function publicRoom(r) {
  return { id: r.id, game: r.game, console: r.console, host: r.host, players: r.players.size, max: r.max,
    locked: !!r.pwHash, split: r.split, since: r.since };
}

const server = http.createServer((req, res) => {
  const url = new URL(req.url, "http://x");
  res.setHeader("Access-Control-Allow-Origin", "*");
  if (url.pathname === "/rooms") {
    res.setHeader("Content-Type", "application/json");
    return res.end(JSON.stringify([...rooms.values()].map(publicRoom)));
  }
  if (url.pathname === "/play") { res.setHeader("Content-Type", "text/html; charset=utf-8"); return res.end(page); }
  if (url.pathname === "/health") return res.end("ok");
  res.statusCode = 404; res.end("Not found");
});

const wss = new WebSocketServer({ noServer: true, maxPayload: 2 * 1024 * 1024 });
server.on("upgrade", (req, socket, head) => {
  const url = new URL(req.url, "http://x");
  if (url.pathname !== "/host" && url.pathname !== "/join") return socket.destroy();
  wss.handleUpgrade(req, socket, head, ws => (url.pathname === "/host" ? onHost : onJoin)(ws, url.searchParams));
});

function onHost(ws, q) {
  if (rooms.size >= MAX_ROOMS) { ws.close(4000, "Too many rooms right now"); return; }
  const salt = crypto.randomBytes(8).toString("hex");
  const pw = q.get("password") || "";
  const r = {
    id: newId(), ws, game: (q.get("game") || "A game").slice(0, 80), console: (q.get("console") || "").slice(0, 40),
    host: (q.get("name") || "TV Hub").slice(0, 40), max: Math.min(Number(q.get("max") || 4), 4),
    reserved: Math.min(Number(q.get("reserved") || 1), 3), split: q.get("split") || "full",
    salt, pwHash: pw ? hash(pw, salt) : null, players: new Map(), since: Date.now(),
  };
  rooms.set(r.id, r);
  ws.send(JSON.stringify({ type: "room", id: r.id }));
  ws.on("message", (data, binary) => {
    if (binary) { for (const p of r.players.values()) if (p.ws.bufferedAmount < 512 * 1024) p.ws.send(data, { binary: true }); return; }
    try {
      const m = JSON.parse(data.toString());
      if (m.type === "split") { r.split = m.split; for (const p of r.players.values()) p.ws.send(JSON.stringify({ type: "split", split: r.split })); }
    } catch (_) {}
  });
  ws.on("close", () => { rooms.delete(r.id); for (const p of r.players.values()) p.ws.close(4001, "The host closed the room"); });
}

function onJoin(ws, q) {
  const r = rooms.get((q.get("room") || "").toUpperCase());
  if (!r) return ws.close(4004, "That room isn't open any more");
  if (r.pwHash && hash(q.get("password") || "", r.salt) !== r.pwHash) return ws.close(4003, "Wrong password");
  const taken = new Set([...r.players.values()].map(p => p.port));
  let port = -1;
  for (let i = r.reserved; i < r.max; i++) if (!taken.has(i)) { port = i; break; }
  if (port < 0) return ws.close(4005, "The game is full");
  const id = crypto.randomBytes(6).toString("hex");
  const name = (q.get("name") || "Player").slice(0, 20);
  r.players.set(id, { ws, port, name });
  ws.send(JSON.stringify({ type: "joined", player: port + 1, game: r.game, host: r.host, split: r.split }));
  r.ws.send(JSON.stringify({ type: "join", id, port, name }));
  ws.on("message", data => {
    try {
      const m = JSON.parse(data.toString());
      if (m.type === "key" && typeof m.key === "string") r.ws.send(JSON.stringify({ type: "key", port, key: m.key.slice(0, 10), down: !!m.down }));
    } catch (_) {}
  });
  ws.on("close", () => { r.players.delete(id); if (r.ws.readyState === 1) r.ws.send(JSON.stringify({ type: "leave", id, port })); });
}

// Keep connections alive through proxies.
setInterval(() => wss.clients.forEach(c => { try { c.ping(); } catch (_) {} }), 25000);
server.listen(PORT, () => console.log("TV Hub lobby on port " + PORT));
