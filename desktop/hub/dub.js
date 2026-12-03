// AI dubbing on the PC, the same API TV Hub already uses (so any TV Hub that points here works):
//   POST /dub {url, lang, start, duration, engine?} -> {id, segment, offset}
//   GET /dub/<id>/status, GET /dub/<id>/audio.m3u8 and /dub/<id>/<n>.ts, POST /dub/<id>/position, DELETE /dub/<id>
// Engines:
//   elevenlabs - ElevenLabs Dubbing: the original actors' voices, cloned, in the new language, with the music and
//                effects kept. Sent in 2-minute pieces just ahead of you (paid per minute by ElevenLabs).
//   local      - free, on this PC: whisper.cpp writes down what's said, Claude (or LibreTranslate) translates,
//                Piper speaks it over the original sound turned down.
// Every finished piece is kept, so watching again (on any TV) costs nothing and starts at once.
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const store = require('./store');
const tools = require('./tools');
const ai = require('./ai');

const SEG = 20;              // seconds per HLS piece
const CHUNK = 120;           // seconds sent to ElevenLabs at a time
const AHEAD = 600;
const VOICES = {
  es: 'es/es_MX/claude/high/es_MX-claude-high', en: 'en/en_US/lessac/medium/en_US-lessac-medium',
  fr: 'fr/fr_FR/siwis/medium/fr_FR-siwis-medium', pt: 'pt/pt_BR/faber/medium/pt_BR-faber-medium',
  de: 'de/de_DE/thorsten/medium/de_DE-thorsten-medium', it: 'it/it_IT/paola/medium/it_IT-paola-medium',
};
const EL_LANGS = ['en', 'es', 'fr', 'pt', 'de', 'it', 'ja', 'ko', 'zh', 'hi', 'ar', 'ru', 'pl', 'tr', 'nl', 'sv', 'id', 'fil', 'vi', 'uk',
  'el', 'cs', 'fi', 'ro', 'da', 'bg', 'ms', 'sk', 'hr', 'ta', 'hu', 'no'];
const sessions = new Map();

function engineFor(asked) {
  const e = asked && asked !== 'auto' ? asked : store.get('dubEngine', 'auto');
  if (e === 'elevenlabs' || e === 'local') return e;
  return store.get('elevenKey') ? 'elevenlabs' : 'local';
}

function mediaKey(url, lang, engine) {
  let id = url;
  try { const u = new URL(url); u.searchParams.delete('X-Plex-Token'); u.searchParams.delete('t'); id = u.pathname + u.search; } catch (_) {}
  return crypto.createHash('sha1').update(`${id}|${lang}|${engine}`).digest('hex').slice(0, 20);
}

function allowed(url) {
  try {
    const u = new URL(url);
    if (!/^https?:$/.test(u.protocol)) return false;
    return u.searchParams.has('X-Plex-Token') || (u.pathname.startsWith('/files/raw') && u.port === String(store.get('port', 8793)));
  } catch (_) { return false; }
}

// ---------------------------------------------------------------------------------------- ElevenLabs
const EL = 'https://api.elevenlabs.io';
async function elevenDub(mp3, lang) {
  const key = store.get('elevenKey');
  if (!key) throw new Error('Add your ElevenLabs API key in TV Hub for Windows > AI.');
  const form = new FormData();
  form.append('file', new Blob([fs.readFileSync(mp3)], { type: 'audio/mpeg' }), 'piece.mp3');
  form.append('target_lang', lang);
  form.append('source_lang', 'auto');
  form.append('num_speakers', '0');
  form.append('name', 'TV Hub ' + path.basename(path.dirname(mp3)));
  let r = await fetch(EL + '/v1/dubbing', { method: 'POST', headers: { 'xi-api-key': key }, body: form });
  if (!r.ok) throw new Error('ElevenLabs: ' + r.status + ' ' + (await r.text()).slice(0, 200));
  const { dubbing_id: id } = await r.json();
  for (let i = 0; i < 400; i++) {
    await new Promise((res) => setTimeout(res, 4000));
    r = await fetch(`${EL}/v1/dubbing/${id}`, { headers: { 'xi-api-key': key } });
    if (!r.ok) continue;
    const st = await r.json();
    if (st.status === 'failed' || st.error) throw new Error('ElevenLabs: ' + (st.error || 'dubbing failed'));
    if (st.status === 'dubbed') break;
  }
  r = await fetch(`${EL}/v1/dubbing/${id}/audio/${lang}`, { headers: { 'xi-api-key': key } });
  if (!r.ok) throw new Error('ElevenLabs download: ' + r.status);
  const out = mp3.replace(/\.mp3$/, '.dub.mp3');
  fs.writeFileSync(out, Buffer.from(await r.arrayBuffer()));
  fetch(`${EL}/v1/dubbing/${id}`, { method: 'DELETE', headers: { 'xi-api-key': key } }).catch(() => {});
  const used = store.get('elevenMinutes', {}); const m = new Date().toISOString().slice(0, 7);
  used[m] = (used[m] || 0) + CHUNK / 60; store.set('elevenMinutes', used);
  return out;
}

