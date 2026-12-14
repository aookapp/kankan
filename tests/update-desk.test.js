'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const { createHash } = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');
const os = require('node:os');
const { listUpdates, stageUpdate } = require('../scripts/update-desk');
const { openEditor } = require('../scripts/maintain');

const personal = 'app.kankantv.player', community = 'app.kankantv.player.community', custom = 'org.example.player';
const hash = data => createHash('sha256').update(data).digest('hex');
function setup(t) {
  const parent = fs.realpathSync(os.tmpdir());
  const base = fs.mkdtempSync(path.join(parent, 'update-desk-'));
  const updates = path.join(base, 'builds'), output = path.join(base, 'drafts');
  fs.mkdirSync(updates);
  fs.mkdirSync(output);
  t.after(() => {
    assert.equal(path.dirname(fs.realpathSync(base)), parent);
    fs.rmSync(base, { recursive: true, force: true });
  });
  function build(packageName = community, versionCode = 17, changes = {}) {
    const dir = path.join(updates, packageName, String(versionCode));
    fs.mkdirSync(dir, { recursive: true });
    const manifest = path.join(dir, packageName + '.json');
    const apk = packageName + '-' + versionCode + '.apk';
    const bytes = Buffer.alloc(530000 + versionCode, versionCode);
    const meta = { schema: 1, packageName, versionCode, versionName: '1.0.' + versionCode,
      minSdk: 23, apk, size: bytes.length, sha256: hash(bytes), notes: '', ...changes };
    fs.writeFileSync(path.join(dir, apk), bytes);
    fs.writeFileSync(manifest, JSON.stringify(meta));
    return { dir, manifest, apk: path.join(dir, apk), meta,
      request: { packageName, versionCode, sha256: meta.sha256, notes: '换台更流畅\n改进播放提示' } };
  }
  return { base, updates, output, build };
}

test('the local catalogue distinguishes all editions, orders builds and discloses no paths', async t => {
  const { updates, build, base } = setup(t);
  build(personal, 14);
  build(custom);
  build(community, 16);
  build(community, 17);
  const result = await listUpdates(updates);
  assert.equal(result.configured, true);
  assert.equal(result.skipped, 0);
  assert.deepEqual(result.versions.map(v => [v.edition, v.versionCode]),
    [['personal', 14], ['community', 17], ['community', 16], ['custom', 17]]);
  assert.ok(!JSON.stringify(result).includes(path.basename(base)));
  assert.deepEqual(await listUpdates(null), { configured: false, versions: [], skipped: 0 });
  assert.deepEqual(await listUpdates(path.join(base, 'future')), { configured: true, versions: [], skipped: 0 });
});

test('staging copies only the selected pair, verifies multi-chunk bytes and leaves earlier output intact', async t => {
  const { updates, output, build } = setup(t);
  const chosen = build();
  build(personal);
  const first = await stageUpdate(updates, output, chosen.request);
  assert.match(path.basename(path.dirname(first.folder)), /^app-release-[a-zA-Z0-9]+$/);
  assert.equal(path.dirname(path.dirname(first.folder)), output);
  assert.equal(path.basename(first.folder), 'updates');
  assert.deepEqual(fs.readdirSync(first.folder).sort(), [first.apk, first.manifest].sort());
  const read = file => JSON.parse(fs.readFileSync(file, 'utf8'));
  assert.deepEqual(read(chosen.manifest), chosen.meta);
  assert.deepEqual(read(path.join(first.folder, first.manifest)), { ...chosen.meta, notes: chosen.request.notes });
  assert.equal(hash(fs.readFileSync(path.join(first.folder, first.apk))), chosen.meta.sha256);
  const notes = '好'.repeat(498) + '。！';
  const second = await stageUpdate(updates, output, { ...chosen.request, notes });
  assert.notEqual(first.folder, second.folder);
  assert.equal(read(path.join(first.folder, first.manifest)).notes, chosen.request.notes);
  assert.deepEqual(read(path.join(second.folder, second.manifest)), { ...chosen.meta, notes });
});

