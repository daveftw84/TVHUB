// AI work for every TV Hub: the Claude connection (TVs use this PC's Anthropic key, so they need none of their
// own), subtitle and caption translation (LibreTranslate-compatible, so older TV Hub builds work too) and the
// assistant on the PC screen.
const https = require('https');
const store = require('./store');

const MODEL = 'claude-opus-5-5';
let client = null, clientKey = null;
function anthropic() {
  const key = store.get('anthropicKey');
  if (!key) throw new Error('Add your Anthropic API key in TV Hub for Windows > AI.');
  if (!client || clientKey !== key) { const Anthropic = require('@anthropic-ai/sdk'); client = new Anthropic({ apiKey: key }); clientKey = key; }
  return client;
}

/** Passes a TV's Claude request on to Anthropic with this PC's key (the TV signs in with its pairing token). */
function proxy(req, res, subPath) {
  const key = store.get('anthropicKey');
  if (!key) { res.writeHead(503, { 'Content-Type': 'application/json' }); return res.end(JSON.stringify({ type: 'error', error: { type: 'api_error', message: 'No Anthropic key on the PC hub.' } })); }
  const headers = {};
  for (const [k, v] of Object.entries(req.headers)) {
    if (['host', 'x-api-key', 'authorization', 'connection', 'content-length', 'accept-encoding'].includes(k)) continue;
    headers[k] = v;
  }
  headers['x-api-key'] = key;
  const up = https.request({ host: 'api.anthropic.com', path: subPath, method: req.method, headers }, (r) => {
    const h = { ...r.headers }; delete h['content-length'];
    res.writeHead(r.statusCode, h);
    r.pipe(res);
  });
  up.on('error', (e) => { if (!res.headersSent) res.writeHead(502); res.end(JSON.stringify({ type: 'error', error: { type: 'api_error', message: e.message } })); });
  req.pipe(up);
}

// ------------------------------------------------------------------------------------------- translation
const cache = new Map();
function remember(k, v) { cache.set(k, v); if (cache.size > 20000) cache.delete(cache.keys().next().value); }
const langName = (c) => { try { return new Intl.DisplayNames(['en'], { type: 'language' }).of(c) || c; } catch (_) { return c; } };

async function claudeLines(lines, to, context) {
  const r = await anthropic().messages.create({ cache_control: { type: 'ephemeral' },
    model: MODEL, max_tokens: 16000,
    output_config: { effort: 'low', format: { type: 'json_schema', schema: {
      type: 'object', properties: { lines: { type: 'array', items: { type: 'string' } } }, required: ['lines'], additionalProperties: false } } },
    system: `You translate ${context} into ${langName(to)}. Keep each line's meaning, tone and slang natural for viewers; keep names; ` +
      'return exactly one translated line per input line, in the same order. Lines already in the target language stay as they are.',
    messages: [{ role: 'user', content: JSON.stringify(lines) }],
  });
  const text = r.content.filter((b) => b.type === 'text').map((b) => b.text).join('');
  const out = JSON.parse(text).lines;
  if (!Array.isArray(out) || out.length !== lines.length) throw new Error('Translation came back with a different number of lines');
  return out;
}

async function libreLines(lines, to) {
  const base = String(store.get('libreUrl', '')).replace(/\/$/, '');
  if (!base) throw new Error('No translator: add an Anthropic key or a LibreTranslate address.');
  const r = await fetch(base + '/translate', { method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ q: lines, source: 'auto', target: to, format: 'text' }) });
  if (!r.ok) throw new Error('LibreTranslate said ' + r.status);
  const o = await r.json();
  return Array.isArray(o.translatedText) ? o.translatedText : [o.translatedText];
}

/** Translates lines (subtitles, captions, dub scripts), using the cache, in batches of 150. */
async function translate(lines, to, context = 'subtitles of a movie or TV show') {
  const out = new Array(lines.length);
  const todo = [];
  lines.forEach((l, i) => { const k = to + '|' + l; if (!l.trim()) out[i] = l; else if (cache.has(k)) out[i] = cache.get(k); else todo.push(i); });
  const useClaude = store.get('translateEngine', 'auto') !== 'libre' && !!store.get('anthropicKey');
  for (let s = 0; s < todo.length; s += 150) {
    const idx = todo.slice(s, s + 150);
    const src = idx.map((i) => lines[i]);
    const got = useClaude ? await claudeLines(src, to, context) : await libreLines(src, to);
    idx.forEach((i, n) => { out[i] = got[n] || lines[i]; remember(to + '|' + lines[i], out[i]); });
  }
  return out;
}

/** SRT/VTT text in, the same file translated out (timings kept). */
async function translateSubtitles(text, to) {
  const blocks = text.replace(/\r/g, '').split(/\n\n+/);
  const lines = [], where = [];
  blocks.forEach((b, bi) => b.split('\n').forEach((l, li) => {
    if (!l.trim() || /-->/.test(l) || /^\d+$/.test(l.trim()) || /^WEBVTT/.test(l)) return;
    lines.push(l); where.push([bi, li]);
  }));
  const got = await translate(lines, to);
  const split = blocks.map((b) => b.split('\n'));
  where.forEach(([bi, li], n) => { split[bi][li] = got[n]; });
  return split.map((b) => b.join('\n')).join('\n\n');
}

// ------------------------------------------------------------------------------------- assistant (PC screen)
const GUIDE = `You are the assistant in TV Hub for Windows, the PC companion of the TV Hub app (Android TV, Fire TV,
Shield, phones). This PC hub does the AI work for paired TVs (Claude, translation, AI dubbing with ElevenLabs or
on the PC), hosts the Plex catalog and game lobbies, shares PC folders and ROMs, keeps backups and settings for every
TV, and sets up Plex, Sonarr, Radarr, Prowlarr, NZBGet, Jellyseerr/Overseerr, RomM and Apollo (Moonlight game
streaming with a virtual display). Help with setup, settings, movies, shows, sports and games. Use tools to act.
Be brief and practical; plain sentences, no markdown tables.`;

async function assistant(messages, tools, runTool) {
  const c = anthropic();
  const convo = messages.slice(-30);
  const defs = [{ type: 'web_search_20260209', name: 'web_search', max_uses: 4 }, ...tools];
  for (let turn = 0; turn < 8; turn++) {
    const r = await c.messages.create({ model: MODEL, max_tokens: 8000, cache_control: { type: 'ephemeral' }, system: GUIDE, tools: defs, messages: convo });
    convo.push({ role: 'assistant', content: r.content });
    if (r.stop_reason === 'pause_turn') continue;
    const calls = r.content.filter((b) => b.type === 'tool_use');
    if (r.stop_reason !== 'tool_use' || !calls.length) {
      return { text: r.content.filter((b) => b.type === 'text').map((b) => b.text).join('\n').trim(), messages: convo };
    }
    const results = [];
    for (const call of calls) {
      let out;
      try { out = JSON.stringify(await runTool(call.name, call.input || {})).slice(0, 20000); }
      catch (e) { out = 'Error: ' + e.message; }
      results.push({ type: 'tool_result', tool_use_id: call.id, content: out });
    }
    convo.push({ role: 'user', content: results });
  }
  return { text: 'That took too many steps; try asking in a smaller piece.', messages: convo };
}

module.exports = { proxy, translate, translateSubtitles, assistant, anthropic, MODEL, langName };
