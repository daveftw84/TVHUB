// Discover: trending and top rated movies and shows (overall and per streaming service, from TMDB), each marked
// with whether it's on your Plex server and whether that copy has audio in your language. For what's missing:
// Request (when the hosting PC has Radarr / Sonarr), or copy your request bot's command and open its channel.
// Settings stay in this browser only (TMDB key, bot commands, channel link).
"use strict";

const D = {
  get: (k, d) => store.get("disc_" + k) ?? d,
  set: (k, v) => store.set("disc_" + k, v),
};
const LANGS = { spa: "Spanish", eng: "English", fra: "French", por: "Portuguese", deu: "German", ita: "Italian", jpn: "Japanese", hin: "Hindi", kor: "Korean" };
const LANG2 = { spa: "es", eng: "en", fra: "fr", por: "pt", deu: "de", ita: "it", jpn: "ja", hin: "hi", kor: "ko" };
const SERVICES = [
  ["Netflix", 8], ["Disney+", 337], ["Max", 1899], ["Prime Video", 9], ["Hulu", 15],
  ["Apple TV+", 350], ["Peacock", 386], ["Paramount+", 531], ["Crunchyroll", 283],
];
const today = () => new Date().toISOString().slice(0, 10);
const region = () => D.get("region", "US");

// Every list: a title, and how to fetch it ([path, type] pairs; type "movie" or "tv").
function lists() {
  const r = region();
  const top = (id, t) => [`/discover/${t}`, `with_watch_providers=${id}&watch_region=${r}&sort_by=vote_average.desc&vote_count.gte=300`];
  const pop = (id, t) => [`/discover/${t}`, `with_watch_providers=${id}&watch_region=${r}&sort_by=popularity.desc`];
  const out = [
    { id: "trend-m", name: "Trending Movies", parts: [["/trending/movie/week", "", "movie"]] },
    { id: "trend-t", name: "Trending TV Shows", parts: [["/trending/tv/week", "", "tv"]] },
    { id: "best-m", name: "Top Rated this Week (Movies)", parts: [["/trending/movie/week", "", "movie"]], byRating: true },
    { id: "best-t", name: "Top Rated this Week (TV)", parts: [["/trending/tv/week", "", "tv"]], byRating: true },
    { id: "now", name: "Now Playing in Theaters", parts: [["/movie/now_playing", `region=${r}`, "movie"]] },
    { id: "airing", name: "New TV (airing now)", parts: [["/tv/on_the_air", "", "tv"]] },
    { id: "soon-m", name: "Coming Soon (Movies)", parts: [["/movie/upcoming", `region=${r}`, "movie"]], soon: true },
    { id: "soon-t", name: "Coming Soon (TV)", parts: [["/discover/tv", `first_air_date.gte=${today()}&sort_by=popularity.desc`, "tv"]], soon: true },
  ];
  for (const [name, id] of SERVICES) {
    out.push({ id: "pop-" + id, name: `Trending on ${name}`, service: true, parts: [[...pop(id, "movie"), "movie"], [...pop(id, "tv"), "tv"]] });
    out.push({ id: "top-" + id, name: `Top Rated on ${name}`, service: true, byRating: true, parts: [[...top(id, "movie"), "movie"], [...top(id, "tv"), "tv"]] });
  }
  return out;
}

async function tmdb(path, query) {
  if (hub && hub.tmdb) {
    const r = await fetch("/webapp/tmdb" + path + (query ? "?" + query : ""));
    if (!r.ok) throw new Error((await r.json().catch(() => ({}))).error || "TMDB said " + r.status);
    return r.json();
  }
  const key = (D.get("tmdbKey", "") || "").trim();
  if (!key) throw new Error("NO_KEY");
  const bearer = key.length > 60;
  const url = "https://api.themoviedb.org/3" + path + "?" + (query ? query + "&" : "") + (bearer ? "" : "api_key=" + encodeURIComponent(key));
  const r = await fetch(url, { headers: bearer ? { Authorization: "Bearer " + key } : {} });
  if (!r.ok) throw new Error("TMDB said " + r.status);
  return r.json();
}

