// AI work for every TV Hub: the Claude connection (TVs use this PC's Anthropic key, so they need none of their
// own), subtitle and caption translation (LibreTranslate-compatible, so older TV Hub builds work too) and the
// assistant on the PC screen.
const https = require('https');
const store = require('./store');

// Cheapest model that does each job well: Haiku translates, Sonnet runs the assistant (web search + tools).
const MODELS = { lines: 'claude-haiku-5-5', assistant: 'claude-sonnet-5-5' };
const MODEL = MODELS.assistant;
let client = null, clientKey = null;
function anthropic() {
  const key = store.get('anthropicKey');
  if (!key) throw new Error('Add your Anthropic API key in TV Hub for Windows > AI.');
  if (!client || clientKey !== key) { const Anthropic = require('@anthropic-ai/sdk'); client = new Anthropic({ apiKey: key }); clientKey = key; }
  return client;
}

// ------------------------------------------------------------------------------------------- spending
// What every request costs, from the usage Anthropic returns (US$ per million tokens; web search $10 per 1,000).
const PRICES = {
  haiku: { in: 0.10, out: 0.50, read: 0.01, write: 0.125 },
  sonnet: { in: 2, out: 10, read: 0.10, write: 2.50 },
  opus: { in: 4, out: 20, read: 0.20, write: 5 },
};
const month = () => new Date().toISOString().slice(0, 7);
function usage() {
  const u = store.get('aiUsage', null);
  return u && u.month === month() ? u : { month: month(), usd: 0, requests: 0, byModel: {}, byDevice: {} };
}
function record(model, u, device) {
  if (!u) return;
  const tier = /haiku/.test(model) ? 'haiku' : /sonnet/.test(model) ? 'sonnet' : 'opus';
  const p = PRICES[tier];
  let inTok = u.input_tokens || 0;
  // Haiku 5.5 costs 5x more when the whole prompt is over 100K tokens.
  const prompt = inTok + (u.cache_read_input_tokens || 0) + (u.cache_creation_input_tokens || 0);
  const k = tier === 'haiku' && prompt > 100000 ? 5 : 1;
  const usd = k * (inTok * p.in + (u.output_tokens || 0) * p.out + (u.cache_read_input_tokens || 0) * p.read +
    (u.cache_creation_input_tokens || 0) * p.write) / 1e6 + ((u.server_tool_use && u.server_tool_use.web_search_requests) || 0) * 0.01;
  const t = usage();
  t.usd += usd; t.requests++;
  t.byModel[tier] = (t.byModel[tier] || 0) + usd;
  if (device) t.byDevice[device] = (t.byDevice[device] || 0) + usd;
  store.set('aiUsage', t);
}
/** The monthly limit in US$ (0 = none). Requests stop until next month once it's reached. */
const capReached = () => { const cap = +store.get('aiCapUsd', 0); return cap > 0 && usage().usd >= cap; };

/** Passes a TV's Claude request on to Anthropic with this PC's key (the TV signs in with its pairing token). */
function proxy(req, res, subPath, device) {
  const key = store.get('anthropicKey');
  if (!key) { res.writeHead(503, { 'Content-Type': 'application/json' }); return res.end(JSON.stringify({ type: 'error', error: { type: 'api_error', message: 'No Anthropic key on the PC hub.' } })); }
  if (capReached()) { res.writeHead(429, { 'Content-Type': 'application/json' }); return res.end(JSON.stringify({ type: 'error', error: { type: 'rate_limit_error', message: 'This month\'s AI budget on the PC hub is used up.' } })); }
  const headers = {};
  for (const [k, v] of Object.entries(req.headers)) {
    if (['host', 'x-api-key', 'authorization', 'connection', 'content-length', 'accept-encoding'].includes(k)) continue;
    headers[k] = v;
  }
  headers['x-api-key'] = key;
  const up = https.request({ host: 'api.anthropic.com', path: subPath, method: req.method, headers }, (r) => {
    const h = { ...r.headers }; delete h['content-length'];
    res.writeHead(r.statusCode, h);
    // Count the cost of plain (non-streamed) answers on the way through.
    const json = String(r.headers['content-type'] || '').includes('json');
    const chunks = [];
    if (json) r.on('data', (c) => chunks.push(c));
    r.on('end', () => { if (json) { try { const b = JSON.parse(Buffer.concat(chunks).toString('utf8')); if (b.usage) record(b.model || '', b.usage, device); } catch (_) {} } });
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
    model: store.get('aiModelLines', MODELS.lines), max_tokens: 16000,
    output_config: { effort: 'low', format: { type: 'json_schema', schema: {
      type: 'object', properties: { lines: { type: 'array', items: { type: 'string' } } }, required: ['lines'], additionalProperties: false } } },
    system: `You translate ${context} into ${langName(to)}. Keep each line's meaning, tone and slang natural for viewers; keep names; ` +
      'return exactly one translated line per input line, in the same order. Lines already in the target language stay as they are.',
    messages: [{ role: 'user', content: JSON.stringify(lines) }],
  });
  record(r.model, r.usage, 'PC');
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
  const defs = [{ type: 'web_search_20260209', name: 'web_search', max_uses: 3 }, ...tools];
  for (let turn = 0; turn < 8; turn++) {
    const r = await c.messages.create({ model: store.get('aiModelAssistant', MODELS.assistant), max_tokens: 8000, cache_control: { type: 'ephemeral' },
      output_config: { effort: 'low' }, system: GUIDE, tools: defs, messages: convo });
    record(r.model, r.usage, 'PC');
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

module.exports = { proxy, translate, translateSubtitles, assistant, anthropic, MODEL, langName, usage, capReached };
