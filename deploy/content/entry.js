'use strict';

const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { loadProfile } = require('../../scripts/config');
const { update } = require('../../scripts/update');
const { refreshGuide } = require('../../scripts/refresh-guide');
const { validateDirectory, validateFile } = require('../../scripts/validate');

function inside(root, file) {
  const rel = path.relative(root, file);
  return !path.isAbsolute(rel) && rel !== '..' && !rel.startsWith('..' + path.sep);
}

function checkFile(root, file, optional = false) {
  if (!inside(root, file)) throw new Error('Outside input');
  let current = root;
  for (const part of path.relative(root, file).split(path.sep)) {
    current = path.join(current, part);
    const stat = fs.lstatSync(current, { throwIfNoEntry: false });
    if (!stat && optional) return;
    if (!stat || stat.isSymbolicLink() || (current === file ? !stat.isFile() : !stat.isDirectory())) {
      throw new Error('Invalid input');
    }
  }
}

function workspace(input, output, mode) {
  const root = fs.realpathSync(input), destination = fs.realpathSync(output);
  const a = fs.statSync(root, { bigint: true }), b = fs.statSync(destination, { bigint: true });
  // Identical bind mounts can have different container paths.
  if (!a.isDirectory() || !b.isDirectory() || (a.dev === b.dev && a.ino === b.ino) ||
      inside(root, destination) || inside(destination, root)) throw new Error('Separate mounts required');
  const configs = ['sources.json', 'profile.json'].map(name => path.join(root, name))
    .filter(file => fs.lstatSync(file, { throwIfNoEntry: false }));
  if (configs.length !== 1) throw new Error('Supply exactly one profile');
  const [config] = configs;
  checkFile(root, config);
  const profile = loadProfile({ KANKAN_CONFIG: config });
  const sources = mode === 'guide' ? profile.epg : [...profile.epg, ...Object.values(profile.playlists).flat()];
  for (const item of sources) if (item.file) checkFile(root, item.file, item.optional);
  return { catalog: root, output: destination, profile };
}

async function sample() {
  const folder = fs.mkdtempSync(path.join(os.tmpdir(), 'kankan-example-'));
  try {
    const offline = () => { throw new Error('Offline example'); };
    await update({ example: true, env: { KANKAN_OUTPUT: folder }, request: offline });
    return { mode: 'sample', files: validateDirectory(folder) };
  } finally {
    fs.rmSync(folder, { recursive: true, force: true });
  }
}

async function run(mode = 'sample', { input = '/input', output = '/output', request = fetch, now = Date.now() } = {}) {
  if (mode === 'sample') return sample();
  if (mode !== 'update' && mode !== 'guide') throw new Error('Unknown command');
  const job = workspace(input, output, mode);
  if (mode === 'guide') {
    const { folder, nowPlaying, tomorrow, cached } = await refreshGuide({ ...job, request, now });
    const xml = fs.readFileSync(path.join(folder, 'epg.xml'), 'utf8');
    return { mode, folder: path.basename(folder), files: { 'epg.xml': validateFile('epg.xml', xml) },
      nowPlaying, tomorrow, cached };
  }

  // Pass the validated snapshot, not a second read of profile.json or the
  // caller's environment. Local inputs are already absolute within /input.
  const settings = { ...job.profile };
  if (!settings.epg.length) delete settings.epg;
  const folder = fs.mkdtempSync(path.join(job.output, 'update-'));
  const env = { KANKAN_OUTPUT: folder, KANKAN_CONFIG_JSON: JSON.stringify(settings) };
  let warnings = 0;
  try {
    await update({ env, request, now, warn: () => { warnings++; } });
    return { mode, folder: path.basename(folder), files: validateDirectory(folder, job.profile), warnings };
  } catch (error) {
    // Never recursively delete an output or an existing batch on failure.
    try { fs.rmdirSync(folder); } catch { /* preserve any rollback evidence */ }
    throw error;
  }
}

if (require.main === module) {
  process.umask(0o077);
  if (process.argv.length > 3 || !['sample', 'update', 'guide'].includes(process.argv[2] ?? 'sample')) {
    console.error('Usage: content [sample|update|guide]');
    process.exitCode = 2;
  } else {
    run(process.argv[2]).then(result => console.log(JSON.stringify(result))).catch(() => {
      // Native errors may contain a URL, access header, local path or raw XML.
      console.error('Content processing failed. Check the mounts, profile and inputs.');
      process.exitCode = 1;
    });
  }
}

module.exports = { run };
