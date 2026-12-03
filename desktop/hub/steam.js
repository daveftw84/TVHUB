// Steam in TV Hub for Windows, like the Xbox app: your installed and owned games, downloads in progress, friends and
// what they're playing, and the Steam store (featured, search, details). Installing, buying, launching and chat are
// handed to the Steam app itself (steam:// links), so your Steam sign-in never touches TV Hub.
// Owned games and friends need a Steam Web API key (steamcommunity.com/dev/apikey) and a public-enough profile.
const fs = require('fs');
const path = require('path');
const store = require('./store');
const tools = require('./tools');

// ------------------------------------------------------------------------------------------------- VDF
function vdf(text) {
  const root = {}; const stack = [root]; let key = null;
  const re = /"((?:[^"\\]|\\.)*)"|([{}])/g; let m;
  while ((m = re.exec(text))) {
    if (m[2] === '{') { const o = {}; stack[stack.length - 1][key] = o; stack.push(o); key = null; }
    else if (m[2] === '}') { stack.pop(); key = null; }
    else if (key === null) key = m[1];
    else { stack[stack.length - 1][key] = m[1].replace(/\\\\/g, '\\'); key = null; }
  }
  return root;
}
const read = (p) => { try { return vdf(fs.readFileSync(p, 'utf8')); } catch (_) { return null; } };

let steamDir = null;
async function dir() {
  if (store.get('steamPath')) return store.get('steamPath');
  if (steamDir) return steamDir;
  if (tools.WIN) {
    const out = await tools.run('reg', ['query', 'HKCU\\Software\\Valve\\Steam', '/v', 'SteamPath']).catch(() => '');
    const m = /SteamPath\s+REG_SZ\s+(.+)/.exec(out);
    if (m) steamDir = path.normalize(m[1].trim());
  }
  for (const p of ['C:\\Program Files (x86)\\Steam', 'C:\\Program Files\\Steam', path.join(require('os').homedir(), '.steam', 'steam')]) if (!steamDir && fs.existsSync(p)) steamDir = p;
  return steamDir;
}

async function user() {
  const d = await dir(); if (!d) return null;
  const users = (read(path.join(d, 'config', 'loginusers.vdf')) || {}).users || {};
  const ids = Object.keys(users);
  const id = store.get('steamId') || ids.find((k) => users[k].MostRecent === '1') || ids[0];
  return id ? { steamid: id, name: (users[id] || {}).PersonaName || '', account: (users[id] || {}).AccountName || '' } : null;
}

/** Installed games and downloads, straight from Steam's own files. */
async function installed() {
  const d = await dir(); if (!d) return [];
  const lf = (read(path.join(d, 'steamapps', 'libraryfolders.vdf')) || {}).libraryfolders || {};
  const libs = Object.values(lf).map((x) => x.path).filter(Boolean);
  if (!libs.length) libs.push(d);
  const out = [];
  for (const lib of libs) {
    const apps = path.join(lib, 'steamapps');
    let files = []; try { files = fs.readdirSync(apps).filter((f) => /^appmanifest_\d+\.acf$/.test(f)); } catch (_) {}
    for (const f of files) {
      const a = (read(path.join(apps, f)) || {}).AppState; if (!a) continue;
      const flags = +a.StateFlags || 0;
      const toGet = +a.BytesToDownload || 0, got = +a.BytesDownloaded || 0;
      out.push({ appid: +a.appid, name: a.name, installed: (flags & 4) === 4, updating: (flags & 2) === 2 || (flags & 1024) === 1024,
        downloading: toGet > 0 && got < toGet, progress: toGet ? got / toGet : 1, size: +a.SizeOnDisk || 0, lastPlayed: (+a.LastPlayed || 0) * 1000, library: lib });
    }
  }
  return out.sort((x, y) => y.lastPlayed - x.lastPlayed || x.name.localeCompare(y.name));
}

// ------------------------------------------------------------------------------------------ Web API
async function api(p) {
  const key = store.get('steamKey');
  if (!key) throw new Error('Add a Steam Web API key (steamcommunity.com/dev/apikey) in Steam › Settings for owned games and friends.');
  const r = await fetch(`https://api.steampowered.com${p}${p.includes('?') ? '&' : '?'}key=${encodeURIComponent(key)}&format=json`);
  if (!r.ok) throw new Error('Steam said ' + r.status + (r.status === 401 || r.status === 403 ? ' (check the key)' : ''));
  return r.json();
}
async function owned() {
  const u = await user(); if (!u) throw new Error('Steam isn\'t installed or signed in on this PC.');
  const o = await api(`/IPlayerService/GetOwnedGames/v1/?steamid=${u.steamid}&include_appinfo=1&include_played_free_games=1`);
  return (o.response.games || []).map((g) => ({ appid: g.appid, name: g.name, playtime: g.playtime_forever, lastPlayed: (g.rtime_last_played || 0) * 1000 }));
}
async function friends() {
  const u = await user(); if (!u) throw new Error('Steam isn\'t installed or signed in on this PC.');
  const list = ((await api(`/ISteamUser/GetFriendList/v1/?steamid=${u.steamid}&relationship=friend`)).friendslist || {}).friends || [];
  const out = [];
  for (let i = 0; i < list.length; i += 100) {
    const ids = list.slice(i, i + 100).map((f) => f.steamid).join(',');
    const s = await api(`/ISteamUser/GetPlayerSummaries/v2/?steamids=${ids}`);
    for (const p of s.response.players) out.push({ steamid: p.steamid, name: p.personaname, avatar: p.avatarfull, state: p.personastate, game: p.gameextrainfo || null, gameid: p.gameid || null });
  }
  const order = (f) => (f.game ? 0 : f.state > 0 ? 1 : 2);
  return out.sort((a, b) => order(a) - order(b) || a.name.localeCompare(b.name));
}