// --------------------------------------------------------------------------------------------- local
let whisperModel = null;
async function localPiece(s, k, work) {
  const t = k * SEG;
  const ff = tools.ffmpeg();
  const speech = path.join(work, 'speech.wav'), bg = path.join(work, 'bg.wav');
  await tools.run(ff, ['-y', '-ss', String(t), '-i', s.url, '-t', String(SEG), '-map', '0:a:0', '-ac', '1', '-ar', '16000', speech]);
  await tools.run(ff, ['-y', '-ss', String(t), '-i', s.url, '-t', String(SEG), '-map', '0:a:0', '-ac', '2', '-ar', '44100', bg]);
  const whisper = await tools.tool('whisper');
  const size = store.get('whisperModel', 'base');
  whisperModel = await tools.asset('whisper', `ggml-${size}.bin`, `https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-${size}.bin`);
  const base = path.join(work, 'words');
  await tools.run(whisper, ['-m', whisperModel, '-f', speech, '-l', 'auto', '-oj', '-of', base, '-np']);
  const segs = (JSON.parse(fs.readFileSync(base + '.json', 'utf8')).transcription || [])
    .map((x) => ({ from: x.offsets.from / 1000, to: x.offsets.to / 1000, text: (x.text || '').replace(/\[.*?\]|\(.*?\)/g, '').trim() }))
    .filter((x) => x.text);
  const said = segs.length ? await ai.translate(segs.map((x) => x.text), s.lang, 'spoken dialogue to be read aloud as a dub') : [];
  const vp = VOICES[s.lang];
  if (!vp) throw new Error(`No free voice for ${ai.langName(s.lang)}: use ElevenLabs for that language.`);
  const name = vp.split('/').pop();
  const hf = 'https://huggingface.co/rhasspy/piper-voices/resolve/v1.0.0/' + vp;
  const onnx = await tools.asset('voices', name + '.onnx', hf + '.onnx');
  await tools.asset('voices', name + '.onnx.json', hf + '.onnx.json');
  const piper = await tools.tool('piper');
  const inputs = ['-i', bg], graph = ['[0]volume=0.22[b]'], labels = ['[b]'];
  for (let i = 0; i < segs.length; i++) {
    const raw = path.join(work, `v${i}.wav`), fit = path.join(work, `f${i}.wav`);
    await tools.run(piper, ['--model', onnx, '--output_file', raw], { input: said[i], cwd: path.dirname(piper) });
    const room = Math.max(0.6, segs[i].to - segs[i].from + 0.4);
    const speed = Math.min(1.6, Math.max(1.0, (await tools.durationOf(raw)) / room));
    await tools.run(ff, ['-y', '-i', raw, '-filter:a', `atempo=${speed.toFixed(3)}`, '-ar', '44100', '-ac', '2', fit]);
    inputs.push('-i', fit);
    const ms = Math.round(segs[i].from * 1000);
    graph.push(`[${i + 1}]adelay=${ms}|${ms},volume=1.6[v${i}]`); labels.push(`[v${i}]`);
  }
  graph.push(labels.join('') + `amix=inputs=${labels.length}:normalize=0:duration=first[out]`);
  await tools.run(ff, ['-y', ...inputs, '-filter_complex', graph.join(';'), '-map', '[out]', '-c:a', 'aac', '-b:a', '128k',
    '-t', String(SEG), '-output_ts_offset', String(t), '-f', 'mpegts', path.join(s.dir, `${k}.ts`)]);
}

async function elevenPieces(s, k, work) {
  const t = k * SEG;
  const ff = tools.ffmpeg();
  const mp3 = path.join(work, 'piece.mp3');
  await tools.run(ff, ['-y', '-ss', String(t), '-i', s.url, '-t', String(CHUNK), '-map', '0:a:0', '-ac', '2', '-ar', '44100', '-b:a', '160k', mp3]);
  const dubbed = await elevenDub(mp3, s.lang);
  const n = CHUNK / SEG;
  for (let j = 0; j < n; j++) {
    const out = path.join(s.dir, `${k + j}.ts`);
    if (fs.existsSync(out)) continue;
    await tools.run(ff, ['-y', '-ss', String(j * SEG), '-i', dubbed, '-t', String(SEG), '-c:a', 'aac', '-b:a', '160k', '-ac', '2',
      '-output_ts_offset', String(t + j * SEG), '-f', 'mpegts', out]).catch(() => {});
  }
  return n;
}

