// TV Hub online lobbies.
// A TV Hub that's playing a game opens a room here (optionally with a password). Its picture is relayed to
// players, and their buttons are relayed back. Anyone can see the room list and join from TV Hub or any
// browser (the /play page is a controller with the game's picture on top).
//   GET  /rooms            open rooms (no passwords, no addresses)
//   WS   /host?...         a TV Hub hosting: sends JPEG frames (binary) and info, gets players' buttons
//   WS   /join?...         a player: gets frames and their player number, sends buttons
//   GET  /play?room=ID     the browser controller
//   WS   /party?...        watch parties (up to 3 people): what's playing, play/pause/seek, chat and reactions
//   GET  /i?...            an invite page (party, game room or RomM) that opens TV Hub, or says how to get it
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
  if (url.pathname === "/i") { res.setHeader("Content-Type", "text/html; charset=utf-8"); return res.end(invitePage(url.searchParams)); }
  res.statusCode = 404; res.end("Not found");
});

const wss = new WebSocketServer({ noServer: true, maxPayload: 2 * 1024 * 1024 });
server.on("upgrade", (req, socket, head) => {
  const url = new URL(req.url, "http://x");
  const route = { "/host": onHost, "/join": onJoin, "/party": onParty }[url.pathname];
  if (!route) return socket.destroy();
  wss.handleUpgrade(req, socket, head, ws => route(ws, url.searchParams));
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

// ------------------------------------------------------------------------------------------ watch parties
// Everyone plays the same thing from their own source (their Plex sign-in, their playlist, YouTube); the party
// only keeps them together. Up to 3 people. Messages (JSON):
//   in:  {type:"media", media} {type:"state", pos, playing} {type:"chat", text} {type:"react", emoji}
//   out: {type:"party", code, members, media, state} {type:"members", members} + the above, with "from"
const parties = new Map();
const PARTY_MAX = 3;
function partyCode() { let c; do { c = crypto.randomBytes(3).toString("hex").toUpperCase(); } while (parties.has(c)); return c; }
function members(p) { return [...p.people.values()].map(m => ({ id: m.id, name: m.name, host: m.id === p.host })); }
function tell(p, msg, except) { const t = JSON.stringify(msg); for (const m of p.people.values()) if (m.ws !== except && m.ws.readyState === 1) m.ws.send(t); }

function onParty(ws, q) {
  let code = (q.get("code") || "").toUpperCase();
  let p = code ? parties.get(code) : null;
  if (code && !p) return ws.close(4004, "That watch party has ended");
  if (!p) {
    if (parties.size >= MAX_ROOMS) return ws.close(4000, "Too many parties right now");
    code = partyCode();
    p = { code, people: new Map(), host: null, media: null, state: { pos: 0, playing: false, at: Date.now() }, since: Date.now() };
    parties.set(code, p);
  }
  if (p.people.size >= PARTY_MAX) return ws.close(4005, "The party is full (3 people)");
  const me = { id: crypto.randomBytes(4).toString("hex"), name: (q.get("name") || "Guest").slice(0, 24), ws };
  p.people.set(me.id, me);
  if (!p.host) p.host = me.id;
  ws.send(JSON.stringify({ type: "party", code, you: me.id, members: members(p), media: p.media, state: p.state, max: PARTY_MAX }));
  tell(p, { type: "members", members: members(p), joined: me.name }, ws);
  ws.on("message", data => {
    let m; try { m = JSON.parse(data.toString()); } catch (_) { return; }
    const from = me.name;
    if (m.type === "media" && m.media && typeof m.media === "object") {
      p.media = JSON.parse(JSON.stringify(m.media).slice(0, 4000));
      p.state = { pos: 0, playing: true, at: Date.now() };
      tell(p, { type: "media", media: p.media, from }, ws);
    } else if (m.type === "state") {
      p.state = { pos: Math.max(0, +m.pos || 0), playing: !!m.playing, at: Date.now() };
      tell(p, { type: "state", ...p.state, from }, ws);
    } else if (m.type === "chat" && typeof m.text === "string") {
      tell(p, { type: "chat", text: m.text.slice(0, 300), from, at: Date.now() });
    } else if (m.type === "react" && typeof m.emoji === "string") {
      tell(p, { type: "react", emoji: m.emoji.slice(0, 8), from });
    }
  });
  ws.on("close", () => {
    p.people.delete(me.id);
    if (!p.people.size) { parties.delete(code); return; }
    if (p.host === me.id) p.host = p.people.keys().next().value;
    tell(p, { type: "members", members: members(p), left: me.name });
  });
}

// --------------------------------------------------------------------------------------------- invites
const APK = "https://github.com/daveftw84/TVHUB/releases/latest/download/tvhub.apk";
const escHtml = s => String(s || "").replace(/[&<>"']/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
function invitePage(q) {
  const kind = q.get("k") || "party";
  const deep = "tvhub://" + kind + "?" + q.toString();
  const what = kind === "party" ? `a watch party${q.get("t") ? ": <b>" + escHtml(q.get("t")) + "</b>" : ""} (code <b>${escHtml(q.get("code"))}</b>)`
    : kind === "game" ? `a game${q.get("t") ? ": <b>" + escHtml(q.get("t")) + "</b>" : ""}` : "their game library (RomM)";
  const extra = kind === "game" && q.get("room") ? `<p><a href="/play?room=${encodeURIComponent(q.get("room"))}">Play in this browser instead</a> (phone as controller)</p>` : "";
  const romm = kind === "romm" && q.get("url") ? `<p><a class="b" href="${escHtml(q.get("url"))}">Create your RomM account</a></p>` : "";
  return `<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>TV Hub invite</title>
<style>body{font:17px system-ui;background:#0b0d12;color:#eee;display:grid;place-items:center;min-height:90vh;margin:0}main{max-width:460px;padding:24px;text-align:center}
a.b{display:inline-block;background:#e5a00d;color:#111;padding:12px 20px;border-radius:10px;text-decoration:none;font-weight:600;margin:6px}a{color:#e5a00d}</style>
<main><h1>📺 TV Hub</h1><p>${escHtml(q.get("from") || "A friend")} invited you to ${what}.</p>${romm}
<p><a class="b" href="${escHtml(deep)}">Open in TV Hub</a></p>${extra}
<p>No TV Hub yet? <a href="${APK}">Get it for Android TV, Fire TV or phones</a>, then open this link again.
On a TV: open TV Hub › Watch party (or Games) › Join, and type the code.</p></main>`;
}

// Keep connections alive through proxies.
setInterval(() => wss.clients.forEach(c => { try { c.ping(); } catch (_) {} }), 25000);
server.listen(PORT, () => console.log("TV Hub lobby on port " + PORT));
