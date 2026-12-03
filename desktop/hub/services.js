// Servers TV Hub uses, set up from the PC: Plex, Sonarr, Radarr, Prowlarr, NZBGet, Jellyseerr, RomM, Apollo,
// plus the TV Hub catalog (your Plex library list) and game lobbies, which run inside this app.
// Requests from TVs go straight to Radarr / Sonarr (no Overseerr needed), with NZBGet downloading.
const fs = require('fs');
const path = require('path');
const { spawn } = require('child_process');
const store = require('./store');
const tools = require('./tools');

const PD = process.env.ProgramData || 'C:\\ProgramData';

const APPS = {
  plex: { name: 'Plex Media Server', winget: 'Plex.PlexMediaServer', port: 32400, web: 'http://localhost:32400/web' },
  sonarr: { name: 'Sonarr', winget: 'TeamSonarr.Sonarr', port: 8989, cfg: path.join(PD, 'Sonarr', 'config.xml'), api: 'v3' },
  radarr: { name: 'Radarr', winget: 'TeamRadarr.Radarr', port: 7878, cfg: path.join(PD, 'Radarr', 'config.xml'), api: 'v3' },
  prowlarr: { name: 'Prowlarr', winget: 'TeamProwlarr.Prowlarr', port: 9696, cfg: path.join(PD, 'Prowlarr', 'config.xml'), api: 'v1' },
  nzbget: { name: 'NZBGet', winget: 'nzbget.nzbget', port: 6789 },
  docker: { name: 'Docker Desktop', winget: 'Docker.DockerDesktop' },
  apollo: { name: 'Apollo (Moonlight game streaming)', github: ['ClassicOldSong/Apollo', /\.exe$/i], port: 47990, web: 'https://localhost:47990' },
  moonlight: { name: 'Moonlight (to play from this PC on another)', winget: 'MoonlightGameStreamingProject.Moonlight' },
  steam: { name: 'Steam', winget: 'Valve.Steam' },
  retroarch: { name: 'RetroArch', winget: 'Libretro.RetroArch' },
  // VPNs: reach the PC hub, Plex and game streaming from anywhere, or change where you appear to be.
  tailscale: { name: 'Tailscale', winget: 'Tailscale.Tailscale', vpn: true, note: 'Easiest way to use this PC from outside the house: install Tailscale on the TV too and pair with the 100.x address.' },
  zerotier: { name: 'ZeroTier', winget: 'ZeroTier.ZeroTierOne', vpn: true },
  wireguard: { name: 'WireGuard', winget: 'WireGuard.WireGuard', vpn: true },
  proton: { name: 'Proton VPN', winget: 'Proton.ProtonVPN', vpn: true },
  mullvad: { name: 'Mullvad VPN', winget: 'MullvadVPN.MullvadVPN', vpn: true },
  nord: { name: 'NordVPN', winget: 'NordSecurity.NordVPN', vpn: true },
  surfshark: { name: 'Surfshark', winget: 'Surfshark.Surfshark', vpn: true },
  warp: { name: 'Cloudflare WARP', winget: 'Cloudflare.Warp', vpn: true },
  openvpn: { name: 'OpenVPN Connect', winget: 'OpenVPNTechnologies.OpenVPNConnect', vpn: true },
};

/** VPN-looking network adapters on this PC and their addresses (Tailscale 100.x, ZeroTier, WireGuard…). */
function vpn() {
  const out = [];
  for (const [name, list] of Object.entries(require('os').networkInterfaces())) {
    const v4 = (list || []).find((i) => i.family === 'IPv4' && !i.internal);
    if (!v4) continue;
    const isVpn = /tailscale|zerotier|wireguard|wg\d|proton|mullvad|nord|surfshark|warp|cloudflare|openvpn|tap|tun|vpn/i.test(name) || /^100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\./.test(v4.address);
    if (isVpn) out.push({ adapter: name, ip: v4.address, tailscale: /^100\./.test(v4.address) });
  }
  const port = +store.get('port', 8793);
  return { adapters: out, apps: Object.entries(APPS).filter(([, a]) => a.vpn).map(([k, a]) => ({ key: k, name: a.name, note: a.note || '', status: (installs[k] || {}).status || '' })),
    pairUrls: out.map((a) => `http://${a.ip}:${port}`) };
}

