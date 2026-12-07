/* Public bundle boundary checks; browser journeys are verified separately. */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const root = path.resolve(__dirname, '../../../public/voc');
const files = ['index.html', 'base.css', 'preview.css', 'cases.js', 'preview.js', '_headers'];
test('public delivery contains only the reviewed static allowlist', () => {
  assert.deepEqual(fs.readdirSync(root).sort(), [...files].sort());
  for (const name of files) assert(fs.statSync(path.join(root, name)).isFile());
});
test('public HTML forbids network connections and sends no forms', () => {
  const html = fs.readFileSync(path.join(root, 'index.html'), 'utf8');
  assert.match(html, /connect-src 'none'/);
  assert.match(html, /form-action 'none'/);
  assert.match(html, /lang="ko"/);
  assert.match(html, /가상/);
  assert(!/https?:\/\//.test(html));
  assert(!/connected\.js|VOC_TOKEN|\/api\//.test(html));
});
test('examples preserve selected existing originals without evaluator payloads', () => {
  const context = vm.createContext({});
  vm.runInContext(fs.readFileSync(path.join(root, 'cases.js'), 'utf8'), context);
  const data = context.VOC_PUBLIC_CASES;
  const seed = require('../../../docs/design/voc-console-baseline/data.js');
  assert.equal(data.length, 5);
  assert.equal(new Set(data.map(x => x.id)).size, data.length);
  for (const row of data) {
    const original = seed.find(x => x.id === row.id);
    assert(original);
    assert.equal(row.original, original.original);
    assert.equal(row.title, original.title);
    assert.equal(row.synthetic, true);
    assert(row.evidence.length && row.next && row.summary);
    assert(!('plannedNext' in row || 'legacy' in row || 'reference' in row));
  }
});
test('static scripts have no business transport, storage, or remote assets', () => {
  for (const name of files) {
    const body = fs.readFileSync(path.join(root, name), 'utf8');
    assert(!/fetch\s*\(|XMLHttpRequest|WebSocket|sendBeacon|localStorage|sessionStorage|document\.cookie|\/api\//.test(body), name);
    // An inline SVG namespace identifies its format; it is not a network asset.
    const checked = name.endsWith('.css') ? body.replaceAll("xmlns='http://www.w3.org/2000/svg'", '') : body;
    assert(!/https?:\/\/|\/Users\/|\.salesforce\.com|Bearer\s+[A-Za-z0-9]|BEGIN [A-Z ]*PRIVATE KEY/.test(checked), name);
  }
  const headers = fs.readFileSync(path.join(root, '_headers'), 'utf8');
  assert.match(headers, /frame-ancestors 'none'/);
});
