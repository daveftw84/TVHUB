// TV Hub live channel check for your own Xtream Codes / XUI panel.
//
// - Tests every live channel on the panel like a viewer would (one connection at a time by default): a full test
//   every day at CHECK_HOUR_UTC (10:00 UTC, the middle of the night in the Americas; CHECK_DAYS sets more days between
//   full tests, never more than 30), and the channels found down again every RECHECK_HOURS (6).
// - A channel that's down is hidden in TV Hub apps until a test finds it working again. Event categories (PPV, UFC,
//   "NFL 04: …" placeholders) are never tested or hidden: they're often dark between events.
// - Before anything is hidden, a failing channel is tried a second time. If more than half of a full test fails, the
//   problem is the panel or the test line (connection limit, expired line), so nothing changes and it tries again
//   the next day.
// - Channels with no guide id are matched to your XMLTV guide by name. Channels with no category get one: the
//   category of the same channel elsewhere in your lineup, else your existing category for its country and kind
//   (sports, news, kids, movies…), else the kind.
// - /live/report is what the apps read: stream ids only (no names, no addresses; the panel's hostnames as hashes).
//   /live/status shows progress; with ?key=ADMIN_KEY it lists the down channels by name.
//   POST /live/check?key=ADMIN_KEY[&kind=recheck] starts a test now.
//
// Environment: XC_URL (panel address, e.g. http://panel.example.com:8080), XC_USER / XC_PASS (a test line that has
// every bouquet), EPG_URL (optional; the panel's xmltv.php otherwise), CHECK_DAYS (1), CHECK_HOUR_UTC (10),
// RECHECK_HOURS (6), CHECK_CONNECTIONS (1), PANEL_HOSTS (other addresses your playlists use, comma-separated), EVENT_WORDS (regex for
// event category names), CHECK_UA (user agent), ADMIN_KEY.
//
// It doesn't look for replacement streams anywhere else: a hidden channel comes back when its own stream works again,
// and the apps already switch to another copy of the same channel in your lineup when one fails.

const fs = require('fs');
const path = require('path');
const zlib = require('zlib');
const crypto = require('crypto');
const { Readable } = require('stream');