// ---------------------------------------------------------------- On your Plex? With audio in your language?

const fold = s => String(s || "").toLowerCase().normalize("NFD").replace(/[̀-ͯ]/g, "").replace(/&/g, "and").replace(/[^a-z0-9]+/g, " ").trim();
const cacheKey = it => `disc_have_${server ? server.name : ""}_${it.type}_${it.id}_${D.get("lang", "spa")}`;
function cached(it) { try { const v = sessionStorage.getItem(cacheKey(it)); return v ? JSON.parse(v) : null; } catch (_) { return null; } }
function remember(it, v) { try { sessionStorage.setItem(cacheKey(it), JSON.stringify(v)); } catch (_) {} }

function hasLang(meta, lang) {
  const two = LANG2[lang] || lang;
  for (const md of meta?.Media || []) for (const p of md.Part || []) for (const s of p.Stream || []) {
    if (s.streamType !== 2) continue;
    const code = String(s.languageCode || "").toLowerCase(), tag = String(s.languageTag || "").toLowerCase();
    const name = String(s.language || s.displayTitle || "").toLowerCase();
    if (code === lang || tag === two || tag.startsWith(two + "-") || name.startsWith(String(LANGS[lang] || "").toLowerCase())) return true;
  }
  return false;
}

async function checkPlex(it) {
  const hit = cached(it);
  if (hit) return hit;
  if (!server) return { state: "noplex" };
  const want = it.type === "tv" ? "show" : "movie";
  const names = [...new Set([it.title, it.original].filter(Boolean))];
  const found = [];
  for (const q of names) {
    const c = await pms("/hubs/search?query=" + encodeURIComponent(q) + "&limit=10").catch(() => ({}));
    for (const h of c.Hub || []) for (const m of h.Metadata || []) {
      if (m.type !== want || found.some(f => f.ratingKey === m.ratingKey)) continue;
      const sameName = fold(m.title) === fold(q) || fold(m.originalTitle) === fold(q);
      const yearOk = !it.year || !m.year || Math.abs(m.year - it.year) <= 1;
      if (sameName && yearOk) found.push(m);
    }
    if (found.length) break;
  }
  if (!found.length) { const v = { state: "missing" }; remember(it, v); return v; }
  // The language check: the movie itself, or a show's first episode. Any copy with it counts (some servers keep a
  // separate library per language).
  const lang = D.get("lang", "spa");
  let lang_ = false;
  for (const m of found.slice(0, 3)) {
    let key = m.ratingKey;
    if (want === "show") {
      const leaves = await pms(`/library/metadata/${m.ratingKey}/allLeaves?X-Plex-Container-Start=0&X-Plex-Container-Size=1`).catch(() => ({}));
      key = (leaves.Metadata || [])[0]?.ratingKey;
      if (!key) continue;
    }
    const full = ((await pms("/library/metadata/" + key).catch(() => ({}))).Metadata || [])[0];
    if (hasLang(full, lang)) { lang_ = true; break; }
  }
  const v = { state: lang_ ? "have" : "nolang", key: found[0].ratingKey };
  remember(it, v);
  return v;
}

// A few lookups at a time, so a big list doesn't flood the server.
async function checkAll(items, onEach) {
  let i = 0;
  const worker = async () => { while (i < items.length) { const it = items[i++]; try { onEach(it, await checkPlex(it)); } catch (_) { onEach(it, { state: "error" }); } } };
  await Promise.all([worker(), worker(), worker(), worker()]);
}

// ---------------------------------------------------------------- Pages

function badge(v) {
  const L = LANGS[D.get("lang", "spa")] || "your language";
  switch (v?.state) {
    case "have": return `<span class="dbadge ok">✓ On Plex · ${esc(L)}</span>`;
    case "nolang": return `<span class="dbadge warn">On Plex · no ${esc(L)}</span>`;
    case "missing": return `<span class="dbadge miss">Not on Plex</span>`;
    case "soon": return `<span class="dbadge soon">Not out yet</span>`;
    case "noplex": return "";
    case "error": return `<span class="dbadge miss">Couldn't check</span>`;
    default: return `<span class="dbadge">Checking…</span>`;
  }
}

