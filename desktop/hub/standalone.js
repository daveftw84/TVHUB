// Runs the hub without the window: as the Windows service (TVHUB_SERVICE=1, see service.js), on a headless PC, or for
// testing (node hub/standalone.js).
const path = require('path');
const store = require('./store');
const service = require('./service');
const dataDir = process.env.TVHUB_DATA;
store.init(dataDir);
if (service.hasLocalKey(store.root)) store.init(store.root, service.fileCrypt());
const res = process.env.TVHUB_RES;
const app = path.join(__dirname, '..');
let version = ''; try { version = require('../package.json').version; } catch (_) {}
require('./server').start({
  uiDir: path.join(app, 'ui'), catalog: path.join(app, 'settings_catalog.json'), version,
  ...(res ? { webDir: path.join(res, 'web'), serverDir: path.join(res, 'server') } : {}),
});
console.log('TV Hub hub on port ' + store.get('port', 8793) + (process.env.TVHUB_SERVICE ? ' (Windows service)' : '') + '  admin token: ' + store.get('adminToken'));
