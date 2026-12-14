'use strict';

const fs = require('node:fs');
const path = require('node:path');
const { createHash, randomUUID } = require('node:crypto');
const { gzipSync } = require('node:zlib');
const { loadProfile, ProfileError } = require('./config');
const { parseInfo } = require('./playlist');
const { readText } = require('./sources');
const { mergeGuide } = require('./epg-merge');
const { twoDaysAt } = require('./xmltv');

function check(ok, message) {
  if (!ok) throw new ProfileError(message);
}

function baselines(profile, root) {
  const stations = [], ids = new Set();
  for (const scope of ['cn', 'hn']) {
    if (!profile.playlists?.[scope]) continue;
    const file = path.join(root, scope + '.m3u');
    const stat = fs.lstatSync(file, { throwIfNoEntry: false });
    if (!stat) continue;
    check(stat.isFile() && stat.size <= 16 * 1024 * 1024, 'Invalid local catalogue');
    for (const line of fs.readFileSync(file, 'utf8').split(/\r?\n/)) {
      const row = parseInfo(line.trim());
      if (!row || !row.name || /:\/\/|[\x00-\x1f]/u.test(row.name)) continue;
      const id = row.id && !/:\/\/|[\x00-\x1f]/u.test(row.id) ? row.id : '';
      const code = JSON.stringify([id, row.name]);
      if (!ids.has(code)) stations.push({ name: row.name, id });
      ids.add(code);
    }
  }
  return stations;
}