async function discoverHome() {
  const L = lists();
  const tile = l => `<button class="dtile" data-go="#discover/${l.id}"><b>${esc(l.name)}</b><span>${l.service ? "Streaming · " + esc(region()) : esc(region())}</span></button>`;
  view.innerHTML = `<section class="row"><h2>🔥 Discover <button class="pill" id="dSet" style="margin-left:8px">⚙ Settings</button></h2>
    <p class="meta" style="margin:0 max(16px,4vw)">Trending and top rated titles, checked against ${esc(server ? server.name : "your Plex")}:
    whether it's there, and with ${esc(LANGS[D.get("lang", "spa")])} audio.</p></section>
    <section class="row"><h2>Popular</h2><div class="dgrid">${L.filter(l => !l.service).map(tile).join("")}</div></section>
    <section class="row"><h2>Streaming services</h2><div class="dgrid">${L.filter(l => l.service).map(tile).join("")}</div></section>`;
  $("#dSet").onclick = discoverSettings;
  focusFirst();
}

async function discoverList(id) {
  const l = lists().find(x => x.id === id);
  if (!l) return discoverHome();
  view.innerHTML = `<div class="center"><p>Loading ${esc(l.name)}…</p></div>`;
  let items;
  try {
    const pages = await Promise.all(l.parts.flatMap(([path, q, type]) => [1, 2].map(p =>
      tmdb(path, (q ? q + "&" : "") + "page=" + p).then(o => (o.results || []).map(x => ({ ...x, _type: type }))).catch(e => { if (e.message === "NO_KEY") throw e; return []; }))));
    items = pages.flat();
  } catch (e) {
    if (e.message === "NO_KEY") return discoverSettings(true);
    throw e;
  }
  const seen = new Set();
  items = items.map(x => ({
    id: x.id, type: x._type === "tv" || x.media_type === "tv" ? "tv" : "movie",
    title: x.title || x.name, original: x.original_title || x.original_name,
    year: +(String(x.release_date || x.first_air_date || "").slice(0, 4)) || 0,
    date: x.release_date || x.first_air_date || "", poster: x.poster_path, overview: x.overview || "",
    rating: x.vote_average || 0, pop: x.popularity || 0,
  })).filter(x => x.title && !seen.has(x.type + x.id) && seen.add(x.type + x.id));
  items.sort(l.byRating ? (a, b) => b.rating - a.rating : (a, b) => b.pop - a.pop);
  items = items.slice(0, 40);
  const filter = D.get("filter", "all");
  const chip = (v, t) => `<button class="pill ${filter === v ? "on" : ""}" data-dfilter="${v}">${esc(t)}</button>`;
  view.innerHTML = `<section class="row"><h2>${esc(l.name)}</h2><div style="display:flex;gap:8px;flex-wrap:wrap;margin:0 max(16px,4vw)">
      ${chip("all", "All")}${chip("missing", "Not on Plex")}${chip("nolang", "No " + (LANGS[D.get("lang", "spa")] || "audio"))}${chip("need", "Missing or no " + (LANGS[D.get("lang", "spa")] || "audio"))}</div></section>
    <div class="grid" id="dgrid">${items.map((it, n) => `<button class="card dcard" data-dn="${n}">
      <div class="art" style="background-image:url('${it.poster ? "https://image.tmdb.org/t/p/w342" + it.poster : ""}')"></div>
      <div class="t">${esc(it.title)}</div><div class="s">${esc([it.year || "", it.type === "tv" ? "TV" : "Movie", it.rating ? "★ " + it.rating.toFixed(1) : ""].filter(Boolean).join(" · "))}</div>
      <div class="dstate" id="ds${n}">${badge(l.soon ? { state: "soon" } : cached(it))}</div></button>`).join("")}</div>`;
  const states = [];
  const apply = () => {
    const f = D.get("filter", "all");
    items.forEach((it, n) => {
      const s = states[n]?.state;
      const show = f === "all" || !s || (f === "missing" && s === "missing") || (f === "nolang" && s === "nolang") || (f === "need" && (s === "missing" || s === "nolang"));
      const el = document.querySelector(`[data-dn="${n}"]`); if (el) el.hidden = !show;
    });
  };
  view.querySelectorAll("[data-dfilter]").forEach(b => b.onclick = () => { D.set("filter", b.dataset.dfilter); view.querySelectorAll("[data-dfilter]").forEach(x => x.classList.toggle("on", x === b)); apply(); });
  view.querySelectorAll("[data-dn]").forEach(b => b.onclick = () => discoverSheet(items[+b.dataset.dn], states[+b.dataset.dn]));
  focusFirst();
  if (!l.soon) await checkAll(items, (it, v) => {
    const n = items.indexOf(it); states[n] = v;
    const el = document.getElementById("ds" + n); if (el) el.innerHTML = badge(v);
    apply();
  });
  else items.forEach((_, n) => states[n] = { state: "soon" });
}

