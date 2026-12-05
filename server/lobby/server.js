// TV Hub online lobbies.
// A TV Hub that's playing a game opens a room here (optionally with a password). Its picture is relayed to
// players, and their buttons are relayed back. Anyone can see the room list and join from TV Hub or any
// browser (the /play page is a controller with the game's picture on top).
//   GET  /rooms            open rooms (no passwords, no addresses)
//   WS   /host?...         a TV Hub hosting: sends JPEG frames (binary) and info, gets players' buttons
//   WS   /join?...         a player: gets frames and their player number, sends buttons
//   GET  /play?room=ID     the browser controller
//   WS   /party?...        watch parties (up to 3 people): what's playing, play/pause/seek, chat and reactions
//   GET  /i?...            an invite page (party, game room, RomM or friend) that opens TV Hub, or says how to get it
//   WS   /me?id&key&name   friends: friend codes, requests, invites, private messages and what friends are watching or playing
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
  return { id: r.id, game: r.game, console: r.console, host: r.host, hostFid: r.fid || null, players: r.players.size, max: r.max,
    locked: !!r.pwHash, split: r.split, since: r.since, people: [...r.players.values()].map(p => ({ name: p.name, fid: p.fid || null })),
    // Native rooms say which game app to use; the address is only given to people who join (and pass the password).
    native: r.native ? r.native.port : null };
}
const fidOf = q => /^[a-f0-9]{16,40}$/.test(q.get("fid") || "") ? q.get("fid") : null;

const server = http.createServer((req, res) => {
  const url = new URL(req.url, "http://x");
  res.setHeader("Access-Control-Allow-Origin", "*");
  if (url.pathname === "/rooms") {
    res.setHeader("Content-Type", "application/json");
    return res.end(JSON.stringify([...rooms.values()].filter(r => !r.key).map(publicRoom)));
  }
  if (url.pathname === "/play") { res.setHeader("Content-Type", "text/html; charset=utf-8"); return res.end(page); }
  if (url.pathname === "/health") return res.end("ok");
  if (url.pathname === "/i") { res.setHeader("Content-Type", "text/html; charset=utf-8"); return res.end(invitePage(url.searchParams)); }
  res.statusCode = 404; res.end("Not found");
});

const wss = new WebSocketServer({ noServer: true, maxPayload: 2 * 1024 * 1024 });
server.on("upgrade", (req, socket, head) => {
  const url = new URL(req.url, "http://x");
  const route = { "/host": onHost, "/join": onJoin, "/party": onParty, "/me": onMe }[url.pathname];
  if (!route) return socket.destroy();
  wss.handleUpgrade(req, socket, head, ws => route(ws, url.searchParams, req));
});

// The address a client connects from (behind a reverse proxy: the first X-Forwarded-For entry).
function clientIp(req) {
  const fwd = (req && req.headers["x-forwarded-for"] || "").split(",")[0].trim();
  return (fwd || (req && req.socket.remoteAddress) || "").replace(/^::ffff:/, "");
}

// A native port's room (sm64coopdx, DevilutionX, Xash3D...): the game has its own netcode, so the lobby only lists it
// and hands joiners the address to type in; no picture is streamed.
function nativeInfo(q, req) {
  const port = Number(q.get("gport") || 0);
  if (!q.get("native") || !(port > 0 && port < 65536)) return null;
  const lan = /^(10|192\.168|172\.(1[6-9]|2\d|3[01]))\.\d+\.\d+(\.\d+)?$/.test(q.get("lan") || "") ? q.get("lan") : null;
  const vpn = /^100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\.\d+\.\d+$/.test(q.get("vpn") || "") ? q.get("vpn") : null;   // Tailscale range
  return { port: String(q.get("native")).slice(0, 40), gport: port, ip: clientIp(req), lan, vpn };
}

