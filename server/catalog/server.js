// TV Hub catalog server.
//
// 1. Reads your Plex libraries once with your own (admin) Plex token, adds each title's IMDb, TVDB, TMDB and
//    Trakt IDs, its genres, studio / network and audio languages (so Spanish audio is known), and keeps it
//    up to date. TV Hub apps download this list instead of crawling Plex and saving it on every device.
// 2. Serves it only to people whose own Plex account can reach your server (checked with plex.tv), so the
//    list never goes to anyone without access. Playing still uses each person's own Plex sign-in.
// 3. Finds subtitles for any movie or episode across OpenSubtitles, SubDL, YIFY Subtitles and Addic7ed.
//
// 4. Optionally tests your own Xtream Codes / XUI panel's live channels and tells TV Hub apps which ones to hide
//    until they work again (livecheck.js).
//
// Environment: PLEX_URL, PLEX_TOKEN (for the catalog); TRAKT_CLIENT_ID, OPENSUBTITLES_API_KEY,
// OPENSUBTITLES_USER / OPENSUBTITLES_PASS, SUBDL_API_KEY (optional); PORT (8792), DATA (/data), REFRESH_MIN (30);
// XC_URL, XC_USER, XC_PASS and the other live check settings (see livecheck.js).

const http = require('http');
const fs = require('fs');
const path = require('path');
const zlib = require('zlib');
const crypto = require('crypto');

const PORT = +(process.env.PORT || 8792);
const DATA = process.env.DATA || path.join(__dirname, 'data');
const PLEX_URL = (process.env.PLEX_URL || '').replace(/\/$/, '');
const PLEX_TOKEN = process.env.PLEX_TOKEN || '';
const TRAKT_ID = process.env.TRAKT_CLIENT_ID || '';
const OS_KEY = process.env.OPENSUBTITLES_API_KEY || '';
const SUBDL_KEY = process.env.SUBDL_API_KEY || '';
const REFRESH_MIN = +(process.env.REFRESH_MIN || 30);
const CLIENT_ID = 'tvhub-catalog';
const UA = 'TVHub Catalog v1.0';

fs.mkdirSync(DATA, { recursive: true });
const DB_FILE = path.join(DATA, 'catalog.json');

// ---------------------------------------------------------------- the database (one JSON file)

let db = { machineId: null, stamp: 0, libs: [], items: {} };   // items: ratingKey -> item
try { db = JSON.parse(fs.readFileSync(DB_FILE, 'utf8')); } catch (_) {}
let saveTimer = null;
function save() {
  clearTimeout(saveTimer);
  saveTimer = setTimeout(() => {
    fs.writeFileSync(DB_FILE + '.tmp', JSON.stringify(db));
    fs.renameSync(DB_FILE + '.tmp', DB_FILE);
  }, 2000);
}
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const log = (...a) => console.log(new Date().toISOString(), ...a);
// Live channel check for your own Xtream Codes / XUI panel (livecheck.js; on when XC_URL, XC_USER and XC_PASS are set).
const liveCheck = require('./livecheck')({ DATA, log });

// ---------------------------------------------------------------- Plex

async function plex(p, extraHeaders = {}) {
  const r = await fetch(PLEX_URL + p, {
    headers: { Accept: 'application/json', 'X-Plex-Token': PLEX_TOKEN, 'X-Plex-Client-Identifier': CLIENT_ID, 'X-Plex-Product': 'TV Hub Catalog', ...extraHeaders },
    signal: AbortSignal.timeout(60000),
  });
  if (!r.ok) throw new Error(`Plex ${r.status} on ${p}`);
  return (await r.json()).MediaContainer || {};
}

function ids(guids) {
  const out = {};
  for (const g of guids || []) {
    const m = /^(imdb|tmdb|tvdb):\/\/(.+)$/.exec(g.id || '');
    if (m) out[m[1]] = m[2];
  }
  return out;
}

const LANG = { spa: 'es', es: 'es', eng: 'en', en: 'en', fra: 'fr', fre: 'fr', por: 'pt', deu: 'de', ger: 'de', ita: 'it', jpn: 'ja', kor: 'ko', zho: 'zh', chi: 'zh' };
function audioLangs(meta) {
  const s = new Set();
  for (const m of meta.Media || []) for (const p of m.Part || []) for (const st of p.Stream || []) {
    if (st.streamType !== 2) continue;
    const code = (st.languageCode || '').toLowerCase();
    const name = (st.language || '').toLowerCase();
    if (LANG[code]) s.add(LANG[code]);
    else if (/espa|spanish|latino|castellano/.test(name)) s.add('es');
    else if (code) s.add(code.slice(0, 2));
  }
  return [...s];
}

