// TV Hub for Windows: the PC screens. Everything goes through the hub on this PC (/api, admin only).
"use strict";
const ADMIN = location.hash.slice(1) || sessionStorage.getItem("admin") || "";
sessionStorage.setItem("admin", ADMIN); history.replaceState(null, "", location.pathname);
const $ = (s, el = document) => el.querySelector(s);
const view = $("#view");
const esc = (s) => String(s ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
function toast(m) { const t = $("#toast"); t.textContent = m; t.hidden = false; clearTimeout(toast.t); toast.t = setTimeout(() => (t.hidden = true), 4200); }
async function api(path, opts = {}) {
  const r = await fetch("/api" + path, { ...opts, headers: { "X-Admin": ADMIN, "Content-Type": "application/json", ...(opts.headers || {}) },
    body: opts.body && typeof opts.body !== "string" ? JSON.stringify(opts.body) : opts.body });
  const ct = r.headers.get("content-type") || "";
  const data = ct.includes("json") ? await r.json() : await r.text();
  if (!r.ok) throw new Error((data && data.error) || "Error " + r.status);
  return data;
}
const post = (p, body) => api(p, { method: "POST", body });
const rawUrl = (p) => `/api/raw?path=${encodeURIComponent(p)}&admin=${ADMIN}`;
const ago = (t) => { if (!t) return "never"; const s = (Date.now() - t) / 1000; return s < 90 ? "just now" : s < 5400 ? Math.round(s / 60) + " min ago" : s < 129600 ? Math.round(s / 3600) + " h ago" : Math.round(s / 86400) + " days ago"; };
const size = (n) => n > 1e9 ? (n / 1e9).toFixed(1) + " GB" : n > 1e6 ? (n / 1e6).toFixed(0) + " MB" : n > 1e3 ? (n / 1e3).toFixed(0) + " KB" : n + " B";
let cfg = {};
async function loadCfg() { cfg = await api("/config"); $("#hubinfo").innerHTML = `Hub: <b>${esc(cfg.lanIp)}:${cfg.port}</b><br>TVs: Settings › PC hub`; }
const field = (k, label, type = "text", ph = "") => `<label class="f">${esc(label)}<input data-k="${k}" type="${type}" value="${esc(cfg[k] ?? "")}" placeholder="${esc(ph)}"></label>`;
const pick = (k, label, opts, def) => `<label class="f">${esc(label)}<select data-k="${k}">${opts.map(([v, t]) => `<option value="${v}" ${String(cfg[k] ?? def) === v ? "selected" : ""}>${esc(t)}</option>`).join("")}</select></label>`;
const check = (k, label, def = false) => `<label class="tog"><input type="checkbox" data-k="${k}" ${(cfg[k] ?? def) ? "checked" : ""}> ${esc(label)}</label>`;
async function saveFields(root) {
  const o = {};
  root.querySelectorAll("[data-k]").forEach((el) => { o[el.dataset.k] = el.type === "checkbox" ? el.checked : el.type === "number" ? +el.value : el.value.trim(); });
  await post("/config", o); await loadCfg(); toast("Saved");
}

// ---------------------------------------------------------------------------------------------- player
let hls = null, ts = null, fsr = null;
function play(url, title) {
  const v = $("#video");
  stopPlayer(true);
  $("#player").hidden = false; $("#ptitle").textContent = title || "";
  if (/\.m3u8(\?|$)/i.test(url) && window.Hls && Hls.isSupported()) { hls = new Hls(); hls.loadSource(url); hls.attachMedia(v); }
  else if (/\.ts(\?|$)|\/live\/|:\d+\/[^.]+$/i.test(url) && window.mpegts && mpegts.isSupported()) { ts = mpegts.createPlayer({ type: "mpegts", isLive: true, url }); ts.attachMediaElement(v); ts.load(); }
  else v.src = url;
  v.play().catch(() => {});
  $("#fsrOn").checked = localStorage.getItem("fsr") === "1";
  setFsr();
}
function setFsr() {
  const on = $("#fsrOn").checked; localStorage.setItem("fsr", on ? "1" : "0");
  try { if (!fsr) fsr = new Fsr($("#video"), $("#fsr")); fsr.sharp = +(cfg.fsrSharp ?? 0.25); on ? fsr.start() : fsr.stop(); }
  catch (e) { toast("FSR isn't available: " + e.message); }
}
function stopPlayer(keep) {
  const v = $("#video"); if (hls) { hls.destroy(); hls = null; } if (ts) { ts.destroy(); ts = null; }
  v.pause(); v.removeAttribute("src"); v.load(); if (fsr) fsr.stop(); if (!keep) $("#player").hidden = true;
}
$("#pclose").onclick = () => stopPlayer();
$("#fsrOn").onchange = setFsr;
document.addEventListener("keydown", (e) => { if (e.key === "Escape" && !$("#player").hidden) stopPlayer(); });

// ---------------------------------------------------------------------------------------------- pages
const PAGES = {
  home: ["🏠", "Home", home], watch: ["🎬", "Watch (Plex)", watch], live: ["📺", "Live TV", live], files: ["📁", "PC folders", files],
  sports: ["🏟", "Sports", sports], assistant: ["✨", "Assistant", assistant], requests: ["➕", "Requests", requests],
  dubbing: ["🗣", "Dubbing", dubbing], video: ["🖥", "Video & upscaling", video], playlists: ["📝", "Playlists", playlists],
  devices: ["📱", "TVs & backups", devicesPage], ring: ["🔔", "Doorbell", ringPage], servers: ["🧩", "Servers", servers], ai: ["🔑", "AI & keys", aiPage],
  settings: ["⚙", "Settings", settingsPage],
};
function menuOrder() {
  const saved = (cfg.menu || []).filter((k) => PAGES[k]);
  return [...saved, ...Object.keys(PAGES).filter((k) => !saved.includes(k))].filter((k) => !(cfg.menuHidden || []).includes(k) || k === "settings");
}
function nav() {
  $("#nav").innerHTML = menuOrder().map((k) => `<a data-p="${k}" tabindex="0">${PAGES[k][0]} <span>${esc(PAGES[k][1])}</span></a>`).join("");
  $("#nav").querySelectorAll("a").forEach((a) => (a.onclick = () => go(a.dataset.p), a.onkeydown = (e) => e.key === "Enter" && go(a.dataset.p)));
}
let current = null, timer = null;
async function go(p) {
  current = p; clearInterval(timer);
  $("#nav").querySelectorAll("a").forEach((a) => a.classList.toggle("on", a.dataset.p === p));
  view.innerHTML = `<p class="meta">Loading…</p>`;
  try { await PAGES[p][2](); } catch (e) { view.innerHTML = `<h1>${esc(PAGES[p][1])}</h1><p class="meta">${esc(e.message)}</p>`; }
}

async function home() {
  const [st, devs, dubs] = await Promise.all([api("/servers"), api("/devices"), api("/dubs")]);
  const k = (name, on, note) => `<div class="card"><div class="row between"><h3>${esc(name)}</h3><span class="dot ${on ? "ok" : ""}"></span></div><div class="meta">${note}</div></div>`;
  view.innerHTML = `<h1>TV Hub for Windows</h1>
    <p class="meta">This PC does the AI work, dubbing, translation, sharing, backups and server setup for every TV Hub at home. Keep it running (it sits by the clock).</p>
    <div class="grid" style="margin-top:16px">
      ${k("Claude (AI)", cfg.anthropicKey, cfg.anthropicKey ? "TVs use this PC's key: assistant, sports picks, translation, game help." : "Add your Anthropic key in AI & keys.")}
      ${k("ElevenLabs dubbing", cfg.elevenKey, cfg.elevenKey ? "Original voices, new language." : "Optional: add a key for natural dubs.")}
      ${k("Paired TVs", devs.length, devs.length ? devs.map((d) => esc(d.name) + " · " + ago(d.seen)).join("<br>") : "Pair one in TVs & backups.")}
      ${k("Plex catalog", st && cfg.plexToken, cfg.plexToken ? "Your Plex list for every TV (port 8792)." : "Add Plex in Servers to host the catalog here.")}
      ${Object.entries(st).filter(([, s]) => s.url).map(([, s]) => k(s.name, s.running, esc(s.url))).join("")}
      ${k("Dubbing now", dubs.some((d) => !d.done), dubs.length ? dubs.map((d) => `${esc(d.title || d.lang)} · ${d.engine} · ${Math.round(d.ready / 60)} min ready`).join("<br>") : "Nothing right now.")}
    </div>`;
}

// --- Watch: TV Hub for the web (Plex, Netflix style), inside the app.
async function watch() {
  view.innerHTML = `<div class="row between"><h1>Watch</h1><span class="meta">Turn on NVIDIA RTX Video Super Resolution (or AMD Video Upscale) in your graphics driver: it upscales this player too.</span></div>
    <iframe id="iframe" src="/web/" allow="fullscreen; autoplay"></iframe>`;
}

// --- Live TV from the playlists kept on this PC.
async function live() {
  const lists = await api("/playlists");
  if (!lists.length) { view.innerHTML = `<h1>Live TV</h1><p class="meta">Add a playlist in Playlists first (your M3U address or file).</p>`; return; }
  const id = localStorage.getItem("livePl") || lists[0].id;
  const pl = await api("/playlists/" + encodeURIComponent(id));
  const groups = [...new Set(pl.channels.filter((c) => !c.hidden).map((c) => c.group || "Other"))];
  view.innerHTML = `<div class="row between"><h1>Live TV</h1><div class="row">
      <select id="pl">${lists.map((l) => `<option value="${l.id}" ${l.id === id ? "selected" : ""}>${esc(l.name)}</option>`).join("")}</select>
      <input id="q" placeholder="Search channels"></div></div>
    <div class="row" style="align-items:flex-start;margin-top:12px">
      <div class="card chlist" style="width:240px">${groups.map((g) => `<div><a class="btn small" style="margin:2px 0;display:block;text-align:left" data-g="${esc(g)}">${esc(g)}</a></div>`).join("")}</div>
      <div class="card chlist" style="flex:1" id="chs"></div></div>`;
  const show = (filter) => {
    const list = pl.channels.filter((c) => !c.hidden && filter(c)).slice(0, 600);
    $("#chs").innerHTML = `<table>${list.map((c, i) => `<tr class="click" data-i="${pl.channels.indexOf(c)}"><td style="width:46px">${c.logo ? `<img src="${esc(c.logo)}" style="width:40px;height:28px;object-fit:contain" loading="lazy">` : ""}</td><td>${esc(c.name)}<div class="meta">${esc(c.group)}</div></td></tr>`).join("")}</table>`;
    $("#chs").querySelectorAll("tr").forEach((tr) => (tr.onclick = () => { const c = pl.channels[+tr.dataset.i]; play(c.url, c.name); }));
  };
  show((c) => (c.group || "Other") === groups[0]);
  view.querySelectorAll("[data-g]").forEach((a) => (a.onclick = () => show((c) => (c.group || "Other") === a.dataset.g)));
  $("#q").oninput = (e) => { const q = e.target.value.toLowerCase(); if (q.length > 1) show((c) => c.name.toLowerCase().includes(q)); };
  $("#pl").onchange = (e) => { localStorage.setItem("livePl", e.target.value); live(); };
}

// --- PC folders: browse, play, share with TVs, enhance.
let here = null;
async function files() {
  const [roots, drives] = await Promise.all([api("/files/roots"), api("/files/drives")]);
  const shares = await api("/files/shares").catch(() => []);
  const shared = (p) => roots.some((r) => r.path === p);
  let list = [];
  if (here) list = await api("/files/list?path=" + encodeURIComponent(here)).catch((e) => { toast(e.message); return []; });
  view.innerHTML = `<h1>PC folders</h1><p class="meta">Folders you share here show up on every paired TV (Files › PC). Network shares from other computers work too.</p>
    <div class="row" style="margin:10px 0">${drives.map((d) => `<button class="btn small" data-go="${esc(d)}">${esc(d)}</button>`).join("")}
      ${shares.map((s) => `<button class="btn small" data-go="${esc(s.path)}">🔗 ${esc(s.name)}</button>`).join("")}
      <input id="unc" placeholder="\\\\computer or \\\\computer\\share" style="width:240px"><button class="btn small" id="uncGo">Open</button></div>
    <div class="card"><h3>Shared with TVs</h3>${roots.length ? roots.map((r, i) => `<div class="row between"><a class="btn small" data-go="${esc(r.path)}">${esc(r.name)}</a><span class="meta">${esc(r.path)}</span><button class="btn small danger" data-unshare="${i}">Stop sharing</button></div>`).join("") : `<p class="meta">Nothing yet.</p>`}</div>
    ${here ? `<h2>${esc(here)}</h2><div class="row"><button class="btn small" id="up">⬆ Up</button>
      <button class="btn small ${shared(here) ? "" : "primary"}" id="share">${shared(here) ? "Shared" : "Share this folder with TVs"}</button>
      <button class="btn small" id="openEx">Open in Explorer</button></div>
      <table style="margin-top:8px">${list.map((f, i) => `<tr class="click" data-i="${i}"><td>${f.dir ? "📁" : f.kind === "video" ? "🎞" : f.kind === "audio" ? "🎵" : f.kind === "image" ? "🖼" : f.kind === "game" ? "🎮" : "📄"} ${esc(f.name)}</td>
        <td class="meta">${f.dir ? "" : size(f.size)}</td><td>${f.kind === "video" ? `<button class="btn small" data-enh="${i}">✨ Enhance</button>` : ""}</td></tr>`).join("")}</table>` : ""}`;
  view.querySelectorAll("[data-go]").forEach((b) => (b.onclick = () => { here = b.dataset.go; files(); }));
  $("#uncGo").onclick = async () => { const v = $("#unc").value.trim(); if (!v) return; const host = /^\\\\([^\\]+)$/.exec(v); if (host) { const s = await api("/files/shares?host=" + encodeURIComponent(host[1])); if (!s.length) return toast("No shares found (sign in to that computer in Explorer once)."); here = s[0].path; } else here = v; files(); };
  view.querySelectorAll("[data-unshare]").forEach((b) => (b.onclick = async () => { roots.splice(+b.dataset.unshare, 1); await post("/files/roots", { folders: roots }); files(); }));
  if (!here) return;
  $("#up").onclick = () => { const p = here.replace(/[\\/][^\\/]+[\\/]?$/, ""); here = p && p !== here ? (p.endsWith(":") ? p + "\\" : p) : null; files(); };
  $("#openEx").onclick = () => window.desktop && desktop.openPath(here);
  $("#share").onclick = async () => { if (shared(here)) return; const name = prompt("Name on the TVs", here.split(/[\\/]/).filter(Boolean).pop() || here); if (!name) return; roots.push({ name, path: here }); await post("/files/roots", { folders: roots }); toast("Shared with your TVs"); files(); };
  view.querySelectorAll("tr[data-i]").forEach((tr) => (tr.onclick = (e) => {
    if (e.target.dataset.enh) return;
    const f = list[+tr.dataset.i];
    if (f.dir) { here = f.path; files(); } else if (["video", "audio"].includes(f.kind)) play(rawUrl(f.path), f.name); else window.desktop && desktop.openPath(f.path);
  }));
  view.querySelectorAll("[data-enh]").forEach((b) => (b.onclick = () => enhanceDialog(list[+b.dataset.enh].path)));
}
async function enhanceDialog(p) {
  const scale = prompt("AI upscale: 1 = none, 2 = double, 4 = quadruple (Real-ESRGAN)", "2"); if (scale === null) return;
  const frames = prompt("AI frame generation: 1 = none, 2 = double the frame rate (RIFE)", "1"); if (frames === null) return;
  await post("/enhance", { path: p, scale: +scale, frames: +frames });
  toast("Started: see Video & upscaling for progress. A new file '(Enhanced)' appears next to the original.");
}

// --- Sports scores (ESPN), live first.
const LEAGUES = [["football/nfl", "NFL"], ["football/college-football", "College Football"], ["basketball/nba", "NBA"], ["basketball/wnba", "WNBA"],
  ["basketball/mens-college-basketball", "NCAA Men"], ["baseball/mlb", "MLB"], ["hockey/nhl", "NHL"], ["soccer/usa.1", "MLS"], ["soccer/eng.1", "Premier League"],
  ["soccer/esp.1", "LaLiga"], ["soccer/mex.1", "Liga MX"], ["soccer/uefa.champions", "Champions League"], ["mma/ufc", "UFC"], ["racing/f1", "F1"]];
async function sports() {
  view.innerHTML = `<h1>Sports</h1><p class="meta">Live first; refreshes every 30 seconds.</p><div id="sp" class="grid" style="margin-top:12px"></div>`;
  const load = async () => {
    const all = (await Promise.all(LEAGUES.map(async ([p, name]) => {
      try { const o = await (await fetch(`https://site.api.espn.com/apis/site/v2/sports/${p}/scoreboard`)).json(); return (o.events || []).map((e) => ({ e, name })); } catch (_) { return []; }
    }))).flat();
    const rank = (x) => ({ in: 0, pre: 1, post: 2 }[x.e.status.type.state] ?? 3);
    all.sort((a, b) => rank(a) - rank(b) || new Date(a.e.date) - new Date(b.e.date));
    if (current !== "sports") return;
    $("#sp").innerHTML = all.slice(0, 120).map(({ e, name }) => {
      const c = e.competitions[0], st = e.status.type;
      return `<div class="card"><div class="row between"><span class="pill ${st.state === "in" ? "live" : ""}">${esc(name)} · ${esc(st.state === "pre" ? new Date(e.date).toLocaleString([], { weekday: "short", hour: "numeric", minute: "2-digit" }) : st.shortDetail)}</span>
        <span class="meta">${esc((c.broadcasts || []).flatMap((b) => b.names || []).join(", "))}</span></div>
        <div class="score" style="margin-top:8px">${(c.competitors || []).map((t) => `<img src="${esc(t.team?.logo || "")}" alt=""><span>${esc(t.team?.displayName || t.athlete?.displayName || "")}</span><b>${esc(t.score ?? "")}</b>`).join("")}</div></div>`;
    }).join("") || `<p class="meta">No games found.</p>`;
  };
  await load(); timer = setInterval(load, 30000);
}

// --- Assistant (Claude on this PC).
let chat = [];
async function assistant() {
  view.innerHTML = `<h1>Assistant</h1><p class="meta">Ask anything: set up servers, request a movie, change a TV's settings, explain a plot, fix a stream.</p>
    <div class="chat" id="chat"></div><div class="row" style="margin-top:12px;max-width:860px"><textarea id="ask" rows="2" style="flex:1" placeholder="Ask TV Hub…"></textarea><button class="btn primary" id="send">Send</button></div>`;
  const draw = () => { $("#chat").innerHTML = chat.filter((m) => typeof m.content === "string" || m.shown).map((m) => `<div class="msg ${m.role === "user" ? "me" : ""}">${esc(m.shown || m.content)}</div>`).join(""); };
  let wire = [];
  draw();
  const send = async () => {
    const q = $("#ask").value.trim(); if (!q) return; $("#ask").value = "";
    chat.push({ role: "user", content: q }); wire.push({ role: "user", content: q }); draw();
    chat.push({ role: "assistant", content: "…" }); draw();
    try { const r = await post("/assistant", { messages: wire }); wire = r.messages; chat[chat.length - 1] = { role: "assistant", content: r.text }; }
    catch (e) { chat[chat.length - 1] = { role: "assistant", content: e.message }; }
    draw();
  };
  $("#send").onclick = send; $("#ask").onkeydown = (e) => { if (e.key === "Enter" && !e.shiftKey) { e.preventDefault(); send(); } };
}

// --- Requests straight to Radarr / Sonarr.
async function requests() {
  view.innerHTML = `<h1>Requests</h1><p class="meta">Goes straight to Radarr (movies) or Sonarr (shows); NZBGet downloads; Plex picks it up. TVs can request too.</p>
    <div class="row" style="margin:12px 0"><select id="rt"><option value="movie">Movie</option><option value="show">Show</option></select>
    <input id="rq" placeholder="Title" style="width:300px"><input id="ry" placeholder="Year" style="width:80px"><button class="btn primary" id="rgo">Request</button></div>
    <h2>Downloading</h2><div id="queue" class="meta">…</div>`;
  $("#rgo").onclick = async () => { try { const r = await post("/request", { type: $("#rt").value, title: $("#rq").value, year: +$("#ry").value || undefined }); toast(`${r.title || ""} ${r.status}`); } catch (e) { toast(e.message); } };
  const q = async () => { const list = await api("/queue").catch(() => []); if (current !== "requests") return;
    $("#queue").innerHTML = list.length ? `<table>${list.map((x) => `<tr><td>${esc(x.title)}</td><td>${esc(x.status)}</td><td>${x.size ? Math.round(100 - (x.left / x.size) * 100) + "%" : ""}</td><td class="meta">${esc(x.eta || "")}</td></tr>`).join("")}</table>` : "Nothing downloading."; };
  await q(); timer = setInterval(q, 10000);
}

// --- Dubbing jobs and "dub ahead".
async function dubbing() {
  const used = cfg.elevenMinutes || {};
  view.innerHTML = `<h1>Dubbing</h1><p class="meta">TVs dub as you watch (Settings › Player › AI dub). Here you can dub ahead, so it's ready, and see what's running. Finished pieces are kept: watching again costs nothing.</p>
    <div class="card" style="max-width:760px;margin-top:12px"><h3>Dub ahead</h3>
      <label class="f">Video: a Plex stream link (with your Plex sign-in) or pick a file on this PC<div class="row"><input id="du" style="flex:1"><button class="btn small" id="dpick">Pick a file</button></div></label>
      <div class="row"><label class="f">Language<select id="dl">${[...new Set([...(cfg.dubLangs?.elevenlabs || []), ...(cfg.dubLangs?.local || [])])].map((l) => `<option>${l}</option>`).join("")}</select></label>
      <label class="f">Engine<select id="de"><option value="auto">Automatic</option><option value="elevenlabs">ElevenLabs (original voices)</option><option value="local">This PC (free voices)</option></select></label>
      <label class="f">Name<input id="dt"></label><button class="btn primary" id="dgo">Start</button></div></div>
    <p class="meta">ElevenLabs used: ${Object.entries(used).map(([m, n]) => `${m}: ${Math.round(n)} min`).join(" · ") || "nothing yet"}</p>
    <h2>Jobs</h2><div id="dj"></div>`;
  $("#dpick").onclick = async () => { const f = window.desktop && (await desktop.pickFile([{ name: "Video", extensions: ["mkv", "mp4", "avi", "mov", "m4v", "ts"] }])); if (f) { $("#du").value = `http://127.0.0.1:${cfg.port}/files/raw?path=${encodeURIComponent(f)}&t=${ADMIN}`; $("#dt").value = f.split(/[\\/]/).pop(); } };
  $("#dgo").onclick = async () => { try { await post("/dubs", { url: $("#du").value.trim(), lang: $("#dl").value, engine: $("#de").value, title: $("#dt").value }); toast("Dubbing started"); } catch (e) { toast(e.message); } };
  const q = async () => { const list = await api("/dubs"); if (current !== "dubbing") return;
    $("#dj").innerHTML = list.length ? `<table>${list.map((d) => `<tr><td>${esc(d.title || "Video")}</td><td>${d.lang}</td><td>${d.engine}</td><td>${Math.round(d.ready / 60)} min ready${d.progress ? " · " + Math.round(d.progress * 100) + "%" : ""}</td><td class="meta">${d.error ? "⚠ " + esc(d.error) : d.done ? "Done" : "Working"}</td></tr>`).join("")}</table>` : `<p class="meta">None.</p>`; };
  await q(); timer = setInterval(q, 5000);
}

// --- Video & upscaling.
async function video() {
  const gpus = window.desktop ? await desktop.gpu() : [];
  const jobs = await api("/enhance");
  view.innerHTML = `<h1>Video & upscaling</h1>
    <div class="grid" style="margin-top:12px">
    <div class="card"><h3>While you watch (real time)</h3><p class="meta">Graphics: ${esc(gpus.join(", ") || "unknown")}</p>
      <p><b>NVIDIA RTX:</b> NVIDIA App › System › Video › <i>RTX Video Super Resolution</i> and <i>RTX Video HDR</i> on. It's NVIDIA's AI upscaler for video (DLSS's sibling for video) and works in this app's players.</p>
      <p><b>AMD:</b> Adrenalin › Graphics › <i>Video Upscale</i> on. <b>Intel Arc:</b> Arc Control › Video Super Resolution.</p>
      <p><b>Any GPU:</b> the FSR 1 switch in the player (AMD's open upscaler, the same one TV Hub uses on Android).</p>
      ${field("fsrSharp", "FSR sharpness (0 = sharpest, 2 = softest)", "number")}
      <button class="btn" id="vsave">Save</button></div>
    <div class="card"><h3>Make an enhanced copy (AI)</h3>
      <p>In PC folders, press ✨ Enhance on a video: <b>Real-ESRGAN</b> upscales 2× or 4× and <b>RIFE</b> generates in-between frames (24 → 48 fps, 30 → 60), on any GPU through Vulkan. The copy is saved next to the original, so Plex shows it as another version.</p>
      <p class="meta">Slow: roughly real time to several times longer than the video on a fast GPU. Best for old shows, anime and home videos.</p></div>
    <div class="card"><h3>Games</h3><p>DLSS, FSR 3/4 and frame generation run inside PC games that include them. Stream those games to your TV with Apollo + Moonlight (Servers): the TV gets the finished, upscaled picture. For games without frame generation, NVIDIA Smooth Motion (RTX 40/50) or AMD Fluid Motion Frames (AFMF) add it from the driver.</p></div>
    </div><h2>Enhance jobs</h2><div id="ej"></div>`;
  $("#vsave").onclick = () => saveFields(view);
  const q = async () => { const list = await api("/enhance"); if (current !== "video") return;
    $("#ej").innerHTML = list.length ? `<table>${list.map((j) => `<tr><td>${esc(j.file.split(/[\\/]/).pop())}</td><td>${j.scale}× · ${j.frames > 1 ? "2× frames" : "same frames"}</td><td style="width:160px"><div class="bar"><i style="width:${Math.round(j.progress * 100)}%"></i></div></td><td class="meta">${esc(j.error || j.status)}</td><td>${j.status !== "Done" && !j.error ? `<button class="btn small" data-stop="${j.id}">Stop</button>` : j.out ? `<button class="btn small" data-play="${esc(j.out)}">Play</button>` : ""}</td></tr>`).join("")}</table>` : `<p class="meta">None.</p>`;
    view.querySelectorAll("[data-stop]").forEach((b) => (b.onclick = () => api("/enhance/" + b.dataset.stop, { method: "DELETE" })));
    view.querySelectorAll("[data-play]").forEach((b) => (b.onclick = () => play(rawUrl(b.dataset.play), "Enhanced"))); };
  await q(); timer = setInterval(q, 4000);
}

// --- Playlists: import, hide, rename, regroup; every TV can use the result.
async function playlists() {
  const lists = await api("/playlists");
  view.innerHTML = `<h1>Playlists</h1><p class="meta">Edit your IPTV playlists here; TVs load the edited version (Playlists on the PC, or the address shown).</p>
    <div class="card" style="max-width:760px;margin-top:12px"><h3>Add or refresh</h3>
      <div class="row"><input id="pn" placeholder="Name"><input id="pu" placeholder="M3U address" style="flex:1"><button class="btn small" id="pf">File…</button></div>
      <div class="row" style="margin-top:6px"><input id="pe" placeholder="Guide (XMLTV) address, optional" style="flex:1"><button class="btn primary" id="pgo">Import</button></div></div>
    <h2>Your playlists</h2>${lists.map((l) => `<div class="card" style="margin-bottom:8px"><div class="row between"><div><h3>${esc(l.name)}</h3><span class="meta">${l.count} channels · TV address: http://${esc(cfg.lanIp)}:${cfg.port}/playlist/${esc(l.id)}.m3u</span></div>
      <div class="row"><button class="btn small" data-edit="${l.id}">Edit</button><button class="btn small" data-ref="${l.id}" data-n="${esc(l.name)}" data-u="${esc(l.source)}">Refresh</button><button class="btn small danger" data-del="${l.id}">Delete</button></div></div></div>`).join("") || `<p class="meta">None yet.</p>`}
    <div id="ped"></div>`;
  let fileText = null;
  $("#pf").onclick = async () => { const f = window.desktop && (await desktop.pickFile([{ name: "Playlist", extensions: ["m3u", "m3u8"] }])); if (f) { fileText = await (await fetch(rawUrl(f))).text(); $("#pu").value = f; } };
  $("#pgo").onclick = async () => { try { await post("/playlists/import", { name: $("#pn").value || "Playlist", url: fileText ? "" : $("#pu").value, text: fileText, epg: $("#pe").value }); toast("Imported"); playlists(); } catch (e) { toast(e.message); } };
  view.querySelectorAll("[data-del]").forEach((b) => (b.onclick = async () => { if (confirm("Delete this playlist?")) { await api("/playlists/" + b.dataset.del, { method: "DELETE" }); playlists(); } }));
  view.querySelectorAll("[data-ref]").forEach((b) => (b.onclick = async () => { if (!b.dataset.u) return toast("Imported from a file: import it again."); await post("/playlists/import", { name: b.dataset.n, url: b.dataset.u }); toast("Refreshed (your edits were kept)"); playlists(); }));
  view.querySelectorAll("[data-edit]").forEach((b) => (b.onclick = () => editPlaylist(b.dataset.edit)));
}
async function editPlaylist(id) {
  const pl = await api("/playlists/" + id);
  pl.groups = pl.groups || []; pl.hiddenGroups = pl.hiddenGroups || [];
  const all = [...new Set(pl.channels.map((c) => c.group || ""))];
  const order = [...pl.groups.filter((g) => all.includes(g)), ...all.filter((g) => !pl.groups.includes(g))];
  let g = order[0];
  const draw = () => {
    $("#ped").innerHTML = `<h2>Editing ${esc(pl.name)}</h2><div class="row" style="align-items:flex-start">
      <div class="card chlist" style="width:300px"><p class="meta">Groups: ↑↓ to move, 👁 to hide</p>${order.map((x, i) => `<div class="row between"><a class="btn small" data-g="${i}" style="${x === g ? "border-color:var(--accent)" : ""}">${esc(x || "(none)")}</a>
        <span><button class="btn small" data-up="${i}">↑</button><button class="btn small" data-dn="${i}">↓</button><button class="btn small" data-hide="${i}">${pl.hiddenGroups.includes(x) ? "🚫" : "👁"}</button></span></div>`).join("")}</div>
      <div class="card chlist" style="flex:1"><table>${pl.channels.map((c, i) => [c, i]).filter(([c]) => (c.group || "") === g).map(([c, i]) => `<tr><td><input value="${esc(c.name)}" data-name="${i}" style="width:100%"></td>
        <td><input value="${esc(c.group)}" data-grp="${i}" style="width:150px"></td><td><input value="${esc(c.chno || "")}" data-no="${i}" style="width:54px" placeholder="#"></td>
        <td><label class="tog"><input type="checkbox" data-vis="${i}" ${c.hidden ? "" : "checked"}> show</label></td><td><button class="btn small" data-try="${i}">▶</button></td></tr>`).join("")}</table></div></div>
      <div class="row" style="margin-top:10px"><button class="btn primary" id="psave">Save</button></div>`;
    $("#ped").querySelectorAll("[data-g]").forEach((b) => (b.onclick = () => { g = order[+b.dataset.g]; draw(); }));
    $("#ped").querySelectorAll("[data-up]").forEach((b) => (b.onclick = () => { const i = +b.dataset.up; if (i > 0) [order[i - 1], order[i]] = [order[i], order[i - 1]]; draw(); }));
    $("#ped").querySelectorAll("[data-dn]").forEach((b) => (b.onclick = () => { const i = +b.dataset.dn; if (i < order.length - 1) [order[i + 1], order[i]] = [order[i], order[i + 1]]; draw(); }));
    $("#ped").querySelectorAll("[data-hide]").forEach((b) => (b.onclick = () => { const x = order[+b.dataset.hide]; pl.hiddenGroups = pl.hiddenGroups.includes(x) ? pl.hiddenGroups.filter((y) => y !== x) : [...pl.hiddenGroups, x]; draw(); }));
    $("#ped").querySelectorAll("[data-name]").forEach((el) => (el.onchange = () => (pl.channels[+el.dataset.name].name = el.value)));
    $("#ped").querySelectorAll("[data-grp]").forEach((el) => (el.onchange = () => (pl.channels[+el.dataset.grp].group = el.value)));
    $("#ped").querySelectorAll("[data-no]").forEach((el) => (el.onchange = () => (pl.channels[+el.dataset.no].chno = el.value)));
    $("#ped").querySelectorAll("[data-vis]").forEach((el) => (el.onchange = () => (pl.channels[+el.dataset.vis].hidden = !el.checked)));
    $("#ped").querySelectorAll("[data-try]").forEach((el) => (el.onclick = () => { const c = pl.channels[+el.dataset.try]; play(c.url, c.name); }));
    $("#psave").onclick = async () => { pl.groups = order; await api("/playlists/" + id, { method: "PUT", body: pl }); toast("Saved: TVs get it next time they load the playlist"); };
  };
  draw();
}

// --- TVs: pairing, settings, backups.
async function devicesPage() {
  const [devs, backups] = await Promise.all([api("/devices"), api("/backups")]);
  view.innerHTML = `<h1>TVs & backups</h1>
    <div class="grid" style="margin-top:12px"><div class="card"><h3>Pair a TV</h3><p class="meta">On the TV: Settings › PC hub › Pair, then type this PC's address <b>${esc(cfg.lanIp)}</b> (TV Hub usually finds it) and the code.</p>
      <div id="code" class="code">——————</div><button class="btn primary" id="mk">Show a code</button></div></div>
    <h2>Paired TVs</h2><table>${devs.map((d) => `<tr><td><b>${esc(d.name)}</b><div class="meta">${esc(d.model)}</div></td><td class="meta">seen ${ago(d.seen)}${d.pending ? " · changes waiting" : ""}</td>
      <td><button class="btn small" data-set="${d.id}" ${d.hasState ? "" : "disabled"}>Settings & menus</button> <button class="btn small" data-copy="${d.id}">Copy settings from…</button> <button class="btn small danger" data-un="${d.id}">Unpair</button></td></tr>`).join("") || `<tr><td class="meta">None yet.</td></tr>`}</table>
    <h2>Backups on this PC</h2><p class="meta">TVs back up here every day (Settings › PC hub). Restore on any TV: Settings › PC hub › Restore. Backups keep your password protection.</p>
    <table>${backups.slice(0, 60).map((b) => `<tr><td>${esc(b.name)}</td><td>${new Date(b.at).toLocaleString()}</td><td class="meta">${size(b.size)}</td><td><a class="btn small" href="/api/backups/${b.device}/${b.file}?admin=${ADMIN}" download="tvhub-${esc(b.name)}-${b.at}.tvhb">Download</a></td></tr>`).join("") || `<tr><td class="meta">None yet.</td></tr>`}</table><div id="ded"></div>`;
  $("#mk").onclick = async () => { const c = await api("/pair-code"); $("#code").textContent = c.code; };
  view.querySelectorAll("[data-un]").forEach((b) => (b.onclick = async () => { if (confirm("Unpair this TV?")) { await api("/devices/" + b.dataset.un, { method: "DELETE" }); devicesPage(); } }));
  view.querySelectorAll("[data-copy]").forEach((b) => (b.onclick = async () => {
    const others = devs.filter((d) => d.id !== b.dataset.copy && d.hasState); if (!others.length) return toast("No other TV has sent its settings yet.");
    const n = prompt("Copy all settings from:\n" + others.map((d, i) => `${i + 1}. ${d.name}`).join("\n"), "1"); const from = others[+n - 1]; if (!from) return;
    await post(`/devices/${b.dataset.copy}/copy`, { from: from.id }); toast("Copied: the TV applies them within a minute while TV Hub is open.");
  }));
  view.querySelectorAll("[data-set]").forEach((b) => (b.onclick = () => deviceSettings(b.dataset.set, devs.find((d) => d.id === b.dataset.set))));
}
async function deviceSettings(id, dev) {
  const [st, catalog] = await Promise.all([api(`/devices/${id}/state`), api("/settings-catalog")]);
  const prefs = (st && st.prefs && st.prefs.tvhub) || {};
  const changes = {};
  const sections = [...new Set(catalog.map((s) => s.section))];
  const val = (s) => prefs[s.key] ? prefs[s.key].v : undefined;
  const typeOf = (s, v) => s.kind === "switch" ? "b" : (prefs[s.key] && prefs[s.key].t) || (typeof v === "number" ? "i" : "s");
  $("#ded").innerHTML = `<h2>${esc(dev.name)}: settings</h2><p class="meta">Sent ${ago(st.at)}. Changes reach the TV within a minute while TV Hub is open there. Menus and everything else the TV has are under "All values".</p>
    ${sections.map((sec) => `<div class="card" style="margin:8px 0"><h3>${esc(sec)}</h3>${catalog.filter((s) => s.section === sec).map((s, i) => {
      const v = val(s); const k = esc(s.key);
      const input = s.kind === "switch" ? `<input type="checkbox" data-key="${k}" data-t="b" ${v === true || (v === undefined && String(s.default) === "true") ? "checked" : ""}>`
        : s.choices ? `<select data-key="${k}" data-t="s">${Object.entries(s.choices).map(([cv, ct]) => `<option value="${esc(cv)}" ${String(v) === cv ? "selected" : ""}>${esc(ct)}</option>`).join("")}</select>`
        : `<input data-key="${k}" data-t="${typeOf(s, v)}" value="${esc(v ?? "")}" placeholder="${esc(s.default ?? "")}">`;
      return `<div class="row between" style="padding:5px 0;border-bottom:1px solid var(--line)"><div style="max-width:70%"><b>${esc(s.title)}</b><div class="meta">${esc(s.note || "")}</div></div>${input}</div>`;
    }).join("")}</div>`).join("")}
    <details class="card"><summary>All values (${Object.keys(prefs).length})</summary><table>${Object.entries(prefs).sort().map(([k, o]) => `<tr><td class="meta">${esc(k)}</td><td><input data-key="${esc(k)}" data-t="${o.t}" value="${esc(o.t === "set" ? JSON.stringify(o.v) : o.v)}" style="width:100%"></td></tr>`).join("")}</table></details>
    <div class="row" style="margin-top:10px"><button class="btn primary" id="dsave">Send changes to the TV</button></div>`;
  $("#ded").querySelectorAll("[data-key]").forEach((el) => (el.onchange = () => {
    const t = el.dataset.t; let v = el.type === "checkbox" ? el.checked : el.value;
    if (t === "i" || t === "l") v = parseInt(v, 10); else if (t === "f") v = parseFloat(v); else if (t === "b" && typeof v === "string") v = v === "true"; else if (t === "set") { try { v = JSON.parse(v); } catch (_) { return toast("Use a list like [\"a\",\"b\"]"); } }
    changes[el.dataset.key] = { t, v };
  }));
  $("#dsave").onclick = async () => { if (!Object.keys(changes).length) return toast("Nothing changed."); await post(`/devices/${id}/set`, { tvhub: changes }); toast("Sent: applied when the TV checks in"); };
  $("#ded").scrollIntoView({ behavior: "smooth" });
}

// --- Servers.
async function servers() {
  const st = await api("/servers");
  const card = (k, s, extra = "") => `<div class="card"><div class="row between"><h3>${esc(s.name)}</h3><span class="dot ${s.running ? "ok" : ""}"></span></div>
    <div class="meta">${esc(s.url || "")}${s.key === false ? " · no API key found yet" : ""}${s.install ? " · " + esc(s.install.status) + (s.install.error ? ": " + esc(s.install.error) : "") : ""}</div>
    <div class="row" style="margin-top:8px">${s.url ? `<button class="btn small" data-open="${esc(s.url)}">Open</button>` : ""}${k !== "romm" && k !== "seerr" ? `<button class="btn small" data-inst="${k}">${s.running ? "Reinstall / update" : "Install"}</button>` : ""}${extra}</div></div>`;
  view.innerHTML = `<h1>Servers</h1><p class="meta">Install and connect what TV Hub uses. Your Linux server can stay as just the catalog feed; or run the catalog here.</p>
    <h2>Built into this app</h2><div class="grid"><div class="card"><h3>Plex catalog (port 8792)</h3><p class="meta">Your Plex library list with IDs and audio languages for every TV, plus online subtitles.</p>
      ${field("plexUrl", "Plex address", "text", "http://localhost:32400")}${field("plexToken", "Plex token (owner)", "password")}${field("traktClientId", "Trakt Client ID (optional)")}
      ${field("opensubtitlesKey", "OpenSubtitles API key (optional)", "password")}${field("subdlKey", "SubDL API key (optional)", "password")}
      <div class="row">${check("catalogOn", "Run the catalog here", true)}${check("lobbyOn", "Run game lobbies (8790)", true)}</div>
      <div class="row" style="margin-top:8px"><button class="btn primary" id="bsave">Save & restart</button></div></div></div>
    <h2>Media, downloads and requests</h2><div class="grid">${["plex", "sonarr", "radarr", "prowlarr", "nzbget", "seerr"].map((k) => card(k, st[k], k === "seerr" ? `<button class="btn small" id="seerrSet">Set up (Docker)</button>` : "")).join("")}</div>
    <div class="card" style="margin-top:12px;max-width:760px"><h3>Connect them all</h3><p class="meta">Adds NZBGet to Sonarr and Radarr, links them to Prowlarr (add your indexers in Prowlarr once), and sets the library folders Plex reads. TVs can then request straight from TV Hub.</p>
      <div class="row"><input id="tvf" placeholder="TV shows folder, e.g. D:\\Media\\TV" value="${esc(cfg.tvFolder || "")}" style="flex:1"><input id="mvf" placeholder="Movies folder" value="${esc(cfg.movieFolder || "")}" style="flex:1"></div>
      <div class="row" style="margin-top:6px"><input id="nzu" placeholder="NZBGet user" value="${esc(cfg.nzbUser || "nzbget")}"><input id="nzp" type="password" placeholder="NZBGet password (default tegbzn6789)"><button class="btn primary" id="conn">Connect</button></div><pre id="clog" class="meta"></pre></div>
    <h2>Games</h2><div class="grid">${card("romm", st.romm, `<button class="btn small" id="rommSet">Set up (Docker)</button>${st.romm.url ? `<button class="btn small" id="rommInv">📨 Invite a friend</button>` : ""}`)}
      ${card("apollo", st.apollo, `<button class="btn small" id="apolloHelp">How to set it up</button>`)}${card("moonlight", st.moonlight)}${card("steam", st.steam, `<button class="btn small" data-go="steam">Open Steam page</button>`)}${card("retroarch", st.retroarch, `<button class="btn small" data-go="cores">Cores</button>`)}${card("docker", st.docker)}</div><div id="apollo"></div>`;
  view.querySelectorAll("[data-open]").forEach((b) => (b.onclick = () => window.desktop ? desktop.openExternal(b.dataset.open) : window.open(b.dataset.open)));
  view.querySelectorAll("[data-inst]").forEach((b) => (b.onclick = async () => { await post(`/servers/${b.dataset.inst}/install`); toast("Installing… (watch this page)"); setTimeout(servers, 4000); }));
  view.querySelectorAll("[data-go]").forEach((b) => (b.onclick = () => go(b.dataset.go)));
  if ($("#rommInv")) $("#rommInv").onclick = () => rommInvite();
  $("#bsave").onclick = async () => { await saveFields(view); const r = await post("/servers/builtins"); toast("Running: " + (r.running.join(", ") || "nothing")); };
  $("#conn").onclick = async () => { $("#clog").textContent = "Connecting…"; try { const log = await post("/servers/connect", { tvFolder: $("#tvf").value, movieFolder: $("#mvf").value, nzbUser: $("#nzu").value, nzbPass: $("#nzp").value || undefined }); $("#clog").textContent = log.join("\n"); } catch (e) { $("#clog").textContent = e.message; } };
  $("#seerrSet").onclick = async () => { try { const r = await post("/servers/seerr"); toast(r.note); servers(); } catch (e) { toast("Needs Docker Desktop running: " + e.message); } };
  $("#rommSet").onclick = async () => {
    const folder = window.desktop ? await desktop.pickFolder() : prompt("ROM folder"); if (!folder) return;
    const pass = prompt("Choose the RomM admin password (you'll create the 'admin' account in RomM with it)"); if (!pass) return;
    try { const r = await post("/servers/romm", { romFolder: folder, pass }); toast(r.note); servers(); } catch (e) { toast("Needs Docker Desktop running: " + e.message); }
  };
  $("#apolloHelp").onclick = () => { $("#apollo").innerHTML = `<div class="card" style="margin-top:12px;max-width:860px"><h3>Apollo + Moonlight: PC games on your TV</h3><ol>
    <li>Install Apollo (button above). It's Sunshine with a built-in <b>virtual display</b> (SudoVDA): each TV gets a screen at its own resolution, refresh rate and HDR, even with the PC's monitor off.</li>
    <li>Open Apollo (https://localhost:47990), create the login, and leave "Virtual display" on in the client settings.</li>
    <li>On the TV: Games › Moonlight (TV Hub opens it) › this PC › type the PIN in Apollo › Pair. TV Hub shows this PC under PC games after pairing.</li>
    <li>Graphics: in each game turn on DLSS (NVIDIA), FSR 3/4 or XeSS and frame generation if offered; the TV gets the result. Set Moonlight's bitrate to 40–80 Mbps on wired / Wi-Fi 6, and HEVC or AV1.</li>
    <li>Apollo can launch Steam Big Picture or Playnite as the app, so the TV shows a game menu.</li></ol>
    <p class="meta">PyroWave (an experimental very-low-latency codec) isn't in Apollo or Moonlight yet, so it can't be used; HEVC / AV1 are the best options today.</p></div>`; };
}

// --- AI & keys.
async function aiPage() {
  view.innerHTML = `<h1>AI & keys</h1><p class="meta">Keys stay on this PC (encrypted by Windows). Paired TVs use them through the hub, so TVs need no keys of their own.</p>
    <div class="grid" style="margin-top:12px"><div class="card"><h3>Claude (Anthropic)</h3>${field("anthropicKey", "Anthropic API key", "password", "sk-ant-…")}
      <p class="meta">Used for the assistant on every TV, sports channel picks, game help, subtitle and caption translation, and the free dub's translation.</p></div>
    <div class="card"><h3>AI spending this month</h3><div id="aiuse" class="meta">…</div>
      ${field("aiCapUsd", "Monthly limit in US$ (0 = no limit)", "number")}
      ${pick("aiModelLines", "Translation model", [["claude-haiku-5-5", "Haiku 5.5 (cheapest, default)"], ["claude-sonnet-5-5", "Sonnet 5.5"], ["claude-opus-5-5", "Opus 5.5"]], "claude-haiku-5-5")}
      ${pick("aiModelAssistant", "PC assistant model", [["claude-sonnet-5-5", "Sonnet 5.5 (default)"], ["claude-opus-5-5", "Opus 5.5"]], "claude-sonnet-5-5")}
      <p class="meta">Each TV picks its own model per feature (Settings › App Behavior › AI models); every request through this PC is counted here.</p></div>
    <div class="card"><h3>ElevenLabs</h3>${field("elevenKey", "ElevenLabs API key", "password")}
      <p class="meta">Dubs with the original actors' voices in the new language, keeping music and effects. Charged per minute by ElevenLabs; finished pieces are kept so rewatching is free.</p></div>
    <div class="card"><h3>Translation</h3>${pick("translateEngine", "Translate with", [["auto", "Claude (best)"], ["libre", "LibreTranslate (free)"]], "auto")}${field("libreUrl", "LibreTranslate address (optional)", "text", "http://server:5000")}</div>
    <div class="card"><h3>Dubbing</h3>${pick("dubEngine", "Default engine", [["auto", "ElevenLabs if there's a key, else this PC"], ["elevenlabs", "ElevenLabs"], ["local", "This PC (free)"]], "auto")}
      ${pick("whisperModel", "Speech recognition (free engine)", [["base", "Base (fast)"], ["small", "Small (better)"], ["medium", "Medium (best, needs a good GPU)"]], "base")}
      ${field("dubMax", "Dubs at once", "number")}</div></div>
    <div class="row" style="margin-top:12px"><button class="btn primary" id="asave">Save</button></div>
    <div class="card" style="margin-top:16px;max-width:760px"><h3>Translate a subtitle file</h3><div class="row"><button class="btn small" id="tsf">Pick .srt / .vtt</button><input id="tsl" value="es" style="width:60px"><button class="btn primary small" id="tsgo">Translate</button></div><p class="meta" id="tsm"></p></div>`;
  $("#asave").onclick = () => saveFields(view);
  api("/ai-usage").then((u) => {
    const by = (o) => Object.entries(o).sort((a, b) => b[1] - a[1]).map(([k, v]) => `${esc(k)} $${v.toFixed(2)}`).join(" · ") || "nothing yet";
    $("#aiuse").innerHTML = `<b>$${u.usd.toFixed(2)}</b> in ${u.requests} requests${u.cap ? ` (limit $${u.cap})` : ""}<br>By model: ${by(u.byModel)}<br>By device: ${by(u.byDevice)}`;
  }).catch(() => {});
  let src = null;
  $("#tsf").onclick = async () => { src = window.desktop && (await desktop.pickFile([{ name: "Subtitles", extensions: ["srt", "vtt"] }])); $("#tsm").textContent = src || ""; };
  $("#tsgo").onclick = async () => { if (!src) return; $("#tsm").textContent = "Translating…";
    try { const text = await (await fetch(rawUrl(src))).text(); const r = await post("/translate", { text, to: $("#tsl").value });
      const a = document.createElement("a"); a.href = URL.createObjectURL(new Blob([r.text])); a.download = src.split(/[\\/]/).pop().replace(/(\.\w+)$/, `.${$("#tsl").value}$1`); a.click(); $("#tsm").textContent = "Done: saved to Downloads."; }
    catch (e) { $("#tsm").textContent = e.message; } };
}

// --- Ring doorbell: sign in once here; every TV Hub at home then pauses and shows the camera when someone rings.
async function ringPage() {
  const r = await api("/ring");
  const cams = r.cameras.map((c) => `<li>${c.doorbell ? "🔔" : "📷"} ${esc(c.name)}${c.battery != null ? ` <span class="meta">· battery ${c.battery}%</span>` : ""}</li>`).join("");
  view.innerHTML = `<h1>Doorbell</h1><p class="meta">When someone rings your Ring doorbell, every TV, phone and this PC pauses what's playing (TV Hub, and on this PC Spotify, browsers, Netflix…) and shows the camera live. It resumes when you close it.</p>
    <div class="grid" style="margin-top:12px">
    ${r.signedIn ? `<div class="card"><h3>Ring: ${r.status === "on" ? "connected ✓" : esc(r.status)}</h3>${r.error ? `<p class="meta">${esc(r.error)}</p>` : ""}
        <ul>${cams || "<li class='meta'>No cameras yet</li>"}</ul>
        <div class="row"><button class="btn primary small" id="rtest">🔔 Test (pretend someone rang)</button><button class="btn small" id="rout">Sign out</button></div></div>`
      : `<div class="card"><h3>Sign in to Ring</h3>
        <label class="f">Email<input id="remail" type="email" autocomplete="username"></label>
        <label class="f">Password<input id="rpass" type="password" autocomplete="current-password"></label>
        <div id="r2" hidden><p class="meta" id="r2p"></p><label class="f">Code<input id="rcode" inputmode="numeric"></label></div>
        <div class="row"><button class="btn primary" id="rgo">Sign in</button></div><p class="meta" id="rmsg">Your password is only sent to Ring; the hub keeps the sign-in token (encrypted by Windows).</p></div>`}
    <div class="card"><h3>When someone rings</h3>
      <div>${check("ringPc", "Pop up the camera on this PC", true)}</div>
      <div>${check("ringResume", "Resume what was playing after closing", true)}</div>
      <div><label class="tog"><input type="checkbox" id="rmotion" ${r.motion ? "checked" : ""}> Also for motion (not just the doorbell)</label></div>
      <button class="btn primary small" id="rsave" style="margin-top:8px">Save</button>
      <p class="meta">TVs and phones: Settings › Doorbell on each (on by default once this PC hub is paired).</p></div></div>`;
  const go2 = $("#rgo");
  if (go2) go2.onclick = async () => {
    $("#rmsg").textContent = "Signing in…";
    try {
      const res = $("#r2").hidden ? await post("/ring/login", { email: $("#remail").value.trim(), password: $("#rpass").value })
        : await post("/ring/verify", { code: $("#rcode").value });
      if (res.need2fa) { $("#r2").hidden = false; $("#r2p").textContent = res.prompt; go2.textContent = "Verify"; $("#rmsg").textContent = ""; $("#rcode").focus(); return; }
      toast("Signed in to Ring"); ringPage();
    } catch (e) { $("#rmsg").textContent = e.message; }
  };
  const t = $("#rtest"); if (t) t.onclick = async () => { try { const o = await post("/ring/test"); toast("Ringing " + o.camera); } catch (e) { toast(e.message); } };
  const o = $("#rout"); if (o) o.onclick = async () => { await post("/ring/logout"); ringPage(); };
  $("#rsave").onclick = async () => { await post("/ring/motion", { on: $("#rmotion").checked }); await saveFields(view.querySelectorAll(".card")[view.querySelectorAll(".card").length - 1]); };
}

// --- Settings, including the menu.
async function settingsPage() {
  const order = menuOrder().concat(Object.keys(PAGES).filter((k) => !menuOrder().includes(k)));
  view.innerHTML = `<h1>Settings</h1><div class="grid" style="margin-top:12px"><div class="card"><h3>This hub</h3>${field("hubName", "Name TVs see")}${field("port", "Port (restart after changing)", "number")}
      ${field("keepBackups", "Backups kept per TV", "number")}${field("partyServer", "Watch party / invite server (public lobby address)", "text", "http://your-server:8790")}<div>${check("startWithWindows", "Start with Windows", true)}</div><div>${check("keepRunning", "Keep running when the window is closed", true)}</div>
      <button class="btn primary" id="ssave" style="margin-top:8px">Save</button></div>
    <div class="card"><h3>Menu</h3><p class="meta">Order and hide pages.</p>${order.map((k, i) => `<div class="row between"><span>${PAGES[k][0]} ${esc(PAGES[k][1])}</span><span><button class="btn small" data-mu="${i}">↑</button><button class="btn small" data-md="${i}">↓</button>${k !== "settings" ? `<label class="tog"><input type="checkbox" data-mv="${k}" ${(cfg.menuHidden || []).includes(k) ? "" : "checked"}></label>` : ""}</span></div>`).join("")}</div></div>`;
  $("#ssave").onclick = () => saveFields(view.querySelector(".card"));
  const saveMenu = async (o, hidden) => { await post("/config", { menu: o, menuHidden: hidden }); await loadCfg(); nav(); settingsPage(); };
  view.querySelectorAll("[data-mu]").forEach((b) => (b.onclick = () => { const i = +b.dataset.mu; if (i > 0) [order[i - 1], order[i]] = [order[i], order[i - 1]]; saveMenu(order, cfg.menuHidden || []); }));
  view.querySelectorAll("[data-md]").forEach((b) => (b.onclick = () => { const i = +b.dataset.md; if (i < order.length - 1) [order[i + 1], order[i]] = [order[i], order[i + 1]]; saveMenu(order, cfg.menuHidden || []); }));
  view.querySelectorAll("[data-mv]").forEach((b) => (b.onchange = () => { const h = new Set(cfg.menuHidden || []); b.checked ? h.delete(b.dataset.mv) : h.add(b.dataset.mv); saveMenu(order, [...h]); }));
}

(async () => { await loadCfg(); nav(); go(menuOrder()[0]); })().catch((e) => { view.innerHTML = `<p>${esc(e.message)}</p>`; });
