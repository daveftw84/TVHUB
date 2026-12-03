// PC folders and Windows network shares for every TV Hub (browse and play over the home network), and video
// enhancement jobs: AI upscaling (Real-ESRGAN) and AI frame generation (RIFE), on any GPU through Vulkan.
const fs = require('fs');
const path = require('path');
const store = require('./store');
const tools = require('./tools');

const TYPES = { mp4: 'video/mp4', m4v: 'video/mp4', mkv: 'video/x-matroska', webm: 'video/webm', avi: 'video/x-msvideo', mov: 'video/quicktime',
  ts: 'video/mp2t', m2ts: 'video/mp2t', mp3: 'audio/mpeg', flac: 'audio/flac', m4a: 'audio/mp4', aac: 'audio/aac', ogg: 'audio/ogg', wav: 'audio/wav',
  jpg: 'image/jpeg', jpeg: 'image/jpeg', png: 'image/png', gif: 'image/gif', webp: 'image/webp', srt: 'application/x-subrip', vtt: 'text/vtt',
  m3u: 'audio/x-mpegurl', m3u8: 'application/vnd.apple.mpegurl', zip: 'application/zip', '7z': 'application/x-7z-compressed', iso: 'application/octet-stream' };
const kind = (n) => { const e = path.extname(n).slice(1).toLowerCase(); const t = TYPES[e] || ''; return t.split('/')[0] || (['nes', 'sfc', 'smc', 'gba', 'gb', 'gbc', 'n64', 'z64', 'nds', 'md', 'gen', 'cue', 'chd', 'iso', 'zip', '7z', 'rvz', 'pbp'].includes(e) ? 'game' : 'file'); };

/** Folders shared with TVs: [{name, path}]. */
function roots() { return store.get('folders', []); }
function inside(p) {
  const full = path.resolve(p);
  return roots().some((r) => { const base = path.resolve(r.path); return full === base || full.startsWith(base + path.sep); });
}

function listDir(p) {
  return fs.readdirSync(p, { withFileTypes: true })
    .filter((e) => !e.name.startsWith('.') && !e.name.startsWith('$'))
    .map((e) => {
      const full = path.join(p, e.name);
      let st = null; try { st = fs.statSync(full); } catch (_) {}
      return { name: e.name, path: full, dir: e.isDirectory(), size: st ? st.size : 0, modified: st ? st.mtimeMs : 0, kind: e.isDirectory() ? 'folder' : kind(e.name) };
    })
    .sort((a, b) => (b.dir - a.dir) || a.name.localeCompare(b.name, undefined, { numeric: true }));
}

/** Shares on this PC (net share) or on another computer (net view \\host). */
async function shares(host) {
  if (!tools.WIN) return [];
  const out = await tools.run('net', host ? ['view', '\\\\' + host.replace(/^\\+/, '')] : ['share']).catch(() => '');
  const res = [];
  for (const line of out.split(/\r?\n/)) {
    const m = host ? /^(\S[^\s].*?)\s{2,}Disk/i.exec(line) : /^(\S+)\s{2,}([A-Z]:\\\S*)/i.exec(line);
    if (m && !m[1].endsWith('$')) res.push(host ? { name: m[1].trim(), path: `\\\\${host}\\${m[1].trim()}` } : { name: m[1], path: m[2] });
  }
  return res;
}

/** Streams a file with Range support (seeking in videos). */
function stream(req, res, p) {
  let st;
  try { st = fs.statSync(p); } catch (_) { res.writeHead(404); return res.end(); }
  const type = TYPES[path.extname(p).slice(1).toLowerCase()] || 'application/octet-stream';
  const range = /bytes=(\d*)-(\d*)/.exec(req.headers.range || '');
  const head = { 'Content-Type': type, 'Accept-Ranges': 'bytes', 'Access-Control-Allow-Origin': '*' };
  if (range) {
    const start = range[1] ? +range[1] : st.size - +range[2];
    const end = range[1] && range[2] ? Math.min(+range[2], st.size - 1) : st.size - 1;
    res.writeHead(206, { ...head, 'Content-Range': `bytes ${start}-${end}/${st.size}`, 'Content-Length': end - start + 1 });
    if (req.method === 'HEAD') return res.end();
    fs.createReadStream(p, { start, end }).pipe(res);
  } else {
    res.writeHead(200, { ...head, 'Content-Length': st.size, 'Content-Disposition': `inline; filename="${encodeURIComponent(path.basename(p))}"` });
    if (req.method === 'HEAD') return res.end();
    fs.createReadStream(p).pipe(res);
  }
}