function light(m, lib) {
  return {
    rk: m.ratingKey, lib, type: m.type, title: m.title, year: m.year || 0, thumb: m.thumb || null,
    rating: m.audienceRating || m.rating || 0, leaf: m.leafCount || 0, contentRating: m.contentRating || null,
    studio: m.studio || null, genres: (m.Genre || []).map((g) => g.tag), added: m.addedAt || 0, updated: m.updatedAt || 0,
    ...ids(m.Guid),
  };
}

let refreshing = false;
async function refresh() {
  if (refreshing || !PLEX_URL || !PLEX_TOKEN) return;
  refreshing = true;
  try {
    const ident = await plex('/identity');
    db.machineId = ident.machineIdentifier;
    const sections = (await plex('/library/sections')).Directory || [];
    db.libs = sections.filter((d) => d.type === 'movie' || d.type === 'show').map((d) => ({ id: d.key, title: d.title, type: d.type }));
    const seen = new Set();
    for (const lib of db.libs) {
      let start = 0, total = 1;
      while (start < total) {
        const c = await plex(`/library/sections/${lib.id}/all?includeGuids=1`, { 'X-Plex-Container-Start': String(start), 'X-Plex-Container-Size': '500' });
        total = c.totalSize ?? c.size ?? 0;
        const page = c.Metadata || [];
        if (!page.length) break;
        for (const m of page) {
          const old = db.items[m.ratingKey];
          const it = light(m, lib.id);
          // Keep what was looked up before unless the title changed on Plex.
          if (old && old.updated === it.updated) { it.langs = old.langs; it.trakt = old.trakt; it.slug = old.slug; }
          db.items[m.ratingKey] = it;
          seen.add(m.ratingKey);
        }
        start += page.length;
      }
    }
    for (const rk of Object.keys(db.items)) if (!seen.has(rk)) delete db.items[rk];
    db.stamp = Date.now();
    save();
    log(`catalog: ${seen.size} titles in ${db.libs.length} libraries`);
    enrich();   // audio languages and Trakt IDs, in the background
  } catch (e) {
    log('refresh failed:', e.message);
  } finally {
    refreshing = false;
  }
}

// Audio languages (from each movie / a show's first episode) and Trakt IDs, a few per second.
let enriching = false;
async function enrich() {
  if (enriching) return;
  enriching = true;
  try {
    for (const it of Object.values(db.items)) {
      if (!it.langs) {
        try {
          const meta = it.type === 'show'
            ? ((await plex(`/library/metadata/${it.rk}/allLeaves`, { 'X-Plex-Container-Start': '0', 'X-Plex-Container-Size': '1' })).Metadata || [])[0]
            : ((await plex(`/library/metadata/${it.rk}`)).Metadata || [])[0];
          const leaf = meta && it.type === 'show' ? ((await plex(`/library/metadata/${meta.ratingKey}`)).Metadata || [])[0] : meta;
          it.langs = leaf ? audioLangs(leaf) : [];
          db.stamp = Date.now(); save();
        } catch (_) {}
        await sleep(150);
      }
      if (TRAKT_ID && it.trakt === undefined && (it.imdb || it.tmdb || it.tvdb)) {
        try {
          const [kind, id] = it.imdb ? ['imdb', it.imdb] : it.tmdb ? ['tmdb', it.tmdb] : ['tvdb', it.tvdb];
          const r = await fetch(`https://api.trakt.tv/search/${kind}/${id}?type=${it.type === 'show' ? 'show' : 'movie'}`, {
            headers: { 'trakt-api-key': TRAKT_ID, 'trakt-api-version': '2', 'Content-Type': 'application/json', 'User-Agent': UA },
          });
          if (r.status === 429) { await sleep(10000); continue; }
          const hit = ((await r.json()) || [])[0];
          const t = hit && (hit.movie || hit.show);
          it.trakt = t ? t.ids.trakt : null;
          it.slug = t ? t.ids.slug : null;
          if (t && !it.tvdb && t.ids.tvdb) it.tvdb = String(t.ids.tvdb);
          if (t && !it.imdb && t.ids.imdb) it.imdb = t.ids.imdb;
          db.stamp = Date.now(); save();
        } catch (_) {}
        await sleep(400);   // Trakt allows 1000 calls per 5 minutes
      }
    }
  } finally {
    enriching = false;
  }
}