/** A sign-up link for your RomM, made with the PC's admin sign-in. */
async function rommInvite(role = 'user') {
  const base = store.get('rommUrl'); if (!base) throw new Error('Set up RomM on this PC first (Servers › RomM).');
  const auth = 'Basic ' + Buffer.from(`${store.get('rommUser', 'admin')}:${store.get('rommPass', '')}`).toString('base64');
  const local = base.replace(lanIp(), '127.0.0.1');
  for (const r of [role, 'viewer']) {
    const res = await fetch(`${local}/api/users/invite-link?role=${r}&expiration=604800`, { method: 'POST', headers: { Authorization: auth } });
    if (res.status === 422 || res.status === 400) continue;
    if (!res.ok) throw new Error(`RomM said ${res.status}${res.status === 401 || res.status === 403 ? ' — put RomM\'s admin name and password in Servers › RomM' : ''}`);
    const o = await res.json();
    return { url: o.url || `${base}/register?token=${o.token}`, days: 7 };
  }
  throw new Error('This RomM version can\'t make invite links; update RomM.');
}

// --------------------------------------------------------------------------------------------- install
async function wingetId(app) {
  try { await tools.run('winget', ['show', '--id', app.winget, '-e', '--accept-source-agreements']); return app.winget; } catch (_) {}
  const out = await tools.run('winget', ['search', app.name.split(' (')[0], '--accept-source-agreements']).catch(() => '');
  const line = out.split(/\r?\n/).find((l) => l.toLowerCase().startsWith(app.name.split(' ')[0].toLowerCase()));
  const id = line && line.trim().split(/\s{2,}/)[1];
  if (!id) throw new Error(`${app.name} wasn't found in winget. Install it from its website, then press Detect.`);
  return id;
}

const installs = {};
async function install(key) {
  const app = APPS[key];
  if (!app) throw new Error('Unknown app');
  if (!tools.WIN) throw new Error('Installing needs Windows.');
  installs[key] = { status: 'Installing…' };
  try {
    if (app.github) {
      const url = await tools.githubAsset(app.github[0], app.github[1]);
      const exe = await tools.download(url, path.join(store.dir('installers'), path.basename(url)), (p) => { installs[key].status = `Downloading ${Math.round(p * 100)}%`; });
      installs[key].status = 'Follow the installer window…';
      await tools.run(exe, []);
    } else {
      const id = await wingetId(app);
      await tools.run('winget', ['install', '--id', id, '-e', '--accept-package-agreements', '--accept-source-agreements', '--silent']);
    }
    installs[key] = { status: 'Installed' };
  } catch (e) { installs[key] = { status: 'Failed', error: e.message }; throw e; }
}

// ------------------------------------------------------------------------------------------ discovery
function xmlKey(file) { try { return /<ApiKey>([^<]+)<\/ApiKey>/.exec(fs.readFileSync(file, 'utf8'))[1]; } catch (_) { return null; } }
async function up(url) { try { const r = await fetch(url, { signal: AbortSignal.timeout(2500) }); return r.status < 500; } catch (_) { return false; } }

function arr(key) {
  const app = APPS[key];
  const url = store.get(key + 'Url', `http://localhost:${app.port}`).replace(/\/$/, '');
  const apiKey = store.get(key + 'Key') || xmlKey(app.cfg);
  return { url, apiKey, api: app.api };
}
async function arrCall(key, p, method = 'GET', body) {
  const a = arr(key);
  if (!a.apiKey) throw new Error(`${APPS[key].name}: no API key found (open it once, or type the key in Servers).`);
  const r = await fetch(`${a.url}/api/${a.api}${p}`, { method, headers: { 'X-Api-Key': a.apiKey, 'Content-Type': 'application/json' }, body: body ? JSON.stringify(body) : undefined });
  const text = await r.text();
  if (!r.ok) throw new Error(`${APPS[key].name} ${r.status}: ${text.slice(0, 200)}`);
  return text ? JSON.parse(text) : null;
}

