'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { gzipSync } = require('node:zlib');
const { Workspace } = require('../scripts/maintenance-store');

const now = Date.parse('2026-12-14T12:00:00+08:00');
const supplement = 'https://raw.githubusercontent.com/example/guide/main/guide.gz';
const primary = 'https://publisher.example.org/schedule.xml';
const playlist = '#EXTM3U\n#EXTINF:-1 tvg-id="local",河南卫视\nhttps://example.org/live\n';
const station = (id, name) => '<channel id="' + id + '"><display-name>' + name + '</display-name></channel>';
const show = (id, hour, title) => '<programme channel="' + id + '" start="20261214' + hour +
  '0000 +0800" stop="20261214' + (hour + 1) + '0000 +0800"><title>' + title + '</title></programme>';
const guide = (name, hour) => '<tv>' + station('local', '河南卫视') + show('local', hour, name) + '</tv>';
const original = guide('原节目', 12);
const fresh = guide('新节目', 12);
const read = (folder, file = 'epg.xml') => fs.readFileSync(path.join(folder, file), 'utf8');

function fixture(t, { backup = original, review = true, response, subscription = fresh } = {}) {
  const folder = fs.mkdtempSync(path.join(os.tmpdir(), 'maintain-guide-'));
  t.after(() => fs.rmSync(folder, { recursive: true, force: true }));
  const profile = path.join(folder, 'config');
  fs.mkdirSync(profile);
  const write = (file, value) => fs.writeFileSync(path.join(profile, file),
    typeof value === 'string' ? value : JSON.stringify(value));
  write('cn.m3u', playlist);
  write('sources.json', { playlists: { cn: [{ file: 'cn.m3u' }] }, epg: [{ url: primary }] });
  if (backup) write('epg.xml', backup);
  if (review) {
    write('review-local.json', { feeds: [], guide: { file: 'unavailable.gz' } });
    write('review-online.json', { feeds: [], guide: { url: supplement } });
  }
  const calls = [];
  const workspace = new Workspace(profile, path.join(folder, 'drafts'), {
    now: () => now, request: async url => {
      calls.push(url);
      if (url === primary) return new Response(subscription);
      if (url === supplement && response) return new Response(response());
      return new Response(null, { status: 503 });
    },
  });
  const preview = async (rebuild, online = true) => (await workspace.change('preview',
    { revision: workspace.state().revision, rebuild, online })).last;
  return { profile, workspace, calls, preview };
}

test('rebuilding carries the new EPG into the reviewed output even without an older EPG or supplement', async t => {
  for (const backup of [null, original, '<tv>broken']) {
    const { profile, calls, preview } = fixture(t, { backup, review: false });
    const result = await preview(true);
    assert.deepEqual(calls, [primary]);
    assert.match(read(result.folder), /新节目/);
    assert.doesNotMatch(read(result.folder), /原节目/);
    assert.equal(read(result.folder, 'cn.m3u'), playlist);
    assert.match(read(result.proposedFolder), /新节目/);
    if (backup) assert.equal(read(profile), backup);
    else assert.ok(!fs.existsSync(path.join(profile, 'epg.xml')));
  }
});

test('approved supplementary programmes fill only uncovered slots in the rebuilt guide', async t => {
  const { profile, calls, preview } = fixture(t, { response: () => gzipSync(
    '<tv>' + station('x', '河南卫视') + show('x', 12, '重叠') + show('x', 13, '下一档') + '</tv>') });
  const result = await preview(true);
  assert.deepEqual(calls, [supplement, primary]);
  assert.equal(result.programmes, 1);
  assert.match(read(result.folder), /新节目/);
  assert.match(read(result.folder), /下一档/);
  assert.doesNotMatch(read(result.folder), /原节目|重叠/);
  assert.doesNotMatch(read(result.proposedFolder), /下一档/);
  assert.equal(read(profile), original);
});

test('an unavailable or malformed optional feed cannot discard a rebuilt programme', async t => {
  for (const response of [null, () => gzipSync('<tv><programme></tv>'), () => Buffer.from('invalid')]) {
    const { profile, preview } = fixture(t, { response });
    const result = await preview(true);
    assert.match(read(result.folder), /新节目/);
    assert.equal(result.skipped, 1);
    assert.equal(read(profile), original);
  }
});

test('a broken refresh cannot replace the last known good supplement or fetch a subscription', async t => {
  let input = guide('缓存节目', 13);
  const { calls, preview } = fixture(t, { response: () => gzipSync(input) });
  const first = await preview(false);
  assert.match(read(first.folder), /缓存节目/);
  input = '<tv><programme></tv>';
  const second = await preview(false);
  assert.equal(second.cached, 1);
  assert.equal(read(second.folder), read(first.folder));
  const offline = await preview(false, false);
  assert.equal(read(offline.folder), read(first.folder));
  assert.deepEqual(calls, [supplement, supplement]);
});

test('disabled guide inputs are never contacted and ordinary previews do not rebuild', async t => {
  const { workspace, calls, preview } = fixture(t);
  const state = workspace.state();
  state.items.find(i => i.id === 'supplement').enabled = false;
  await workspace.change('save', state);
  const regular = await preview(false);
  assert.ok(!fs.existsSync(path.join(regular.folder, 'epg.xml')));
  assert.deepEqual(calls, []);
  const draft = await preview(true);
  assert.deepEqual(calls, [primary]);
  assert.match(read(draft.folder), /新节目/);
});

