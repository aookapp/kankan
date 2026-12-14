const assert = require('node:assert/strict');
const { test } = require('node:test');
const { createHash } = require('node:crypto');
const { spawnSync } = require('node:child_process');
const path = require('node:path');
const fs = require('node:fs');
const os = require('node:os');
const { buildRegions, validateRegions } = require('../scripts/regions');
const { update } = require('../scripts/update');
const { validateDirectory } = require('../scripts/validate');
const { loadProfile } = require('../scripts/config');
const { regions } = require('../config/regions.example.json');
const route = regions.routes[0];
const second = {
  region: '11', carrier: 'unicom', id: 'demo-lt', name: '第二个示例',
  url: 'https://example.org/demo-lt.m3u', origins: ['rtsp://example.org:554'],
};

function directory(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'kankan-region-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  return dir;
}

test('a deterministic Android catalogue contains route URLs and only hashed media origins', () => {
  const settings = { ...regions, routes: [route, second], trimLabels: [second.id] };
  const text = buildRegions(settings);
  const data = JSON.parse(text);
  assert.equal(data.schema, 1);
  assert.equal(data.userAgent, regions.userAgent);
  assert.deepEqual(data.routes.map(r => r.id), [second.id, route.id]);
  assert.deepEqual(data.trimLabels, [second.id]);
  assert.deepEqual(validateRegions(text), { routes: 2, origins: 3 });
  assert.equal(buildRegions({ ...settings, routes: [second, route] }), text);
  assert.doesNotMatch(text, /:8080|rtsp:/);
  const hashes = ['demo-yd|https://example.org:443', 'demo-yd|http://example.org:8080',
    'demo-lt|rtsp://example.org:554'].map(s => createHash('sha256').update(s).digest('hex')).sort();
  assert.deepEqual(data.origins, hashes);
  assert.throws(() => validateRegions(JSON.stringify({ ...data, origins: ['not-a-hash'] })));
});

test('ambiguous, reserved, mismatched and credential-bearing routes cannot be published', () => {
  for (const change of [
    { region: '00' }, { region: 41 }, { carrier: 'test' }, { url: 'https://example.org/' },
    { url: 'https://example.org/other.m3u' }, { url: 'http://example.org/demo-yd.m3u' },
    { url: 'https://example.org/dir/../demo-yd.m3u' }, { url: 'https://example.org/demo-yd.m3u?key=sensitive' },
    { url: 'https://user@example.org/demo-yd.m3u' }, { url: 'https://example.org/demo-yd.m3u#x' },
    { url: 'https://example.org:1234/demo-yd.m3u' }, { origins: [] }, { origins: ['https://example.org/path'] },
    { origins: ['https://example.org:0'] }, { origins: ['rtmp://example.org'] },
    { origins: ['https://example.org/?key=sensitive'] }, { privateHeader: 'sensitive' },
    ...['cn','hn','extra','channels','migu','local-aa','1a','xx/zz','A','a'.repeat(33)]
      .map(id => ({ id, url: 'https://example.org/' + id + '.m3u' })),
  ]) {
    assert.throws(() => buildRegions({ ...regions, routes: [{ ...route, ...change }] }), /Invalid region/);
  }
  for (const userAgent of ['', '\n', 'demo\r\nheader', 'x'.repeat(129), '示例']) {
    assert.throws(() => buildRegions({ ...regions, userAgent }), /userAgent/);
  }
  assert.throws(() => buildRegions({ ...regions, routes: [route, route] }), /duplicate/);
  assert.throws(() => buildRegions({ ...regions, routes: [route, { ...second, carrier: 'mobile', region: '41' }] }), /duplicate/);
  assert.throws(() => buildRegions({ ...regions, trimLabels: ['other'] }), /trimLabels/);
});