async function status() {
  const out = {};
  for (const [k, app] of Object.entries(APPS)) {
    if (!app.port) { out[k] = { name: app.name, install: installs[k] }; continue; }
    const url = store.get(k + 'Url', `${k === 'apollo' ? 'https' : 'http'}://localhost:${app.port}`);
    out[k] = { name: app.name, url, running: k === 'apollo' ? fs.existsSync('C:\\Program Files\\Apollo') : await up(url), install: installs[k],
      key: app.cfg ? !!(store.get(k + 'Key') || xmlKey(app.cfg)) : undefined };
  }
  out.romm = { name: 'RomM (game library)', url: store.get('rommUrl', ''), running: store.get('rommUrl') ? await up(store.get('rommUrl')) : false };
  out.seerr = { name: 'Jellyseerr (requests)', url: store.get('seerrUrl', ''), running: store.get('seerrUrl') ? await up(store.get('seerrUrl')) : false };
  return out;
}

// ------------------------------------------------------------------------------- connect everything
/** Links NZBGet into Sonarr and Radarr, Sonarr and Radarr into Prowlarr, and adds the library folders. */
async function connectAll(o = {}) {
  const log = [];
  const nz = { host: o.nzbHost || 'localhost', port: +(o.nzbPort || 6789), user: o.nzbUser || store.get('nzbUser', 'nzbget'), pass: o.nzbPass || store.get('nzbPass', 'tegbzn6789') };
  store.set('nzbUser', nz.user); store.set('nzbPass', nz.pass);
  const folders = { sonarr: o.tvFolder || store.get('tvFolder'), radarr: o.movieFolder || store.get('movieFolder') };
  if (o.tvFolder) store.set('tvFolder', o.tvFolder);
  if (o.movieFolder) store.set('movieFolder', o.movieFolder);
  for (const key of ['sonarr', 'radarr']) {
    try {
      const have = await arrCall(key, '/downloadclient');
      if (!have.some((c) => c.implementation === 'Nzbget')) {
        const schema = (await arrCall(key, '/downloadclient/schema')).find((s) => s.implementation === 'Nzbget');
        const set = { host: nz.host, port: nz.port, username: nz.user, password: nz.pass, tvCategory: 'tv', movieCategory: 'movies' };
        schema.fields.forEach((f) => { if (f.name in set) f.value = set[f.name]; });
        await arrCall(key, '/downloadclient', 'POST', { ...schema, name: 'NZBGet', enable: true, priority: 1 });
        log.push(`${APPS[key].name}: NZBGet added`);
      } else log.push(`${APPS[key].name}: NZBGet already there`);
      if (folders[key]) {
        const roots = await arrCall(key, '/rootfolder');
        if (!roots.some((r) => path.resolve(r.path) === path.resolve(folders[key]))) { await arrCall(key, '/rootfolder', 'POST', { path: folders[key] }); log.push(`${APPS[key].name}: library folder ${folders[key]}`); }
      }
    } catch (e) { log.push(e.message); }
  }
  try {
    const apps = await arrCall('prowlarr', '/applications');
    for (const key of ['sonarr', 'radarr']) {
      const impl = key === 'sonarr' ? 'Sonarr' : 'Radarr';
      if (apps.some((a) => a.implementation === impl)) continue;
      const a = arr(key);
      if (!a.apiKey) continue;
      const schema = (await arrCall('prowlarr', '/applications/schema')).find((s) => s.implementation === impl);
      const set = { prowlarrUrl: arr('prowlarr').url, baseUrl: a.url, apiKey: a.apiKey };
      schema.fields.forEach((f) => { if (f.name in set) f.value = set[f.name]; });
      await arrCall('prowlarr', '/applications', 'POST', { ...schema, name: impl, syncLevel: 'fullSync' });
      log.push(`Prowlarr: ${impl} linked (indexers sync to it)`);
    }
  } catch (e) { log.push(e.message); }
  return log;
}

