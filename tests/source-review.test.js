const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs/promises');
const path = require('node:path');
const os = require('node:os');
const { createHash } = require('node:crypto');
const { streamId } = require('../scripts/home-quality');
const { entries, stationKey, regionalMatch, inspect, qualityRows } = require('../scripts/review-catalog');
const { reviewSources } = require('../scripts/source-review');
const { repositoryFile, outputFolder, runReview } = require('../scripts/review-sources');

const now = Date.UTC(2026, 3, 4, 4);
const line = (url, name = 'CCTV1', group = '央视') => '#EXTINF:-1 group-title="' + group + '",' + name + '\n' + url + '\n';
const m3u = (...rows) => '#EXTM3U\n' + rows.join('');
const host = name => 'https://media.example.org/' + name + '.m3u8';
const old = m3u(line(host('baseline')));
const pin = (id, name) => createHash('sha256').update(id + '|https://' + name + ':443').digest('hex');
const directory = {
  routes: [{ id: 'henan', region: '41', carrier: 'mobile' }, { id: 'jiangsu', region: '32', carrier: 'mobile' },
    { id: 'other', region: '41', carrier: 'telecom' }],
  origins: [pin('henan', 'local.example.org'), pin('jiangsu', 'js.example.org'), pin('other', 'dx.example.org')],
};
const sample = (url, more) => ({ id: streamId(url), ok: true, samples: 10, passes: 10, status: 206,
  responseMs: 120, time: now - 1000, ...more });
const check = (url, more) => ({ id: streamId(url), station: 'CCTV1', time: now - 500, media: 'hls', chain: [302, 200], ...more });
const submit = ({ url = host('candidate'), name, group, baseline = old, scope = 'cn', kind = 'national',
    route = 'henan', history, proof, text, extra = {} } = {}) => reviewSources({
  now, route, directory, baseline: { [scope]: baseline },
  feeds: [{ kind, text: text || m3u(line(url, name, group)) }],
  evidence: { [scope]: { samples: { samples: [sample(url, history)] }, checks: [check(url, proof)] } }, ...extra,
});

test('four separate classes retain all existing rows and precise catalogue positions', () => {
  const result = reviewSources({ now, baseline: { cn: old, hn: m3u(line('https://local.example.org/a.m3u8'),
    line(host('loose'), '咪咕影院', '本地')) }, directory, route: 'henan', feeds: [
    { kind: 'migu', text: m3u(line(host('migu')), line(host('notice'), 'Github「使用说明」')) },
    { kind: 'webview', text: m3u(line(host('wrapped'))) },
  ] });
  assert.deepEqual(result.summary.existingByClass, { local: 1, national: 1, migu: 0, other: 1 });
  assert.equal(result.inventory.length, 6);
  assert.equal(result.inventory.filter(x => x.scope && x.decision === 'retained').length, 3);
  assert.deepEqual(result.summary.feeds[0].formats, { mobileOnly: 1, notice: 1 });
  assert.equal(result.summary.feeds[1].formats.webview, 1);
  assert.equal(result.summary.appended, 0);
  assert.ok(!JSON.stringify([result.summary, result.inventory]).includes('example.org'));
  const none = reviewSources({ baseline: { hn: old } });
  assert.equal(none.inventory[0].category, 'other');
});

test('native programmes retain variants, approximate aliases and unknown generic titles do not fuse', () => {
  const key = (name, group = 'A') => stationKey({ name, group });
  assert.equal(key('ＣＣＴＶ-５ ＰＬＵＳ 高清'), key('CCTV5+', 'B'));
  assert.equal(key('CCTV1 综合'), key('CCTV-1', 'B'));
  assert.equal(key('河南卫视高清'), key('河南卫视', 'B'));
  for (const [a, b] of [['CCTV5', 'CCTV5+'], ['CCTV4', 'CCTV4K'], ['CCTV16', 'CCTV16-4K'], ['CCTV1', 'CCTV10']])
    assert.notEqual(key(a), key(b));
  for (const name of ['综合', '地方卫视', '体育', '新闻', '影视台', '卫视']) {
    assert.notEqual(key(name), key(name, 'B'));
    const res = submit({ baseline: m3u(line(host('old'), name, 'A')), name, group: 'B', proof: { station: name } });
    assert.equal(res.summary.appended, 0);
  }
  const ambiguous = submit({ baseline: m3u(line(host('old')), line(host('next'), 'CCTV-1', 'B')) });
  assert.equal(ambiguous.summary.appended, 0);
});