// ---------------------------------------------------------------- who may read it

const allowed = new Map();   // sha256(token) -> { ok, at }
async function hasAccess(token) {
  if (!token) return false;
  if (token === PLEX_TOKEN) return true;
  const key = crypto.createHash('sha256').update(token).digest('hex');
  const c = allowed.get(key);
  if (c && Date.now() - c.at < 3600_000) return c.ok;
  let ok = false;
  try {
    const r = await fetch('https://plex.tv/api/v2/resources?includeHttps=1', {
      headers: { Accept: 'application/json', 'X-Plex-Token': token, 'X-Plex-Client-Identifier': CLIENT_ID, 'X-Plex-Product': 'TV Hub Catalog' },
      signal: AbortSignal.timeout(15000),
    });
    if (r.ok) ok = ((await r.json()) || []).some((d) => d.clientIdentifier === db.machineId);
  } catch (_) { if (c) return c.ok; }
  allowed.set(key, { ok, at: Date.now() });
  return ok;
}

// ---------------------------------------------------------------- subtitles

const L3 = { es: 'spa', en: 'eng', fr: 'fre', pt: 'por', de: 'ger', it: 'ita' };
const LNAME = { es: 'Spanish', en: 'English', fr: 'French', pt: 'Portuguese', de: 'German', it: 'Italian', ar: 'Arabic', ja: 'Japanese', ko: 'Korean', zh: 'Chinese' };

function decodeText(buf) {
  try { return new TextDecoder('utf-8', { fatal: true }).decode(buf).replace(/^﻿/, ''); }
  catch (_) { return new TextDecoder('windows-1252').decode(buf); }
}
function fromZip(buf) {
  const AdmZip = require('adm-zip');
  const z = new AdmZip(buf);
  const e = z.getEntries().filter((x) => /\.(srt|vtt|ass|ssa)$/i.test(x.entryName)).sort((a, b) => b.header.size - a.header.size)[0];
  if (!e) throw new Error('no subtitle in the zip');
  return { text: decodeText(e.getData()), ext: e.entryName.split('.').pop().toLowerCase() };
}
async function get(url, opts = {}) {
  const r = await fetch(url, { ...opts, headers: { 'User-Agent': UA, ...(opts.headers || {}) }, signal: AbortSignal.timeout(20000) });
  if (!r.ok) throw new Error(`${r.status} from ${new URL(url).host}`);
  return r;
}
const enc = (o) => Buffer.from(JSON.stringify(o)).toString('base64url');
const dec = (s) => JSON.parse(Buffer.from(s, 'base64url').toString());

let osToken = null, osTokenAt = 0;
async function osAuth() {
  if (!process.env.OPENSUBTITLES_USER) return null;
  if (osToken && Date.now() - osTokenAt < 12 * 3600_000) return osToken;
  const r = await get('https://api.opensubtitles.com/api/v1/login', {
    method: 'POST', headers: { 'Api-Key': OS_KEY, 'Content-Type': 'application/json', Accept: 'application/json' },
    body: JSON.stringify({ username: process.env.OPENSUBTITLES_USER, password: process.env.OPENSUBTITLES_PASS || '' }),
  });
  osToken = (await r.json()).token; osTokenAt = Date.now();
  return osToken;
}