function onHost(ws, q, req) {
  if (rooms.size >= MAX_ROOMS) { ws.close(4000, "Too many rooms right now"); return; }
  const salt = crypto.randomBytes(8).toString("hex");
  const pw = q.get("password") || "";
  const r = {
    id: newId(), ws, game: (q.get("game") || "A game").slice(0, 80), console: (q.get("console") || "").slice(0, 40),
    host: (q.get("name") || "TV Hub").slice(0, 40), max: Math.min(Number(q.get("max") || 4), 4),
    reserved: Math.min(Number(q.get("reserved") || 1), 3), split: q.get("split") || "full",
    salt, pwHash: pw ? hash(pw, salt) : null, players: new Map(), since: Date.now(), fid: fidOf(q),
    native: nativeInfo(q, req),
    // Share links (like a console's game share): not listed in the lobby, joined only with the link's key.
    key: q.get("private") ? crypto.randomBytes(5).toString("hex") : null,
    view: !!q.get("view"),   // screen share: everyone watches, no one controls
  };
  if (r.native) r.max = Math.min(Number(q.get("max") || 4), 16);
  if (r.view) r.max = 8;
  rooms.set(r.id, r);
  ws.send(JSON.stringify({ type: "room", id: r.id, key: r.key }));
  ws.on("message", (data, binary) => {
    if (binary) { for (const p of r.players.values()) if (p.ws.bufferedAmount < 512 * 1024) p.ws.send(data, { binary: true }); return; }
    try {
      const m = JSON.parse(data.toString());
      if (m.type === "split") { r.split = m.split; for (const p of r.players.values()) p.ws.send(JSON.stringify({ type: "split", split: r.split })); }
      // What guests' buttons do right now (whole-app shares): "menu" (TV Hub's menus and videos), "game", or "watch".
      if (m.type === "mode" && ["menu", "game", "watch"].includes(m.mode)) {
        r.mode = m.mode; r.what = String(m.what || "").slice(0, 80);
        for (const p of r.players.values()) p.ws.send(JSON.stringify({ type: "mode", mode: r.mode, what: r.what }));
      }
    } catch (_) {}
  });
  ws.on("close", () => { rooms.delete(r.id); for (const p of r.players.values()) p.ws.close(4001, "The host closed the room"); });
}