test('cross-region, wrong carrier and shared regional origin never enter a legacy list', () => {
  const url = 'https://local.example.org/tv.m3u8';
  const args = { scope: 'hn', kind: 'local', url };
  assert.equal(submit(args).summary.appended, 1);
  for (const [route, sub] of [['jiangsu', 'js'], ['other', 'dx'], ['jiangsu', 'local'], ['henan', 'js']]) {
    const out = submit({ ...args, url: 'https://' + sub + '.example.org/tv.m3u8', route });
    assert.equal(out.summary.appended, 0);
    assert.equal(out.summary.decision.otherRegion, 1);
  }
  assert.equal(submit({ url }).summary.appended, 0);
  const shared = { ...directory, origins: [...directory.origins, pin('other', 'local.example.org')] };
  assert.equal(submit({ ...args, extra: { directory: shared } }).summary.appended, 0);
  assert.throws(() => regionalMatch(directory, 'not-registered'));
  assert.throws(() => regionalMatch({ ...directory, routes: [...directory.routes, directory.routes[0]] }, 'henan'));
});

test('unsupported protocols, temporary URLs, request options and pages stay isolated', () => {
  const urls = ['webview://example.org/path', '{NOT_READY}', 'javascript://example.org', 'rtsp://example.org',
    'https://example.org/page.html', 'https://example.org/proxy/play.m3u8', 'https://example.org/abc.m3u8?token=private',
    'https://example.org:1234/other.m3u8','https://example.org/x.m3u8$HD', 'https://example.org/x.m3u8|User-Agent=x',
    'https://example.org/../x.m3u8', 'https://example.org/%2e%2e/x.m3u8','https://127.0.0.1/x.m3u8',
    'https://foo.local/x.m3u8','https://user:pw@example.org/x.m3u8','https://[::1]/x.m3u8'];
  for (const url of urls) {
    const item = [...entries(m3u(line(url)))][0];
    assert.ok(!['https', 'http'].includes(inspect(item, 'other')), url);
  }
  for (const text of [m3u('#KODIPROP:inputstream=sample\n', line(host('x'))),
    m3u(line(host('x')).replace('\n', '\n#EXTVLCOPT:http-referrer=test\n')),
    m3u(line(host('x')).replace('-1', '-1 http-user-agent="x"')),
    m3u(line(host('x')).replace('-1', '-1 http-referrer="x"'))]) {
    assert.equal(submit({ text, url: host('x') }).summary.decision.separate, 1);
  }
  for (const text of [old + '#EXT-X-ENDLIST', m3u('#EXTINF:-1,Missing\n'), '<html>example</html>', m3u(host('one'))])
    assert.throws(() => [...entries(text)]);
});

test('actual quality, audience, media type, time and full redirect chain must agree', () => {
  const stale = { time: now - 86400000 };
  for (const history of [{ samples: 1, passes: 1 }, { passes: 8 }, stale, { time: now + 1 },
    { status: 403, passes: 9, ok: false }]) assert.equal(submit({ history }).summary.appended, 0);
  for (const proof of [stale, { time: now + 1 }, { station: 'CCTV10' }, { media: 'ts' }, { media: 'html' },
    { scope: 'hn' }, { chain: [301, 302, 307, 308, 200] }, { chain: [301, 403] }, { chain: [404, 200] }])
    assert.equal(submit({ proof }).summary.appended, 0);
  assert.equal(submit({ kind: 'other' }).summary.appended, 0);
  assert.equal(submit({ kind: 'other', proof: { scope: 'cn' } }).summary.appended, 1);
  for (const kind of ['migu', 'local', 'webview']) assert.equal(submit({ kind, proof: { scope: 'cn' } }).summary.appended, 0);
  const result = submit({ name: 'CCTV-1', group: '卫视', proof: { chain: [301, 307, 206] } });
  assert.equal(result.files['cn.m3u'], old + line(host('candidate')));
  assert.equal(result.inventory.find(x => x.decision === 'added').hops, 2);
  assert.equal(submit({ extra: { evidence: {} } }).summary.decision.needHistory, 1);
});