const providers = {
  // OpenSubtitles.com (API key from opensubtitles.com/consumers).
  async opensubtitles(q) {
    if (!OS_KEY || !q.imdb) return [];
    const p = new URLSearchParams({ languages: q.lang });
    const num = q.imdb.replace(/^tt/, '');
    if (q.season) { p.set('parent_imdb_id', num); p.set('season_number', q.season); p.set('episode_number', q.episode || '1'); }
    else p.set('imdb_id', num);
    const r = await get('https://api.opensubtitles.com/api/v1/subtitles?' + p, { headers: { 'Api-Key': OS_KEY, Accept: 'application/json' } });
    return ((await r.json()).data || []).slice(0, 15).map((d) => ({
      provider: 'OpenSubtitles', name: d.attributes.release || d.attributes.files?.[0]?.file_name || 'Subtitle', lang: q.lang,
      downloads: d.attributes.download_count || 0, hearingImpaired: !!d.attributes.hearing_impaired,
      id: enc({ p: 'opensubtitles', f: d.attributes.files?.[0]?.file_id }),
    })).filter((x) => x.id);
  },
  // SubDL (API key from subdl.com/panel/api).
  async subdl(q) {
    if (!SUBDL_KEY || !(q.imdb || q.tmdb)) return [];
    const p = new URLSearchParams({ api_key: SUBDL_KEY, languages: q.lang.toUpperCase(), subs_per_page: '20', type: q.season ? 'tv' : 'movie' });
    if (q.imdb) p.set('imdb_id', q.imdb); else p.set('tmdb_id', q.tmdb);
    if (q.season) { p.set('season_number', q.season); p.set('episode_number', q.episode || '1'); }
    const j = await (await get('https://api.subdl.com/api/v1/subtitles?' + p)).json();
    return (j.subtitles || []).map((s) => ({ provider: 'SubDL', name: s.release_name || s.name, lang: q.lang, downloads: 0, hearingImpaired: !!s.hi,
      id: enc({ p: 'subdl', u: s.url }) }));
  },
  // YIFY Subtitles (movies).
  async yify(q) {
    if (q.season || !q.imdb) return [];
    const html = await (await get('https://yifysubtitles.ch/movie-imdb/' + q.imdb)).text();
    const want = (LNAME[q.lang] || q.lang).toLowerCase();
    const out = [];
    const rows = html.split('<tr').slice(1);
    for (const row of rows) {
      const lang = (/class="sub-lang">([^<]+)</.exec(row) || [])[1];
      const href = (/href="(\/subtitles\/[^"]+)"/.exec(row) || [])[1];
      if (!lang || !href || lang.trim().toLowerCase() !== want) continue;
      const name = ((/<span class="text-muted">subtitle<\/span>\s*([^<]+)</.exec(row) || [])[1] || href.split('/').pop()).trim();
      const rating = +((/class="label[^"]*">(-?\d+)</.exec(row) || [])[1] || 0);
      out.push({ provider: 'YIFY', name, lang: q.lang, downloads: rating, hearingImpaired: false, id: enc({ p: 'yify', u: href }) });
    }
    return out.slice(0, 10);
  },
  // Addic7ed (TV episodes).
  async addic7ed(q) {
    if (!q.season || !q.title) return [];
    const term = `${q.title} ${q.season}x${String(q.episode || 1).padStart(2, '0')}`;
    const r = await get('https://www.addic7ed.com/srch.php?search=' + encodeURIComponent(term) + '&Submit=Search', { redirect: 'follow' });
    let html = await r.text(); let page = r.url;
    if (!/class="tabel95"/.test(html)) {
      const link = (/href="(serie\/[^"]+\/\d+\/\d+\/[^"]+)"/.exec(html) || [])[1];
      if (!link) return [];
      page = 'https://www.addic7ed.com/' + link;
      html = await (await get(page)).text();
    }
    const want = LNAME[q.lang] || q.lang;
    const out = [];
    for (const block of html.split('class="tabel95"').slice(1)) {
      const version = ((/Version ([^,<]+)/.exec(block) || [])[1] || 'Addic7ed').trim();
      const re = /class="language">([^<]+)<[\s\S]*?<b>([^<]*Completed|[^<]*%)[\s\S]*?href="(\/(?:original|updated)\/[^"]+)"/g;
      let m;
      while ((m = re.exec(block))) {
        if (!m[1].trim().startsWith(want) || !/Completed/.test(m[2])) continue;
        out.push({ provider: 'Addic7ed', name: version + (m[1].includes('Latin') ? ' (Latino)' : ''), lang: q.lang, downloads: 0, hearingImpaired: /hearing/i.test(block),
          id: enc({ p: 'addic7ed', u: m[3], ref: page }) });
      }
    }
    return out.slice(0, 10);
  },
};