// ------------------------------------------------------------------------------------------- sessions
class Session {
  constructor({ url, lang, start = 0, duration = 0, engine, ahead = false }) {
    this.id = crypto.randomBytes(6).toString('hex');
    this.url = url; this.lang = lang; this.engine = engineFor(engine);
    this.duration = +duration || 0;
    this.k0 = Math.floor((+start || 0) / SEG);
    this.key = mediaKey(url, lang, this.engine);
    this.dir = store.dir('dubs', this.key);
    this.clientPos = +start || 0; this.seen = Date.now(); this.ahead = ahead;
    this.done = false; this.error = null; this.stopped = false;
    this.title = ''; this.progress = 0;
    this.work().catch(() => {});
  }
  has(k) { return fs.existsSync(path.join(this.dir, `${k}.ts`)); }
  /** Seconds of voice ready from the start point, without gaps. */
  ready() { let k = this.k0; while (this.has(k)) k++; return (k - this.k0) * SEG; }
  playlist() {
    const lines = ['#EXTM3U', '#EXT-X-VERSION:3', `#EXT-X-TARGETDURATION:${SEG + 1}`, '#EXT-X-PLAYLIST-TYPE:EVENT', '#EXT-X-MEDIA-SEQUENCE:0'];
    let k = this.k0;
    while (this.has(k)) { lines.push(`#EXTINF:${SEG.toFixed(3)},`, `${k}.ts`); k++; }
    if (this.done) lines.push('#EXT-X-ENDLIST');
    return lines.join('\n') + '\n';
  }
  async work() {
    let k = this.k0;
    try {
      while (!this.stopped) {
        const t = k * SEG;
        if (this.duration && t >= this.duration) break;
        if (!this.ahead && Date.now() - this.seen > 300000) break;
        if (!this.ahead && t - this.clientPos > AHEAD) { await new Promise((r) => setTimeout(r, 2000)); continue; }
        if (this.has(k)) { k++; continue; }
        const work = fs.mkdtempSync(path.join(store.dir('work'), 'd-'));
        try {
          if (this.engine === 'elevenlabs') k += await elevenPieces(this, k, work);
          else { await localPiece(this, k, work); k++; }
        } finally { fs.rmSync(work, { recursive: true, force: true }); }
        if (this.duration) this.progress = Math.min(1, (k * SEG) / this.duration);
      }
    } catch (e) { this.error = String(e.message || e).slice(0, 300); }
    this.done = true;
  }
}

function start(o) {
  if (!allowed(o.url || '')) throw Object.assign(new Error('Only Plex links (with your Plex sign-in) or this PC\'s files can be dubbed.'), { code: 403 });
  const engine = engineFor(o.engine);
  if (engine === 'local' && !VOICES[o.lang]) throw Object.assign(new Error(`No free voice for ${ai.langName(o.lang)}. Add an ElevenLabs key for it.`), { code: 400 });
  if (engine === 'elevenlabs' && !EL_LANGS.includes(o.lang)) throw Object.assign(new Error('ElevenLabs can\'t dub into that language.'), { code: 400 });
  for (const [k, v] of sessions) if (v.done && Date.now() - v.seen > 600000) sessions.delete(k);
  const busy = [...sessions.values()].filter((v) => !v.done).length;
  if (busy >= +store.get('dubMax', 3)) throw Object.assign(new Error('The PC is dubbing too many things at once. Try again in a few minutes.'), { code: 503 });
  const s = new Session(o);
  s.title = o.title || '';
  sessions.set(s.id, s);
  return s;
}

function list() {
  return [...sessions.values()].map((s) => ({ id: s.id, title: s.title, lang: s.lang, engine: s.engine, ready: s.ready(), done: s.done,
    error: s.error, ahead: s.ahead, progress: s.progress }));
}

/** Handles /dub routes. Returns true when handled. */
async function route(req, res, parts, body, send) {
  if (parts[0] !== 'dub') return false;
  if (req.method === 'POST' && parts.length === 1) {
    try { const s = start(await body()); send(200, { id: s.id, segment: SEG, offset: s.k0 * SEG, engine: s.engine }); }
    catch (e) { send(e.code || 500, { error: e.message }); }
    return true;
  }
  const s = sessions.get(parts[1]);
  if (!s) { send(404, { error: 'Not found' }); return true; }
  s.seen = Date.now();
  if (req.method === 'DELETE') { if (!s.ahead) s.stopped = true; sessions.delete(s.id); send(200, { ok: true }); return true; }
  if (parts[2] === 'position') { const b = await body(); s.clientPos = +b.pos || s.clientPos; send(200, { ok: true }); return true; }
  if (parts[2] === 'status') { send(200, { ready: s.ready(), done: s.done, error: s.error, offset: s.k0 * SEG, engine: s.engine }); return true; }
  if (parts[2] === 'audio.m3u8') { send(200, s.playlist(), 'application/vnd.apple.mpegurl'); return true; }
  const m = /^(\d+)\.ts$/.exec(parts[2] || '');
  if (m && s.has(+m[1])) { send(200, fs.readFileSync(path.join(s.dir, parts[2])), 'video/mp2t'); return true; }
  send(404, { error: 'Not ready' });
  return true;
}

module.exports = { route, start, list, sessions, VOICES, EL_LANGS, SEG };