function command(it) {
  const t = it.type === "tv" ? D.get("cmdTv", "/tv category:Spanish name:tmdb:{tmdb}") : D.get("cmdMovie", "/movie category:Spanish name:tmdb:{tmdb}");
  return t.replace(/\{tmdb\}/g, it.id).replace(/\{title\}/g, it.title).replace(/\{year\}/g, it.year || "");
}

// Copies without the Clipboard API too (it needs https, and the hub is plain http on your Wi-Fi).
function copyText(text) {
  if (window.Native) { try { return Promise.resolve(window.Native.copy(text)); } catch (_) {} }   // the TV Hub Discover app
  try { if (navigator.clipboard && window.isSecureContext) return navigator.clipboard.writeText(text).then(() => true, () => false); } catch (_) {}
  const ta = document.createElement("textarea"); ta.value = text; ta.style.position = "fixed"; ta.style.opacity = "0";
  document.body.appendChild(ta); ta.select();
  let ok = false; try { ok = document.execCommand("copy"); } catch (_) {}
  ta.remove(); return Promise.resolve(ok);
}

function discoverSheet(it, v) {
  const cmd = command(it);
  const link = D.get("discord", "");
  const sheet = document.createElement("div");
  sheet.className = "dsheet";
  sheet.innerHTML = `<div class="dbox">
    <div style="display:flex;gap:14px">
      ${it.poster ? `<img src="https://image.tmdb.org/t/p/w185${it.poster}" alt="" style="width:110px;border-radius:10px">` : ""}
      <div><h2 style="margin:0">${esc(it.title)}</h2><div class="meta">${esc([it.year, it.type === "tv" ? "TV show" : "Movie", it.date].filter(Boolean).join(" · "))}</div>
      <div style="margin-top:6px">${badge(v)}</div></div>
    </div>
    <p class="summary" style="-webkit-line-clamp:5">${esc(it.overview)}</p>
    <div class="actions">
      ${v?.key ? `<button class="btn" data-dact="open">▶ Open on Plex</button>` : ""}
      ${hub && hub.requests ? `<button class="btn" data-dact="request">➕ Request</button>` : ""}
      <button class="btn ${v?.key || (hub && hub.requests) ? "alt" : ""}" data-dact="copy">📋 Copy request command</button>
      ${link ? `<button class="btn alt" data-dact="discord">💬 Open request channel</button>` : ""}
      <button class="btn alt" data-dact="close">Close</button>
    </div>
    <input class="dcmd" readonly value="${esc(cmd)}" aria-label="Request command">
    <p class="meta" id="dOut" style="font-size:13px">${link ? "Copy the command, open the channel, paste it into the message box." : "Set your request channel's link in Discover › Settings to open it from here."}</p>
  </div>`;
  document.body.appendChild(sheet);
  const close = () => { sheet.remove(); document.removeEventListener("keydown", esc_, true); };
  const esc_ = e => { if (e.key === "Escape" || e.keyCode === 10009 || e.keyCode === 461) { e.preventDefault(); e.stopPropagation(); close(); } };
  document.addEventListener("keydown", esc_, true);
  sheet.onclick = async e => {
    if (e.target === sheet) return close();
    const a = e.target.closest("[data-dact]")?.dataset.dact; if (!a) return;
    if (a === "close") close();
    if (a === "open") { close(); if (window.openOnPlex) window.openOnPlex(v.key); else location.hash = "#item/" + v.key; }
    if (a === "copy") { const ok = await copyText(cmd); $("#dOut").textContent = ok ? "Copied: " + cmd : "Select the command above and copy it."; if (!ok) sheet.querySelector(".dcmd").select(); }
    if (a === "discord") { await copyText(cmd); if (window.Native) window.Native.open(link); else window.open(link, "_blank", "noopener"); }
    if (a === "request") {
      $("#dOut").textContent = "Asking…";
      const r = await fetch("/webapp/request", { method: "POST", body: JSON.stringify({ type: it.type === "tv" ? "show" : "movie", title: it.title, year: it.year || undefined, tmdb: it.id }) });
      const o = await r.json().catch(() => ({}));
      $("#dOut").textContent = r.ok ? "Requested: " + (o.title || it.title) : (o.error || "Didn't work");
    }
  };
  (sheet.querySelector(".btn") || sheet).focus();
}