test('old bytes, BOM and order survive admission; best new routes fill only available slots', () => {
  const baseline = '\ufeff' + m3u(...['a', 'b', 'c'].map(x => line(host(x)))).trimEnd().replaceAll('\n', '\r\n');
  const urls = ['fast', 'slow', 'stable', 'two-hops'].map(host);
  const scores = [sample(urls[0], { passes: 9, responseMs: 1 }), sample(urls[1], { responseMs: 350 }),
    sample(urls[2]), sample(urls[3])];
  const checks = urls.map((url, i) => check(url, i === 3 ? { chain: [301, 302, 200] } : {}));
  const text = m3u(...urls.map(url => line(url)));
  const out = submit({ baseline, text, extra: { evidence: { cn: { samples: scores, checks } } } });
  assert.equal(out.files['cn.m3u'], baseline + '\r\n' + (line(urls[2]) + line(urls[3])).replaceAll('\n', '\r\n'));
  assert.equal(out.summary.decision.full, 2);
  assert.equal(out.summary.appended, 2);
  const repeated = submit({ baseline: out.files['cn.m3u'], text, extra: { evidence: { cn: { samples: scores, checks } } } });
  assert.equal(repeated.files['cn.m3u'], out.files['cn.m3u']);
  assert.equal(repeated.summary.appended, 0);
});

test('duplicates and ambiguous address ownership do not displace an original route', () => {
  const url = host('candidate');
  const text = m3u(line(url), line(url, 'CCTV5+'), line(host('baseline')));
  assert.deepEqual(submit({ text }).summary.decision, { conflict: 2, existing: 1 });
  const out = submit({ text: m3u(line(url), line(url.replace('media.', 'MEDIA.'))) });
  assert.equal(out.summary.decision.duplicate, 1);
  assert.equal(out.summary.appended, 1);
  const dirty = submit({ text: m3u(line(url), '#EXTHTTP:header\n', line(url)) });
  assert.equal(dirty.summary.appended, 0);
  const overlap = submit({ baseline: m3u(line(host('old')), line(host('old'), 'CCTV10')) });
  assert.equal(overlap.summary.conflictingAddresses, 1);
});

test('reject malformed or duplicate evidence; current first-frame results beat HTTP alone', () => {
  const a = sample(host('one')), b = sample(host('two'));
  for (const rows of [[a, a], [{ ...a, status: 204 }], [{ ...a, passes: 11 }], [{ ...a, responseMs: -1 }],
    [{ ...a, firstMs: 1 }], [{ ...a, ok: false, status: 403 }]]) assert.throws(() => qualityRows(rows, now));
  const { status, responseMs, ...play } = b;
  const scores = qualityRows([a, { ...play, firstMs: 3000 }], now);
  assert.ok(scores.get(b.id).score > scores.get(a.id).score);
  assert.equal(qualityRows([{ ...a, time: now - 7 * 86400000 }], now).get(a.id).grade, 'unknown');
});

const github = 'https://github.com/example/guide/raw/refs/heads/master/feed/epg.gz';
const mirror = 'https://raw.githubusercontent.com/example/guide/refs/heads/master/feed/epg.gz';
const raw = 'https://raw.githubusercontent.com/example/live/refs/heads/main/result.m3u';

test('metadata imports follow only the same public repository object and never a media URL', async () => {
  const calls = [];
  const response = await repositoryFile(github, true, async (url, opts) => {
    assert.equal(opts.credentials, 'omit');
    assert.equal(opts.redirect, 'manual');
    assert.equal(opts.headers.Authorization, undefined);
    calls.push(url);
    return url === github ? new Response(null, { status: 302, headers: { Location: mirror } }) : new Response('example');
  });
  assert.equal(response.bytes.toString(), 'example');
  assert.equal(response.redirects, 1);
  assert.deepEqual(calls, [github, mirror]);
  for (const location of [raw, mirror + '?private', 'https://example.org', github]) {
    let count = 0;
    await assert.rejects(repositoryFile(github, true, async () => {
      count++;
      return new Response(null, { status: 302, headers: { Location: location } });
    }));
    assert.equal(count, 1);
  }
  for (const uri of [host('channel'), raw + '?auth=test', raw.replace('https:', 'http:'),
    raw.replace('example/live', 'example/../live'), github, 'https://example.org/live.m3u']) {
    let called = false;
    await assert.rejects(repositoryFile(uri, false, async () => { called = true; }));
    assert.equal(called, false);
  }
  for (const r of [new Response('', { status: 451 }), new Response('', { headers: { 'content-type': 'text/html' } }),
    new Response('', { headers: { 'content-length': String(5 * 1024 * 1024) } })])
    await assert.rejects(repositoryFile(raw, false, async () => r));
});