// ------------------------------------------------------------------------------------------ requests
async function request({ type, tmdb, tvdb, imdb, title, year }) {
  if (type === 'movie') {
    let m = tmdb ? await arrCall('radarr', `/movie/lookup/tmdb?tmdbId=${tmdb}`) : (imdb ? await arrCall('radarr', `/movie/lookup/imdb?imdbId=${imdb}`) : null);
    if (!m) m = (await arrCall('radarr', `/movie/lookup?term=${encodeURIComponent(title + (year ? ' ' + year : ''))}`))[0];
    if (!m) throw new Error('Radarr couldn\'t find that movie.');
    if (m.id) return { status: m.hasFile ? 'Available' : 'Already requested' };
    const [profile] = await arrCall('radarr', '/qualityprofile'); const [root] = await arrCall('radarr', '/rootfolder');
    if (!root) throw new Error('Radarr has no library folder yet (TV Hub for Windows > Servers > Connect).');
    await arrCall('radarr', '/movie', 'POST', { ...m, qualityProfileId: +store.get('radarrProfile', profile.id), rootFolderPath: root.path, monitored: true, addOptions: { searchForMovie: true } });
    return { status: 'Requested', title: m.title };
  }
  const term = tvdb ? `tvdb:${tvdb}` : (imdb ? `imdb:${imdb}` : title);
  const s = (await arrCall('sonarr', `/series/lookup?term=${encodeURIComponent(term)}`))[0];
  if (!s) throw new Error('Sonarr couldn\'t find that show.');
  if (s.id) return { status: 'Already requested' };
  const [profile] = await arrCall('sonarr', '/qualityprofile'); const [root] = await arrCall('sonarr', '/rootfolder');
  if (!root) throw new Error('Sonarr has no library folder yet (TV Hub for Windows > Servers > Connect).');
  await arrCall('sonarr', '/series', 'POST', { ...s, qualityProfileId: +store.get('sonarrProfile', profile.id), rootFolderPath: root.path, monitored: true,
    seasonFolder: true, addOptions: { searchForMissingEpisodes: true, monitor: 'all' } });
  return { status: 'Requested', title: s.title };
}

async function queue() {
  const out = [];
  for (const key of ['radarr', 'sonarr']) {
    try {
      const q = await arrCall(key, '/queue?pageSize=50');
      for (const r of q.records || []) out.push({ app: key, title: r.title, status: r.trackedDownloadState || r.status, left: r.sizeleft, size: r.size, eta: r.timeleft });
    } catch (_) {}
  }
  return out;
}

// --------------------------------------------------------------------------- Docker apps (RomM, Jellyseerr)
function compose(name, yaml) {
  const dir = store.dir('docker', name);
  fs.writeFileSync(path.join(dir, 'docker-compose.yml'), yaml);
  return tools.run('docker', ['compose', 'up', '-d'], { cwd: dir });
}
const rnd = () => require('crypto').randomBytes(12).toString('hex');

async function setupRomm({ romFolder, user = 'admin', pass }) {
  if (!romFolder) throw new Error('Pick your ROM folder (folders per system: nes, snes, n64, gba, psx…).');
  const dbPass = rnd();
  const yaml = `services:
  romm:
    image: rommapp/romm:latest
    restart: unless-stopped
    environment:
      - DB_HOST=romm-db
      - DB_NAME=romm
      - DB_USER=romm
      - DB_PASSWD=${dbPass}
      - ROMM_AUTH_SECRET_KEY=${rnd()}${rnd()}
    volumes:
      - romm_resources:/romm/resources
      - romm_redis:/redis-data
      - "${romFolder.replace(/\\/g, '/')}:/romm/library/roms"
      - ./assets:/romm/assets
      - ./config:/romm/config
    ports:
      - "8085:8080"
    depends_on: [romm-db]
  romm-db:
    image: mariadb:latest
    restart: unless-stopped
    environment:
      - MARIADB_ROOT_PASSWORD=${rnd()}
      - MARIADB_DATABASE=romm
      - MARIADB_USER=romm
      - MARIADB_PASSWORD=${dbPass}
    volumes:
      - mysql_data:/var/lib/mysql
volumes:
  mysql_data:
  romm_resources:
  romm_redis:
`;
  await compose('romm', yaml);
  store.set('rommUrl', 'http://' + lanIp() + ':8085');
  store.set('rommUser', user); if (pass) store.set('rommPass', pass);
  return { url: store.get('rommUrl'), note: 'Open RomM, create the admin account (use the same name and password here), then press Scan in RomM.' };
}