// --------------------------------------------------------------------------------------------- store
const cache = new Map();
async function storeGet(url, ttl = 600000) {
  const hit = cache.get(url); if (hit && Date.now() - hit.at < ttl) return hit.v;
  const r = await fetch(url, { headers: { 'User-Agent': 'TVHub-Windows', 'Accept-Language': 'en' } });
  if (!r.ok) throw new Error('Steam store said ' + r.status);
  const v = await r.json(); cache.set(url, { at: Date.now(), v }); return v;
}
const cc = () => store.get('steamCountry', 'US');
async function featured() {
  const o = await storeGet(`https://store.steampowered.com/api/featuredcategories?cc=${cc()}&l=english`);
  const pick = (k) => ((o[k] || {}).items || []).map((x) => ({ appid: x.id, name: x.name, price: x.final_price, discount: x.discount_percent, currency: x.currency, image: x.large_capsule_image || x.header_image }));
  return { specials: pick('specials'), topSellers: pick('top_sellers'), newReleases: pick('new_releases'), comingSoon: pick('coming_soon') };
}
async function search(term) {
  const o = await storeGet(`https://store.steampowered.com/api/storesearch/?term=${encodeURIComponent(term)}&l=english&cc=${cc()}`, 120000);
  return (o.items || []).map((x) => ({ appid: x.id, name: x.name, price: x.price ? x.price.final : 0, currency: x.price ? x.price.currency : '', image: x.tiny_image }));
}
async function details(appid) {
  const o = await storeGet(`https://store.steampowered.com/api/appdetails?appids=${+appid}&cc=${cc()}&l=english`, 3600000);
  const d = (o[appid] || {}).data; if (!d) throw new Error('No store page for that game');
  return { appid: +appid, name: d.name, about: d.short_description, header: d.header_image, price: d.price_overview ? d.price_overview.final_formatted : (d.is_free ? 'Free' : ''),
    genres: (d.genres || []).map((g) => g.description), developers: d.developers, release: d.release_date && d.release_date.date,
    screenshots: (d.screenshots || []).slice(0, 8).map((s) => s.path_full), metacritic: d.metacritic && d.metacritic.score,
    controller: d.controller_support || null, platforms: d.platforms };
}

// ------------------------------------------------------------------------------------- open in Steam
const ACTIONS = { run: 'rungameid', install: 'install', uninstall: 'uninstall', store: 'store', validate: 'validate' };
async function open(url) {
  if (!tools.WIN) throw new Error('Needs Windows with Steam.');
  // As a Windows service there's no desktop to open Steam on: the TV Hub window (in your session) does it.
  if (process.env.TVHUB_SERVICE) {
    const r = await fetch(`http://127.0.0.1:${+store.get('port', 8793) + 1}/open`, { method: 'POST', headers: { 'X-Admin': store.get('adminToken') }, body: url })
      .catch(() => null);
    if (!r || !r.ok) throw new Error('Sign in on the PC and keep TV Hub running in the tray: Steam opens on your desktop through it.');
    return;
  }
  return tools.run('cmd.exe', ['/c', 'start', '', url]);
}
async function act(action, appid) {
  if (action === 'bigpicture') return open('steam://open/bigpicture');
  if (action === 'downloads') return open('steam://open/downloads');
  if (action === 'friends') return open('steam://open/friends');
  if (action === 'chat') return open(`steam://friends/message/${String(appid).replace(/\D/g, '')}`);
  if (action === 'join') return open(`steam://joinlobby/${String(appid).replace(/[^\d/]/g, '')}`);
  const a = ACTIONS[action]; if (!a) throw new Error('Unknown Steam action');
  return open(`steam://${a}/${+appid}`);
}

/** The game Steam is running right now (Steam writes it to the registry), for "Playing …" on your friends' screens. */
async function running() {
  if (!tools.WIN) return null;
  const out = await tools.run('reg', ['query', 'HKCU\\Software\\Valve\\Steam', '/v', 'RunningAppID']).catch(() => '');
  const id = parseInt((/RunningAppID\s+REG_DWORD\s+(0x[0-9a-f]+)/i.exec(out) || [])[1] || '0', 16);
  if (!id) return null;
  const g = (await installed()).find((x) => x.appid === id);
  return { appid: id, name: g ? g.name : 'a Steam game' };
}

const art = (id) => ({ cover: `https://cdn.cloudflare.steamstatic.com/steam/apps/${id}/library_600x900.jpg`, header: `https://cdn.cloudflare.steamstatic.com/steam/apps/${id}/header.jpg`,
  hero: `https://cdn.cloudflare.steamstatic.com/steam/apps/${id}/library_hero.jpg` });

module.exports = { running, dir, user, installed, owned, friends, featured, search, details, act, art, vdf };