test('skip invalid metadata and incomplete, changed or mismatched builds without publishing them', async t => {
  const { updates, output, build } = setup(t);
  const bad = [{ schema: 2 }, { versionCode: 0 }, { versionCode: '1' }, { versionName: 'nightly' },
    { minSdk: '23' }, { packageName: personal }, { apk: 'not-the-package.apk' }, { size: 0 },
    { size: 128 * 1024 * 1024 + 1 }, { sha256: '0'.repeat(64) }, { notes: 'a'.repeat(501) }, { other: 5 }];
  for (const [i, values] of bad.entries()) build(community, i + 1, values);
  const duplicate = build(community, 91);
  fs.writeFileSync(duplicate.manifest, '{"schema":1,' + JSON.stringify(duplicate.meta).slice(1));
  const decimal = build(community, 92);
  fs.writeFileSync(decimal.manifest, JSON.stringify(decimal.meta).replace('"minSdk":23', '"minSdk":23.0'));
  const absent = build(community, 93);
  fs.unlinkSync(absent.apk);
  const good = build();
  const listed = await listUpdates(updates);
  assert.equal(listed.skipped, bad.length + 3);
  assert.equal(listed.versions.length, 1);
  fs.writeFileSync(good.apk, Buffer.alloc(good.meta.size, 8));
  await assert.rejects(stageUpdate(updates, output, good.request));
  assert.deepEqual(fs.readdirSync(output), []);
  assert.equal((await listUpdates(updates)).versions.length, 0);
});

test('staging rejects stale selections, supplied file paths, controls and links in release notes', async t => {
  const { updates, output, build } = setup(t);
  const { request } = build();
  const stage = item => stageUpdate(updates, output, { ...request, ...item });
  await assert.rejects(stage({ sha256: '0'.repeat(64) }), { code: 409 });
  for (const invalid of [{ apk: 'other.apk' }, { folder: 'change' }, { versionCode: -1 },
    { versionCode: '17' }, { packageName: '../folder' }, { packageName: 'abc/name' }, { packageName: 'abc\\name' }])
    await assert.rejects(stage(invalid));
  for (const notes of ['https://example.org', 'example.org', 'ftp:test', '邮箱 test@example.org', 'BEGIN SAMPLE KEY',
    '文字\u0001', '文字\u200f', '数据\udc00', '好'.repeat(501), 123, null]) await assert.rejects(stage({ notes }));
  assert.deepEqual(fs.readdirSync(output), []);
  const clean = await stage({ notes: '2026/12/14 更新至 1.9.3\r\n修复“换台”问题。' });
  assert.ok(fs.existsSync(clean.folder));
});

test('an unrelated linked folder is never treated as an installed build', async t => {
  const { build, base, updates, output } = setup(t);
  const { dir, request } = build();
  const elsewhere = path.join(base, 'elsewhere');
  fs.renameSync(dir, elsewhere);
  fs.symlinkSync(elsewhere, dir, process.platform === 'win32' ? 'junction' : 'dir');
  try {
    const listed = await listUpdates(updates);
    assert.equal(listed.versions.length, 0);
    assert.equal(listed.skipped, 1);
    await assert.rejects(stageUpdate(updates, output, request));
  } finally { fs.unlinkSync(dir); }
});

test('loopback console exposes metadata and staged output only, separately from subscriptions', async t => {
  const { build, updates, output } = setup(t);
  const chosen = build();
  const { service, url } = await openEditor({ output }, undefined, updates);
  try {
    const html = await (await fetch(url)).text();
    assert.match(html, /aria-controls="updates"[^>]*>应用更新/);
    const get = await fetch(url + 'api/updates');
    assert.equal(get.status, 200);
    assert.equal((await get.json()).versions[0].sha256, chosen.meta.sha256);
    const post = (headers, request) => fetch(url + 'api/updates', { method: 'POST',
      headers: { Origin: new URL(url).origin, 'Content-Type': 'application/json', ...headers },
      body: JSON.stringify(request) });
    assert.equal((await post({}, chosen.request)).status, 403);
    const headers = { 'X-Kankan-Editor': '1' };
    assert.equal((await post(headers, { ...chosen.request, notes: 'https://example.org' })).status, 400);
    const result = await post(headers, chosen.request);
    assert.equal(result.status, 200);
    const staged = await result.json();
    assert.equal(staged.apk, chosen.meta.apk);
    assert.ok(fs.existsSync(path.join(staged.folder, staged.apk)));
    assert.equal((await fetch(url + staged.apk)).status, 404);
  } finally { service.closeAllConnections(); await new Promise(resolve => service.close(resolve)); }
});
