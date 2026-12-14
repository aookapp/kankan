'use strict';
const path = require('node:path');
const fs = require('node:fs');
const { createHash, randomUUID } = require('node:crypto');
const { compileBlocklist } = require('./official-blocklist');
const { loadProfile } = require('./config');
const { update } = require('./update');
const { refreshGuide } = require('./refresh-guide');
const { validateRegions } = require('./regions');
const { SaxesParser } = require('saxes');
const { runReview, locations, repositoryFile } = require('./review-sources');
const { entries } = require('./review-catalog');

const sha = value => createHash('sha256').update(value).digest('hex');
const data = value => JSON.stringify(value, null, 2) + '\n';
const paths = (root, name) => path.join(root, name);
const write = (file, content) => fs.writeFileSync(file, content, { mode: 0o600, flag: 'wx' });
const mkdir = target => fs.mkdirSync(target, { recursive: true, mode: 0o700 });
const read = (file, fallback) => {
  if (fallback !== undefined && !fs.existsSync(file)) return fallback;
  const stat = fs.lstatSync(file);
  if (!stat.isFile() || stat.size > 8 * 1024 * 1024) throw new Error('Unexpected input');
  return JSON.parse(fs.readFileSync(file, 'utf8').replace(/^\uFEFF/, ''));
};
const below = (root, child) => {
  const rel = path.relative(root, child);
  return !path.isAbsolute(rel) && rel !== '..' && !rel.startsWith('..' + path.sep);
};
const validRevision = value => Number.isSafeInteger(value) && value > 0;
class MaintenanceError extends Error {
  constructor(message, code = 400) { super(message); this.code = code; }
}
function check(ok, message, code) {
  if (!ok) throw new MaintenanceError(message, code);
}

