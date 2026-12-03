// Run the hub as a Windows service: it starts with the PC (before anyone signs in), restarts if it stops, and keeps
// serving TVs when the window is closed or nobody is logged in. Uses WinSW (github.com/winsw/winsw) as the service
// wrapper around TV Hub's own runtime (ELECTRON_RUN_AS_NODE), so nothing else gets installed.
// Things that need your desktop (opening Steam, installers, folder pickers) still go through the TV Hub window.
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const store = require('./store');
const tools = require('./tools');

const ID = 'TVHubHub';
const dir = () => store.dir('service');
const exe = () => path.join(dir(), 'tvhub-service.exe');

function xml({ execPath, script, data, res }) {
  const x = (s) => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/"/g, '&quot;');
  return `<service>
  <id>${ID}</id>
  <name>TV Hub (hub for your TVs)</name>
  <description>TV Hub for Windows: AI, dubbing, files, backups, cores, web app and servers for every TV Hub at home.</description>
  <executable>${x(execPath)}</executable>
  <arguments>"${x(script)}"</arguments>
  <env name="ELECTRON_RUN_AS_NODE" value="1"/>
  <env name="TVHUB_SERVICE" value="1"/>
  <env name="TVHUB_DATA" value="${x(data)}"/>
  <env name="TVHUB_RES" value="${x(res)}"/>
  <startmode>Automatic</startmode>
  <delayedAutoStart>true</delayedAutoStart>
  <onfailure action="restart" delay="10 sec"/>
  <resetfailure>1 hour</resetfailure>
  <log mode="roll-by-size"><sizeThreshold>2048</sizeThreshold><keepFiles>3</keepFiles></log>
  <logpath>${x(path.join(data, 'service', 'logs'))}</logpath>
</service>`;
}

/** Runs the wrapper elevated (Windows asks for permission once). */
function elevated(args) {
  const ps = `Start-Process -FilePath '${exe().replace(/'/g, "''")}' -ArgumentList '${args}' -Verb RunAs -Wait -WindowStyle Hidden`;
  return tools.run('powershell.exe', ['-NoProfile', '-Command', ps]);
}

async function status() {
  if (!tools.WIN) return { supported: false, installed: false, running: false };
  const out = await tools.run('sc.exe', ['query', ID]).catch((e) => String(e.message));
  return { supported: true, installed: !/1060|does not exist/i.test(out), running: /RUNNING/.test(out), logs: path.join(dir(), 'logs') };
}

/**
 * Secrets saved with Windows' per-user protection can't be read by a service, so before switching they're
 * re-saved with a key kept in TV Hub's data folder (only you and the system can read that folder).
 */
function localKey() {
  const f = path.join(store.root, 'local.key');
  if (!fs.existsSync(f)) fs.writeFileSync(f, crypto.randomBytes(32).toString('hex'), { mode: 0o600 });
  return Buffer.from(fs.readFileSync(f, 'utf8').trim(), 'hex');
}
function fileCrypt() {
  const key = localKey();
  return {
    enc: (s) => { const iv = crypto.randomBytes(12); const c = crypto.createCipheriv('aes-256-gcm', key, iv); const e = Buffer.concat([c.update(s, 'utf8'), c.final()]); return 'k1:' + Buffer.concat([iv, c.getAuthTag(), e]).toString('base64'); },
    dec: (s) => { const b = Buffer.from(String(s).replace(/^k1:/, ''), 'base64'); const d = crypto.createDecipheriv('aes-256-gcm', key, b.subarray(0, 12)); d.setAuthTag(b.subarray(12, 28)); return Buffer.concat([d.update(b.subarray(28)), d.final()]).toString('utf8'); },
  };
}
const hasLocalKey = (root) => fs.existsSync(path.join(root, 'local.key'));

async function install({ execPath, script, res }) {
  if (!tools.WIN) throw new Error('Windows services need Windows.');
  if (!fs.existsSync(exe())) {
    const url = await tools.githubAsset('winsw/winsw', /WinSW-x64\.exe$/i);
    await tools.download(url, exe());
  }
  store.recrypt(fileCrypt());
  fs.writeFileSync(path.join(dir(), 'tvhub-service.xml'), xml({ execPath, script, data: store.root, res }));
  await elevated('install');
  await elevated('start');
  store.set('serviceMode', true);
  return status();
}
async function uninstall() {
  if (!fs.existsSync(exe())) return status();
  await elevated('stop').catch(() => {});
  await elevated('uninstall');
  store.set('serviceMode', false);
  return status();
}

module.exports = { install, uninstall, status, fileCrypt, hasLocalKey, ID };
