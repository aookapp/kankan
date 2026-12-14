'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { Workspace } = require('../scripts/maintenance-store');
const { openEditor } = require('../scripts/maintain');
const { validateDirectory } = require('../scripts/validate');
const { loadProfile } = require('../scripts/config');
const { update } = require('../scripts/update');
const { streamId } = require('../scripts/home-quality');
const { rankCatalog } = require('../scripts/review-sources');

const now = Date.UTC(2026, 10, 22);
const baseURL = 'https://publisher.example.org/channels.m3u';
const metadata = 'https://raw.githubusercontent.com/example/player/main/programmes.m3u';
const item = (source, name = 'CCTV1') => '#EXTINF:-1 group-title="央视",' + name + '\n' + source + '\n';
const live = 'https://media.example.org/live.m3u8';
const list = '#EXTM3U\n' + item(live);
const contents = (folder, name) => JSON.parse(fs.readFileSync(path.join(folder, name), 'utf8'));
function setup(t, request = () => assert.fail('No upstream connection')) {
  const folder = fs.mkdtempSync(path.join(os.tmpdir(), 'kankan-maintain-'));
  t.after(() => fs.rmSync(folder, { recursive: true, force: true }));
  const base = path.join(folder, 'profile'), output = path.join(folder, 'previews');
  fs.mkdirSync(base);
  function write(file, content) {
    fs.writeFileSync(path.join(base, file), typeof content === 'string' ? content : JSON.stringify(content));
  }
  write('sources.json', { playlists: {
    cn: [{ url: baseURL, headers: { 'User-Agent': 'Example' } }, { url: 'https://publisher.example.org/private?value=hidden' }],
    hn: [{ url: baseURL }, { file: 'other.m3u' }] }, blocklist: ['media.example.org', '300.300.300.300'] });
  write('regions.json', { schema: 1, userAgent: 'Example/1', source: 'Directory', purpose: 'Tests', routes: [{ carrier: 'mobile', id: 'henan', region: '41', name: '河南移动',
    url: 'https://publisher.example.org/mobile/henan.m3u' }], origins: [], trimLabels: [] });
  write('cn.m3u', list);
  write('hn.m3u', '#EXTM3U\n' + item('https://local.example.org/special.m3u8'));
  write('other.m3u', list);
  write('review-local.json', { feeds: [{ kind: 'other', file: 'other.m3u' }] });
  write('review-online.json', { feeds: [{ kind: 'other', url: metadata }] });
  const workspace = new Workspace(base, output, { now: () => now, request });
  return { base, output, write, workspace, folder };
}
const save = (ws, s) => ws.change('save', { revision: s.revision, items: s.items, rules: s.rules });

test('a versioned save updates shared references, never exposes headers or mutates original files', async t => {
  const { base, output, workspace: ws } = setup(t);
  const state = ws.state();
  assert.equal(state.ignored, 1);
  assert.equal(state.rules.length, 1);
  assert.equal(state.items.filter(x => x.locked).length, 2);
  assert.doesNotMatch(JSON.stringify(state), /hidden|User-Agent/);
  const before = fs.readFileSync(path.join(base, 'sources.json'));
  const changed = 'https://elsewhere.example.org/new.m3u';
  state.items[0].url = changed;
  state.items[1].enabled = false;
  state.rules.push('=other.example.org');
  const next = await save(ws, state);
  assert.ok(next.revision > state.revision);
  const config = contents(path.join(base, 'maintenance', String(next.revision)), 'sources.json');
  assert.equal(config.playlists.cn.length, 1);
  assert.equal(config.playlists.cn[0].headers, undefined);
  assert.equal(config.playlists.cn[0].url, changed);
  assert.equal(config.playlists.hn[0].url, changed);
  assert.equal(config.officialBlocklist.length, 2);
  assert.equal(config.blocklist, undefined);
  assert.deepEqual(fs.readFileSync(path.join(base, 'sources.json')), before);
  const reopened = new Workspace(base, output, { now: () => now });
  await assert.rejects(save(reopened, state), { code: 409 });
  const rollback = await reopened.change('restore', { revision: next.revision, target: state.revision });
  assert.equal(rollback.items[0].url, baseURL);
  assert.equal(rollback.rules.length, 1);
  assert.equal(rollback.history.length, 3);
  assert.ok(rollback.revision > next.revision);
});

