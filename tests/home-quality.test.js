const { test } = require('node:test');
const assert = require('node:assert/strict');
const { spawnSync } = require('node:child_process');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { streamId, loadHomeQuality, homeCandidates } = require('../scripts/home-quality');

const base = 'https://example.org';
const settings = { KANKAN_HOME_URL: base + '/', KANKAN_HOME_READ_TOKEN: 'fixture-token' };
const url = base + '/live';
const sample = (source, changes = {}) => ({
  id: streamId(source), time: Date.now() - 1000, ok: true, firstMs: 120, passes: 1, samples: 1, ...changes,
});

test('stream identifiers match Android Catalog.parse fixture hashes', () => {
  assert.equal(streamId(url), '139b4f435dd98910a9212c5c9c0623706d0767bd7d502116ff3298511b5a89c6');
  assert.equal(streamId('http://Example.org:80?c=1'), 'eb41caa6ebe1ea4a27b4e9a6a097d693cb21b730b56cb09013d813c58977f617');
  assert.equal(streamId('https://EXAMPLE.org:443/live/../x%2Fy?A=Ab&x=1&b=3'),
    'a38305dd6fc82ef59e4bcdc04e7138fdae4f9cabeada0b2a5e27f378296c5038');
  assert.equal(streamId('http://[2606:4700:4700:0000::1111]:8080/Live'),
    'd2990e39731696e6ef3a94b48d8a077a8bead9164558841051337cb01250307e');
});

test('do not send anything with missing or invalid configuration', async () => {
  let calls = 0;
  for (const config of [{}, { KANKAN_HOME_URL: base }, { KANKAN_HOME_READ_TOKEN: 'fixture-token' },
    ...['http://example.org', base + '/path', 'https://user@example.org', base + '?p=1', base + '#test']
      .map(KANKAN_HOME_URL => ({ ...settings, KANKAN_HOME_URL }))]) {
    assert.equal((await loadHomeQuality(config, () => calls++, () => {})).size, 0);
  }
  assert.equal(calls, 0);
});

test('read-only quality fetch promotes recent successes before truncation and keeps fallback order', async () => {
  const urls = Array.from({ length: 10 }, (_, i) => url + i);
  const samples = [
    sample(urls[1], { time: Date.now() - 7 * 86400000 }),
    sample(urls[2], { ok: false, firstMs: -1, passes: 0 }),
    sample(urls[3], { time: Date.now() + 86400000 }),
    sample(urls[7]), sample(urls[8], { firstMs: 90 }), sample(urls[9], { passes: 3, samples: 3 }),
    sample(base + '/not-in-catalog'),
  ];
  let sent;
  const scores = await loadHomeQuality(settings, async (endpoint, options) => {
    sent = { endpoint, options };
    return Response.json({ samples });
  });
  assert.equal(sent.endpoint.href, base + '/v1/quality');
  assert.equal(sent.options.method, 'GET');
  assert.equal(sent.options.redirect, 'error');
  assert.equal(sent.options.headers.Authorization, 'Bearer fixture-token');
  assert.equal(sent.options.body, undefined);
  assert.equal(scores.size, 4);
  assert.deepEqual(homeCandidates(urls, scores).map(c => c.url), [9, 8, 7, 0, 1, 2, 3, 4].map(i => urls[i]));
  assert.deepEqual(homeCandidates(urls, new Map()).map(c => c.url), urls.slice(0, 8));
});

test('unavailable or malformed reports revert to source order without exposing the token', async () => {
  const warnings = [];
  for (const request of [
    () => { throw new Error('fixture-token'); },
    () => new Response('fixture-token', { status: 403 }),
    () => new Response('not JSON'),
    () => Response.json({ samples: [sample(url), sample(url)] }),
    () => Response.json({ samples: [sample(url), { id: 'invalid' }] }),
    () => Response.json({ samples: [sample(url, { passes: 2 })] }),
    () => new Response(' '.repeat(2 * 1024 * 1024) + JSON.stringify({ samples: [sample(url)] })),
  ]) {
    const scores = await loadHomeQuality(settings, request, message => warnings.push(message));
    assert.equal(scores.size, 0);
  }
  assert.equal(warnings.length, 7);
  assert.doesNotMatch(warnings.join(' '), /fixture-token/);
});

