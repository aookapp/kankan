'use strict';

const fs = require('node:fs/promises');
const path = require('node:path');
const { createHash } = require('node:crypto');

const packageId = /^[a-z][a-z0-9_]*(?:\.[a-z][a-z0-9_]*)+$/;
const digest = /^[0-9a-f]{64}$/;
const manifestFields = ['schema', 'packageName', 'versionCode', 'versionName', 'minSdk', 'apk', 'size', 'sha256', 'notes'];

class UpdateError extends Error {
  constructor(message, code = 400) { super(message); this.code = code; }
}
function check(ok, message = '安装包或版本信息无效。请重新构建后再试。', code) {
  if (!ok) throw new UpdateError(message, code);
}
function fields(value, keys) {
  return value && typeof value === 'object' && !Array.isArray(value) &&
    Object.keys(value).length === keys.length && keys.every(key => Object.hasOwn(value, key));
}
function validPackage(value) {
  return typeof value === 'string' && packageId.test(value) && !/^(?:con|prn|aux|nul|com\d|lpt\d)\./i.test(value);
}
function validCode(code) {
  return Number.isInteger(code) && code > 0 && code <= 2147483647;
}

function validNotes(notes) {
  if (typeof notes !== 'string' || notes.length > 500 ||
      /[\x00-\x09\x0b\x0c\x0e-\x1f\x7f-\x9f\p{Cs}\p{Cf}]/u.test(notes)) return false;
  const text = notes.normalize('NFKC');
  return !/(?:\/\/|\\|[a-z]:\/|www\.|(?:https?|ftp|javascript|data|mailto|file|intent|market|tel|sms):|(?:[\w-]+\.)+[a-z]{2,}|(?:\d{1,3}\.){3}\d{1,3}|BEGIN [A-Z ]*KEY)/i.test(text);
}

// Never interpret a request as a path. Only these two generated filenames
// are eligible for reading, and the version and package must agree throughout.
function names(id, code) {
  check(validPackage(id) && validCode(code));
  return { manifest: id + '.json', apk: id + '-' + code + '.apk' };
}

async function directory(folder) {
  const stat = await fs.lstat(folder);
  check(stat.isDirectory() && !stat.isSymbolicLink() && path.relative(folder, await fs.realpath(folder)) === '');
  return folder;
}
async function localRoot(root) {
  check(typeof root === 'string' && root.trim() && !/^[\\/]{2}/.test(root), '尚未配置本机更新目录。');
  return directory(path.resolve(root));
}
async function input(file, limit) {
  const stat = await fs.lstat(file);
  check(stat.isFile() && stat.nlink === 1 && stat.size > 0 && stat.size <= limit);
  const handle = await fs.open(file, 'r');
  try {
    const actual = await handle.stat();
    check(actual.isFile() && stat.dev === actual.dev && stat.ino === actual.ino &&
      stat.size === actual.size && actual.nlink === 1);
    return handle;
  } catch (error) {
    await handle.close();
    throw error;
  }
}
async function metadata(folder, id, code) {
  const expected = names(id, code);
  const file = await input(path.join(folder, expected.manifest), 32 * 1024);
  try {
    const raw = await file.readFile();
    const text = new TextDecoder('utf-8', { fatal: true }).decode(raw);
    const value = JSON.parse(text, (name, field, context) => {
      if (typeof field === 'number') check(/^[1-9]\d{0,9}$/.test(context.source));
      return field;
    });
    // Android rejects duplicate keys and non-integer number spellings. Count
    // delimiters outside strings because JSON.parse would retain only the last key.
    check(text.replace(/"(?:[^"\\]|\\.)*"/g, '').split(':').length === manifestFields.length + 1);
    check(fields(value, manifestFields) && value.schema === 1 && value.packageName === id &&
      value.versionCode === code && value.minSdk === 23 && typeof value.versionName === 'string' &&
      /^\d+\.\d+\.\d+$/.test(value.versionName) && value.apk === expected.apk &&
      Number.isSafeInteger(value.size) && value.size > 0 && value.size <= 128 * 1024 * 1024 &&
      typeof value.sha256 === 'string' && digest.test(value.sha256) && validNotes(value.notes));
    return value;
  } finally { await file.close(); }
}

