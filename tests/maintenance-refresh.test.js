'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const path = require('node:path');
const fs = require('node:fs');
const os = require('node:os');
const { gzipSync } = require('node:zlib');
const { Workspace } = require('../scripts/maintenance-store');
const { openEditor } = require('../scripts/maintain');

const now = Date.parse('2026-12-14T12:00:00+08:00');
const primary = 'https://provider.example.org/current.xml';
const standby = 'https://provider.example.org/disabled.xml';
const supplement = 'https://raw.githubusercontent.com/example/guide/main/additional.gz';
const playlist = '#EXTM3U\n#EXTINF:-1 tvg-id="local",河南卫视\nhttps://example.org/live\n';
const xml = (hour, title) => '<tv><channel id="local"><display-name>河南卫视</display-name></channel>' +
  '<programme channel="local" start="20261214' + hour + '0000 +0800" stop="20261214' + (hour + 1) +
  '0000 +0800"><title>' + title + '</title></programme></tv>';
const read = (folder, name) => fs.readFileSync(path.join(folder, name), 'utf8');

async function fixture(t, mode = 'none') {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'guide-action-'));
  t.after(() => fs.rmSync(root, { recursive: true, force: true }));
  const base = path.join(root, 'profile'), output = path.join(root, 'output');
  fs.mkdirSync(base);
  const write = (name, value) => fs.writeFileSync(path.join(base, name), value);
  const config = { playlists: { cn: [{ url: 'https://provider.example.org/channels.m3u' }] } };
  if (mode !== 'empty') config.epg = [{ url: primary }, { url: standby }];
  write('sources.json', JSON.stringify(config));
  write('cn.m3u', playlist);
  write('epg.xml', xml(11, '基线'));
  if (['online', 'file', 'disabled'].includes(mode)) {
    write('review-local.json', JSON.stringify({ feeds: [], guide: { file: 'extra.gz' } }));
    write('extra.gz', gzipSync(xml(13, '本机补档')));
    if (mode !== 'file') write('review-online.json', JSON.stringify({ feeds: [], guide: { url: supplement } }));
  }
  const calls = [];
  const options = { now: () => now, request: async url => {
    calls.push(url);
    if (url === primary) return new Response(xml(12, '更新内容'));
    if (url === supplement) return new Response(gzipSync(xml(13, '远端补档')));
    throw new Error('unexpected media or disabled source request');
  } };
  const ws = new Workspace(base, output, options);
  const state = ws.state();
  for (const item of state.items) {
    if (item.url === standby || (mode === 'disabled' && item.usage === 'review')) item.enabled = false;
  }
  const { revision } = await ws.change('save', state);
  return { base, output, ws, revision, calls, options };
}

test('separate guide refresh preserves the preview, update staging, version and all original files', async t => {
  const { base, output, ws, revision, calls, options } = await fixture(t);
  const { last } = await ws.change('preview', { revision, online: false });
  const staged = path.join(output, 'existing-app-update');
  fs.mkdirSync(staged);
  fs.writeFileSync(path.join(staged, 'manifest.json'), '{}');
  const snapshot = read(output, 'latest.json');
  const before = read(base, 'sources.json');
  const result = await ws.change('guide', { revision });
  assert.deepEqual(calls, [primary]);
  assert.equal(result.revision, revision);
  assert.deepEqual(result.last, last);
  assert.equal(read(output, 'latest.json'), snapshot);
  assert.equal(read(staged, 'manifest.json'), '{}');
  assert.equal(read(base, 'sources.json'), before);
  assert.equal(read(base, 'cn.m3u'), playlist);
  assert.equal(read(base, 'epg.xml'), xml(11, '基线'));
  assert.equal(result.guide.channels, 1);
  assert.equal(result.guide.nowPlaying, 1);
  assert.ok(result.guide.programmes >= 1);
  assert.equal(path.dirname(result.guide.folder), output);
  assert.deepEqual(fs.readdirSync(result.guide.folder).sort(), ['epg.xml', 'report.json']);
  assert.match(read(result.guide.folder, 'epg.xml'), /更新内容/);
  assert.doesNotMatch(JSON.stringify(result.guide), /https?:|provider\.example|直播地址/i);
  const reopened = new Workspace(base, output, options);
  assert.deepEqual(reopened.state().guide, result.guide);
  const next = await reopened.change('guide', { revision });
  assert.notEqual(next.guide.folder, result.guide.folder);
  assert.match(read(result.guide.folder, 'epg.xml'), /更新内容/);
  assert.deepEqual(next.last, last);
});