const HOUR = 3600_000;
const DAY = 24 * HOUR;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const sha1 = (s) => crypto.createHash('sha1').update(String(s).toLowerCase()).digest('hex');
const hostOf = (u) => { try { return new URL(/^https?:\/\//.test(u) ? u : 'http://' + u).hostname.toLowerCase(); } catch (_) { return ''; } };

// "US| ESPN HD" -> { country: "US", n: "espn" }. Keeps "+1" (time-shifted channels are different channels).
const PREFIX = /^\W*([a-z]{2,3})\s*[:|\-]+\s*/i;
function parts(name) {
  let s = String(name || '').trim();
  const m = s.match(PREFIX);
  if (m) s = s.slice(m[0].length);
  const n = s.toLowerCase()
    .replace(/\b(hd|fhd|uhd|sd|4k|hevc|h\.?265|1080p?|720p?|50fps|60fps|backup|vip|raw|multi|ᴴᴰ|ᵁᴴᴰ)\b/g, ' ')
    .replace(/[^\p{L}\p{N}+]+/gu, '');
  return { country: m ? m[1].toUpperCase() : '', n };
}

// The kind of channel, from its name (for channels with no category). First match wins.
const KINDS = [
  ['Adult', /xxx|adult|18\+|playboy|hustler|brazzers|vivid|penthouse|redlight/i],
  ['Kids', /kids|junior|disney ?(jr|junior|channel|xd)|nick(elodeon| ?jr|toons)?|cartoon|boomerang|baby ?tv|pbs kids|duck ?tv|universal kids|discovery family|treehouse|cbeebies|cbbc|clan\b|infantil/i],
  ['Sports', /sport|espn|bein|tsn|dazn|nfl|nba|mlb|nhl|golf|tennis|racing|\bf1\b|motogp|wwe|ufc|boxing|cricket|rugby|soccer|f[uú]tbol|\bliga\b|premier league|eurosport|tyc|tudn|fox deportes|deportes/i],
  ['News', /news|cnn|msnbc|cnbc|bloomberg|fox business|sky news|al ?jazeera|euronews|france ?24|\bdw\b|noticias|newsmax|c-?span|\bcp24\b/i],
  ['Music', /music|mtv|vh1|\bcmt\b|bet jams|stingray|vevo|hits|m[uú]sica|radio/i],
  ['Documentary', /discovery|nat ?geo|national geographic|history|animal planet|science|smithsonian|documentar|investigation|viceland|love nature/i],
  ['Movies', /movie|cinema|cine|film|hbo|showtime|starz|cinemax|\btcm\b|\bamc\b|mgm|epix|sky cinema|hallmark|pel[ií]culas|lifetime movie/i],
  ['Religious', /gospel|catholic|ewtn|\btbn\b|daystar|christian|church|islam|quran|religio|\bgod\b/i],
  ['Entertainment', /comedy|\be!|bravo|\btlc\b|hgtv|food|travel|a&e|lifetime|usa network|syfy|\btbs\b|\btnt\b|\bfx\b|freeform|\babc\b|\bnbc\b|\bcbs\b|\bfox\b|\bcw\b|\bpbs\b|\bion\b|entertainment/i],
];
// Words that name each kind inside your category names ("US| SPORTS", "UK NEWS", "LATINO | DEPORTES").
const KIND_WORDS = {
  Adult: /adult|xxx|18\+/i, Kids: /kid|child|infantil|family/i, Sports: /sport|deport/i, News: /news|noticia/i,
  Music: /music|m[uú]sica/i, Documentary: /doc/i, Movies: /movie|cinema|cine|film|pel[ií]cula/i,
  Religious: /relig|faith|christian/i, Entertainment: /entertain|general|variety|entreten/i,
};
const kindOf = (name) => (KINDS.find(([, re]) => re.test(name)) || [])[0] || '';

const decodeXml = (s) => s.replace(/&(amp|lt|gt|quot|apos|#\d+|#x[0-9a-f]+);/gi, (m, e) => {
  const k = e.toLowerCase();
  if (k === 'amp') return '&'; if (k === 'lt') return '<'; if (k === 'gt') return '>'; if (k === 'quot') return '"'; if (k === 'apos') return "'";
  const code = k.startsWith('#x') ? parseInt(k.slice(2), 16) : parseInt(k.slice(1), 10);
  return Number.isFinite(code) ? String.fromCodePoint(code) : m;
});

module.exports = function liveCheck({ DATA, log }) {
  const XC = (process.env.XC_URL || '').trim().replace(/\/$/, '').replace(/^(?!https?:\/\/)/, 'http://');
  const USER = process.env.XC_USER || '';
  const PASS = process.env.XC_PASS || '';
  const enabled = !!(process.env.XC_URL && USER && PASS);
  const DAYS = Math.min(30, Math.max(1, Math.round(+(process.env.CHECK_DAYS || 1)) || 1));
  const START = +(process.env.CHECK_HOUR_UTC || 10);
  const START_HOUR = Number.isFinite(START) ? Math.min(23, Math.max(0, Math.floor(START))) : 10;
  const RECHECK = Math.max(1, +(process.env.RECHECK_HOURS || 6)) * HOUR;
  const CONN = Math.min(8, Math.max(1, +(process.env.CHECK_CONNECTIONS || 1)));
  const UA = process.env.CHECK_UA || 'VLC/3.0.20 LibVLC/3.0.20';
  const ADMIN = process.env.ADMIN_KEY || '';
  const EVENT_CAT = new RegExp(process.env.EVENT_WORDS || 'event|ppv|pay.?per.?view|sunday ticket|game ?pass|espn\\+|peacock|dazn|flo ?sports|fanatiz|league pass|center ice|mlb\\.tv|ncaa|ufc|boxing|fight|wwe|aew', 'i');
  const EVENT_NAME = /\s(vs?\.?|versus|x)\s|\s@\s|\b\d{1,2}:\d{2}\s*(am|pm)?\b|\bppv\b|\bevent\b/i;
  const FILE = path.join(DATA, 'livecheck.json');

  let st = { lastFull: 0, lastRecheck: 0, streams: {}, hosts: [], epg: {}, cats: {}, events: 0, total: 0 };
  try { st = { ...st, ...JSON.parse(fs.readFileSync(FILE, 'utf8')) }; } catch (_) {}
  const save = () => { fs.writeFileSync(FILE + '.tmp', JSON.stringify(st)); fs.renameSync(FILE + '.tmp', FILE); };
  let running = null;

  const q = (s) => encodeURIComponent(s);
  async function api(action) {
    const r = await fetch(`${XC}/player_api.php?username=${q(USER)}&password=${q(PASS)}${action ? '&action=' + action : ''}`,
      { headers: { 'User-Agent': UA }, signal: AbortSignal.timeout(120000) });
    if (!r.ok) throw new Error(`panel answered ${r.status}`);
    return r.json();
  }
  const catIds = (s) => {
    const many = Array.isArray(s.category_ids) ? s.category_ids.map(String) : [];
    return [...new Set([s.category_id != null ? String(s.category_id) : null, ...many].filter((x) => x && x !== 'null'))];
  };

  // The panel's live lineup: where streams are served from, categories, and which categories are events.
  async function lineup() {
    const info = await api('');
    if (!info.user_info || String(info.user_info.auth) !== '1') throw new Error('the panel refused the test line (XC_USER / XC_PASS)');
    const si = info.server_info || {};
    const proto = si.server_protocol || 'http';
    const port = proto === 'https' ? (si.https_port || si.port) : si.port;
    const base = si.url ? `${proto}://${si.url}${port ? ':' + port : ''}` : XC;
    const catName = Object.fromEntries(((await api('get_live_categories')) || []).map((c) => [String(c.category_id), String(c.category_name || '').trim()]));
    const raw = (await api('get_live_streams')) || [];
    const byCat = {};
    for (const s of raw) for (const c of catIds(s)) (byCat[c] = byCat[c] || []).push(s);
    const eventCats = new Set(Object.entries(byCat).filter(([c, list]) => EVENT_CAT.test(catName[c] || '')
      || list.filter((s) => EVENT_NAME.test(String(s.name || ''))).length >= Math.max(2, Math.floor(list.length * 0.3))).map(([c]) => c));
    const streams = raw.filter((s) => s.stream_id != null).map((s) => {
      const cats = catIds(s);
      return { id: String(s.stream_id), name: String(s.name || '').trim(), cats, epg: String(s.epg_channel_id || '').trim(), event: cats.some((c) => eventCats.has(c)) };
    });
    const hosts = [hostOf(XC), hostOf(si.url || ''), ...(process.env.PANEL_HOSTS || '').split(',').map(hostOf)].filter(Boolean);
    return { base, streams, catName, hosts: [...new Set(hosts)] };
  }

  // One test: the stream must start sending MPEG-TS (or an HLS playlist) and deliver 64 KB within 12 seconds.
  async function probe(base, id) {
    const ctl = new AbortController();
    const timer = setTimeout(() => ctl.abort(), 12000);
    let bytes = 0;
    let head = null;
    try {
      const r = await fetch(`${base}/live/${q(USER)}/${q(PASS)}/${id}.ts`, { headers: { 'User-Agent': UA }, redirect: 'follow', signal: ctl.signal });
      if (!r.ok) return { ok: false, why: 'HTTP ' + r.status };
      if (/text\/html|json/i.test(r.headers.get('content-type') || '')) return { ok: false, why: 'not a video' };
      for await (const chunk of r.body) {
        const b = Buffer.from(chunk);
        head = head ? (head.length < 4096 ? Buffer.concat([head, b]).subarray(0, 4096) : head) : b.subarray(0, 4096);
        bytes += b.length;
        if (head.subarray(0, 7).toString() === '#EXTM3U') return { ok: /#EXTINF/.test(head.toString()), why: 'empty HLS playlist' };
        if (bytes >= 65536) break;
      }
      if (bytes < 65536) return { ok: false, why: bytes ? 'stopped sending' : 'no data' };
      let ts = false;
      for (let k = 0; k < 188 && !ts; k++) ts = head[k] === 0x47 && head[k + 188] === 0x47 && head[k + 376] === 0x47;
      return ts ? { ok: true } : { ok: false, why: 'not a TV stream' };
    } catch (e) {
      return { ok: false, why: bytes ? 'too slow' : (e.name === 'AbortError' ? 'timed out' : e.message) };
    } finally {
      clearTimeout(timer);
      ctl.abort();   // closes the connection right away (the panel counts it as a viewer while it's open)
    }
  }

  // XMLTV <channel> entries (id + display names). Stops at the first <programme>, so huge guides are quick.
  async function guideChannels(url) {
    const r = await fetch(url, { headers: { 'User-Agent': UA }, signal: AbortSignal.timeout(300000) });
    if (!r.ok) throw new Error('guide answered ' + r.status);
    const src = Readable.fromWeb(r.body);
    const out = [];
    let text = '';
    const dec = new TextDecoder();
    await new Promise((resolve, reject) => {
      let first = true, gz = null, done = false;
      const finish = () => { if (!done) { done = true; src.destroy(); if (gz) gz.destroy(); resolve(); } };
      const onText = (chunk) => {
        if (done) return;
        text += dec.decode(chunk, { stream: true });
        const re = /<channel\b[^>]*?\bid\s*=\s*"([^"]*)"[^>]*>([\s\S]*?)<\/channel>/g;
        let m, end = 0;
        while ((m = re.exec(text))) {
          const names = [...m[2].matchAll(/<display-name[^>]*>([^<]*)<\/display-name>/g)].map((x) => decodeXml(x[1]).trim()).filter(Boolean);
          out.push({ id: decodeXml(m[1]).trim(), names });
          end = re.lastIndex;
        }
        text = text.slice(end);
        if (text.includes('<programme') || text.length > 8e6) finish();
      };
      src.on('data', (c) => {
        if (first) { first = false; if (c[0] === 0x1f && c[1] === 0x8b) { gz = zlib.createGunzip(); gz.on('data', onText); gz.on('end', finish); gz.on('error', (e) => (done ? null : reject(e))); } }
        if (gz) gz.write(c); else onText(c);
      });
      src.on('end', () => (gz ? gz.end() : finish()));
      src.on('error', (e) => (done ? resolve() : reject(e)));
    });
    return out;
  }

  // Guide ids for channels the panel has none for: the same name in the guide (the same country first).
  async function matchGuide(L) {
    const need = L.streams.filter((s) => !s.epg && !s.event);
    if (!need.length) return {};
    const guide = await guideChannels(process.env.EPG_URL || `${XC}/xmltv.php?username=${q(USER)}&password=${q(PASS)}`);
    const byName = new Map();
    for (const g of guide) {
      for (const label of [...g.names, g.id.replace(/\.[a-z]{2,3}$/i, '')]) {
        const n = parts(label).n;
        if (n.length < 2) continue;
        if (!byName.has(n)) byName.set(n, []);
        byName.get(n).push(g.id);
      }
    }
    // Ids the lineup already uses for the same name are the surest match.
    const used = new Map();
    for (const s of L.streams) if (s.epg) { const n = parts(s.name).n; if (n && !used.has(n)) used.set(n, s.epg); }
    const out = {};
    for (const s of need) {
      const { country, n } = parts(s.name);
      if (n.length < 2) continue;
      const ids = [...new Set(byName.get(n) || [])];
      const pick = used.get(n) || (country && ids.find((id) => new RegExp(`\\.${country}$|\\b${country}\\b`, 'i').test(id))) || (ids.length === 1 ? ids[0] : null);
      if (pick) out[s.id] = pick;
    }
    return out;
  }

  // Categories for channels that have none (or "Uncategorized" / "Other").
  function categorize(L) {
    const blank = (name) => !name || /^(uncategori[sz]ed|other|others|none|misc|null|undefined|-+)$/i.test(name.trim());
    const named = (s) => s.cats.map((c) => L.catName[c]).filter((x) => !blank(x));
    const sameEpg = new Map(), sameName = new Map();
    for (const s of L.streams) {
      const c = named(s)[0];
      if (!c || s.event) continue;
      if (s.epg && !sameEpg.has(s.epg)) sameEpg.set(s.epg, c);
      const n = parts(s.name).n;
      if (n && !sameName.has(n)) sameName.set(n, c);
    }
    const catList = [...new Set(Object.values(L.catName).filter((x) => !blank(x)))];
    const out = {};
    for (const s of L.streams) {
      if (s.event || named(s).length) continue;
      const { country, n } = parts(s.name);
      let c = (s.epg && sameEpg.get(s.epg)) || sameName.get(n);
      if (!c) {
        const kind = kindOf(s.name);
        if (kind) {
          const words = KIND_WORDS[kind];
          const countryRe = country ? new RegExp(`(^|\\W)${country}(\\W|$)`, 'i') : null;
          c = catList.find((x) => words.test(x) && countryRe && countryRe.test(x)) || (!country && catList.find((x) => words.test(x)))
            || (country ? `${country} ${kind}` : kind);
        }
      }
      if (c) out[s.id] = c;
    }
    return out;
  }

  async function run(kind) {
    if (running || !enabled) return;
    running = { kind, done: 0, total: 0, down: 0, started: Date.now() };
    try {
      const L = await lineup();
      const now = Date.now();
      const tests = L.streams.filter((s) => !s.event && (kind === 'full' || st.streams[s.id]?.down));
      running.total = tests.length;
      log(`live check (${kind}): testing ${tests.length} channels (${L.streams.filter((s) => s.event).length} event channels skipped)`);
      const results = {};
      let next = 0;
      const worker = async () => {
        while (next < tests.length) {
          const s = tests[next++];
          let r = await probe(L.base, s.id);
          if (!r.ok) { await sleep(15000); r = await probe(L.base, s.id); }   // a second try before calling it down
          results[s.id] = r;
          running.done++;
          if (!r.ok) running.down++;
          await sleep(400);   // lets the panel close the connection before the next one
        }
      };
      await Promise.all(Array.from({ length: CONN }, worker));
      const failed = Object.values(results).filter((r) => !r.ok).length;
      if (kind === 'full' && tests.length >= 20 && failed > tests.length / 2) {
        log(`live check: ${failed} of ${tests.length} failed, so the panel or the test line is the problem; nothing changed. Trying again tomorrow.`);
        st.lastFull = now - (DAYS - 1) * DAY;
        save();
        return;
      }
      if (kind === 'full') {
        st.fullHours = Math.round((Date.now() - now) / HOUR * 10) / 10;
        if (Date.now() - now > DAYS * DAY - 3 * HOUR)
          log(`live check: the full test took ${st.fullHours} hours, about as long as the time between tests. Raise CHECK_CONNECTIONS (up to the test line's connection limit) to finish sooner.`);
      }
      for (const s of tests) {
        const r = results[s.id];
        const prev = st.streams[s.id] || {};
        st.streams[s.id] = r.ok ? { name: s.name, tested: now } : { name: s.name, down: true, since: prev.down ? prev.since : now, why: r.why, tested: now };
      }
      const ids = new Set(L.streams.filter((s) => !s.event).map((s) => s.id));
      for (const id of Object.keys(st.streams)) if (!ids.has(id)) delete st.streams[id];   // gone from the panel, or now an event
      st.hosts = L.hosts.map(sha1);
      st.total = L.streams.length;
      st.events = L.streams.length - ids.size;
      st.cats = categorize(L);
      try { st.epg = await matchGuide(L); } catch (e) { log('live check: guide matching skipped:', e.message); }
      if (kind === 'full') st.lastFull = now;
      st.lastRecheck = now;
      save();
      log(`live check (${kind}) done: ${Object.values(st.streams).filter((x) => x.down).length} down, ${Object.keys(st.epg).length} guide ids and ${Object.keys(st.cats).length} categories filled in`);
    } catch (e) {
      log('live check failed:', e.message);
    } finally {
      running = null;
    }
  }

  // When the next full test starts: at START_HOUR (UTC) once CHECK_DAYS have passed, so it doesn't drift through the
  // day. After one that started off schedule (server down at that hour, a test started by hand) it's back on schedule
  // at the next slot at least 10 hours later, or 26 hours later at most.
  function nextFullAt() {
    if (!st.lastFull) return 0;
    const earliest = st.lastFull + DAYS * DAY - 14 * HOUR;
    const d = new Date(earliest);
    let slot = Date.UTC(d.getUTCFullYear(), d.getUTCMonth(), d.getUTCDate(), START_HOUR);
    if (slot < earliest) slot += DAY;
    return Math.min(slot, st.lastFull + DAYS * DAY + 2 * HOUR);
  }

  function tick() {
    if (!enabled || running) return;
    const now = Date.now();
    if (now >= nextFullAt()) run('full');
    else if (now - st.lastRecheck >= RECHECK && Object.values(st.streams).some((x) => x.down)) run('recheck');
  }
  if (enabled) { setTimeout(tick, 60_000); setInterval(tick, 10 * 60_000); }

  const downIds = () => Object.entries(st.streams).filter(([, x]) => x.down).map(([id]) => id);

  /** Handles /live/… requests; false for other paths. */
  return function handle(req, res, u, send) {
    if (!u.pathname.startsWith('/live/')) return false;
    if (!enabled) { send(req, res, 404, { error: 'Live channel check is off (set XC_URL, XC_USER and XC_PASS).' }); return true; }
    const admin = ADMIN && u.searchParams.get('key') === ADMIN;
    if (u.pathname === '/live/report') {
      send(req, res, 200, { updated: st.lastRecheck, lastFull: st.lastFull, hosts: st.hosts, down: downIds(), epg: st.epg, categories: st.cats });
      return true;
    }
    if (u.pathname === '/live/status') {
      const down = downIds();
      send(req, res, 200, {
        running, lastFull: st.lastFull || null, nextFull: st.lastFull ? nextFullAt() : null, fullTestHours: st.fullHours ?? null,
        lastRecheck: st.lastRecheck || null,
        channels: st.total, eventChannels: st.events, down: down.length, guideIdsFilled: Object.keys(st.epg).length, categoriesFilled: Object.keys(st.cats).length,
        downList: admin ? down.map((id) => ({ id, ...st.streams[id] })) : undefined,
      });
      return true;
    }
    if (u.pathname === '/live/check' && req.method === 'POST') {
      if (!admin) { send(req, res, 403, { error: 'Needs ?key=ADMIN_KEY.' }); return true; }
      const kind = u.searchParams.get('kind') === 'recheck' ? 'recheck' : 'full';
      if (running) { send(req, res, 409, { error: 'A test is already running.', running }); return true; }
      run(kind);
      send(req, res, 202, { started: kind });
      return true;
    }
    send(req, res, 404, { error: 'not found' });
    return true;
  };
};