// Back to the Discover page (also when the address already says #discover, so nothing would change).
function home_() { if (location.hash === "#discover") route(); else location.hash = "#discover"; }

function discoverSettings(needKey = false) {
  const viaHub = hub && hub.tmdb;
  const opt = (o, cur) => Object.entries(o).map(([k, n]) => `<option value="${k}" ${k === cur ? "selected" : ""}>${esc(n)}</option>`).join("");
  view.innerHTML = `<div class="center"><div style="max-width:560px;width:100%;text-align:left">
    <h1>Discover settings</h1>
    ${needKey ? `<p class="meta">Discover needs a free TMDB key (themoviedb.org › Settings › API).</p>` : ""}
    ${viaHub ? `<p class="meta">Lists come from ${esc(hub.name)}'s TMDB key.</p>`
      : `<p><label>TMDB key (API key or read access token)<br><input id="dKey" class="dinput" value="${esc(D.get("tmdbKey", ""))}" autocomplete="off"></label></p>`}
    <p><label>Country (streaming services and release dates)<br><input id="dRegion" class="dinput" value="${esc(region())}" maxlength="2" style="width:80px;text-transform:uppercase"></label></p>
    <p><label>Audio language to check<br><select id="dLang" class="dinput">${opt(LANGS, D.get("lang", "spa"))}</select></label></p>
    <p><label>Movie request command ({tmdb}, {title}, {year} are filled in)<br><input id="dCmdM" class="dinput" value="${esc(D.get("cmdMovie", "/movie category:Spanish name:tmdb:{tmdb}"))}"></label></p>
    <p><label>TV request command<br><input id="dCmdT" class="dinput" value="${esc(D.get("cmdTv", "/tv category:Spanish name:tmdb:{tmdb}"))}"></label></p>
    <p><label>Request channel link (optional, e.g. your Discord channel)<br><input id="dLink" class="dinput" value="${esc(D.get("discord", ""))}" placeholder="https://discord.com/channels/…"></label></p>
    <p class="meta" style="font-size:13px">These stay in this browser only.</p>
    <button class="btn" id="dSave">Save</button> <button class="btn alt" id="dBack">Back</button>
    ${window.discoverExtraSettings ? window.discoverExtraSettings() : ""}
  </div></div>`;
  $("#dSave").onclick = () => {
    if (!viaHub) D.set("tmdbKey", $("#dKey").value.trim());
    D.set("region", ($("#dRegion").value.trim() || "US").toUpperCase());
    D.set("lang", $("#dLang").value);
    D.set("cmdMovie", $("#dCmdM").value.trim()); D.set("cmdTv", $("#dCmdT").value.trim());
    const link = $("#dLink").value.trim(); D.set("discord", /^https:\/\//.test(link) ? link : null);
    toast("Saved"); home_();
  };
  $("#dBack").onclick = home_;
}