const typeLabel = { national: '全国', local: '本地', guide: '节目单', migu: '移动咪咕', webview: '网页', other: '其他' };
const publicLink = url => {
  if (typeof url !== 'string' || url.length > 2048 || !/^https?:\/\/[^/?#\s\\]+/i.test(url) ||
      /[?#\s\\<>"\x00-\x1f\x7f]/.test(url)) return false;
  const target = URL.parse(url);
  return !!(target?.hostname && !target.username && !target.password);
};

function linked(item, url) {
  if (!publicLink(url)) return false;
  if (item.usage === 'directory') {
    const next = new URL(url), old = new URL(item.url);
    if (next.protocol !== 'https:' || next.origin !== old.origin || next.href !== url ||
        !/^\/[A-Za-z0-9_./-]+\.m3u$/.test(next.pathname) || path.posix.basename(next.pathname) !== path.posix.basename(old.pathname))
      return false;
  } else if (item.usage === 'review') {
    try { locations(url, item.kind === 'guide'); } catch { return false; }
  }
  return true;
}

function editEntries(state, incoming) {
  check(Array.isArray(incoming) && incoming.length <= 512, '条目过多。');
  const remaining = new Map(state.items.map(item => [item.id, item]));
  const replacements = new Map();
  const rows = incoming.map(input => {
    check(input && typeof input.label === 'string' && /^[^\x00-\x1f\x7f<>]{1,36}$/u.test(input.label.trim()) &&
      !input.label.includes('://') && typeof input.enabled === 'boolean', '请填写 1 到 36 字的名称。');
    const item = remaining.get(input.id);
    if (!item) {
      check(input.id === '' && (input.usage === 'subscription' ? ['national', 'local', 'guide'].includes(input.kind) :
        input.usage === 'review' && ['other', 'webview'].includes(input.kind)) && linked(input, input.url),
      '新增地址不符合来源要求，请检查类型和网址。');
      return { id: randomUUID(), label: input.label.trim(), kind: input.kind, usage: input.usage,
        url: input.url, locked: false, enabled: input.enabled, optional: true };
    }
    remaining.delete(item.id);
    check(['kind', 'usage', 'locked', 'optional'].every(key => item[key] === input[key]), '条目属性已变化，请重新载入。');
    if (input.url !== item.url) {
      check(!item.locked && linked(item, input.url), '请核对新地址。地区入口要保留原主机和文件名。');
      check(!replacements.has(item.url) || replacements.get(item.url) === input.url, '同一来源填了两个替换地址，请统一修改。');
      replacements.set(item.url, input.url);
    }
    return { ...item, label: input.label.trim(), enabled: input.enabled };
  });
  check(!remaining.size, '已有条目请使用停用开关。');
  for (const row of rows) {
    if (row.locked || !replacements.has(row.url)) continue;
    const updated = replacements.get(row.url);
    check(linked(row, updated), '替换地址不适用于共用该地址的其他清单。');
    row.url = updated;
  }
  return rows;
}

function loadInitial(base) {
  const sources = read(paths(base, 'sources.json'));
  const directory = read(paths(base, 'regions.json'), null);
  const local = read(paths(base, 'review-local.json'), null);
  const remote = read(paths(base, 'review-online.json'), null);
  const items = [], original = new Map();
  function add(id, usage, kind, entry, label, fallback) {
    const locked = !publicLink(entry.url) || Object.keys(entry.headers || {}).some(name => !/^user-agent$/i.test(name));
    const url = locked ? '' : entry.url;
    original.set(id, { entry, fallback });
    items.push({ id, usage, kind, label, locked, url, enabled: true, optional: !!entry.optional });
  }
  for (const [key, kind] of [['cn', 'national'], ['hn', 'local'], ['epg', 'guide']]) {
    const list = key === 'epg' ? sources.epg : sources.playlists[key];
    (list || []).forEach((entry, i) => add(key + ':' + i, 'subscription', kind, entry,
      typeLabel[kind] + (entry.file ? ' · 本机文件' : ' · 输入 ' + (i + 1))));
  }
  if (directory) {
    for (const row of directory.routes) add('area:' + row.id, 'directory', 'local', row, row.name);
    if (directory.migu) add('migu', 'directory', 'migu', { url: directory.migu }, '移动咪咕');
  }
  if (local) {
    for (const [index, entry] of local.feeds.entries()) {
      const source = remote?.feeds?.[index] || entry;
      check(source.kind === entry.kind, '在线和本地候选的类型顺序不一致。');
      const existing = items.find(item => item.kind === entry.kind &&
        (entry.kind === 'migu' && item.id === 'migu' ||
        entry.file && original.get(item.id)?.entry.file === entry.file && item.usage === 'subscription'));
      if (existing) {
        original.get(existing.id).fallback = entry;
        continue;
      }
      add('feed:' + index, 'review', entry.kind, source, source.label || typeLabel[entry.kind] + ' · 候选 ' + (index + 1), entry);
    }
    if (local.guide) add('supplement', 'review', 'guide', remote?.guide || local.guide, '节目单 · 补档', local.guide);
  }
  const rules = [], ignored = [];
  for (const rule of sources.officialBlocklist ?? sources.blocklist ?? []) {
    try { compileBlocklist([rule], 1); rules.push(rule); } catch { ignored.push(rule); }
  }
  return { base, sources, directory, local, remote, original, state: { items, rules, ignored: ignored.length } };
}

function draft(context, state, stage) {
  const { base, sources, directory, original } = context;
  const profile = { ...sources, playlists: {}, epg: [], officialBlocklist: state.rules };
  // Legacy URL substring filters migrate to the optional policy only on the first import.
  if (!sources.officialBlocklist) delete profile.blocklist;
  for (const item of state.items) {
    if (!item.enabled || item.usage !== 'subscription') continue;
    const old = original.get(item.id)?.entry;
    const source = old ? { ...old } : { optional: true };
    if (source.file) source.file = path.resolve(base, source.file);
    if (!item.locked) {
      if (old?.url && new URL(old.url).origin !== new URL(item.url).origin) delete source.headers;
      source.url = item.url;
    }
    if (item.kind === 'guide') profile.epg.push(source);
    else (profile.playlists[item.kind === 'national' ? 'cn' : 'hn'] ??= []).push(source);
  }
  for (const name of Object.keys(sources.playlists))
    check(profile.playlists[name]?.length, '原有清单至少要留一个启用的输入。');
  if (sources.epg?.length) check(profile.epg.length, '请保留至少一份节目单输入。');
  if (!profile.epg.length) delete profile.epg;
  const config = paths(stage, 'sources.json');
  write(config, data(profile));
  loadProfile({ KANKAN_CONFIG: config });
  write(paths(stage, 'blocklist.json'), data(compileBlocklist(state.rules, state.revision)));
  if (directory) {
    const byId = new Map(state.items.map(item => [item.id, item]));
    const next = { ...directory, routes: [] };
    for (const route of directory.routes) {
      const current = byId.get('area:' + route.id);
      check(current, '地区目录已变化，重新导入后再保存。');
      if (current.enabled) next.routes.push({ ...route, name: current.label, url: current.url || route.url });
    }
    const app = read(paths(base, 'android.json'), {});
    const minimum = Math.max(app.minRoutes || 1, Math.ceil(directory.routes.length * 0.8));
    check(next.routes.length >= minimum, '地区目录保留的数量过少，客户端会拒绝该版本。');
    const ids = new Set(next.routes.map(r => r.id));
    next.trimLabels = (directory.trimLabels || []).filter(id => ids.has(id));
    if (byId.get('migu')?.enabled) next.migu = byId.get('migu').url || directory.migu;
    else delete next.migu;
    check(Buffer.byteLength(data(next)) <= 131072, '地区目录超过设备支持的大小。');
    validateRegions(data(next));
    write(paths(stage, 'regions.json'), data(next));
  }
  write(paths(stage, 'state.json'), data(state));
}

function qualitySummary(file, now) {
  try {
    const raw = read(file, null);
    if (!raw || raw.schema !== 1 || !validRevision(raw.generatedAt) || raw.generatedAt > now ||
        now - raw.generatedAt > 6 * 3600000 || !raw.regions) return null;
    const regions = [];
    for (const [area, rows] of Object.entries(raw.regions)) {
      if (!/^\d{2}\.(mobile|telecom|unicom)$/.test(area) || !Array.isArray(rows) || !rows.length || rows.length > 2000) continue;
      const [region, carrier] = area.split('.');
      const row = { region, carrier, normal: 0, cooldown: 0, recovering: 0, average: 0 };
      for (const item of rows) {
        if (!['normal', 'cooldown', 'recovering'].includes(item.state) ||
            !Number.isInteger(item.score) || item.score < 0 || item.score > 100) return null;
        row[item.state]++;
        row.average += item.score;
      }
      row.average = Math.round(row.average / rows.length);
      regions.push(row);
    }
    return { generatedAt: raw.generatedAt, regions };
  } catch { return null; }
}

function reviewedRows(bytes, guide) {
  if (!bytes.length || bytes.length > (guide ? 8 : 4) * 1024 * 1024) throw new Error('Invalid response size');
  if (guide) {
    const xml = require('node:zlib').gunzipSync(bytes, { maxOutputLength: 64 * 1024 * 1024 });
    // Reject broken snapshots before replacing the last healthy file. Individual
    // rows are filtered by the supplement merger, not by the final output validator.
    const parser = new SaxesParser();
    let depth = 0, programmes = 0;
    parser.on('opentag', ({ name, attributes: a }) => {
      if (++depth > 24 || (depth === 1 && name !== 'tv')) throw new Error('Invalid guide');
      if (depth === 2 && name === 'programme' && a.channel && a.start && a.stop) programmes++;
    });
    parser.on('closetag', () => depth--);
    parser.write(new TextDecoder('utf-8', { fatal: true }).decode(xml)).close();
    if (!programmes) throw new Error('Missing guide data');
    return programmes;
  }
  return [...entries(new TextDecoder('utf-8', { fatal: true }).decode(bytes))].length;
}

// An explicit rebuild is confined to a new batch. Only the saved M3U/XMLTV
// inputs are fetched. Do not inherit cloud probes or household credentials.
async function propose(state, revisionDir, output, request, now, profile) {
  const dir = paths(output, 'proposal-' + randomUUID());
  const env = { KANKAN_CONFIG: paths(revisionDir, 'sources.json'), KANKAN_OUTPUT: dir };
  const statuses = new Map();
  const byName = {};
  for (const [name, kind] of [['cn', 'national'], ['hn', 'local'], ['epg', 'guide']]) {
    const entries = state.items.filter(item => item.enabled && item.kind === kind && item.usage === 'subscription');
    const saved = name === 'epg' ? profile.epg : (profile.playlists[name] || []);
    byName[name] = entries;
    entries.forEach((item, i) => statuses.set(item.id, saved[i].file ? 'local' : 'downloaded'));
  }
  const warn = message => {
    const match = /^(cn|hn|epg) source #(\d+) /.exec(message);
    const item = match && byName[match[1]][Number(match[2]) - 1];
    if (item) statuses.set(item.id, 'missing');
  };
  const files = await update({ env, request, now: new Date(now), warn, includeSatellite: profile.epgIncludeSatellite ?? true });
  return { dir, files, statuses };
}

async function prepare(context, state, revisionDir, output, online, now, request, rebuild = false) {
  const { base, original, local } = context;
  const config = { baseline: {}, feeds: [], policy: paths(revisionDir, 'blocklist.json') };
  for (const scope of Object.keys(context.sources.playlists))
    config.baseline[scope] = paths(base, scope + '.m3u');
  const regionFile = paths(revisionDir, 'regions.json');
  if (local?.local && fs.existsSync(regionFile) && read(regionFile).routes.some(r => r.id === local.local.route))
    config.local = { directory: regionFile, route: local.local.route };
  if (config.local && fs.existsSync(paths(base, 'approved-regions')))
    config.approvedRegions = paths(base, 'approved-regions');
  if (local?.evidence) {
    config.evidence = {};
    for (const [scope, spec] of Object.entries(local.evidence))
      config.evidence[scope] = Object.fromEntries(Object.entries(spec).map(([key, name]) => [key, path.resolve(base, name)]));
  }
  const cache = paths(output, 'cache');
  mkdir(cache);
  let skipped = 0, cached = 0, downloaded = 0;
  const results = [];
  let supplement;
  for (const item of state.items) {
    if (!item.enabled) continue;
    const record = original.get(item.id);
    if (item.usage !== 'review' && !record?.fallback) continue;
    const guide = item.kind === 'guide';
    const kind = record?.fallback?.kind || item.kind;
    const remote = !item.locked && item.url;
    const status = { id: item.id, result: 'missing' };
    results.push(status);
    const saved = remote && paths(cache, sha(item.url) + (guide ? '.gz' : '.m3u'));
    let fallback, rows;
    const backup = record?.fallback?.file;
    const sameAddress = !remote || record?.entry?.url === remote;
    const tryFiles = [saved, sameAddress && backup && path.resolve(base, backup)];
    for (const file of tryFiles) {
      if (!file || !fs.existsSync(file)) continue;
      try {
        const stat = fs.lstatSync(file);
        if (!stat.isFile() || stat.size > 8 * 1024 * 1024) continue;
        rows = reviewedRows(fs.readFileSync(file), guide);
        fallback = file;
        break;
      } catch { /* Ignore a damaged cache, not the known-good baseline. */ }
    }
    let selected = fallback;
    if (remote && online) {
      try {
        const result = await repositoryFile(item.url, guide, request);
        const incoming = reviewedRows(result.bytes, guide);
        if (rows && incoming * 2 < rows) throw new Error('Unexpected shrink');
        const temp = saved + '.' + randomUUID() + '.tmp';
        write(temp, result.bytes);
        fs.renameSync(temp, saved);
        selected = saved;
        downloaded++;
        status.result = 'downloaded';
      } catch {
        skipped++;
        if (fallback) { cached++; status.result = 'fallback'; }
      }
    } else if (selected) status.result = 'local';
    else skipped++;
    if (guide) supplement = selected ? { file: selected } : {};
    else if (selected) config.feeds.push({ kind, file: selected });
  }
  const profile = loadProfile({ KANKAN_CONFIG: paths(revisionDir, 'sources.json') });
  let proposal;
  if (rebuild) {
    try {
      proposal = await propose(state, revisionDir, output, request, now(), profile);
    } catch {
      throw new MaintenanceError('本次订阅重建未完成，已保留上次结果。请核对必需来源及节目单。');
    }
    for (const [id, result] of proposal.statuses) {
      if (!results.some(row => row.id === id)) results.push({ id, result });
      if (result === 'missing') skipped++;
      if (result === 'downloaded') downloaded++;
    }
    for (const [name, kind] of [['cn.m3u', 'national'], ['hn.m3u', 'local']]) {
      if (proposal.files[name]) config.feeds.push({ kind, file: paths(proposal.dir, name) });
    }
  }
  // Rebuilding supplies a new primary guide regardless of supplement availability.
  // A normal preview may only consult the base guide if a supplement was enabled.
  if (proposal?.files['epg.xml'] || supplement) {
    const baseline = paths(base, 'epg.xml');
    const guide = { ...supplement };
    if (fs.existsSync(baseline)) guide.baseline = baseline;
    if (proposal?.files['epg.xml']) guide.proposal = paths(proposal.dir, 'epg.xml');
    if (guide.baseline || guide.proposal) config.guide = guide;
  }
  const stamp = now();
  const folder = paths(output, String(stamp) + '-' + randomUUID().slice(0, 8));
  // Carry the approved names, never upstream source locations or request headers.
  const { epgChannels, epgIncludeSatellite, aliases } = profile;
  const summary = await runReview(config, folder, {
    now: stamp, guideProfile: { epgChannels, epgIncludeSatellite, aliases },
  });
  if (summary.guide?.proposalFallback) skipped++;
  if (fs.existsSync(regionFile)) fs.copyFileSync(regionFile, paths(folder, 'regions.json'), fs.constants.COPYFILE_EXCL);
  const record = {
    revision: state.revision, time: stamp, folder, inputFolder: revisionDir, online, rebuild,
    proposedFolder: proposal?.dir,
    stations: summary.stations, rows: summary.rows, candidates: Object.values(summary.candidates).reduce((a, b) => a + b, 0),
    added: summary.appended, programmes: summary.guide?.addedPrograms || 0, blocked: summary.blocklist.inputMatches,
    downloaded, skipped, cached, report: '/report', results,
  };
  write(paths(folder, 'run.json'), data(record));
  return record;
}

function selectedSupplement(context, state) {
  const item = state.items.find(row => row.enabled && row.kind === 'guide' && row.usage === 'review');
  if (!item) return;
  if (!item.locked && item.url) {
    locations(item.url, true);
    return { url: item.url };
  }
  const input = context.original.get(item.id)?.fallback?.file;
  if (input) return { file: path.resolve(context.base, input) };
}

// Keep only aggregate data in the marker. Resolve the directory under the local
// output root, even when a previous run was moved or its report was removed.
function guideRecord(root, record) {
  const { batch, revision, time, channels, programmes, nowPlaying, tomorrow, used, skipped, cached } = record;
  if (!/^guide-\d+-[a-f0-9]{8}$/.test(batch) || !validRevision(revision) || !validRevision(time) ||
      ![channels, programmes, nowPlaying, used, skipped, cached].every(n => Number.isSafeInteger(n) && n >= 0))
    return null;
  const folder = paths(root, batch);
  if (!fs.lstatSync(folder).isDirectory() || !fs.lstatSync(paths(folder, 'epg.xml')).isFile() ||
      !fs.lstatSync(paths(folder, 'report.json')).isFile()) return null;
  const result = { folder, revision, time, channels, programmes, nowPlaying, used, skipped, cached };
  if (Number.isSafeInteger(tomorrow) && tomorrow >= 0) result.tomorrow = tomorrow;
  return result;
}

class Workspace {
  constructor(base, output, { request = fetch, now = Date.now } = {}) {
    const repository = fs.realpathSync(path.resolve(__dirname, '..'));
    const root = fs.realpathSync(base);
    const destination = path.resolve(output);
    let ancestor = destination;
    while (!fs.existsSync(ancestor) && path.dirname(ancestor) !== ancestor) ancestor = path.dirname(ancestor);
    const actual = path.resolve(fs.realpathSync(ancestor), path.relative(ancestor, destination));
    check(!below(repository, root) && !below(repository, actual) && !below(root, actual) && !below(actual, root),
      '请使用分开的仓库外配置目录和预览目录。');
    this.context = loadInitial(root);
    this.base = root;
    this.output = actual;
    this.request = request;
    this.now = now;
    this.history = paths(root, 'maintenance');
    mkdir(this.history);
    mkdir(this.output);
    check(below(root, fs.realpathSync(this.history)), '配置目录不可用。');
    this.active = paths(this.history, 'active.json');
    this.latest = paths(this.output, 'latest.json');
    this.guideMarker = paths(this.output, 'maintenance-guide-latest.json');
    if (!fs.existsSync(this.active)) this.commit(this.context.state);
  }

  version(revision) {
    check(validRevision(revision), '版本号无效。');
    const folder = paths(this.history, String(revision));
    check(fs.lstatSync(folder).isDirectory(), '版本不存在。');
    const state = read(paths(folder, 'state.json'));
    check(state.revision === revision, '版本号不一致。');
    return state;
  }

  selected() { return this.version(read(this.active).revision); }

  commit(state) {
    const revision = Math.max(this.now(), (read(this.active, {}).revision || 0) + 1);
    const dir = paths(this.history, String(revision));
    const stage = fs.mkdtempSync(paths(this.history, '.draft-'));
    const next = { ...state, revision };
    try {
      draft(this.context, next, stage);
      fs.renameSync(stage, dir);
    } catch (error) {
      // Only these newly created files belong to the uncommitted revision.
      for (const file of ['state.json', 'blocklist.json', 'sources.json', 'regions.json']) {
        const target = paths(stage, file);
        if (fs.existsSync(target) && fs.lstatSync(target).isFile()) fs.unlinkSync(target);
      }
      if (!fs.readdirSync(stage).length) fs.rmdirSync(stage);
      throw error;
    }
    const marker = this.active + '.' + randomUUID();
    write(marker, data({ revision }));
    fs.renameSync(marker, this.active);
    return next;
  }

  last() {
    const pointer = read(this.latest, {});
    if (!/^\d+-[a-f0-9]{8}$/.test(pointer.batch || '')) return null;
    const folder = paths(this.output, pointer.batch);
    if (!fs.existsSync(folder) || !fs.lstatSync(folder).isDirectory() || !fs.existsSync(paths(folder, 'report.html'))) return null;
    return { ...read(paths(folder, 'run.json')), folder };
  }

  lastGuide() {
    try { return guideRecord(this.output, read(this.guideMarker, {})); }
    catch { return null; }
  }

  async updateGuide(current) {
    const revision = current.revision;
    const profile = loadProfile({ KANKAN_CONFIG: path.join(this.history, String(revision), 'sources.json') });
    const supplement = selectedSupplement(this.context, current);
    check(profile.epg.length || supplement, '请先添加并保存可用的节目单订阅。');
    try {
      const result = await refreshGuide({
        profile, catalog: this.base, output: this.output, now: this.now(), request: this.request, supplement,
      });
      const batch = path.basename(result.folder);
      const record = guideRecord(this.output, { ...result, batch, revision });
      if (!record || record.folder !== path.resolve(result.folder)) throw new Error('Incomplete guide');
      const marker = this.guideMarker + '.' + randomUUID();
      const { folder, ...counts } = record;
      write(marker, data({ ...counts, batch }));
      fs.renameSync(marker, this.guideMarker);
    } catch {
      throw new MaintenanceError('节目单更新失败。请检查节目单订阅和本机频道清单，上次结果仍保留。');
    }
  }

  state() {
    const active = this.selected();
    const history = fs.readdirSync(this.history).filter(n => /^\d{1,16}$/.test(n)).map(Number)
      .filter(rev => rev <= active.revision).sort((a, b) => b - a).slice(0, 40).map(revision => {
        const v = this.version(revision);
        return { revision, enabled: v.items.filter(i => i.enabled).length, rules: v.rules.length };
      });
    return { ...active, history, last: this.last(), guide: this.lastGuide(),
      quality: qualitySummary(paths(this.base, 'regional-scores.json'), this.now()) };
  }

  async change(action, input) {
    check(!this.busy, '已有操作正在运行，请稍后再试。', 409);
    this.busy = true;
    try {
      const current = this.selected();
      check(input?.revision === current.revision, '其他窗口已更新配置，请重新载入后再保存。', 409);
      if (action === 'save') {
        const items = editEntries(current, input.items);
        try { compileBlocklist(input.rules, current.revision); }
        catch { throw new MaintenanceError('黑名单有无效规则。请检查主机、IP 地址或无参数的完整线路。'); }
        this.commit({ ...current, items, rules: input.rules });
      } else if (action === 'restore') {
        check(validRevision(input.target) && input.target < current.revision &&
          fs.existsSync(paths(this.history, String(input.target))), '找不到可恢复的历史版本。');
        this.commit(this.version(input.target));
      } else if (action === 'guide') {
        check(Object.keys(input).length === 1, '请使用已保存的节目单订阅。');
        await this.updateGuide(current);
      } else if (action === 'preview') {
        check(typeof input.online === 'boolean' && (input.rebuild === undefined || typeof input.rebuild === 'boolean') &&
          (!input.rebuild || input.online), '请指定预览模式。');
        const result = await prepare(this.context, current, paths(this.history, String(current.revision)),
          this.output, input.online, this.now, this.request, input.rebuild);
        const pointer = this.latest + '.' + randomUUID();
        write(pointer, data({ batch: path.basename(result.folder) }));
        fs.renameSync(pointer, this.latest);
      } else throw new MaintenanceError('不支持的操作。');
      return this.state();
    } finally { this.busy = false; }
  }
}

module.exports = { Workspace, MaintenanceError, qualitySummary };
