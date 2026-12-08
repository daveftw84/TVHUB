// TV Hub for the web: your Plex libraries, Netflix-style, in any browser (iPhone, iPad, Mac, PC,
// Samsung and LG TV browsers). Every viewer signs in with their own Plex account; Plex decides what
// they can see and play.
// Hub mode: when TV Hub for Windows (or a TV running TV Hub) hosts this page at http://<it>:port/app, nobody signs in:
// it uses that device's Plex and playlists through /webapp, and adds Live TV and Requests.
"use strict";

const PRODUCT = "TV Hub";
const $ = s => document.querySelector(s);
const view = $("#view");
const store = {
  get: k => { try { return localStorage.getItem("tvhub_" + k); } catch (_) { return null; } },
  set: (k, v) => { try { v == null ? localStorage.removeItem("tvhub_" + k) : localStorage.setItem("tvhub_" + k, v); } catch (_) {} },
};
let clientId = store.get("client") || (crypto.randomUUID ? crypto.randomUUID() : String(Date.now()) + Math.random());
store.set("client", clientId);
let token = store.get("token");
let server = null;          // { name, uri, token }
let libraries = [];
let hub = null;             // the hosting PC / TV's /webapp/config, in hub mode

function toast(msg) { const t = $("#toast"); t.textContent = msg; t.hidden = false; clearTimeout(toast.t); toast.t = setTimeout(() => t.hidden = true, 3500); }
function esc(s) { return String(s ?? "").replace(/[&<>"']/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c])); }
function plexHeaders(t = token) {
  return { Accept: "application/json", "X-Plex-Product": PRODUCT, "X-Plex-Client-Identifier": clientId,
    "X-Plex-Platform": "Web", "X-Plex-Device-Name": "TV Hub (web)", ...(t ? { "X-Plex-Token": t } : {}) };
}
async function tv(path, opts = {}) {   // plex.tv
  const r = await fetch("https://plex.tv" + path, { ...opts, headers: { ...plexHeaders(), ...(opts.headers || {}) } });
  if (!r.ok) throw new Error("Plex said " + r.status);
  return r.json();
}
async function pms(path) {             // your Plex server
  const sep = path.includes("?") ? "&" : "?";
  const r = await fetch(server.uri + path + sep + "X-Plex-Token=" + encodeURIComponent(server.token), { headers: plexHeaders(server.token) });
  if (!r.ok) throw new Error("Your server said " + r.status);
  return (await r.json()).MediaContainer;
}
function img(path, w = 300, h = 450) {
  if (!path || !server) return "";
  if (path.startsWith("http")) return path;
  return server.uri + "/photo/:/transcode?width=" + w + "&height=" + h + "&minSize=1&upscale=1&url=" + encodeURIComponent(path) + "&X-Plex-Token=" + encodeURIComponent(server.token);
}

// ---------------------------------------------------------------- Sign in (a code, like the TV app)

async function signIn() {
  view.innerHTML = `<div class="center"><div><h1>Sign in to Plex</h1><p>Getting a code…</p></div></div>`;
  try {
    const pin = await tv("/api/v2/pins?strong=true", { method: "POST" });
    const url = "https://app.plex.tv/auth#?" + new URLSearchParams({ clientID: clientId, code: pin.code, "context[device][product]": PRODUCT }).toString();
    view.innerHTML = `<div class="center"><div>
      <h1>Sign in to Plex</h1>
      <p>Use your own Plex account. You'll see what your Plex server shares with you.</p>
      <p><a class="btn" href="${esc(url)}" target="_blank" rel="noopener">Sign in with Plex</a></p>
      <p class="meta">This page continues by itself once you're signed in.</p></div></div>`;
    for (let i = 0; i < 180; i++) {
      await new Promise(r => setTimeout(r, 2000));
      const p = await tv("/api/v2/pins/" + pin.id);
      if (p.authToken) { token = p.authToken; store.set("token", token); return start(); }
    }
    view.innerHTML = `<div class="center"><div><p>The code expired.</p><button class="btn" onclick="signIn()">Try again</button></div></div>`;
  } catch (e) {
    view.innerHTML = `<div class="center"><div><p>Couldn't reach Plex: ${esc(e.message)}</p><button class="btn" onclick="signIn()">Try again</button></div></div>`;
  }
}

function signOut() { token = null; server = null; store.set("token", null); store.set("server", null); signIn(); }

// Finds a server this account can use, and the fastest working address for it.
async function pickServer() {
  const list = await tv("/api/v2/resources?includeHttps=1&includeRelay=1");
  const servers = list.filter(r => (r.provides || "").includes("server"));
  if (!servers.length) throw new Error("This Plex account has no servers shared with it.");
  const want = store.get("server");
  servers.sort((a, b) => (b.clientIdentifier === want) - (a.clientIdentifier === want) || (b.owned - a.owned));
  for (const s of servers) {
    const conns = (s.connections || []).filter(c => c.protocol === "https" || location.protocol === "http:")
      .sort((a, b) => (a.relay - b.relay) || (b.local - a.local));
    for (const c of conns) {
      try {
        const ctl = new AbortController(); setTimeout(() => ctl.abort(), 4000);
        const r = await fetch(c.uri + "/identity", { headers: plexHeaders(s.accessToken), signal: ctl.signal });
        if (r.ok) { store.set("server", s.clientIdentifier); return { name: s.name, uri: c.uri, token: s.accessToken || token }; }
      } catch (_) {}
    }
  }
  throw new Error("Couldn't connect to your Plex server.");
}

// ---------------------------------------------------------------- Pages

async function hubStart() {
  try { const r = await fetch("/webapp/config"); if (!r.ok) return false; hub = await r.json(); if (!hub.hub) { hub = null; return false; } } catch (_) { return false; }
  if (hub.pin) {
    view.innerHTML = `<div class="center"><div><h1>${esc(hub.name)}</h1><p>Type the PIN for this TV Hub.</p>
      <p><input id="pin" type="password" inputmode="numeric" style="font-size:22px;padding:10px;border-radius:10px;width:180px"></p><button class="btn" id="pinGo">Open</button></div></div>`;
    const go = async () => { const r = await fetch("/webapp/login", { method: "POST", body: JSON.stringify({ pin: $("#pin").value }) }); if (r.ok) start(); else toast("Wrong PIN"); };
    $("#pinGo").onclick = go; $("#pin").onkeydown = e => e.key === "Enter" && go(); $("#pin").focus();
    return true;
  }
  $("#userBtn").textContent = (hub.name || "T").slice(0, 1).toUpperCase(); $("#userBtn").title = hub.name;
  $("#searchBtn").hidden = !hub.plex;
  if (hub.plex) {
    server = { name: hub.name, uri: location.origin + "/webapp/plex", token: "hub" };
    try { libraries = ((await pms("/library/sections")).Directory || []).filter(d => d.type === "movie" || d.type === "show"); }
    catch (e) { hub.plex = false; toast("Plex: " + e.message); }
  }
  if (!hub.plex && !location.hash && hub.live.length) location.hash = "#live/" + hub.live[0].id;
  renderPills(); route();
  return true;
}

async function liveTv(id) {
  const chs = await (await fetch("/webapp/live/" + encodeURIComponent(id))).json();
  if (!Array.isArray(chs)) throw new Error(chs.error || "No channels");
  const groups = [...new Set(chs.map(c => c.group).filter(Boolean))];
  const draw = g => {
    $("#grid").innerHTML = chs.filter(c => !g || c.group === g).map(c => `<button class="card chan" data-ch="${c.n}" data-kind="${c.kind}">
      <div class="art" style="background-image:url('${esc(c.logo)}');background-size:contain;background-repeat:no-repeat;background-position:center"></div><div class="t">${esc(c.name)}</div><div class="s">${esc(c.group || "")}</div></button>`).join("");
    $("#grid").querySelectorAll("[data-ch]").forEach(b => b.onclick = () => playLive(id, +b.dataset.ch, b.dataset.kind, b.querySelector(".t").textContent));
  };
  view.innerHTML = `<section class="row"><h2>Live TV</h2><div class="strip">${["", ...groups].map(g => `<button class="pill" data-g="${esc(g)}">${esc(g || "All")}</button>`).join("")}</div></section><div class="grid" id="grid"></div>`;
  view.querySelectorAll("[data-g]").forEach(b => b.onclick = () => draw(b.dataset.g));
  draw(""); focusFirst();
}
let ts = null;
function loadScript(src) { return new Promise((ok, no) => { const s = document.createElement("script"); s.src = src; s.onload = ok; s.onerror = no; document.head.appendChild(s); }); }
async function playLive(id, n, kind, title) {
  const src = `/webapp/ch/${encodeURIComponent(id)}/${n}`;
  const v = $("#video"); closePlayer(); $("#player").hidden = false; document.title = title + " · TV Hub";
  if (kind === "hls" && v.canPlayType("application/vnd.apple.mpegurl")) v.src = src;
  else if (kind === "hls" && window.Hls && Hls.isSupported()) { hls = new Hls(); hls.loadSource(src); hls.attachMedia(v); }
  else if (kind === "ts") {
    if (!window.mpegts) await loadScript("https://cdnjs.cloudflare.com/ajax/libs/mpegts.js/1.7.3/mpegts.min.js").catch(() => {});
    if (window.mpegts && mpegts.isSupported()) { ts = mpegts.createPlayer({ type: "mpegts", isLive: true, url: location.origin + src }); ts.attachMediaElement(v); ts.load(); }
    else v.src = src;
  } else v.src = src;
  v.play().catch(() => {}); v.focus();
}

async function requestPage() {
  view.innerHTML = `<div class="center"><div><h1>Request a movie or show</h1><p class="meta">It's added to ${esc(hub.name)}'s downloads (Radarr / Sonarr) and shows up in Plex when it's ready.</p>
    <p><select id="rqType" class="pill"><option value="movie">Movie</option><option value="show">TV show</option></select>
    <input id="rqTitle" placeholder="Title" style="font-size:18px;padding:9px;border-radius:10px"> <input id="rqYear" placeholder="Year" inputmode="numeric" style="width:90px;font-size:18px;padding:9px;border-radius:10px"></p>
    <button class="btn" id="rqGo">Request</button><p id="rqOut" class="meta"></p></div></div>`;
  $("#rqGo").onclick = async () => {
    $("#rqOut").textContent = "Asking…";
    const r = await fetch("/webapp/request", { method: "POST", body: JSON.stringify({ type: $("#rqType").value, title: $("#rqTitle").value.trim(), year: +$("#rqYear").value || undefined }) });
    const o = await r.json().catch(() => ({}));
    $("#rqOut").textContent = r.ok ? "Requested: " + (o.title || $("#rqTitle").value) + (o.year ? " (" + o.year + ")" : "") : (o.error || "Didn't work");
  };
}

async function start() {
  if (!hub && await hubStart()) return;
  if (hub) return hubStart();
  if (!token) return signIn();
  view.innerHTML = `<div class="center"><p>Connecting to your Plex server…</p></div>`;
  try {
    server = await pickServer();
    libraries = ((await pms("/library/sections")).Directory || []).filter(d => d.type === "movie" || d.type === "show");
    const user = await tv("/api/v2/user").catch(() => null);
    $("#userBtn").textContent = (user?.title || user?.username || "U").slice(0, 1).toUpperCase();
    renderPills();
    route();
  } catch (e) {
    view.innerHTML = `<div class="center"><div><p>${esc(e.message)}</p><button class="btn" onclick="start()">Try again</button> <button class="btn alt" onclick="signOut()">Sign out</button></div></div>`;
  }
}

function renderPills() {
  const here = location.hash || "#home";
  const pill = (go, t) => `<button class="pill ${here === go ? "on" : ""}" data-go="${go}">${esc(t)}</button>`;
  $("#pills").innerHTML = (server ? [pill("#home", "Home")].concat(libraries.map(l => pill("#lib/" + l.key, l.title))) : [])
    .concat(hub ? hub.live.map(p => pill("#live/" + p.id, hub.live.length > 1 ? "📺 " + p.name : "📺 Live TV")) : [])
    .concat(server || hub ? [pill("#discover", "🔥 Discover")] : [])
    .concat(hub && hub.requests ? [pill("#request", "➕ Request")] : []).join("");
}

function card(m, wide = false) {
  const title = m.type === "episode" ? m.grandparentTitle : m.title;
  const sub = m.type === "episode" ? `S${m.parentIndex} · E${m.index} · ${m.title}` : (m.year || "");
  const art = wide ? img(m.type === "episode" ? m.thumb : (m.art || m.thumb), 480, 270) : img(m.type === "episode" ? (m.grandparentThumb || m.thumb) : m.thumb);
  const pct = m.viewOffset && m.duration ? Math.min(100, m.viewOffset / m.duration * 100) : 0;
  return `<button class="card ${wide ? "wide" : ""}" data-key="${esc(m.ratingKey)}" data-type="${esc(m.type)}" data-resume="${wide ? 1 : 0}">
    <div class="art" style="background-image:url('${art}')">${pct ? `<div class="bar"><i style="width:${pct}%"></i></div>` : ""}</div>
    <div class="t">${esc(title)}</div><div class="s">${esc(sub)}</div></button>`;
}
function row(title, items, wide = false) {
  if (!items || !items.length) return "";
  return `<section class="row"><h2>${esc(title)}</h2><div class="strip">${items.map(m => card(m, wide)).join("")}</div></section>`;
}

async function home() {
  view.innerHTML = `<div class="center"><p>Loading…</p></div>`;
  const [deck, hubs] = await Promise.all([pms("/library/onDeck?X-Plex-Container-Size=30").catch(() => ({})), pms("/hubs?count=20").catch(() => ({}))]);
  const featured = (hubs.Hub || []).flatMap(h => h.Metadata || []).filter(m => m.art && (m.type === "movie" || m.type === "show"))[0];
  let html = "";
  if (featured) html += `<section class="hero" style="background-image:url('${img(featured.art, 1600, 900)}')"><div>
      <div class="kicker">${featured.type === "show" ? "S E R I E S" : "F I L M"}</div><h1>${esc(featured.title)}</h1>
      <div class="meta">${esc([featured.year, featured.contentRating].filter(Boolean).join("  ·  "))}</div>
      <p class="summary">${esc(featured.summary || "")}</p>
      <div class="actions"><button class="btn" data-play="${esc(featured.ratingKey)}">▶ Play</button><button class="btn alt" data-key="${esc(featured.ratingKey)}">ⓘ More info</button></div></div></section>`;
  html += row("Continue Watching", deck.Metadata, true);
  for (const h of hubs.Hub || []) if ((h.Metadata || []).length && h.hubIdentifier !== "home.continue") html += row(h.title, h.Metadata);
  view.innerHTML = html || `<div class="center"><p>Nothing here yet.</p></div>`;
  focusFirst();
}

async function library(key) {
  const lib = libraries.find(l => String(l.key) === String(key));
  view.innerHTML = `<section class="row"><h2>${esc(lib?.title || "Library")}</h2></section><div class="grid" id="grid"></div><div class="center" id="more"></div>`;
  let start = 0, total = 1;
  const grid = $("#grid");
  async function page() {
    if (start >= total) return;
    const c = await pms(`/library/sections/${key}/all?sort=titleSort&X-Plex-Container-Start=${start}&X-Plex-Container-Size=60`);
    total = c.totalSize ?? c.size ?? 0;
    grid.insertAdjacentHTML("beforeend", (c.Metadata || []).map(m => card(m)).join(""));
    start += (c.Metadata || []).length;
    if (start === (c.Metadata || []).length) focusFirst();
  }
  await page();
  const io = new IntersectionObserver(e => { if (e[0].isIntersecting) page(); });
  io.observe($("#more"));
}

async function detail(key) {
  view.innerHTML = `<div class="center"><p>Loading…</p></div>`;
  const m = ((await pms("/library/metadata/" + key)).Metadata || [])[0];
  if (!m) { view.innerHTML = `<div class="center"><p>Not found.</p></div>`; return; }
  let html = `<section class="hero" style="background-image:url('${img(m.art || m.thumb, 1600, 900)}');min-height:40vh"></section>
    <div class="detail"><img alt="" src="${img(m.thumb)}"><div class="info">
    <h1>${esc(m.type === "episode" ? m.grandparentTitle + " · " + m.title : m.title)}</h1>
    <div class="meta">${esc([m.year, m.contentRating, m.duration ? Math.round(m.duration / 60000) + " min" : "", (m.Genre || []).map(g => g.tag).slice(0, 3).join(", ")].filter(Boolean).join("  ·  "))}</div>
    <p>${esc(m.summary || "")}</p><div class="actions">`;
  if (m.type !== "show") html += `<button class="btn" data-play="${esc(m.ratingKey)}">▶ ${m.viewOffset ? "Resume" : "Play"}</button>` +
    (m.viewOffset ? `<button class="btn alt" data-play="${esc(m.ratingKey)}" data-from="0">Start over</button>` : "");
  html += `</div></div></div>`;
  if (m.type === "show" || m.type === "season") {
    const kids = (await pms(`/library/metadata/${key}/${m.type === "show" ? "allLeaves" : "children"}`)).Metadata || [];
    html += `<section class="row"><h2>Episodes</h2></section>` + kids.map(e => `<button class="ep" data-play="${esc(e.ratingKey)}">
      <img alt="" src="${img(e.thumb, 320, 180)}"><div><b>S${e.parentIndex} · E${e.index} · ${esc(e.title)}</b>
      <div class="meta">${e.viewCount ? "✓ Watched" : (e.viewOffset ? "In progress" : "")}</div><div class="summary">${esc(e.summary || "")}</div></div></button>`).join("");
  }
  view.innerHTML = html;
  focusFirst();
}

async function search() {
  view.innerHTML = `<input type="search" id="q" placeholder="Search your Plex" autofocus><div id="results"></div>`;
  const q = $("#q"); q.focus();
  let t;
  q.addEventListener("input", () => {
    clearTimeout(t);
    t = setTimeout(async () => {
      if (q.value.trim().length < 2) return;
      const c = await pms("/hubs/search?limit=30&query=" + encodeURIComponent(q.value.trim()));
      $("#results").innerHTML = (c.Hub || []).filter(h => (h.Metadata || []).length && ["movie", "show", "episode"].includes(h.type))
        .map(h => row(h.title, h.Metadata)).join("") || `<div class="center"><p>Nothing found.</p></div>`;
    }, 350);
  });
}

// ---------------------------------------------------------------- Playing (Plex converts it for the browser)

let hls = null, timeline = null, playingKey = null;
async function play(key, fromStart = false) {
  const m = ((await pms("/library/metadata/" + key)).Metadata || [])[0];
  if (!m) return;
  const offset = fromStart ? 0 : Math.floor((m.viewOffset || 0) / 1000);
  const session = (crypto.randomUUID ? crypto.randomUUID() : String(Math.random()).slice(2));
  const q = new URLSearchParams({ path: "/library/metadata/" + key, protocol: "hls", directPlay: 0, directStream: 1, fastSeek: 1,
    mediaIndex: 0, partIndex: 0, offset, session, "X-Plex-Session-Identifier": session, "X-Plex-Token": server.token,
    "X-Plex-Client-Identifier": clientId, "X-Plex-Product": PRODUCT, "X-Plex-Platform": "Chrome", videoQuality: 100, maxVideoBitrate: 20000 });
  const src = server.uri + "/video/:/transcode/universal/start.m3u8?" + q.toString();
  const v = $("#video");
  $("#player").hidden = false;
  playingKey = key;
  if (v.canPlayType("application/vnd.apple.mpegurl")) v.src = src;           // Safari / Apple devices
  else if (window.Hls && Hls.isSupported()) { hls = new Hls(); hls.loadSource(src); hls.attachMedia(v); }
  else { toast("This browser can't play video streams."); return; }
  v.play().catch(() => {});
  v.focus();
  // Tell Plex where you are (Continue Watching on every device).
  clearInterval(timeline);
  timeline = setInterval(() => {
    const state = v.paused ? "paused" : "playing";
    fetch(server.uri + `/:/timeline?ratingKey=${key}&key=/library/metadata/${key}&state=${state}&time=${Math.floor((offset + v.currentTime) * 1000)}&duration=${m.duration || 0}&X-Plex-Token=${encodeURIComponent(server.token)}`,
      { headers: plexHeaders(server.token) }).catch(() => {});
  }, 10000);
}
function closePlayer() {
  const v = $("#video"); v.pause();
  if (hls) { hls.destroy(); hls = null; }
  if (ts) { ts.destroy(); ts = null; }
  v.removeAttribute("src"); v.load();
  clearInterval(timeline);
  $("#player").hidden = true;
  playingKey = null;
}

// ---------------------------------------------------------------- Navigation (mouse, touch and TV remote arrows)

function route() {
  renderPills();
  const h = location.hash || "#home";
  window.scrollTo(0, 0);
  const done = p => p.catch(e => { view.innerHTML = `<div class="center"><p>${esc(e.message)}</p></div>`; });
  if (h.startsWith("#lib/")) return done(library(h.slice(5)));
  if (h.startsWith("#item/")) return done(detail(h.slice(6)));
  if (h === "#search") return done(search());
  if (h.startsWith("#live/")) return done(liveTv(decodeURIComponent(h.slice(6))));
  if (h === "#request" && hub) return done(requestPage());
  if (h === "#discover") return done(discoverHome());
  if (h.startsWith("#discover/")) return done(discoverList(h.slice(10)));
  if (!server) return;
  return done(home());
}
window.addEventListener("hashchange", () => ((token && server) || hub) && route());

document.addEventListener("click", e => {
  const el = e.target.closest("[data-go],[data-key],[data-play]");
  if (!el) return;
  if (el.dataset.go) location.hash = el.dataset.go;
  else if (el.dataset.play) play(el.dataset.play, el.dataset.from === "0");
  else if (el.dataset.key) {
    if (el.dataset.resume === "1" && el.dataset.type !== "show") play(el.dataset.key);
    else location.hash = "#item/" + el.dataset.key;
  }
});
$("#searchBtn").onclick = () => location.hash = "#search";
$("#userBtn").onclick = () => { if (hub) return toast("This is " + hub.name + "'s TV Hub: no sign-in needed."); if (confirm("Sign out of Plex on this browser?")) signOut(); };
$("#closePlayer").onclick = closePlayer;

function focusables() { return [...document.querySelectorAll("button:not([hidden]),a[href],input")].filter(el => el.offsetParent !== null && !el.closest("[hidden]")); }
function focusFirst() { if (matchMedia("(hover: none)").matches) return; const f = view.querySelector(".btn,.card,.ep"); if (f) f.focus({ preventScroll: true }); }

// Arrow keys move to the nearest button in that direction (TV remotes on Samsung, LG and other TV browsers).
document.addEventListener("keydown", e => {
  if (!$("#player").hidden) {
    if (e.key === "Escape" || e.key === "Backspace" || e.keyCode === 10009 || e.keyCode === 461) { e.preventDefault(); closePlayer(); }
    return;
  }
  if ((e.keyCode === 10009 || e.keyCode === 461 || e.key === "Escape") && location.hash && location.hash !== "#home") { e.preventDefault(); history.back(); return; }
  const dirs = { ArrowLeft: [-1, 0], ArrowRight: [1, 0], ArrowUp: [0, -1], ArrowDown: [0, 1] };
  const d = dirs[e.key];
  if (!d || (document.activeElement?.tagName === "INPUT" && d[1] === 0)) return;
  const cur = document.activeElement && document.activeElement !== document.body ? document.activeElement : null;
  if (!cur) { focusFirst(); e.preventDefault(); return; }
  const a = cur.getBoundingClientRect(), ax = a.left + a.width / 2, ay = a.top + a.height / 2;
  let best = null, bestScore = Infinity;
  for (const el of focusables()) {
    if (el === cur) continue;
    const b = el.getBoundingClientRect(), bx = b.left + b.width / 2, by = b.top + b.height / 2;
    const dx = bx - ax, dy = by - ay;
    if (d[0] && Math.sign(dx) !== d[0]) continue;
    if (d[1] && Math.sign(dy) !== d[1]) continue;
    const main = d[0] ? Math.abs(dx) : Math.abs(dy), cross = d[0] ? Math.abs(dy) : Math.abs(dx);
    const score = main + cross * 2.5;
    if (score < bestScore) { bestScore = score; best = el; }
  }
  if (best) { e.preventDefault(); best.focus({ preventScroll: true }); best.scrollIntoView({ block: "nearest", inline: "nearest", behavior: "smooth" }); }
});

start();
