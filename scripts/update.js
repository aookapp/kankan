const fs = require('node:fs');
const path = require('node:path');
const { loadProfile, outputDirectory, expectedFiles, ProfileError } = require('./config');
const { createPlaylist } = require('./parse-playlist');
const { buildRegions } = require('./regions');
const { mergeGuide } = require('./epg-merge');
const { eachSource } = require('./sources');
const { createCheck } = require('./remote-check');
const { loadHomeQuality, homeCandidates } = require('./home-quality');
const { validateFile } = require('./validate');
const { compileBlocklist } = require('./official-blocklist');

async function selectStreams(playlist, rule, { env, request, warn }) {
  if (!rule?.home && !rule?.probe) return playlist.render();
  const scores = rule.home ? await loadHomeQuality(env, request, warn) : new Map();
  const check = rule.probe ? createCheck(env, request) : null;
  if (rule.probe && !check) warn('Remote check is not configured, preserving candidate URLs');
  const preserve = rule.preserveHosts?.map(host => host.toLowerCase()) || [];
  const candidates = new Map();
  const accepted = new Set();
  const pending = new Set();
  for (const [key, channel] of playlist.channels) {
    const ranked = homeCandidates(channel.urls, scores);
    candidates.set(key, ranked.map(item => item.url));
    for (const { url, score } of ranked) {
      const host = new URL(url).hostname.toLowerCase();
      if (!check || score || preserve.some(keyword => host.includes(keyword))) accepted.add(url);
      else pending.add(url);
    }
  }
  const urls = [...pending];
  for (let i = 0; i < urls.length; i += 50) {
    for (const url of await check(urls.slice(i, i + 50))) accepted.add(url);
  }
  return playlist.render(key => candidates.get(key).filter(url => accepted.has(url)));
}

async function generate(profile, options) {
  const files = new Map();
  if (profile.regions) files.set('regions.json', buildRegions(profile.regions));
  if (options.regionsOnly) return files;
  if (profile.officialBlocklist) {
    const policy = compileBlocklist(profile.officialBlocklist, Number(options.now ?? Date.now()));
    files.set('blocklist.json', JSON.stringify(policy) + '\n');
  }
  const channels = [];
  for (const [name, inputs] of Object.entries(profile.playlists)) {
    const playlist = createPlaylist(profile);
    await eachSource(inputs, name, text => {
      if (!playlist.ingest(text)) throw new Error('No accepted entries');
    }, options);
    const result = await selectStreams(playlist, profile.ranking?.[name], options);
    files.set(name + '.m3u', result.output);
    for (const station of result.stations) channels.push(station);
  }
  if (profile.epg.length) files.set('epg.xml', await mergeGuide(profile, channels, options));
  return files;
}

function checkDestination(destination, profile, env, regionsOnly) {
  const files = expectedFiles(profile);
  const inputs = [...Object.values(profile.playlists).flat(), ...profile.epg];
  const paths = [env.KANKAN_CONFIG, ...inputs.map(input => input.file)].filter(Boolean).map(file => path.resolve(file));
  let ancestor = destination;
  while (!fs.existsSync(ancestor) && path.dirname(ancestor) !== ancestor) ancestor = path.dirname(ancestor);
  const existing = path.resolve(fs.realpathSync(ancestor), path.relative(ancestor, destination));
  const relative = path.relative(fs.realpathSync(path.resolve(__dirname, '..')), existing);
  if (profile.regions && !path.isAbsolute(relative) && relative !== '..' && !relative.startsWith('..' + path.sep)) {
    throw new ProfileError('Set KANKAN_OUTPUT outside the repository for region data');
  }
  if (!relative ||
      paths.some(file => path.dirname(file) === existing ||
        (fs.existsSync(file) && path.dirname(fs.realpathSync(file)) === existing))) {
    throw new ProfileError('Use a dedicated output directory outside the source files');
  }
  const targets = regionsOnly ? [] : ['cn.m3u', 'hn.m3u', 'epg.xml', 'blocklist.json'];
  if (profile.regions) targets.push('regions.json');
  for (const name of targets) {
    const stat = fs.lstatSync(path.join(destination, name), { throwIfNoEntry: false });
    if (stat && (!stat.isFile() || !files.includes(name))) {
      throw new ProfileError('Output contains a conflicting file. Use a separate directory');
    }
  }
}

// Keep the prior batch until every new output validates. Rename within one
// filesystem, and roll back already replaced files if any later rename fails.
function publish(destination, files, example) {
  const info = {};
  for (const [name, contents] of files) {
    info[name] = validateFile(name, contents);
    const file = path.join(destination, name);
    if (example && fs.existsSync(file) && fs.readFileSync(file, 'utf8') !== contents) {
      throw new ProfileError('Example mode cannot replace existing data. Use a separate output directory');
    }
  }
  fs.mkdirSync(destination, { recursive: true, mode: 0o700 });
  const stage = fs.mkdtempSync(path.join(destination, '.kankan-'));
  const installed = [];
  let retainBackup = false;
  try {
    for (const [name, contents] of files) {
      fs.writeFileSync(path.join(stage, name), contents, { flag: 'wx', mode: 0o600 });
    }
    for (const name of files.keys()) {
      const target = path.join(destination, name);
      const previous = fs.existsSync(target) ? path.join(stage, name + '.old') : null;
      if (previous) fs.copyFileSync(target, previous, fs.constants.COPYFILE_EXCL);
      fs.renameSync(path.join(stage, name), target);
      installed.push({ target, previous });
    }
  } catch (error) {
    for (const { target, previous } of installed.reverse()) {
      try {
        if (previous) fs.renameSync(previous, target);
        else fs.unlinkSync(target);
      } catch {
        retainBackup = true;
      }
    }
    if (retainBackup) throw new ProfileError('Could not restore all outputs. Keep the .kankan- backup directory');
    throw error;
  } finally {
    if (!retainBackup) fs.rmSync(stage, { recursive: true, force: true });
  }
  return info;
}

async function update({
  env = process.env, example = false, regionsOnly = false, request = fetch, warn = console.warn, now, includeSatellite,
} = {}) {
  const profile = loadProfile(env, example);
  if (regionsOnly && !profile.regions) throw new ProfileError('Configure regions explicitly');
  if (profile.regions && !env.KANKAN_OUTPUT?.trim()) throw new ProfileError('Set KANKAN_OUTPUT for region data');
  const destination = outputDirectory(env, example);
  checkDestination(destination, profile, example ? {} : env, regionsOnly);
  if (example && [...Object.values(profile.playlists).flat(), ...profile.epg].some(input => input.url)) {
    throw new ProfileError('Example inputs must be local');
  }
  const files = await generate(profile, { env: example ? {} : env, request, warn, now, regionsOnly, includeSatellite });
  return publish(destination, files, example);
}

function runCli({ regionsOnly = false } = {}) {
  const example = !regionsOnly && process.argv[2] === '--example';
  if (process.argv.length > (example ? 3 : 2)) {
    console.error('Use KANKAN_CONFIG or KANKAN_CONFIG_JSON to select a profile');
    process.exitCode = 1;
    return;
  }
  update({ example, regionsOnly }).then(info => console.log('Generated', info)).catch(error => {
    console.error(error instanceof ProfileError ? error.message : 'Update failed. Check inputs and output directory');
    process.exitCode = 1;
  });
}

if (require.main === module) runCli();
module.exports = { update, runCli };