// Only cache public XMLTV with no query credentials. A network or parsing
// failure cannot evict the previous good input. Always reapply the time window.
function reader(cache, request, now, hits) {
  return async (input, index, consume) => {
    if (!input.url || /[?#]/.test(input.url) ||
        Object.keys(input.headers || {}).some(name => !/^user-agent$/i.test(name)))
      return consume(await readText(input, true, request));
    const hash = createHash('sha256').update(JSON.stringify([input.url, input.headers || {}])).digest('hex');
    const file = path.join(cache, hash + '.xml.gz');
    const stat = fs.lstatSync(file, { throwIfNoEntry: false });
    const cached = stat?.isFile() && stat.size > 0 && stat.size <= 128 * 1024 * 1024;
    const reuse = async () => {
      const stats = consume(await readText({ file }, true, request));
      hits.add(index + 1);
      return stats;
    };
    if (cached && now >= stat.mtimeMs && now - stat.mtimeMs < (input.cacheHours ?? 12) * 3600000) {
      try { return await reuse(); } catch { /* damaged cache: request the original */ }
    }
    let text, stats;
    try {
      text = await readText(input, true, request);
      stats = consume(text);
    } catch (error) {
      if (!cached) throw error;
      return reuse();
    }
    // Empty or outdated responses do not displace a usable fallback.
    if (!stats.matched && cached) {
      try { return await reuse(); } catch { return stats; }
    }
    if (stats.matched) {
      const pending = file + '.' + randomUUID();
      try {
        fs.writeFileSync(pending, gzipSync(text, { level: 1 }), { flag: 'wx', mode: 0o600 });
        fs.utimesSync(pending, new Date(now), new Date(now));
        fs.renameSync(pending, file);
      } catch {
        if (fs.existsSync(pending)) fs.unlinkSync(pending);
      }
    }
    return stats;
  };
}

function summary(schedules, now) {
  const day = twoDaysAt(now);
  let channels = 0, programmes = 0, nowPlaying = 0, upcoming = 0, tomorrow = 0;
  for (const rows of schedules.values()) {
    if (!rows.length) continue;
    channels++;
    programmes += rows.length;
    if (rows.some(row => row.start <= now && now < row.end)) nowPlaying++;
    if (rows.some(row => row.end > now)) upcoming++;
    if (rows.some(row => row.end > day.start + 86400000)) tomorrow++;
  }
  return { channels, programmes, nowPlaying, upcoming, tomorrow };
}

/** Explicit guide-only refresh. No playlist downloads, stream probes or publishing. */
async function refreshGuide({ profile, catalog, output, now = Date.now(), request = fetch, supplement }) {
  check(Number.isSafeInteger(now) && now > 0 && catalog && output, 'Missing guide workspace');
  const root = fs.realpathSync(catalog);
  const destination = path.resolve(output);
  let parent = destination;
  while (!fs.existsSync(parent)) parent = path.dirname(parent);
  const actual = path.resolve(fs.realpathSync(parent), path.relative(parent, destination));
  for (const avoid of [root, fs.realpathSync(path.resolve(__dirname, '..'))]) {
    const relative = path.relative(avoid, actual);
    check(relative === '..' || relative.startsWith('..' + path.sep) || path.isAbsolute(relative),
      'Choose a guide output directory outside the source and catalogue');
  }
  const stations = baselines(profile, root);
  const epg = [...(profile.epg || [])];
  if (supplement && !epg.some(x => x.url ? x.url === supplement.url : x.file === supplement.file))
    epg.push({ ...supplement, optional: true });
  check(epg.length, 'No guide inputs configured');
  const cache = path.join(actual, 'guide-cache');
  fs.mkdirSync(cache, { recursive: true });
  check(fs.lstatSync(cache).isDirectory(), 'Invalid cache directory');
  const cached = new Set(), stats = new Map();
  let coverage;
  const xml = await mergeGuide({ ...profile, epg, epgWindow: 'current' }, stations, {
    now: new Date(now), includeSatellite: profile.epgIncludeSatellite ?? true, requireStop: true,
    loadGuide: reader(cache, request, now, cached),
    warn() {}, onSource: row => stats.set(row.source, row), onSchedules: list => { coverage = summary(list, now); },
  });
  check(coverage?.upcoming > 0, 'No current or upcoming programmes');
  check(Buffer.byteLength(xml) <= 8 * 1024 * 1024 && coverage.channels < 4096 && coverage.programmes <= 80000,
    'The merged guide exceeds the Android limits');
  const sources = epg.map((_, index) => {
    const source = index + 1;
    return { source, cached: cached.has(source), ...stats.get(source) };
  });
  const report = { time: now, ...coverage, used: sources.filter(row => row.accepted > 0).length,
    skipped: sources.filter(row => !row.matched).length, cached: cached.size };
  const folder = path.join(actual, 'guide-' + now + '-' + randomUUID().slice(0, 8));
  const stage = fs.mkdtempSync(path.join(actual, '.guide-'));
  try {
    fs.writeFileSync(path.join(stage, 'epg.xml'), xml, { flag: 'wx' });
    fs.writeFileSync(path.join(stage, 'report.json'), JSON.stringify({ ...report, sources }, null, 2) + '\n', { flag: 'wx' });
    fs.renameSync(stage, folder);
  } catch (error) {
    for (const name of ['epg.xml', 'report.json']) {
      const file = path.join(stage, name);
      if (fs.existsSync(file)) fs.unlinkSync(file);
    }
    if (fs.existsSync(stage)) fs.rmdirSync(stage);
    throw error;
  }
  return { ...report, folder };
}

if (require.main === module) {
  (async () => {
    const profile = loadProfile(process.env);
    const catalog = process.env.KANKAN_CATALOG ||
      (process.env.KANKAN_CONFIG && path.dirname(path.resolve(process.env.KANKAN_CONFIG)));
    const result = await refreshGuide({ profile, catalog, output: process.env.KANKAN_OUTPUT });
    console.log('节目单已生成', result.folder, '频道', result.channels, '节目', result.programmes,
      '正在播出', result.nowPlaying, '明日有节目', result.tomorrow);
  })().catch(error => {
    console.error(error instanceof ProfileError ? error.message : 'Guide refresh failed. Existing files are unchanged.');
    process.exitCode = 1;
  });
}
module.exports = { refreshGuide };
