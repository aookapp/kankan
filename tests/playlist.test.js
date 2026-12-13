const { test } = require('node:test');
const assert = require('node:assert/strict');
const { spawnSync } = require('node:child_process');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { createMatcher, validatePlaylist } = require('../scripts/playlist');
const { validateGuide } = require('../scripts/validate');

test('prefer exact and longest channel names, respect numeric boundaries', () => {
  const match = createMatcher(new Set(['cctv1', 'cctv5', 'cctv5+', '电影']), { 电影: ['影 视'] });
  assert.equal(match('CCTV-1 FHD'), 'cctv1');
  assert.equal(match('CCTV10 HD'), null);
  assert.equal(match('CCTV-5+ 体育'), 'cctv5+');
  assert.equal(match('影　视高清'), '电影');
});

test('reject missing, duplicate, excess and malformed playlist entries', () => {
  const head = '#EXTM3U\n';
  const entry = '#EXTINF:-1,News\n';
  const line = entry + 'https://example.org/live\n';
  for (const body of ['', entry, line.repeat(2), entry + 'httpbroken', entry + 'file:///tmp',
    Array.from({ length: 6 }, (_, i) => entry + 'https://example.org/' + i).join('\n')]) {
    assert.throws(() => validatePlaylist(head + body));
  }
  assert.deepEqual(validatePlaylist(head + line), { channels: 1, links: 1 });
});

test('XMLTV must be well formed with unique, resolvable channel IDs', () => {
  const channel = '<channel id="n"/>';
  const programme = '<programme start="20270101000000 +0800" channel="n"/>';
  for (const body of [channel, programme, channel + channel + programme, channel + programme + '<bad>']) {
    assert.throws(() => validateGuide('<tv>' + body + '</tv>'));
  }
  assert.equal(validateGuide('<tv>' + channel + programme + '</tv>').programmes, 1);
});

test('national CLI fetches once per source, deduplicates and preserves the last good file on failure', t => {
  const cwd = fs.mkdtempSync(path.join(os.tmpdir(), 'kankan-cn-'));
  t.after(() => fs.rmSync(cwd, { recursive: true, force: true }));
  const script = path.resolve(__dirname, '../scripts/index-cn.js');
  const run = body => spawnSync(process.execPath, ['-e', [
    'const seen = new Set();',
    'global.fetch = async url => {',
    '  if (seen.has(url)) process.exitCode = 2;',
    '  seen.add(url); return new Response(' + JSON.stringify(body) + ');',
    '}; require(' + JSON.stringify(script) + ');'
  ].join('\n')], { cwd, encoding: 'utf8' });
  const result = run('#EXTM3U\n#EXTINF:-1,CCTV-5+ 体育\nhttps://example.org/a\nCCTV5+,https://example.org/a#https://example.org/b');
  assert.equal(result.status, 0, result.stderr);
  const read = () => fs.readFileSync(path.join(cwd, 'cn.m3u'), 'utf8');
  const good = read();
  assert.match(good, /,CCTV5\+\n/);
  assert.deepEqual(validatePlaylist(good), { channels: 1, links: 2 });
  assert.equal(run('').status, 1);
  assert.equal(read(), good);
});

const { createPlaylist } = require('../scripts/parse-playlist');
const { isStream } = require('../scripts/playlist');

test('mixed TXT, invalid lines and new headers consume pending M3U records', () => {
  const list = createPlaylist({ template: '#Test\nNews\nMovies' });
  for (const separator of ['Local,#genre#', 'invalid', 'https:///missing-host', '#EXTM3U',
    'Unknown,https://example.org/a', 'Movies,https://example.org/b']) {
    list.ingest('#EXTINF:-1 tvg-id="orphan",News\n' + separator + '\nhttps://example.org/orphan');
  }
  list.ingest('#EXTINF:-1,News');
  list.ingest('https://example.org/new-source');
  assert.equal(list.channels.get('news').urls.size, 0);
  assert.deepEqual([...list.channels.get('movies').urls], ['https://example.org/b']);
  assert.doesNotMatch(list.render().output, /orphan/);
});

test('metadata follows approved entries and quoted commas survive mixed formats', () => {
  const list = createPlaylist({ template: '#Main\nNews, East\nMovies', blocklist: ['blocked'] });
  list.ingest([
    '#EXTM3U x-tvg-url="https://example.org/guide"',
    '#EXTINF:-1 tvg-id="bad",Movies',
    'https://example.org/blocked',
    '#EXTINF:-1 tvg-logo="https://example.org/1,2.png" tvg-id="ok",News, East',
    '#EXTVLCOPT:network-caching=1000',
    'https://example.org/live?c=1,2',
    'Movies,https://example.org/a,b$label#https://example.org/b',
  ].join('\r\n'));
  const { output, channels, links, blocked } = list.render();
  assert.deepEqual([channels, links, blocked], [2, 3, 1]);
  assert.match(output, /tvg-id="ok".*1,2\.png",News, East/);
  assert.doesNotMatch(output, /bad|blocked|label/);
  assert.ok(output.includes('https://example.org/a,b\n'));
  assert.ok(output.includes('https://example.org/live?c=1,2\n'));
});

test('stream URLs require a real authority and valid delimiters', () => {
  for (const url of ['https:///live', 'rtsp://?x', 'rtmp:///x', 'https://host:65536/x',
    'https://example.org/<tag>', 'http://example.org/a b', 'http://example.org/\\x', null]) {
    assert.equal(isStream(url), false, String(url));
  }
  for (const scheme of ['https', 'HTTP', 'rtsp', 'rtmps']) {
    assert.equal(isStream(scheme + '://example.org/live?a=1,b=2'), true);
  }
});