test('invalid changes leave the last saved version selected', async t => {
  const { workspace } = setup(t);
  const initial = workspace.state();
  for (const edit of [
    x => { x.items[0].url = 'https://admin:pass@example.org/a.m3u'; },
    x => { x.items[1].url = baseURL; },
    x => { x.items[0].kind = 'other'; },
    x => { x.items.find(i => i.usage === 'directory').url = 'https://elsewhere.example.org/mobile/henan.m3u'; },
    x => { x.items.find(i => i.usage === 'directory').url = 'https://publisher.example.org/mobile/other.m3u'; },
    x => { x.items.pop(); },
    x => { x.rules.push('not a valid rule'); },
    x => { x.items[0].enabled = false; x.items[1].enabled = false; },
  ]) {
    const input = structuredClone(initial);
    edit(input);
    await assert.rejects(save(workspace, input));
    assert.equal(workspace.state().revision, initial.revision);
    assert.equal(workspace.state().history.length, 1);
  }
});

test('offline preview writes a private report and optional policy, with no upstream or media request', async t => {
  const { workspace: ws } = setup(t);
  const { revision } = ws.state();
  const { last } = await ws.change('preview', { revision, online: false });
  assert.equal(last.rows, 2);
  assert.equal(last.stations, 1);
  assert.equal(last.downloaded, 0);
  assert.equal(last.blocked, 1);
  assert.equal(last.skipped, 0);
  const raw = contents(last.folder, 'review.json');
  assert.equal(raw.blocklist.existingMatches, 1);
  assert.equal(raw.blocklist.inputMatches, 1);
  assert.equal(fs.readFileSync(path.join(last.folder, 'cn.m3u'), 'utf8'), list);
  assert.doesNotMatch(fs.readFileSync(path.join(last.folder, 'blocklist.json'), 'utf8'), /example/);
  assert.doesNotMatch(fs.readFileSync(path.join(last.folder, 'report.html'), 'utf8'), /example\.org|https?:\/\//);
  const rank = contents(last.folder, 'rank-catalog.json');
  assert.deepEqual(rank.national, [streamId(live)]);
  assert.equal(rank.regions['41.mobile'].length, 1);
  assert.equal(ws.last().folder, last.folder);
});

test('known public inputs keep their last healthy copy on failure, shrinkage or a partial response', async t => {
  let current = '#EXTM3U\n' + [1, 2, 3].map(i => item('https://media.example.org/' + i + '.m3u8')).join('');
  const called = [];
  const { workspace: ws } = setup(t, async address => {
    called.push(address);
    return current ? new Response(current) : new Response('unavailable', { status: 503 });
  });
  const { revision } = ws.state();
  const first = await ws.change('preview', { revision, online: true });
  assert.equal(first.last.downloaded, 1);
  assert.equal(first.last.candidates, 3);
  for (const broken of ['', list, 'not a playlist']) {
    current = broken;
    const s = await ws.change('preview', { revision, online: true });
    assert.equal(s.last.cached, 1);
    assert.equal(s.last.skipped, 1);
    assert.equal(s.last.candidates, 3);
  }
  assert.deepEqual(called, [metadata, metadata, metadata, metadata]);
  const state = ws.state();
  state.items.find(i => i.usage === 'review').url = metadata.replace('programmes', 'new');
  const next = await save(ws, state);
  const noCache = await ws.change('preview', { revision: next.revision, online: false });
  assert.equal(noCache.last.candidates, 0);
  assert.equal(noCache.last.skipped, 1);
});

test('operations report is aggregate only, expires and never leaks the original addresses or IDs', t => {
  const { workspace: ws, write } = setup(t);
  assert.equal(ws.state().quality, null);
  const snapshot = { schema: 1, generatedAt: now - 1,
    regions: { '41.mobile': [{ id: streamId(live), state: 'recovering', score: 60 }, { id: 'hidden', state: 'normal', score: 80 }] } };
  write('regional-scores.json', snapshot);
  assert.deepEqual(ws.state().quality.regions[0], { region: '41', carrier: 'mobile', normal: 1, recovering: 1, cooldown: 0, average: 70 });
  assert.doesNotMatch(JSON.stringify(ws.state().quality), /hidden|[0-9a-f]{64}/);
  write('regional-scores.json', { ...snapshot, generatedAt: now - 7 * 3600000 });
  assert.equal(ws.state().quality, null);
});

test('scoring catalog never includes arbitrary candidates, notices or webview items', () => {
  const x = streamId(live);
  const rank = rankCatalog([{ id: x, category: 'other', decision: 'reviewScope' },
    { id: x, category: 'migu', format: 'notice' }, { id: x, category: 'other', format: 'webview' }]);
  assert.deepEqual(rank, { schema: 1, national: [], mobile: [], regions: {} });
  assert.deepEqual(rankCatalog([{ id: x, category: 'migu', format: 'mobileOnly' }]).mobile, [x]);
});

test('subscription rules are opt-in client data, not a permanent upstream exclusion', async t => {
  const { folder, base, write } = setup(t);
  write('optional.json', { playlists: { cn: [{ file: 'cn.m3u' }] }, officialBlocklist: ['media.example.org'] });
  const env = { KANKAN_CONFIG: path.join(base, 'optional.json'), KANKAN_OUTPUT: path.join(folder, 'optional') };
  const out = await update({ env, now, request: () => assert.fail('must remain offline') });
  assert.equal(out['blocklist.json'].rules, 1);
  assert.equal(out['cn.m3u'].links, 1);
  assert.deepEqual(validateDirectory(env.KANKAN_OUTPUT, loadProfile(env)), out);
});

test('loopback maintenance can read, save, prepare and load the static report through its own origin', async t => {
  const { workspace } = setup(t);
  const { service, url } = await openEditor(workspace);
  try {
    assert.equal(service.address().address, '127.0.0.1');
    for (const suffix of ['', 'maintain.css', 'maintain.js']) assert.equal((await fetch(url + suffix)).status, 200);
    const state = await (await fetch(url + 'api/state')).json();
    assert.equal(state.revision, now);
    const send = (op, body) => fetch(url + 'api/' + op, { method: 'POST',
      headers: { Origin: new URL(url).origin, 'Content-Type': 'application/json', 'X-Kankan-Editor': '1' }, body: JSON.stringify(body) });
    state.items[0].label = '更新频道';
    const result = await send('save', state);
    assert.equal(result.status, 200);
    const version = await result.json();
    assert.equal(version.items[0].label, '更新频道');
    const prepared = await send('preview', { revision: version.revision, online: false });
    assert.equal(prepared.status, 200);
    const report = await fetch(url + 'report');
    assert.equal(report.status, 200);
    assert.match(await report.text(), /线路体检/);
  } finally { service.closeAllConnections(); await new Promise(resolve => service.close(resolve)); }
});

test('an explicit rebuild reads saved subscriptions, keeps a separate draft and never probes media', async t => {
  const calls = [];
  const replacement = 'https://new.example.org/approved.m3u';
  const { workspace, base } = setup(t, async input => {
    const url = String(input);
    calls.push(url);
    if (url === metadata) return new Response(list);
    assert.equal(url, replacement);
    return new Response('#EXTM3U\n' + item('https://media.example.org/alternate.m3u8'));
  });
  const state = workspace.state();
  state.items[0].url = replacement;
  state.items[1].enabled = false;
  const { revision } = await save(workspace, state);
  await assert.rejects(workspace.change('preview', { revision, online: false, rebuild: true }));
  const { last } = await workspace.change('preview', { revision, online: true, rebuild: true });
  assert.equal(last.rebuild, true);
  assert.deepEqual(calls, [metadata, replacement, replacement]);
  assert.equal(last.added, 0);
  assert.equal(fs.readFileSync(path.join(base, 'cn.m3u'), 'utf8'), list);
  assert.equal(fs.readFileSync(path.join(last.folder, 'cn.m3u'), 'utf8'), list);
  assert.match(fs.readFileSync(path.join(last.proposedFolder, 'cn.m3u'), 'utf8'), /alternate\.m3u8/);
  assert.doesNotMatch(JSON.stringify(last), /example\.org|user-agent/i);
  workspace.request = async () => new Response('unavailable', { status: 503 });
  await assert.rejects(workspace.change('preview', { revision, online: true, rebuild: true }));
  assert.equal(workspace.last().folder, last.folder);
});

test('approved regional files add only the relevant operator digests and ignore unrelated names', async t => {
  const { base } = setup(t);
  const catalog = rankCatalog([]);
  const folder = path.join(base, 'approved-regions');
  fs.mkdirSync(folder);
  const src = '#EXTM3U\n' + item(live) + item('rtsp://example.org/rtsp') + item(live);
  fs.writeFileSync(path.join(folder, 'henan.m3u'), src);
  fs.writeFileSync(path.join(folder, 'other.m3u'), list);
  const { addRegionalIds } = require('../scripts/review-sources');
  const result = await addRegionalIds(catalog, contents(base, 'regions.json'), base, 'approved-regions');
  assert.equal(result.files, 1);
  assert.deepEqual(catalog.regions, { '41.mobile': [streamId(live)] });
  assert.equal(catalog.national.length, 0);
  assert.doesNotMatch(JSON.stringify(catalog), /example\.org/);
});