test('region-only mode does not contact subscription hosts and cannot replace a good file after errors', async t => {
  const output = directory(t);
  let calls = 0;
  const request = async () => { calls++; throw new Error('Network forbidden'); };
  const config = { regions, playlists: { cn: [{ url: 'https://example.org/never-contact' }] } };
  const env = { KANKAN_OUTPUT: output, KANKAN_CONFIG_JSON: JSON.stringify(config) };
  const run = () => update({ regionsOnly: true, env, request });
  const info = await run();
  assert.equal(calls, 0);
  assert.deepEqual(info, validateDirectory(output));
  assert.deepEqual(fs.readdirSync(output), ['regions.json']);
  const read = () => fs.readFileSync(path.join(output, 'regions.json'), 'utf8');
  const old = read();
  config.regions = { ...regions, userAgent: '' };
  env.KANKAN_CONFIG_JSON = JSON.stringify(config);
  await assert.rejects(run(), /userAgent/);
  assert.equal(read(), old);
  assert.equal(calls, 0);
});

test('combined update validates both the playlist and the configured region catalogue', async t => {
  const root = directory(t);
  const env = {
    KANKAN_OUTPUT: path.join(root, 'out'),
    KANKAN_CONFIG_JSON: JSON.stringify({ regions, playlists: { cn: [{ file: path.resolve(__dirname, '../examples/channels.m3u') }] } }),
  };
  const result = await update({ env, request: async () => { throw Error('unexpected network'); } });
  assert.deepEqual(result, validateDirectory(env.KANKAN_OUTPUT, loadProfile(env)));
  assert.deepEqual(Object.keys(result).sort(), ['cn.m3u', 'regions.json']);
});

test('region CLI requires an explicit profile and external output; paths and sensitive values stay out of logs', t => {
  const root = directory(t);
  const script = path.resolve(__dirname, '../scripts/regions.js');
  const env = { ...process.env, KANKAN_OUTPUT: '', KANKAN_CONFIG: '', KANKAN_CONFIG_JSON: '' };
  const run = () => spawnSync(process.execPath, [script], { cwd: root, encoding: 'utf8', env });
  assert.equal(run().status, 1);
  env.KANKAN_CONFIG = path.resolve(__dirname, '../config/regions.example.json');
  assert.equal(run().status, 1);
  assert.deepEqual(fs.readdirSync(root), []);
  env.KANKAN_OUTPUT = path.resolve(__dirname, '..');
  assert.equal(run().status, 1);
  env.KANKAN_OUTPUT = path.join(root, 'out');
  assert.equal(run().status, 0);
  assert.equal(validateDirectory(env.KANKAN_OUTPUT)['regions.json'].routes, 1);
  env.KANKAN_CONFIG = '';
  env.KANKAN_CONFIG_JSON = JSON.stringify({ regions: { ...regions, routes: [{ ...route, url: 'sensitive-test' }] } });
  const result = run();
  assert.equal(result.status, 1);
  assert.doesNotMatch(result.stdout + result.stderr, /sensitive-test|example\.org/);
});

test('leading spaces in user-agent are invalid on Android', () => {
  assert.throws(() => buildRegions({ ...regions, userAgent: ' ExamplePlayer/1.0' }), /userAgent/);
});

test('existing mobile directories may have public-only routes and a separate operator list', () => {
  const legacy = { ...JSON.parse(buildRegions(regions)), source: 'Directory', purpose: 'Manual use',
    migu: 'https://example.org/updates/Mobile.m3u', origins: [] };
  assert.deepEqual(validateRegions(JSON.stringify(legacy)), { routes: legacy.routes.length, origins: 0 });
  for (const migu of ['http://example.org/x.m3u','https://user@example.org/x.m3u',
    'https://example.org/../x.m3u','https://example.org/x.m3u?private=1','https://example.org/index.html'])
    assert.throws(() => validateRegions(JSON.stringify({ ...legacy, migu })));
  assert.throws(() => validateRegions(JSON.stringify({ ...legacy, source: { invalid: true } })));
  assert.throws(() => validateRegions(JSON.stringify({ ...legacy, other: true })));
  assert.throws(() => validateRegions(JSON.stringify({ ...legacy, origins: ['not-a-digest'] })));
});
