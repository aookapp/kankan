const fs = require('node:fs/promises');
const path = require('node:path');
const { createHash } = require('node:crypto');
const { reviewSources } = require('./source-review');
const { classes, entries } = require('./review-catalog');
const { streamId } = require('./home-quality');
const { supplementGuide, validateBaseline } = require('./guide-supplement');
const { validateGuide } = require('./validate');
const { mergeGuide } = require('./epg-merge');
const { key: guideKey } = require('./xmltv');
const { renderReport } = require('./review-report');

const MB = 1024 * 1024;
const decode = bytes => new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(bytes);
const json = data => JSON.stringify(data, null, 2) + '\n';
const sha = data => createHash('sha256').update(data).digest('hex');

function expect(ok) {
  if (!ok) throw new Error('Check source review inputs');
}

function fields(value, allowed) {
  expect(value && typeof value === 'object' && !Array.isArray(value) &&
    Object.keys(value).every(key => allowed.includes(key)));
}

// Public repository files only. The approved input is the exact path, not
// the whole origin. A mirror redirect must still identify that same file.
function locations(url, guide) {
  const parsed = typeof url === 'string' && URL.parse(url);
  expect(parsed && parsed.href === url && parsed.protocol === 'https:' &&
    !parsed.username && !parsed.password && !parsed.port && !/[?#%]/.test(url));
  const { hostname, pathname } = parsed;
  expect(/^\/[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+\/(?:raw\/)?(?:refs\/heads\/)?(?:master|main)\/(?:[A-Za-z0-9_.-]+\/)*[A-Za-z0-9_.-]+$/.test(pathname));
  expect(guide ? /\.(?:xml\.)?gz$/i.test(pathname) : /\.m3u$/i.test(pathname));
  const raw = pathname.split('/')[3] === 'raw';
  if (hostname === 'raw.githubusercontent.com' && !raw) return [url];
  if (hostname === 'github.com' && raw)
    return [url, 'https://raw.githubusercontent.com' + pathname.replace(/^(\/[^/]+\/[^/]+)\/raw\//, '$1/')];
  if (hostname === 'gitee.com' && raw) return [url, 'https://raw.giteeusercontent.com' + pathname];
  throw new Error('Unsupported repository file');
}

async function repositoryFile(url, guide, request = fetch) {
  const allowed = locations(url, guide);
  const limit = guide ? 8 * MB : 4 * MB;
  const signal = AbortSignal.timeout(20000);
  for (const [i, target] of allowed.entries()) {
    const response = await request(target, { redirect: 'manual', credentials: 'omit', signal,
      headers: { 'Accept-Encoding': 'identity', 'User-Agent': 'KankanCatalog/1' } });
    if (response.status !== 200) {
      await response.body?.cancel();
      const next = response.headers.get('location');
      expect([301, 302, 303, 307, 308].includes(response.status) && next && allowed[i + 1] === next);
      continue;
    }
    expect(response.body && !/html/i.test(response.headers.get('content-type') || '') &&
      Number(response.headers.get('content-length') || 0) <= limit);
    const chunks = [];
    let length = 0;
    for await (const part of response.body) {
      length += part.length;
      expect(length <= limit);
      chunks.push(part);
    }
    return { bytes: Buffer.concat(chunks), redirects: i };
  }
  throw new Error('Repository file unavailable');
}

async function checkedFile(root, file, limit) {
  expect(typeof file === 'string' && file.trim() && !/^(?:[a-z]+:\/\/|[\\/]{2})/i.test(file));
  const target = path.resolve(root, file);
  const stat = await fs.lstat(target);
  expect(stat.isFile() && stat.size <= limit);
  return target;
}

async function readLocal(root, file, limit) {
  const bytes = await fs.readFile(await checkedFile(root, file, limit));
  expect(bytes.length <= limit);
  return bytes;
}

async function outputFolder(output) {
  expect(typeof output === 'string' && output.trim() && !/^[\\/]{2}/.test(output));
  const repo = await fs.realpath(path.resolve(__dirname, '..'));
  const absolute = path.resolve(output);
  const outside = target => {
    const relative = path.relative(repo, target);
    return path.isAbsolute(relative) || relative === '..' || relative.startsWith('..' + path.sep);
  };
  expect(outside(absolute) && path.dirname(absolute) !== absolute);
  let current = absolute;
  for (;;) {
    try {
      const stat = await fs.lstat(current);
      expect(current !== absolute && stat.isDirectory());
      break;
    } catch (error) {
      if (error.code !== 'ENOENT' || current === path.dirname(current)) throw error;
      current = path.dirname(current);
    }
  }
  const actual = path.resolve(await fs.realpath(current), path.relative(current, absolute));
  expect(outside(actual));
  return actual;
}

// Review only adds lines to existing stations, so a proposal can have different
// IDs and unapproved channels. Rebind the draft to the final playlist, giving
// its fresh programmes priority over the previous guide's uncovered intervals.
async function rebuildGuide(root, guide, stations, now, guideProfile) {
  const epg = [{ file: await checkedFile(root, guide.proposal, 128 * MB) }];
  if (guide.baseline) {
    try {
      epg.push({ file: await checkedFile(root, guide.baseline, 8 * MB), optional: true });
    } catch (error) {
      if (error.code !== 'ENOENT') throw error;
    }
  }
  // Additional satellite schedules apply to the guide only, never to playback
  // approvals. The merger reads local files only, including for the prior guide.
  const targets = [...stations];
  const { aliases, epgIncludeSatellite = true } = guideProfile;
  try {
    const xml = await mergeGuide({ epg, aliases, epgWindow: 'current' }, stations, {
      now: new Date(now), includeSatellite: epgIncludeSatellite, onStations: rows => targets.push(...rows),
      request: () => { throw new Error('Expected local XMLTV snapshots'); }, warn() {},
    });
    const original = Buffer.from(xml);
    return { original, targets, count: validateBaseline(original, now) };
  } catch (error) {
    if (!guide.baseline) throw error;
    // Nothing reliable was rebuilt. Only a valid previous snapshot can be used.
    const original = await readLocal(root, guide.baseline, 8 * MB);
    return { original, targets: stations, fallback: true };
  }
}

async function runReview(file, output, { now = Date.now(), request = fetch, guideProfile = {} } = {}) {
  const target = await outputFolder(output);
  const config = typeof file === 'string' ? JSON.parse(decode(await readLocal(process.cwd(), file, MB))
    .replace(/^\uFEFF/, '')) : file;
  fields(config, ['baseline', 'local', 'feeds', 'guide', 'evidence', 'policy', 'approvedRegions']);
  fields(config.baseline, ['cn', 'hn']);
  expect(Array.isArray(config.feeds) && config.feeds.length <= 64);
  const root = typeof file === 'string' ? path.dirname(path.resolve(file)) : process.cwd();
  const load = (name, max = MB) => readLocal(root, name, max);
  const data = async (name, max) => JSON.parse(decode(await load(name, max)).replace(/^\uFEFF/, ''));
  const baseline = {}, feeds = [], evidence = {};
  let directory, route, total = 0;
  if (config.local) {
    fields(config.local, ['directory', 'route']);
    expect(typeof config.local.route === 'string' && config.local.route);
    route = config.local.route;
    directory = await data(config.local.directory, 128 * 1024);
  }
  const supply = async (item, guide) => {
    expect(('file' in item) !== ('url' in item));
    if ('file' in item) return { bytes: await load(item.file, (guide ? 8 : 4) * MB), redirects: 0 };
    return repositoryFile(item.url, guide, request);
  };
  if (config.evidence) fields(config.evidence, Object.keys(config.baseline));
  for (const [scope, name] of Object.entries(config.baseline)) {
    baseline[scope] = decode(await load(name));
    const source = config.evidence?.[scope];
    if (source) {
      fields(source, ['samples', 'checks']);
      evidence[scope] = {
        samples: source.samples ? await data(source.samples, 8 * MB) : undefined,
        checks: source.checks ? await data(source.checks, 8 * MB) : undefined,
      };
    }
  }
  for (const item of config.feeds) {
    fields(item, ['kind', 'file', 'url']);
    expect([...classes, 'webview'].includes(item.kind));
    const { bytes, redirects } = await supply(item, false);
    total += bytes.length;
    expect(total <= 32 * MB);
    feeds.push({ kind: item.kind, text: decode(bytes), sha256: sha(bytes), redirects });
  }
  const blocklist = config.policy ? await data(config.policy, 65536) : null;
  const { files, stations, inventory, summary } = reviewSources({ baseline, feeds, directory, route, evidence, blocklist, now });
  if (blocklist) files['blocklist.json'] = json(blocklist);
  const ranking = rankCatalog(inventory);
  if (config.approvedRegions) {
    summary.regionalCatalog = await addRegionalIds(ranking, directory, root, config.approvedRegions);
  }
  summary.asOf = new Date(now).toISOString();
  for (const [index, feed] of feeds.entries())
    Object.assign(summary.feeds[index], { sha256: feed.sha256, redirects: feed.redirects });
  if (config.guide) {
    const guide = config.guide;
    fields(guide, ['baseline', 'proposal', 'file', 'url']);
    expect(!('file' in guide && 'url' in guide));
    if ('url' in guide) locations(guide.url, true);
    const approved = [...stations];
    const known = new Set(stations.map(row => guideKey(row.name)));
    for (const name of guideProfile.epgChannels || []) {
      const key = guideKey(name);
      if (key && !known.has(key)) {
        approved.push({ name });
        known.add(key);
      }
    }
    const { original, targets, fallback, count } = guide.proposal
      ? await rebuildGuide(root, guide, approved, now, guideProfile)
      : { original: await load(guide.baseline, 8 * MB), targets: approved };
    const baselinePrograms = count ?? validateBaseline(original, now);
    files['epg.xml'] = original;
    summary.guide = { baselinePrograms, addedPrograms: 0, addedStations: 0 };
    if ('file' in guide || 'url' in guide) {
      try {
        const incoming = await supply(guide, true);
        const { stats, xml } = supplementGuide({
          baseline: original, incoming: incoming.bytes, stations: targets, now,
          twoDays: true, includeSatellite: guideProfile.epgIncludeSatellite ?? true,
        });
        if (xml !== original) validateGuide(decode(xml));
        files['epg.xml'] = xml;
        summary.guide = { ...stats, baselinePrograms, sha256: sha(incoming.bytes), redirects: incoming.redirects };
      } catch {
        summary.guide.invalidInput = 1;
      }
    }
    if (fallback) summary.guide.proposalFallback = 1;
  }
  summary.outputs = Object.fromEntries(Object.entries(files).map(([key, value]) => [key, sha(value)]));
  const write = (name, value) => fs.writeFile(path.join(target, name), value, { flag: 'wx', mode: 0o600 });
  // A run always owns a fresh directory. No replacement or auto-publication.
  // Write review.json last so a partial write has no completion marker.
  await fs.mkdir(path.dirname(target), { recursive: true, mode: 0o700 });
  await fs.mkdir(target, { mode: 0o700 });
  for (const [key, value] of Object.entries(files)) await write(key, value);
  for (const category of classes)
    await write(category + '.json', json(inventory.filter(item => item.category === category)));
  await write('rank-catalog.json', json(ranking));
  await write('report.html', renderReport({ summary, inventory, baseline }));
  await write('review.json', json(summary));
  return summary;
}

// Accept only publisher-approved snapshots named by the active regional
// directory. These IDs never expand access, download a list or trigger a probe.
async function addRegionalIds(catalog, directory, root, folder) {
  expect(directory && Array.isArray(directory.routes) && typeof folder === 'string' && folder.trim() &&
    !/^(?:[a-z]+:\/\/|[\\/]{2})/i.test(folder));
  const base = path.resolve(root, folder);
  expect((await fs.lstat(base)).isDirectory());
  let files = 0, rows = 0;
  let total = Buffer.byteLength(json(catalog));
  for (const { id, region, carrier } of directory.routes) {
    expect(/^[a-z][a-z0-9_-]{1,31}$/.test(id) && /^(?:1[1-5]|2[1-3]|3[1-7]|4[1-6]|5[0-4]|6[1-5]|71|81|82)$/.test(region) &&
      ['mobile', 'telecom', 'unicom'].includes(carrier));
    let source;
    try { source = decode(await readLocal(base, id + '.m3u', MB)); }
    catch (err) { if (err.code === 'ENOENT') continue; throw err; }
    const key = region + '.' + carrier;
    const ids = new Set(catalog.regions[key] || []);
    let count = 0;
    for (const entry of entries(source)) {
      expect(++count <= 2000);
      const digest = streamId(entry.url);
      // A digest is only a membership check. Ignore non-HTTP playback-only transports.
      if (!digest || entry.custom) continue;
      ids.add(digest);
      rows++;
    }
    if (ids.size) {
      catalog.regions[key] = [...ids].sort();
      total += ids.size * 76;
      expect(total <= 8 * MB);
    }
    files++;
  }
  return { files, rows };
}

// The service needs only the digest and its approved scope, never the media URL.
// Unknown and trial entries must not become rankable merely by being proposed.
function rankCatalog(inventory) {
  const national = new Set(), mobile = new Set(), local = new Set();
  for (const item of inventory) {
    if (!item.id) continue;
    const scope = item.scope || item.destination;
    if (scope === 'cn' && item.category !== 'local') national.add(item.id);
    if (scope === 'hn') local.add(item.id);
    if (item.category === 'migu' && item.format === 'mobileOnly') mobile.add(item.id);
  }
  return { schema: 1, national: [...national].sort(), mobile: [...mobile].sort(),
    regions: local.size ? { '41.mobile': [...local].sort() } : {} };
}

module.exports = { runReview, repositoryFile, outputFolder, rankCatalog, locations, addRegionalIds };
if (require.main === module) {
  const args = process.argv.slice(2);
  if (args.length !== 2) {
    console.error('用法为 npm run review -- <外部配置文件> <仓库外新目录>');
    process.exitCode = 1;
  } else runReview(...args).then(result => {
    console.log('现有频道', result.stations, '条目', result.rows, '候选频道', result.candidateStations,
      '补入线路', result.appended, '补入节目', result.guide?.addedPrograms || 0);
    if (result.guide?.oversized || result.guide?.invalidInput) console.warn('补充节目单不可用，已保留原节目单。');
  }).catch(() => {
    console.error('整理失败。请核对配置、输入内容和输出目录。原文件未被替换。');
    process.exitCode = 1;
  });
}