async function fetchSubtitle(id) {
  const x = dec(id);
  if (x.p === 'opensubtitles') {
    const auth = await osAuth().catch(() => null);
    const r = await get('https://api.opensubtitles.com/api/v1/download', {
      method: 'POST', headers: { 'Api-Key': OS_KEY, 'Content-Type': 'application/json', Accept: 'application/json', ...(auth ? { Authorization: 'Bearer ' + auth } : {}) },
      body: JSON.stringify({ file_id: x.f, sub_format: 'srt' }),
    });
    const link = (await r.json()).link;
    if (!link) throw new Error('OpenSubtitles download limit reached');
    return { text: decodeText(Buffer.from(await (await get(link)).arrayBuffer())), ext: 'srt' };
  }
  if (x.p === 'subdl') return fromZip(Buffer.from(await (await get('https://dl.subdl.com' + x.u)).arrayBuffer()));
  if (x.p === 'yify') {
    const zip = 'https://yifysubtitles.ch' + x.u.replace('/subtitles/', '/subtitle/') + '.zip';
    return fromZip(Buffer.from(await (await get(zip)).arrayBuffer()));
  }
  if (x.p === 'addic7ed') {
    const buf = Buffer.from(await (await get('https://www.addic7ed.com' + x.u, { headers: { Referer: x.ref } })).arrayBuffer());
    if (buf.slice(0, 15).toString().includes('<!DOCTYPE')) throw new Error('Addic7ed download limit reached');
    return { text: decodeText(buf), ext: 'srt' };
  }
  throw new Error('unknown provider');
}

// ---------------------------------------------------------------- HTTP

function send(req, res, status, body, type = 'application/json; charset=utf-8') {
  let data = Buffer.from(typeof body === 'string' ? body : JSON.stringify(body));
  const headers = { 'Content-Type': type, 'Access-Control-Allow-Origin': '*', 'Access-Control-Allow-Headers': 'X-Plex-Token' };
  if (data.length > 2048 && /gzip/.test(req.headers['accept-encoding'] || '')) { data = zlib.gzipSync(data); headers['Content-Encoding'] = 'gzip'; }
  res.writeHead(status, headers);
  res.end(data);
}

http.createServer(async (req, res) => {
  const u = new URL(req.url, 'http://x');
  if (req.method === 'OPTIONS') return send(req, res, 204, '');
  if (liveCheck(req, res, u, send)) return;   // /live/…: stream ids only, for TV Hub apps on your panel
  if (u.pathname === '/health') return send(req, res, 200, { ok: true, titles: Object.keys(db.items).length, stamp: db.stamp, providers: { opensubtitles: !!OS_KEY, subdl: !!SUBDL_KEY, yify: true, addic7ed: true } });
  const token = req.headers['x-plex-token'] || u.searchParams.get('token');
  if (!(await hasAccess(token))) return send(req, res, 401, { error: 'Sign in with a Plex account that has access to this server.' });
  try {
    if (u.pathname === '/catalog') {
      // ?since=<stamp> returns only titles changed since then (and the list of keys, to drop removed ones).
      const since = +(u.searchParams.get('since') || 0);
      const lib = u.searchParams.get('lib');
      let items = Object.values(db.items);
      if (lib) items = items.filter((i) => i.lib === lib);
      const changed = since ? items.filter((i) => (i.updated || 0) * 1000 > since - 3600_000 || i.added * 1000 > since - 3600_000) : items;
      return send(req, res, 200, { server: db.machineId, stamp: db.stamp, libs: db.libs, items: since ? changed : items, keys: since ? items.map((i) => i.rk) : undefined });
    }
    if (u.pathname === '/subs/search') {
      const q = Object.fromEntries(['imdb', 'tmdb', 'title', 'year', 'season', 'episode', 'lang'].map((k) => [k, u.searchParams.get(k) || '']));
      q.lang = (q.lang || 'es').slice(0, 2).toLowerCase();
      const want = (u.searchParams.get('providers') || 'opensubtitles,subdl,yify,addic7ed').split(',');
      const results = await Promise.all(want.filter((p) => providers[p]).map((p) => providers[p](q).catch((e) => { log(p, e.message); return []; })));
      return send(req, res, 200, results.flat().sort((a, b) => b.downloads - a.downloads));
    }
    if (u.pathname === '/subs/file') {
      const s = await fetchSubtitle(u.searchParams.get('id') || '');
      const type = s.ext === 'vtt' ? 'text/vtt' : s.ext === 'ass' || s.ext === 'ssa' ? 'text/x-ssa' : 'application/x-subrip';
      return send(req, res, 200, s.text, type + '; charset=utf-8');
    }
    send(req, res, 404, { error: 'not found' });
  } catch (e) {
    send(req, res, 502, { error: e.message });
  }
}).listen(PORT, () => log(`TV Hub catalog on :${PORT}`));

refresh();
setInterval(refresh, REFRESH_MIN * 60_000);
