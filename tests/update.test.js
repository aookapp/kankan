const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const os = require('node:os');
const { spawnSync } = require('node:child_process');
const { gzipSync } = require('node:zlib');
const { update } = require('../scripts/update');
const { loadProfile } = require('../scripts/config');
const { validateDirectory } = require('../scripts/validate');

function fixture(t) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'kankan-update-'));
  const output = path.join(root, 'out');
  const read = name => fs.readFileSync(path.join(output, name), 'utf8');
  const write = (name, data) => fs.writeFileSync(path.join(root, name), data);
  const env = { KANKAN_CONFIG: path.join(root, 'sources.json'), KANKAN_OUTPUT: output };
  const configure = obj => write('sources.json', JSON.stringify(obj));
  t.after(() => fs.rmSync(root, { recursive: true, force: true }));
  return { root, output, env, read, write, configure };
}
const noNetwork = async () => { throw new Error('Unexpected network access'); };
const profile = { playlists: { cn: [{ file: 'local.txt' }] } };
const row = 'News,https://example.org/news';

test('an absent, ambiguous or invalid profile makes no network calls or output', async t => {
  const { output } = fixture(t);
  const invalid = [
    {}, { KANKAN_CONFIG_JSON: '{}', KANKAN_CONFIG: 'bad' },
    ...['invalid', {}, { playlists: {} }, { playlists: { cn: [] } },
      { playlists: { cn: [{ file: 'local', url: 'https://example.org/' }] } },
      { playlists: { cn: [{ url: 'file:///example.txt' }] } },
      { playlists: { cn: [{ url: 'https://example.org/', headers: { Authorization: '\n' } }] } },
      { ...profile, ranking: { cn: { probe: 'yes' } } },
      { ...profile, unknown: true },
    ].map(data => ({ KANKAN_CONFIG_JSON: JSON.stringify(data) })),
  ];
  let calls = 0;
  for (const options of invalid) {
    const env = { KANKAN_OUTPUT: output, ...options };
    await assert.rejects(update({ env, request: async () => { calls++; } }));
  }
  assert.equal(calls, 0);
  assert.equal(fs.existsSync(output), false);
});

test('one relative TXT file can produce a single grouped playlist without any guide or service', async t => {
  const { env, output, write, read, configure } = fixture(t);
  env.KANKAN_HOME_URL = 'https://example.org';
  env.KANKAN_HOME_READ_TOKEN = 'fixture';
  env.TENCENT_API_URL = 'https://example.org/probe';
  env.KANKAN_PROBE_TOKEN = 'fixture';
  configure(profile);
  write('local.txt', '\uFEFF我的分组,#genre#\r\n' + row + '#https://example.org/alt$line\r\n');
  let calls = 0;
  const result = await update({ env, request: async () => { calls++; } });
  assert.equal(calls, 0);
  assert.deepEqual(result, { 'cn.m3u': { channels: 1, links: 2 } });
  assert.deepEqual(result, validateDirectory(output, loadProfile(env)));
  assert.deepEqual(fs.readdirSync(output), ['cn.m3u']);
  assert.match(read('cn.m3u'), /group-title="我的分组",News/);
  assert.doesNotMatch(read('cn.m3u'), /x-tvg-url/);
});

