// Runs the hub without the window (for testing, or a headless PC): node hub/standalone.js
const store = require('./store');
store.init(process.env.TVHUB_DATA);
require('./server').start();
console.log('TV Hub hub on port ' + store.get('port', 8793) + '  admin token: ' + store.get('adminToken'));