test('guide refresh respects the saved supplement switch and file permissions', async t => {
  for (const mode of ['online', 'file', 'disabled']) {
    const { ws, calls, revision } = await fixture(t, mode);
    const { guide } = await ws.change('guide', { revision });
    const out = read(guide.folder, 'epg.xml');
    assert.match(out, /更新内容/);
    if (mode === 'online') {
      assert.deepEqual(calls.sort(), [primary, supplement].sort());
      assert.match(out, /远端补档/);
    } else {
      assert.deepEqual(calls, [primary]);
      if (mode === 'file') assert.match(out, /本机补档/);
      else assert.doesNotMatch(out, /补档/);
    }
  }
});

test('guide API requires same origin, request marker and saved revision; no path or source overrides', async t => {
  const { ws, revision, calls } = await fixture(t);
  const { service, url } = await openEditor(ws);
  t.after(() => { service.closeAllConnections(); service.close(); });
  const headers = { Origin: new URL(url).origin, 'Content-Type': 'application/json', 'X-Kankan-Editor': '1' };
  const post = (payload, extra) => fetch(url + 'api/guide', {
    method: 'POST', headers: { ...headers, ...extra }, body: JSON.stringify(payload),
  });
  assert.equal((await fetch(url + 'api/guide')).status, 404);
  assert.equal((await post({ revision }, { Origin: 'https://example.org' })).status, 403);
  assert.equal((await post({ revision }, { 'X-Kankan-Editor': '' })).status, 403);
  assert.equal((await post({ revision: revision - 1 })).status, 409);
  assert.equal((await post({ revision, output: 'other', url: 'https://example.org' })).status, 400);
  assert.deepEqual(calls, []);
  const response = await post({ revision });
  assert.equal(response.status, 200);
  assert.deepEqual(calls, [primary]);
  const result = await response.json();
  assert.equal(result.last, null);
  assert.equal(result.guide.channels, 1);
  assert.equal(result.guide.revision, revision);
});

test('a missing guide configuration is reported without requesting playlist subscriptions', async t => {
  const { ws, revision, calls } = await fixture(t, 'empty');
  await assert.rejects(ws.change('guide', { revision }), /节目单/);
  assert.deepEqual(calls, []);
  assert.equal(ws.state().guide, null);
});

test('refresh reuses the guide cache, then keeps the last result when all data has expired', async t => {
  const { ws, revision, calls, output } = await fixture(t);
  const initial = await ws.change('guide', { revision });
  assert.equal(initial.guide.cached, 0);
  ws.now = () => now + 3600;
  const cached = await ws.change('guide', { revision });
  assert.deepEqual(calls, [primary]);
  assert.equal(cached.guide.cached, 1);
  assert.equal(cached.guide.tomorrow, 0);
  const marker = read(output, 'maintenance-guide-latest.json');
  ws.now = () => now + 3 * 86400000;
  ws.request = async url => {
    calls.push(url);
    throw new Error('private error test');
  };
  await assert.rejects(ws.change('guide', { revision }), err => {
    assert.doesNotMatch(err.message, /private error test/);
    assert.match(err.message, /节目单更新失败/);
    return true;
  });
  assert.deepEqual(calls, [primary, primary]);
  assert.deepEqual(ws.state().guide, cached.guide);
  assert.equal(read(output, 'maintenance-guide-latest.json'), marker);
  assert.match(read(initial.guide.folder, 'epg.xml'), /更新内容/);
});

test('a refresh holds the workspace revision and never overlaps a second guide job', async t => {
  const { ws, revision } = await fixture(t);
  const run = ws.change('guide', { revision });
  await assert.rejects(ws.change('guide', { revision }), { code: 409 });
  await assert.rejects(ws.change('preview', { revision, online: false }), { code: 409 });
  assert.equal((await run).guide.revision, revision);
});