test('explicit example mode ignores all inherited profile and service settings and is fully offline', async t => {
  const { output, env, read } = fixture(t);
  env.KANKAN_CONFIG_JSON = 'not json';
  env.KANKAN_HOME_URL = 'https://example.org';
  const result = await update({ env, example: true, request: noNetwork });
  assert.deepEqual(result['epg.xml'], { channels: 3, programmes: 3 });
  assert.deepEqual(result, validateDirectory(output));
  assert.match(read('cn.m3u'), /^#EXTM3U x-tvg-url="https:\/\/example\.org\/epg\.xml"/);
  assert.deepEqual(fs.readdirSync(output).sort(), ['cn.m3u', 'epg.xml', 'hn.m3u']);
});

test('remote source headers are isolated; input guide addresses never become output by accident', async t => {
  const { output, read } = fixture(t);
  const env = {
    KANKAN_OUTPUT: output,
    KANKAN_CONFIG_JSON: JSON.stringify({ playlists: { hn: [
      { url: 'https://example.org/list?key=private', headers: { Authorization: 'fixture' } },
      { url: 'https://example.org/another' },
    ] } }),
  };
  const requests = [];
  await update({ env, request: async (url, settings) => {
    requests.push({ url, settings });
    return new Response('#EXTM3U x-tvg-url="https://example.org/guide?key=private"\n' +
      '#EXTINF:-1 group-title="Group" tvg-id="112",Outside Template\nhttps://example.org/one');
  } });
  assert.equal(requests.length, 2);
  assert.equal(requests[0].settings.headers.Authorization, 'fixture');
  assert.equal(requests[0].settings.redirect, 'error');
  assert.equal(requests[1].settings.headers, undefined);
  assert.match(read('hn.m3u'), /group-title="Group",Outside Template/);
  assert.doesNotMatch(read('hn.m3u'), /private|fixture/);
});

test('gzip guide joins on explicit tvg-id even with another display name', async t => {
  const { env, configure, write, read } = fixture(t);
  configure({ ...profile, epg: [{ file: 'guide.xml.gz' }] });
  write('local.txt', '#EXTM3U\n#EXTINF:-1 tvg-id="signal",频道\nhttps://example.org/signal');
  write('guide.xml.gz', gzipSync('<tv><channel id="signal"><display-name>Other</display-name></channel>' +
    '<programme channel="signal" start="20250202050000 +0800"><title>News</title></programme></tv>'));
  await update({ env, request: noNetwork });
  assert.match(read('epg.xml'), /<channel id="signal"><display-name>频道<\/display-name>/);
  assert.match(read('epg.xml'), /<programme channel="signal"/);
});

test('bad required sources, late XML failure and file conflicts do not replace old outputs', async t => {
  const { env, output, configure, write, read } = fixture(t);
  const both = { playlists: { ...profile.playlists, hn: [{ file: 'other.txt' }] } };
  const withGuide = { ...both, epg: [{ file: 'guide.xml' }] };
  configure(withGuide);
  write('local.txt', row);
  write('other.txt', row);
  write('guide.xml', '<tv><channel id="n"><display-name>News</display-name></channel>' +
    '<programme channel="n" start="20250101000000"><title>Example</title></programme></tv>');
  const run = () => update({ env, request: noNetwork });
  await run();
  const current = () => fs.readdirSync(output).sort().map(read);
  const previous = current();
  write('local.txt', row + '2');
  write('other.txt', '<html><body>Access denied</body></html>');
  await assert.rejects(run(), /hn source/);
  assert.deepEqual(current(), previous);
  write('other.txt', row + '2');
  write('guide.xml', '<tv><broken>');
  await assert.rejects(run(), /epg source/);
  assert.deepEqual(current(), previous);
  configure(both);
  await assert.rejects(run(), /conflicting/);
  assert.deepEqual(current(), previous);
  env.KANKAN_OUTPUT = path.dirname(env.KANKAN_CONFIG);
  await assert.rejects(run(), /dedicated/);
});

test('optional inputs can fail without exposing request details', async t => {
  const { env, configure, write, read } = fixture(t);
  configure({ playlists: { cn: [{ url: 'https://example.org/key', optional: true }, { file: 'local.txt' }] } });
  write('local.txt', row);
  const warnings = [];
  await update({
    env,
    request: async () => { throw new Error('secret-key'); },
    warn: message => warnings.push(message),
  });
  assert.equal(warnings.length, 1);
  assert.doesNotMatch(warnings[0], /secret|example.org/);
  assert.match(read('cn.m3u'), /News/);
});

test('the CLI keeps malformed profiles, paths and XML diagnostics out of logs', t => {
  const { root, write, configure, env } = fixture(t);
  const script = path.resolve(__dirname, '../scripts/update.js');
  const run = () => spawnSync(process.execPath, [script], {
    cwd: root, encoding: 'utf8', env: { ...process.env, KANKAN_CONFIG_JSON: '', ...env },
  });
  write('sources.json', '{"private-value":"never-print-this", broken}');
  let result = run();
  assert.equal(result.status, 1);
  assert.doesNotMatch(result.stdout + result.stderr, /never-print-this|private-value/);
  configure({ playlists: { cn: [{ file: 'private-path.txt' }] } });
  result = run();
  assert.equal(result.status, 1);
  assert.doesNotMatch(result.stdout + result.stderr, /private-path/);
  configure(profile);
  write('local.txt', row);
  assert.equal(run().status, 0);
  configure({ ...profile, epg: [{ file: 'guide.xml' }] });
  write('guide.xml', '<tv><broken private-secret></tv>');
  result = run();
  assert.equal(result.status, 1);
  assert.doesNotMatch(result.stdout + result.stderr, /private-secret|guide\.xml/);
});

test('example output cannot overwrite an existing custom batch', async t => {
  const { env, read, output } = fixture(t);
  fs.mkdirSync(output);
  fs.writeFileSync(path.join(output, 'cn.m3u'), 'user data');
  await assert.rejects(update({ env, example: true, request: noNetwork }), /cannot replace/);
  assert.equal(read('cn.m3u'), 'user data');
  assert.deepEqual(fs.readdirSync(output), ['cn.m3u']);
});

test('a failed second rename restores the previous batch and removes staging files', async t => {
  const { env, output, configure, write, read } = fixture(t);
  configure({ playlists: { cn: [{ file: 'a.txt' }], hn: [{ file: 'b.txt' }] } });
  write('a.txt', row);
  write('b.txt', row);
  await update({ env, request: noNetwork });
  const snapshot = () => fs.readdirSync(output).sort().map(read);
  const old = snapshot();
  write('a.txt', row + '2');
  write('b.txt', row + '3');
  const rename = fs.renameSync;
  const mock = t.mock.method(fs, 'renameSync', (from, to) => {
    if (path.basename(from) === 'hn.m3u') throw new Error('second rename');
    rename(from, to);
  });
  await assert.rejects(update({ env, request: noNetwork }), /second rename/);
  mock.mock.restore();
  assert.deepEqual(snapshot(), old);
  await update({ env, request: noNetwork });
  assert.notDeepEqual(snapshot(), old);
});
