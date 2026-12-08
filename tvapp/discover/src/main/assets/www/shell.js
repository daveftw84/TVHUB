// TV Hub Discover (the app): signs in to Plex with a code, picks the server to check, and shows the Discover pages
// from discover.js. Everything is saved on this device only.
"use strict";

const PRODUCT = "TV Hub Discover";
const $ = s => document.querySelector(s);
const view = $("#view");
const hub = null;
const store = {
  get: k => { try { return localStorage.getItem("tvhubd_" + k); } catch (_) { return null; } },
  set: (k, v) => { try { v == null ? localStorage.removeItem("tvhubd_" + k) : localStorage.setItem("tvhubd_" + k, v); } catch (_) {} },
};
let clientId = store.get("client") || (crypto.randomUUID ? crypto.randomUUID() : String(Date.now()) + Math.random());
store.set("client", clientId);
let token = store.get("token");
let server = null;          // { name, uri, token, id }

function toast(msg) { const t = $("#toast"); t.textContent = msg; t.hidden = false; clearTimeout(toast.t); toast.t = setTimeout(() => t.hidden = true, 3500); }
function esc(s) { return String(s ?? "").replace(/[&<>"']/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c])); }
function plexHeaders(t = token) {
  return { Accept: "application/json", "X-Plex-Product": PRODUCT, "X-Plex-Client-Identifier": clientId,
    "X-Plex-Platform": "Android", "X-Plex-Device-Name": PRODUCT, ...(t ? { "X-Plex-Token": t } : {}) };
}
async function tv(path, opts = {}) {
  const r = await fetch("https://plex.tv" + path, { ...opts, headers: { ...plexHeaders(), ...(opts.headers || {}) } });
  if (!r.ok) throw new Error("Plex said " + r.status);
  return r.json();
}
async function pms(path) {
  const sep = path.includes("?") ? "&" : "?";
  const r = await fetch(server.uri + path + sep + "X-Plex-Token=" + encodeURIComponent(server.token), { headers: plexHeaders(server.token) });
  if (!r.ok) throw new Error("Your server said " + r.status);
  return (await r.json()).MediaContainer;
}
function focusFirst() { const f = view.querySelector(".btn,.card,.dtile,input"); if (f) f.focus({ preventScroll: true }); }

// Sign in like the TV apps: a 4-letter code to enter at plex.tv/link on a phone or computer.
async function signIn() {
  view.innerHTML = `<div class="center"><div><h1>Sign in to Plex</h1><p>Getting a code…</p></div></div>`;
  try {
    const pin = await tv("/api/v2/pins", { method: "POST" });
    view.innerHTML = `<div class="center"><div><h1>Sign in to Plex</h1>
      <p>On your phone or computer, go to <b>plex.tv/link</b> and enter:</p><div class="code">${esc(pin.code)}</div>
      <p class="meta">This continues by itself once you're signed in.</p>
      <button class="btn alt" id="openLink">Open plex.tv/link on this device</button></div></div>`;
    $("#openLink").onclick = () => window.Native ? Native.open("https://plex.tv/link") : (location.href = "https://plex.tv/link");
    $("#openLink").focus();
    for (let i = 0; i < 150; i++) {
      await new Promise(r => setTimeout(r, 2000));
      const p = await tv("/api/v2/pins/" + pin.id);
      if (p.authToken) { token = p.authToken; store.set("token", token); return start(); }
    }
    view.innerHTML = `<div class="center"><div><p>The code expired.</p><button class="btn" id="again">Get a new code</button></div></div>`;
    $("#again").onclick = signIn; $("#again").focus();
  } catch (e) {
    view.innerHTML = `<div class="center"><div><p>Couldn't reach Plex: ${esc(e.message)}</p><button class="btn" id="again">Try again</button></div></div>`;
    $("#again").onclick = signIn; $("#again").focus();
  }
}

let servers = [];
async function loadServers() {
  const list = await tv("/api/v2/resources?includeHttps=1&includeRelay=1");
  servers = list.filter(r => (r.provides || "").includes("server"));
  return servers;
}
// The fastest working (https) address for a server.
async function connect(s) {
  const conns = (s.connections || []).filter(c => c.protocol === "https").sort((a, b) => (a.relay - b.relay) || (b.local - a.local));
  for (const c of conns) {
    try {
      const ctl = new AbortController(); setTimeout(() => ctl.abort(), 4000);
      const r = await fetch(c.uri + "/identity", { headers: plexHeaders(s.accessToken), signal: ctl.signal });
      if (r.ok) return { name: s.name, uri: c.uri, token: s.accessToken || token, id: s.clientIdentifier };
    } catch (_) {}
  }
  return null;
}
function chooseServer() {
  view.innerHTML = `<div class="center"><div style="max-width:560px;width:100%"><h1>Which Plex server?</h1>
    <p class="meta">Discover checks titles on the server you pick. You can change it in Settings.</p>
    ${servers.map((s, i) => `<p><button class="btn ${i ? "alt" : ""}" data-srv="${i}" style="width:100%">${esc(s.name)}${s.owned ? " (yours)" : " (shared with you)"}</button></p>`).join("")}</div></div>`;
  view.querySelectorAll("[data-srv]").forEach(b => b.onclick = () => { store.set("server", servers[+b.dataset.srv].clientIdentifier); start(); });
  focusFirst();
}

async function start() {
  if (!token) return signIn();
  view.innerHTML = `<div class="center"><p>Connecting to Plex…</p></div>`;
  try {
    await loadServers();
    if (!servers.length) throw new Error("This Plex account has no servers shared with it.");
    const want = store.get("server");
    const s = servers.find(x => x.clientIdentifier === want) || (servers.length === 1 ? servers[0] : null);
    if (!s) return chooseServer();
    server = await connect(s);
    if (!server) throw new Error("Couldn't connect to " + s.name + ". It may be offline.");
    const user = await tv("/api/v2/user").catch(() => null);
    $("#userBtn").textContent = (user?.title || user?.username || "U").slice(0, 1).toUpperCase();
    route();
  } catch (e) {
    view.innerHTML = `<div class="center"><div><p>${esc(e.message)}</p><button class="btn" id="again">Try again</button>
      ${servers.length > 1 ? `<button class="btn alt" id="pick">Pick another server</button>` : ""}<button class="btn alt" id="out">Sign out</button></div></div>`;
    $("#again").onclick = start; $("#out").onclick = signOut; if ($("#pick")) $("#pick").onclick = chooseServer;
    $("#again").focus();
  }
}
function signOut() { token = null; server = null; store.set("token", null); store.set("server", null); signIn(); }

// Discover hooks: open a title in Plex, and the Plex part of Discover's settings page.
window.openOnPlex = key => {
  const url = `https://app.plex.tv/desktop/#!/server/${server.id}/details?key=${encodeURIComponent("/library/metadata/" + key)}`;
  window.Native ? Native.open(url) : (location.href = url);
};
window.discoverExtraSettings = () => `<p style="margin-top:28px"><b>Plex</b>: checking ${esc(server ? server.name : "—")}</p>
  ${servers.length > 1 ? `<button class="btn alt" onclick="chooseServer()">Change server</button> ` : ""}<button class="btn alt" onclick="signOut()">Sign out of Plex</button>`;

function route() {
  if (!server) return;
  const h = location.hash || "#discover";
  window.scrollTo(0, 0);
  const done = p => Promise.resolve(p).catch(e => { view.innerHTML = `<div class="center"><p>${esc(e.message)}</p></div>`; });
  if (h.startsWith("#discover/")) return done(discoverList(h.slice(10)));
  return done(discoverHome());
}
window.addEventListener("hashchange", route);
// The remote's Back: close an open title card first (the app asks before going back a page).
window.onNativeBack = () => { const c = document.querySelector('.dsheet [data-dact="close"]'); if (c) { c.click(); return true; } return false; };
document.addEventListener("click", e => { const el = e.target.closest("[data-go]"); if (el) location.hash = el.dataset.go; });
$("#userBtn").onclick = () => { if (server) discoverSettings(); };

// TV remotes: the arrow keys move to the nearest button in that direction.
document.addEventListener("keydown", e => {
  const dirs = { ArrowLeft: [-1, 0], ArrowRight: [1, 0], ArrowUp: [0, -1], ArrowDown: [0, 1] };
  const d = dirs[e.key];
  if (!d || (document.activeElement?.tagName === "INPUT" && d[1] === 0)) return;
  const sheet = document.querySelector(".dsheet");
  const scope = sheet || document;
  const all = [...scope.querySelectorAll("button:not([hidden]),a[href],input,select")].filter(el => el.offsetParent !== null && !el.closest("[hidden]"));
  const cur = document.activeElement && document.activeElement !== document.body && all.includes(document.activeElement) ? document.activeElement : null;
  if (!cur) { (all[0] || {}).focus?.(); e.preventDefault(); return; }
  const a = cur.getBoundingClientRect(), ax = a.left + a.width / 2, ay = a.top + a.height / 2;
  let best = null, bestScore = Infinity;
  for (const el of all) {
    if (el === cur) continue;
    const b = el.getBoundingClientRect(), bx = b.left + b.width / 2, by = b.top + b.height / 2;
    const dx = bx - ax, dy = by - ay;
    if (d[0] && Math.sign(dx) !== d[0]) continue;
    if (d[1] && Math.sign(dy) !== d[1]) continue;
    const score = (d[0] ? Math.abs(dx) : Math.abs(dy)) + (d[0] ? Math.abs(dy) : Math.abs(dx)) * 2.5;
    if (score < bestScore) { bestScore = score; best = el; }
  }
  if (best) { e.preventDefault(); best.focus({ preventScroll: true }); best.scrollIntoView({ block: "nearest", inline: "nearest", behavior: "smooth" }); }
});

start();