async function setupSeerr() {
  await compose('jellyseerr', `services:
  jellyseerr:
    image: fallenbagel/jellyseerr:latest
    restart: unless-stopped
    ports:
      - "5055:5055"
    volumes:
      - ./config:/app/config
`);
  store.set('seerrUrl', 'http://' + lanIp() + ':5055');
  return { url: store.get('seerrUrl'), note: 'Open it, sign in with Plex and add Radarr and Sonarr; the API key is picked up for your TVs.' };
}
function seerrKey() {
  if (store.get('seerrKey')) return store.get('seerrKey');
  try { return JSON.parse(fs.readFileSync(path.join(store.dir('docker', 'jellyseerr'), 'config', 'settings.json'), 'utf8')).main.apiKey; } catch (_) { return null; }
}

// --------------------------------------------------------------------- built-in services (catalog, lobby)
const children = {};
function startChild(name, script, env) {
  stopChild(name);
  if (!fs.existsSync(script)) return;
  const p = spawn(process.execPath, [script], { env: { ...process.env, ELECTRON_RUN_AS_NODE: '1', ...env }, windowsHide: true, cwd: path.dirname(script) });
  p.stdout.on('data', (d) => log(name, d)); p.stderr.on('data', (d) => log(name, d));
  p.on('exit', (c) => { if (children[name] === p) { delete children[name]; log(name, `stopped (${c})`); } });
  children[name] = p;
}
function stopChild(name) { if (children[name]) { const p = children[name]; delete children[name]; p.kill(); } }
const logs = {};
function log(name, d) { logs[name] = ((logs[name] || '') + String(d)).slice(-6000); }

function startBuiltins(base) {
  if (store.get('catalogOn', true) && store.get('plexToken') && store.get('plexUrl')) {
    startChild('catalog', path.join(base, 'catalog', 'server.js'), { PORT: '8792', DATA: store.dir('catalog'), PLEX_URL: store.get('plexUrl'),
      PLEX_TOKEN: store.get('plexToken'), TRAKT_CLIENT_ID: store.get('traktClientId', ''), OPENSUBTITLES_API_KEY: store.get('opensubtitlesKey', ''),
      OPENSUBTITLES_USER: store.get('opensubtitlesUser', ''), OPENSUBTITLES_PASS: store.get('opensubtitlesPass', ''), SUBDL_API_KEY: store.get('subdlKey', '') });
  } else stopChild('catalog');
  if (store.get('lobbyOn', true)) startChild('lobby', path.join(base, 'lobby', 'server.js'), { PORT: '8790', DATA: store.dir('lobby') }); else stopChild('lobby');
}

function lanIp() {
  for (const list of Object.values(require('os').networkInterfaces())) for (const i of list || []) {
    if (i.family === 'IPv4' && !i.internal && !/^169\.254/.test(i.address)) return i.address;
  }
  return 'localhost';
}

/** What paired TVs get to fill in their own settings. */
async function forDevices() {
  const ip = lanIp();
  const fix = (u) => u && u.replace('localhost', ip).replace('127.0.0.1', ip);
  return {
    catalog: children.catalog ? `http://${ip}:8792` : null,
    lobby: children.lobby ? `http://${ip}:8790` : null,
    seerr: store.get('seerrUrl') && seerrKey() ? { url: fix(store.get('seerrUrl')), key: seerrKey() } : null,
    romm: store.get('rommUrl') ? { url: fix(store.get('rommUrl')), user: store.get('rommUser', ''), pass: store.get('rommPass', '') } : null,
    requests: !!(arr('radarr').apiKey || arr('sonarr').apiKey),
    moonlight: fs.existsSync('C:\\Program Files\\Apollo') ? { host: ip } : null,
  };
}

module.exports = { APPS, install, installs, status, connectAll, request, queue, setupRomm, setupSeerr, startBuiltins, stopChild, children, logs, lanIp, forDevices, arrCall, vpn, rommInvite };