test('Henan generation retains home-confirmed and carrier URLs when the cloud reports no playable streams', t => {
  const cwd = fs.mkdtempSync(path.join(os.tmpdir(), 'kankan-home-'));
  t.after(() => fs.rmSync(cwd, { recursive: true, force: true }));
  const carrier = 'https://hnyd.example.org/local';
  const sources = [url + '/unknown', carrier, url].map(u => 'CCTV1,' + u).join('\n');
  const script = path.resolve(__dirname, '../scripts/index-hn.js');
  const run = spawnSync(process.execPath, ['-e', [
    'global.fetch = async (target, options) => {',
    '  if (String(target) === "https://example.org/v1/quality?metric=http") return Response.json({ samples: [] });',
    '  if (String(target) === "https://example.org/v1/quality") return Response.json(' +
      JSON.stringify({ samples: [sample(url)] }) + ');',
    '  if (options.method === "POST") return Response.json({ aliveUrls: [] });',
    '  return new Response(' + JSON.stringify(sources) + ');',
    '}; require(' + JSON.stringify(script) + ');',
  ].join('\n')], {
    cwd, encoding: 'utf8',
    env: { ...process.env, ...settings, KANKAN_PROBE_TOKEN: 'fixture', TENCENT_API_URL: base + '/check' },
  });
  assert.equal(run.status, 0, run.stderr);
  const result = fs.readFileSync(path.join(cwd, 'hn.m3u'), 'utf8').split(/\r?\n/);
  const related = result.filter(l => l === url || l === carrier || l === url + '/unknown');
  assert.deepEqual(related, [url, carrier]);
});

const httpSample = (source, changes = {}) => ({
  id: streamId(source), time: Date.now() - 1000, status: 200, responseMs: 120, ok: true,
  passes: 1, samples: 1, ...changes,
});

test('HTTP ranking prefers recent success rate then response time, without mixing legacy scores', async () => {
  const urls = ['slow', 'fast', 'reliable', 'offline', 'expired'].map(name => url + '/' + name);
  const samples = [
    httpSample(urls[0], { responseMs: 250 }),
    httpSample(urls[1], { status: 206, responseMs: 0 }),
    httpSample(urls[2], { passes: 4, samples: 4, responseMs: 60000 }),
    httpSample(urls[3], { ok: false, status: 0, passes: 0 }),
    httpSample(urls[4], { time: Date.now() - 7 * 86400000 }),
  ];
  const calls = [];
  const scores = await loadHomeQuality(settings, async (endpoint, options) => {
    calls.push([endpoint.href, options]);
    return Response.json({ samples });
  });
  assert.equal(calls.length, 1);
  assert.equal(calls[0][0], base + '/v1/quality?metric=http');
  assert.equal(calls[0][1].redirect, 'error');
  assert.equal(calls[0][1].cache, 'no-store');
  assert.equal(calls[0][1].headers.Authorization, 'Bearer fixture-token');
  assert.equal(scores.size, 3);
  assert.deepEqual(homeCandidates(urls, scores).map(x => x.url), [2, 1, 0, 3, 4].map(i => urls[i]));
});

test('empty or unsupported HTTP reports fall back once within a shared deadline', async () => {
  for (const empty of [Response.json({ samples: [] }), new Response(null, { status: 404 })]) {
    const calls = [];
    const scores = await loadHomeQuality(settings, async (endpoint, options) => {
      calls.push([endpoint.href, options.signal]);
      return calls.length === 1 ? empty : Response.json({ samples: [sample(url)] });
    });
    assert.deepEqual(calls.map(x => x[0]), [base + '/v1/quality?metric=http', base + '/v1/quality']);
    assert.equal(calls[0][1], calls[1][1]);
    assert.ok(scores.has(streamId(url)));
  }
});

test('an HTTP failure is not silently replaced by old playback success', async () => {
  let calls = 0;
  const scores = await loadHomeQuality(settings, async () => {
    calls++;
    return Response.json({ samples: [httpSample(url, { status: 403, ok: false, passes: 0 })] });
  });
  assert.equal(calls, 1);
  assert.equal(scores.size, 0);
});

test('invalid HTTP data and authorization errors stop without retrying or logging secrets', async () => {
  for (const response of [
    new Response('fixture-token', { status: 401 }),
    ...[{ responseMs: -1 }, { responseMs: 60001 }, { responseMs: 1.5 }, { firstMs: 300 },
      { width: 720 }, { status: 204 }, { status: 600, ok: false, passes: 0 },
      { status: 200, ok: false, passes: 0 }].map(changes => Response.json({ samples: [httpSample(url, changes)] })),
    Response.json({ samples: [sample(url), httpSample(url + '/another')] }),
  ]) {
    let calls = 0;
    const warnings = [];
    const scores = await loadHomeQuality(settings, () => { calls++; return response; }, s => warnings.push(s));
    assert.equal(calls, 1);
    assert.equal(scores.size, 0);
    assert.equal(warnings.length, 1);
    assert.doesNotMatch(warnings[0], /fixture-token/);
  }
});