// Hash the bytes read from the same handle used for the staged copy. A stale
// selection can never be combined with the bytes of a replacement build.
async function verify(folder, meta, destination) {
  const source = await input(path.join(folder, meta.apk), meta.size);
  try {
    const hash = createHash('sha256');
    const buffer = Buffer.allocUnsafe(256 * 1024);
    let size = 0;
    for (;;) {
      const { bytesRead } = await source.read(buffer);
      if (!bytesRead) break;
      size += bytesRead;
      check(size <= meta.size);
      const part = buffer.subarray(0, bytesRead);
      hash.update(part);
      if (destination) await destination.writeFile(part);
    }
    check(size === meta.size && hash.digest('hex') === meta.sha256,
      '安装包与原清单不一致，请刷新版本并检查构建结果。', 409);
  } finally { await source.close(); }
}

function edition(id) {
  if (id === 'app.kankantv.player') return 'personal';
  if (id === 'app.kankantv.player.community') return 'community';
  return 'custom';
}

async function listUpdates(root) {
  const result = { configured: !!root, versions: [], skipped: 0 };
  if (!root) return result;
  let base;
  try { base = await localRoot(root); }
  catch (error) {
    if (error.code === 'ENOENT') return result;
    throw new UpdateError('无法读取更新目录。请检查本机配置。');
  }
  for (const id of await fs.readdir(base)) {
    if (!validPackage(id)) continue;
    let app, codes;
    try {
      app = await directory(path.join(base, id));
      codes = await fs.readdir(app);
    } catch { result.skipped++; continue; }
    for (const value of codes) {
      const code = Number(value);
      if (!validCode(code) || String(code) !== value) continue;
      try {
        const folder = await directory(path.join(app, value));
        const item = await metadata(folder, id, code);
        await verify(folder, item);
        result.versions.push({ ...item, edition: edition(id) });
      } catch { result.skipped++; }
    }
  }
  result.versions.sort((a, b) => a.packageName.localeCompare(b.packageName, 'en') || b.versionCode - a.versionCode);
  return result;
}

async function stageUpdate(root, output, data) {
  check(fields(data, ['packageName', 'versionCode', 'sha256', 'notes']), '请选择已构建的应用版本。');
  const { packageName: id, versionCode: code, sha256, notes } = data;
  const { manifest, apk } = names(id, code);
  check(typeof sha256 === 'string' && digest.test(sha256));
  check(validNotes(notes), '更新说明最多 500 字，请去掉链接、地址和特殊控制字符。');
  const base = await localRoot(root);
  const app = await directory(path.join(base, id));
  const folder = await directory(path.join(app, String(code)));
  const item = await metadata(folder, id, code);
  check(item.sha256 === sha256, '该版本已有新的构建，请刷新列表后重选。', 409);

  const destination = await localRoot(output);
  const batch = await fs.mkdtemp(path.join(destination, 'app-release-'));
  const temp = path.join(batch, '.preparing');
  const ready = path.join(batch, 'updates');
  const created = [];
  try {
    await fs.mkdir(temp, { mode: 0o700 });
    await directory(temp);
    const apkPath = path.join(temp, apk);
    const out = await fs.open(apkPath, 'wx', 0o600);
    created.push(apkPath);
    try {
      await verify(folder, item, out);
      await out.sync();
    } finally { await out.close(); }
    await verify(temp, item);
    const manifestPath = path.join(temp, manifest);
    const json = JSON.stringify({ ...item, notes }, null, 2) + '\n';
    check(Buffer.byteLength(json) <= 32 * 1024);
    const header = await fs.open(manifestPath, 'wx', 0o600);
    created.push(manifestPath);
    try {
      await header.writeFile(json);
      await header.sync();
    } finally { await header.close(); }
    await fs.rename(temp, ready);
    return { folder: ready, apk, manifest, versionCode: code, packageName: id, size: item.size, sha256 };
  } catch (error) {
    // Remove only files created by this attempt. Never clear a directory recursively.
    for (const file of created) await fs.unlink(file).catch(() => {});
    await fs.rmdir(temp).catch(() => {});
    await fs.rmdir(batch).catch(() => {});
    throw error;
  }
}

module.exports = { listUpdates, stageUpdate, UpdateError };