// --------------------------------------------------------------------------------------- enhance jobs
const jobs = [];
async function probe(file) {
  const out = await tools.run(tools.ffprobe(), ['-v', 'error', '-select_streams', 'v:0', '-show_entries', 'stream=r_frame_rate,width,height:format=duration', '-of', 'json', file]);
  const o = JSON.parse(out); const s = o.streams[0] || {};
  const [a, b] = String(s.r_frame_rate || '24/1').split('/').map(Number);
  return { fps: b ? a / b : a, w: s.width, h: s.height, duration: +o.format.duration || 0 };
}

async function encode(args) {
  const ff = tools.ffmpeg();
  for (const v of [['-c:v', 'hevc_nvenc', '-preset', 'p5', '-cq', '22'], ['-c:v', 'hevc_amf', '-quality', 'quality', '-qp_i', '22', '-qp_p', '24'],
    ['-c:v', 'hevc_qsv', '-global_quality', '22'], ['-c:v', 'libx265', '-crf', '20', '-preset', 'medium']]) {
    try { return await tools.run(ff, [...args.pre, ...v, ...args.post]); } catch (e) { if (v[1] === 'libx265') throw e; }
  }
}

/**
 * Makes an enhanced copy next to the original: "<name> (Enhanced).mkv".
 * scale: 1 (none), 2 or 4 with Real-ESRGAN; frames: 1 (none) or 2 (double the frame rate with RIFE).
 */
function enhance(file, scale = 2, frames = 1, model = 'realesr-animevideov3') {
  const job = { id: Date.now().toString(36), file, scale, frames, status: 'starting', progress: 0, error: null, out: null, stop: false };
  jobs.unshift(job);
  (async () => {
    const info = await probe(file);
    const parts = [];
    const work = store.dir('work', 'enhance-' + job.id);
    const ff = tools.ffmpeg();
    const esr = scale > 1 ? await tools.tool('realesrgan', (p) => { job.status = `Downloading Real-ESRGAN ${Math.round(p * 100)}%`; }) : null;
    const rife = frames > 1 ? await tools.tool('rife', (p) => { job.status = `Downloading RIFE ${Math.round(p * 100)}%`; }) : null;
    const PIECE = 30;
    for (let t = 0, n = 0; t < info.duration; t += PIECE, n++) {
      if (job.stop) throw new Error('Stopped');
      job.status = `Working on ${Math.floor(t / 60)}:${String(Math.floor(t % 60)).padStart(2, '0')}`;
      const a = path.join(work, 'a'), b = path.join(work, 'b'), c = path.join(work, 'c');
      for (const d of [a, b, c]) { fs.rmSync(d, { recursive: true, force: true }); fs.mkdirSync(d); }
      await tools.run(ff, ['-y', '-ss', String(t), '-i', file, '-t', String(PIECE), '-map', '0:v:0', '-vsync', '0', path.join(a, '%08d.png')]);
      let cur = a;
      if (esr) { await tools.run(esr, ['-i', cur, '-o', b, '-n', model, '-s', String(scale), '-f', 'png'], { cwd: path.dirname(esr) }); cur = b; }
      if (rife) { await tools.run(rife, ['-i', cur, '-o', c, '-m', 'rife-v4.6'], { cwd: path.dirname(rife) }); cur = c; }
      const piece = path.join(work, `p${n}.mkv`);
      await encode({ pre: ['-y', '-framerate', String(info.fps * frames), '-i', path.join(cur, '%08d.png')], post: ['-pix_fmt', 'yuv420p10le', piece] });
      parts.push(piece);
      job.progress = Math.min(1, (t + PIECE) / info.duration);
    }
    const list = path.join(work, 'list.txt');
    fs.writeFileSync(list, parts.map((p) => `file '${p.replace(/'/g, "'\\''")}'`).join('\n'));
    const out = file.replace(/\.[^.]+$/, '') + ' (Enhanced).mkv';
    job.status = 'Putting it together';
    await tools.run(ff, ['-y', '-f', 'concat', '-safe', '0', '-i', list, '-i', file, '-map', '0:v', '-map', '1:a?', '-map', '1:s?', '-c', 'copy', out]);
    fs.rmSync(work, { recursive: true, force: true });
    job.out = out; job.status = 'Done'; job.progress = 1;
  })().catch((e) => { job.error = e.message; job.status = 'Failed'; });
  return job;
}

module.exports = { roots, inside, listDir, shares, stream, kind, enhance, jobs, probe };