test('a rebuilt satellite schedule is available to local subscriptions without approving any new address', async t => {
  const subscription = '<tv>' + station('local', '河南卫视') + station('other', '天津卫视')
    + station('movie', '未审电影') + show('local', 12, '新节目')
    + show('other', 12, '天津午间') + show('movie', 13, '独家电影') + '</tv>';
  const { preview } = fixture(t, { subscription, review: false });
  const result = await preview(true);
  assert.match(read(result.proposedFolder), /天津午间/);
  assert.match(read(result.folder), /天津午间/);
  assert.doesNotMatch(read(result.folder), /独家电影/);
  assert.equal(read(result.folder, 'cn.m3u'), playlist);
});

test('normal refresh adds only trusted satellite schedules within two Beijing calendar days', async t => {
  const next = show('another', 11, '明日上午').replaceAll('20261214', '20261215');
  const late = show('another', 10, '后天越界').replaceAll('20261214', '20261216');
  const { calls, preview } = fixture(t, { response: () => gzipSync(
    '<tv>' + station('another', '天津卫视') + station('foreign', '候选频道')
      + next + late + show('foreign', 13, '未审核节目') + '</tv>') });
  const result = await preview(false);
  assert.deepEqual(calls, [supplement]);
  assert.match(read(result.folder), /明日上午/);
  assert.doesNotMatch(read(result.folder), /后天越界|未审核节目/);
  assert.equal(read(result.folder, 'cn.m3u'), playlist);
});

test('ordinary refresh preserves the baseline when its optional guide cannot be acquired', async t => {
  const { calls, preview } = fixture(t);
  const result = await preview(false);
  assert.deepEqual(calls, [supplement]);
  assert.equal(result.skipped, 1);
  assert.equal(read(result.folder), original);
});

test('a newly saved guide survives reopening and edits without dropping existing sources or guide-only names', async t => {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'maintain-add-guide-'));
  t.after(() => fs.rmSync(root, { recursive: true, force: true }));
  const base = path.join(root, 'base'), output = path.join(root, 'output');
  fs.mkdirSync(base);
  const settings = {
    playlists: { cn: [{ file: 'cn.m3u' }] },
    epg: [{ file: 'initial.xml' }], epgWindow: 'current', epgIncludeSatellite: false,
    epgChannels: ['地方新闻'], aliases: { '河南卫视': ['河南台'] },
    epgUrl: 'https://example.org/epg.xml',
  };
  fs.writeFileSync(path.join(base, 'sources.json'), JSON.stringify(settings));
  fs.writeFileSync(path.join(base, 'cn.m3u'), playlist);
  fs.writeFileSync(path.join(base, 'initial.xml'), original);
  const calls = [];
  const options = { now: () => now, request: async url => {
    calls.push(url);
    return new Response('<tv>' + station('county', '地方新闻') + station('tv', '天津卫视')
      + station('hn', '河南台') + show('county', 13, '本地新闻') + show('tv', 13, '不应扩展')
      + show('hn', 14, '下午剧场') + '</tv>');
  } };
  const ws = new Workspace(base, output, options);
  const state = ws.state();
  state.items.push({ id: '', kind: 'guide', usage: 'subscription', enabled: true, label: '新增节目单', url: primary });
  await ws.change('save', state);
  const reopened = new Workspace(base, output, options);
  const saved = reopened.state();
  const added = saved.items.find(i => i.label === '新增节目单');
  assert.ok(added.id);
  added.label = '调整名称';
  const { revision } = await reopened.change('save', saved);
  const profile = JSON.parse(read(path.join(base, 'maintenance', String(revision)), 'sources.json'));
  assert.deepEqual(profile.epg, [{ file: path.join(base, 'initial.xml') }, { url: primary, optional: true }]);
  for (const key of ['epgIncludeSatellite', 'epgChannels', 'aliases', 'epgUrl', 'epgWindow'])
    assert.deepEqual(profile[key], settings[key]);
  const { last } = await reopened.change('preview', { revision, online: true, rebuild: true });
  assert.deepEqual(calls, [primary]);
  for (const dir of [last.folder, last.proposedFolder]) {
    const xml = read(dir);
    assert.match(xml, /本地新闻/);
    assert.match(xml, /原节目/);
    assert.match(xml, /下午剧场/);
    assert.doesNotMatch(xml, /不应扩展/);
  }
  assert.equal(read(last.folder, 'cn.m3u'), playlist);
  assert.equal(read(base, 'initial.xml'), original);
  assert.deepEqual(JSON.parse(read(base, 'sources.json')), settings);
  const updated = reopened.state();
  updated.items.find(i => i.id === added.id).enabled = false;
  const off = await reopened.change('save', updated);
  const preview = await reopened.change('preview', { revision: off.revision, online: true, rebuild: true });
  assert.deepEqual(calls, [primary]);
  assert.match(read(preview.last.folder), /原节目/);
  assert.doesNotMatch(read(preview.last.folder), /本地新闻|下午剧场/);
});