async function fixture(t) {
  const folder = await fs.mkdtemp(path.join(os.tmpdir(), 'review-'));
  t.after(() => fs.rm(folder, { recursive: true, force: true }));
  const baseline = '\ufeff' + old.replaceAll('\n', '\r\n');
  const file = path.join(folder, 'config.json');
  await fs.writeFile(path.join(folder, 'channels.m3u'), baseline);
  const config = { baseline: { cn: 'channels.m3u' }, feeds: [{ kind: 'other', url: raw }] };
  await fs.writeFile(file, JSON.stringify(config));
  return { folder, baseline, config, file };
}

test('CLI produces immutable snapshots with a complete classified index and no extra media requests', async t => {
  const { folder, baseline, file } = await fixture(t);
  const destination = path.join(folder, 'day1', 'one');
  const calls = [];
  const request = async url => {
    calls.push(url);
    return new Response(m3u(line(host('candidate')), line(host('token') + '?token=secret'), line('webview://abc')));
  };
  const stats = await runReview(file, destination, { now, request });
  assert.deepEqual(calls, [raw]);
  assert.equal(stats.candidates.other, 1);
  assert.equal(await fs.readFile(path.join(destination, 'cn.m3u'), 'utf8'), baseline);
  assert.equal((await fs.readFile(path.join(folder, 'channels.m3u'), 'utf8')), baseline);
  let rows = 0;
  for (const name of ['other', 'local', 'national', 'migu', 'review']) {
    const text = await fs.readFile(path.join(destination, name + '.json'), 'utf8');
    assert.doesNotMatch(text, /https?:|webview:|secret|example\.org|Authorization/i);
    if (name !== 'review') rows += JSON.parse(text).length;
  }
  assert.equal(rows, 4);
  await assert.rejects(runReview(file, destination, { now, request }));
  assert.equal(calls.length, 1);
  await assert.rejects(outputFolder(path.resolve(__dirname, '../new-output')));
  await assert.rejects(outputFolder(path.resolve(__dirname)));
  await assert.rejects(outputFolder(folder));
});

test('bad required subscription or invalid profile leaves no output directory', async t => {
  const { folder, file, config } = await fixture(t);
  const destination = path.join(folder, 'batch');
  const request = async () => new Response('unavailable', { status: 503 });
  await assert.rejects(runReview(file, destination, { now, request }));
  await assert.rejects(fs.stat(destination), { code: 'ENOENT' });
  await fs.writeFile(file, JSON.stringify({ ...config, feeds: [{ kind: 'local', url: raw, file: 'channels.m3u' }] }));
  await assert.rejects(runReview(file, destination, { now, request }));
  await assert.rejects(fs.stat(destination), { code: 'ENOENT' });
});

test('unavailable optional guide preserves the programme-only Android baseline exactly', async t => {
  const { folder, file, config } = await fixture(t);
  const xml = '<tv><programme channel="CCTV1" start="20260404113000 +0800" stop="20260404130000 +0800"><title>News</title></programme></tv>';
  await fs.writeFile(path.join(folder, 'old.xml'), xml);
  config.feeds = [];
  config.guide = { baseline: 'old.xml', file: 'bad.gz' };
  await fs.writeFile(file, JSON.stringify(config));
  for (const name of ['unavailable', 'corrupt']) {
    if (name === 'corrupt') await fs.writeFile(path.join(folder, 'bad.gz'), Buffer.from('not an archive'));
    const destination = path.join(folder, name);
    const result = await runReview(file, destination, { now, request: () => assert.fail() });
    assert.equal(result.guide.invalidInput, 1);
    assert.equal(result.guide.baselinePrograms, 1);
    assert.equal(await fs.readFile(path.join(destination, 'epg.xml'), 'utf8'), xml);
  }
});