function onJoin(ws, q, req) {
  const r = rooms.get((q.get("room") || "").toUpperCase());
  if (!r) return ws.close(4004, "That room isn't open any more");
  if (r.key && q.get("k") !== r.key) return ws.close(4003, "This share link is no longer valid. Ask for a new one.");
  if (r.pwHash && hash(q.get("password") || "", r.salt) !== r.pwHash) return ws.close(4003, "Wrong password");
  const taken = new Set([...r.players.values()].map(p => p.port));
  let port = -1;
  for (let i = r.reserved; i < r.max; i++) if (!taken.has(i)) { port = i; break; }
  if (r.native) { port = r.players.size + 1; if (port >= r.max) return ws.close(4005, "The game is full"); }
  // Screen shares, and games with every controller taken: join as a spectator (up to 8 people in a room).
  if (r.view) port = -1;
  if (port < 0 && !r.native) { if (r.players.size >= 8) return ws.close(4005, "The room is full"); port = -1; }
  const id = crypto.randomBytes(6).toString("hex");
  const name = (q.get("name") || "Player").slice(0, 20);
  const fid = fidOf(q);
  r.players.set(id, { ws, port, name, fid });
  ws.send(JSON.stringify({ type: "joined", player: port + 1, game: r.game, host: r.host, hostFid: r.fid || null, split: r.split,
    view: r.view, spectator: port < 0 && !r.native, mode: r.mode || null, what: r.what || null,
    native: r.native ? { port: r.native.port, gport: r.native.gport, ip: r.native.ip, lan: r.native.lan, vpn: r.native.vpn,
      sameNetwork: !!r.native.ip && r.native.ip === clientIp(req) } : null }));
  r.ws.send(JSON.stringify({ type: "join", id, port, name, fid }));
  ws.on("message", data => {
    try {
      const m = JSON.parse(data.toString());
      if (m.type === "key" && typeof m.key === "string" && port >= 0 && !r.view) r.ws.send(JSON.stringify({ type: "key", port, key: m.key.slice(0, 10), down: !!m.down }));
      // Touch on the guest's picture (DS bottom screen, touch games): x and y are 0..1 across the whole game picture.
      if (m.type === "touch" && port >= 0 && !r.view) {
        const c = v => Math.min(1, Math.max(0, Number(v) || 0));
        r.ws.send(JSON.stringify({ type: "touch", port, x: c(m.x), y: c(m.y), down: !!m.down }));
      }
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
    : kind === "game" ? `a game${q.get("t") ? ": <b>" + escHtml(q.get("t")) + "</b>" : ""}`
    : kind === "friend" ? `be friends on TV Hub (friend code <b>${escHtml(q.get("code"))}</b>)` : "their game library (RomM)";
  const extra = kind === "game" && q.get("room") ? `<p><a href="/play?room=${encodeURIComponent(q.get("room"))}">Play in this browser instead</a> (phone as controller)</p>` : "";
  const romm = kind === "romm" && q.get("url") ? `<p><a class="b" href="${escHtml(q.get("url"))}">Create your RomM account</a></p>` : "";
  return `<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>TV Hub invite</title>
<style>body{font:17px system-ui;background:#0b0d12;color:#eee;display:grid;place-items:center;min-height:90vh;margin:0}main{max-width:460px;padding:24px;text-align:center}
a.b{display:inline-block;background:#e5a00d;color:#111;padding:12px 20px;border-radius:10px;text-decoration:none;font-weight:600;margin:6px}a{color:#e5a00d}</style>
<main><h1>📺 TV Hub</h1><p>${escHtml(q.get("from") || "A friend")} invited you to ${what}.</p>${romm}
<p><a class="b" href="${escHtml(deep)}">Open in TV Hub</a></p>${extra}
<p>No TV Hub yet? <a href="${APK}">Get it for Android TV, Fire TV or phones</a>, then open this link again.
On a TV: open TV Hub › ${kind === "friend" ? "Friends › Add, and type the friend code" : "Watch party (or Games) › Join, and type the code"}.</p></main>`;
}

// ------------------------------------------------------------------------------------------------ friends
// Each TV Hub (TV, phone, PC) has a private id + key it made itself, and a friend code others can type. Friendships
// need both sides: a request is accepted, or the friend link/QR you made (which pre-approves whoever opens it).
// Only friends see what you're doing ("Watching Dune", "Playing Mario Kart 64 · room AB12CD34", "In a watch party").
//   in:  {type:"status", activity} {type:"add", code|id, tok?} {type:"accept"|"decline"|"remove", id} {type:"link"}
//        {type:"invite", id, what:{kind:"party"|"game"|"romm", code, room, server, title, url}} {type:"name", name}
//   out: {type:"me", code, friends, requests} {type:"presence", id, online, activity} {type:"request", from}
//        {type:"friend", friend} {type:"removed", id} {type:"link", tok, code} {type:"invite", from, what} {type:"error", text}
const DATA = process.env.DATA || __dirname + "/data";
const USERS_FILE = DATA + "/friends.json";
let users = {};
try { users = JSON.parse(fs.readFileSync(USERS_FILE, "utf8")); } catch (_) {}
let saveTimer = null;
function saveUsers() {
  clearTimeout(saveTimer);
  saveTimer = setTimeout(() => { try { fs.mkdirSync(DATA, { recursive: true }); fs.writeFileSync(USERS_FILE + ".tmp", JSON.stringify(users)); fs.renameSync(USERS_FILE + ".tmp", USERS_FILE); } catch (e) { console.error("save", e.message); } }, 1000);
}
const online = new Map(); // id -> { sockets:Set, activity, app }
const ALPH = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
function friendCode() {
  const taken = new Set(Object.values(users).map(u => u.code));
  let c; do { c = [...crypto.randomBytes(8)].map(b => ALPH[b % ALPH.length]).join(""); c = c.slice(0, 4) + "-" + c.slice(4); } while (taken.has(c));
  return c;
}
const byCode = c => { c = String(c || "").toUpperCase().replace(/[^A-Z0-9]/g, ""); return Object.keys(users).find(id => users[id].code.replace("-", "") === c); };
function card(id) {
  const u = users[id], o = online.get(id);
  return { id, name: u.name, code: u.code, online: !!o, activity: o ? o.activity : null, app: o ? o.app : null, seen: u.seen || 0 };
}
function push(id, msg) { const o = online.get(id); if (!o) return; const t = JSON.stringify(msg); for (const w of o.sockets) if (w.readyState === 1) w.send(t); }
function toFriends(id, msg) { for (const f of users[id].friends) push(f, msg); }
function befriend(a, b) {
  if (a === b) return;
  for (const [x, y] of [[a, b], [b, a]]) {
    const u = users[x];
    if (!u.friends.includes(y)) u.friends.push(y);
    u.requests = u.requests.filter(r => r !== y);
    if (u.friends.length > 300) u.friends.shift();
    push(x, { type: "friend", friend: card(y) });
  }
  saveUsers();
}
function snapshot(id) {
  const u = users[id];
  return { type: "me", id, code: u.code, name: u.name, friends: u.friends.filter(f => users[f]).map(card), requests: u.requests.filter(f => users[f]).map(f => ({ id: f, name: users[f].name, code: users[f].code })) };
}

function onMe(ws, q) {
  const id = q.get("id") || "", key = q.get("key") || "";
  if (!/^[a-f0-9]{16,40}$/.test(id) || key.length < 16) return ws.close(4002, "Bad identity");
  const keyHash = crypto.createHash("sha256").update(key).digest("hex");
  let u = users[id];
  if (!u) {
    if (Object.keys(users).length > 200000) return ws.close(4000, "Full");
    u = users[id] = { keyHash, name: "", code: friendCode(), friends: [], requests: [], links: {}, since: Date.now() };
  } else if (u.keyHash !== keyHash) return ws.close(4003, "Wrong key for this TV Hub");
  u.name = (q.get("name") || u.name || "TV Hub").slice(0, 32);
  const wasOnline = online.has(id);
  const o = online.get(id) || { sockets: new Set(), activity: null, app: null };
  o.sockets.add(ws); o.app = (q.get("app") || o.app || "").slice(0, 20);
  online.set(id, o);
  saveUsers();
  ws.send(JSON.stringify(snapshot(id)));
  // Messages that arrived while every one of this person's TV Hubs was off.
  if (u.inbox && u.inbox.length) { for (const x of u.inbox) ws.send(JSON.stringify(x)); u.inbox = []; saveUsers(); }
  if (!wasOnline) toFriends(id, { type: "presence", id, name: u.name, online: true, activity: o.activity, app: o.app });
  const err = text => ws.send(JSON.stringify({ type: "error", text }));
  ws.on("message", data => {
    let m; try { m = JSON.parse(data.toString()); } catch (_) { return; }
    if (m.type === "status") {
      o.activity = m.activity && typeof m.activity === "object" ? JSON.parse(JSON.stringify(m.activity).slice(0, 1000)) : null;
      toFriends(id, { type: "presence", id, name: u.name, online: true, activity: o.activity, app: o.app });
    } else if (m.type === "name" && typeof m.name === "string") {
      u.name = m.name.slice(0, 32); saveUsers();
    } else if (m.type === "link") {
      const tok = crypto.randomBytes(6).toString("hex");
      const now = Date.now();
      for (const [t, exp] of Object.entries(u.links)) if (exp < now) delete u.links[t];
      u.links[tok] = now + 14 * 86400e3; saveUsers();
      ws.send(JSON.stringify({ type: "link", tok, code: u.code }));
    } else if (m.type === "add") {
      const to = m.id && users[m.id] ? m.id : byCode(m.code);
      if (!to) return err("No one has that friend code.");
      if (to === id) return err("That's your own code.");
      const t = users[to];
      if (u.friends.includes(to)) return err(t.name + " is already your friend.");
      if (m.tok && t.links[m.tok] > Date.now()) return befriend(id, to);       // their invite link: no waiting
      if (u.requests.includes(to)) return befriend(id, to);                   // they asked you already
      if (!t.requests.includes(id)) { t.requests.push(id); if (t.requests.length > 100) t.requests.shift(); saveUsers(); }
      push(to, { type: "request", from: { id, name: u.name, code: u.code } });
      ws.send(JSON.stringify({ type: "sent", to: { id: to, name: t.name } }));
    } else if (m.type === "accept" && u.requests.includes(m.id) && users[m.id]) {
      befriend(id, m.id);
    } else if (m.type === "decline") {
      u.requests = u.requests.filter(r => r !== m.id); saveUsers(); ws.send(JSON.stringify(snapshot(id)));
    } else if (m.type === "remove" && users[m.id]) {
      u.friends = u.friends.filter(f => f !== m.id); users[m.id].friends = users[m.id].friends.filter(f => f !== id); saveUsers();
      ws.send(JSON.stringify({ type: "removed", id: m.id })); push(m.id, { type: "removed", id });
    } else if (m.type === "msg" && users[m.id] && typeof m.text === "string" && m.text.trim()) {
      // Private messages: only between friends; kept here only until the other side is online (200 at most).
      if (!u.friends.includes(m.id)) return err("You can only message friends.");
      const msg = { type: "msg", from: { id, name: u.name }, text: m.text.slice(0, 1000), at: Date.now() };
      if (online.has(m.id)) push(m.id, msg);
      else { const t = users[m.id]; (t.inbox = t.inbox || []).push(msg); if (t.inbox.length > 200) t.inbox.shift(); saveUsers(); }
      // Your other TV Hubs (same profile) see what you sent too.
      for (const w of o.sockets) if (w !== ws && w.readyState === 1) w.send(JSON.stringify({ type: "msgsent", to: m.id, text: msg.text, at: msg.at }));
    } else if (m.type === "invite" && users[m.id]) {
      if (!u.friends.includes(m.id)) return err("You can only invite friends this way.");
      if (!online.has(m.id)) return err(users[m.id].name + " isn't online. Send the invite by message instead.");
      push(m.id, { type: "invite", from: { id, name: u.name }, what: JSON.parse(JSON.stringify(m.what || {}).slice(0, 2000)) });
      ws.send(JSON.stringify({ type: "invited", to: users[m.id].name }));
    }
  });
  ws.on("close", () => {
    o.sockets.delete(ws);
    if (!o.sockets.size) { online.delete(id); u.seen = Date.now(); saveUsers(); toFriends(id, { type: "presence", id, name: u.name, online: false, activity: null }); }
  });
}

// Keep connections alive through proxies.
setInterval(() => wss.clients.forEach(c => { try { c.ping(); } catch (_) {} }), 25000);
server.listen(PORT, () => console.log("TV Hub lobby on port " + PORT));
