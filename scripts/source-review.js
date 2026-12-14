const { validatePlaylist } = require('./playlist');
const { streamId } = require('./home-quality');
const { validateBlocklist, isBlocked } = require('./official-blocklist');
const { classes, categories, entries, stationKey, regionalMatch, classify, inspect, qualityRows, verifiedMedia } =
  require('./review-catalog');

const tick = (counts, reason) => { counts[reason] = (counts[reason] || 0) + 1; };
const direct = format => format === 'https' || format === 'http';
const identity = info => JSON.stringify([info.group, info.name]);

// Matches are exact within a catalogue. Duplicate normalized names in two
// different groups remain ambiguous even when the provider supplies an alias.
function catalogue(text) {
  const tally = validatePlaylist(text);
  const stations = new Map(), rows = [...entries(text)];
  if (rows.length !== tally.links || Buffer.byteLength(text) > 1048576 || tally.links > 2000)
    throw new Error('Baseline exceeds player limits');
  for (const [i, row] of rows.entries()) {
    const key = stationKey(row.info);
    if (!stations.has(key)) stations.set(key, { ...row, position: i + 1, count: 0, ambiguous: false });
    const station = stations.get(key);
    if (identity(row.info) !== identity(station.info) || row.info.id !== station.info.id) station.ambiguous = true;
    station.count++;
  }
  return { tally, stations, rows };
}

function compare(a, b) {
  return b.score - a.score || classes.indexOf(a.category) - classes.indexOf(b.category) ||
    (a.hops ?? 99) - (b.hops ?? 99) || Number(b.format === 'https') - Number(a.format === 'https') ||
    a.order - b.order;
}

function reviewSources({ baseline, feeds = [], directory, route, evidence = {}, blocklist, now = Date.now() }) {
  const regionOf = regionalMatch(directory, route);
  const scopes = Object.keys(baseline);
  if (!scopes.length || scopes.some(key => !['cn', 'hn'].includes(key))) throw new Error('Unknown baseline');
  const groups = new Map(), old = new Set(), oldKeys = new Map(), all = new Map();
  const stations = [], inventory = [], queue = [], byId = new Map();
  const summary = { existing: {}, existingByClass: categories(), rows: 0, uniqueAddresses: 0, conflictingAddresses: 0,
    stations: 0, stationsAboveFive: 0, feeds: [], observed: categories(), candidates: categories(),
    candidateStations: 0, decision: {}, appended: 0 };
  const files = {};
  const rules = blocklist ? validateBlocklist(blocklist) : 0;
  summary.blocklist = { rules, existingMatches: 0, inputMatches: 0 };
  let order = 0;
  for (const scope of scopes) {
    const base = catalogue(baseline[scope]);
    const { samples, checks } = evidence[scope] || {};
    const group = { ...base, scores: qualityRows(samples, now), checks: verifiedMedia(checks, now),
      extra: [], classes: categories() };
    groups.set(scope, group);
    const kind = scope === 'cn' ? 'national' : 'local';
    for (const [i, row] of base.rows.entries()) {
      const category = classify(kind, regionOf(row.url));
      const id = streamId(row.url);
      if (!id) throw new Error('Unsupported baseline entry');
      const station = identity(row.info);
      if (!all.has(station)) all.set(station, new Set());
      all.get(station).add(id);
      if (!oldKeys.has(id)) oldKeys.set(id, new Set());
      oldKeys.get(id).add(station);
      old.add(id);
      stations.push({ id: row.info.id || row.info.name, name: row.info.name });
      const quality = group.scores.get(id), media = group.checks.get(id);
      const blocked = rules && isBlocked(blocklist, row.url) || undefined;
      if (blocked) summary.blocklist.existingMatches++;
      inventory.push({ category, scope, blocked, position: i + 1, id, format: inspect(row, kind),
        grade: quality?.grade || 'unknown', hops: media?.hops ?? quality?.hops, decision: 'retained',
        order: order++, score: quality?.score || 0 });
      group.classes[category]++;
      summary.existingByClass[category]++;
      summary.rows++;
    }
    summary.existing[scope] = { ...base.tally, byClass: group.classes };
  }
  summary.uniqueAddresses = old.size;
  summary.conflictingAddresses = [...oldKeys.values()].filter(names => names.size > 1).length;
  summary.stations = all.size;
  summary.stationsAboveFive = [...all.values()].filter(ids => ids.size > 5).length;

  for (const [index, feed] of feeds.entries()) {
    const { kind, text } = feed;
    if (![...classes, 'webview'].includes(kind)) throw new Error('Unrecognized source type');
    const stats = { input: index + 1, kind, rows: 0, byClass: categories(), formats: {}, decision: {} };
    summary.feeds.push(stats);
    let position = 0;
    for (const row of entries(text)) {
      const region = regionOf(row.url);
      const category = classify(kind, region);
      const format = inspect(row, kind);
      const id = streamId(row.url);
      const key = stationKey(row.info);
      const item = { ...row, key, region, category, format, id, stats, order: order++, position: ++position };
      queue.push(item);
      if (queue.length > 100000) throw new Error('Too many entries');
      stats.rows++;
      stats.byClass[category]++;
      summary.observed[category]++;
      tick(stats.formats, format);
      if (id) {
        if (!byId.has(id)) byId.set(id, { keys: new Set(), categories: new Set(), dirty: false });
        const record = byId.get(id);
        record.keys.add(key);
        record.categories.add(category);
        if (!direct(format)) record.dirty = true;
      }
    }
  }

  const seen = new Set(), matched = new Set(), qualified = [];
  for (const item of queue) {
    const { id, category, format, key, stats } = item;
    const record = byId.get(id);
    const confirmed = stats.kind === 'other' && category === 'other' && groups.get('cn')?.checks.get(id)?.scope === 'cn';
    const target = item.region === 'hn' && category === 'local' ? 'hn' :
      (category === 'national' || confirmed) ? 'cn' : null;
    const group = groups.get(target);
    const station = group?.stations.get(key);
    const home = group?.scores.get(id);
    const media = group?.checks.get(id);
    item.score = home?.score ?? 0;
    item.hops = media?.hops ?? home?.hops;
    item.grade = home?.grade || 'unknown';
    item.matches = {};
    for (const [scope, g] of groups) {
      const entry = g.stations.get(key);
      if (entry && !entry.ambiguous) item.matches[scope] = entry.position;
    }
    const listed = Object.keys(item.matches).length;
    const expectedMedia = /\.m3u8$/i.test(item.url) ? 'hls' : /\.ts$/i.test(item.url) ? 'ts' : 'flv';
    if (!direct(format) || !id) item.decision = 'separate';
    else if (item.region === 'separate') item.decision = 'otherRegion';
    else if (old.has(id)) item.decision = 'existing';
    else if (record.keys.size > 1 || record.categories.size > 1 || record.dirty) item.decision = 'conflict';
    else if (seen.has(id)) item.decision = 'duplicate';
    else {
      seen.add(id);
      if (!listed) item.decision = 'unmatched';
      else {
        matched.add(key);
        summary.candidates[category]++;
        if (!group || !station || station.ambiguous || station.custom) item.decision = 'reviewScope';
        else if (!home?.reliable) item.decision = home?.grade === 'failed' ? 'failed' : 'needHistory';
        else if (!media?.verified || media.station !== station.info.name || media.media !== expectedMedia ||
            (media.scope !== undefined && media.scope !== target)) item.decision = 'needMedia';
        else {
          item.destination = target;
          item.station = station;
          item.group = group;
          qualified.push(item);
        }
      }
    }
  }
  summary.candidateStations = matched.size;
  // New sources can only fill free slots. The original file is a literal prefix.
  // Do not pin the final CDN hop or re-emit metadata from an unfamiliar list.
  for (const item of qualified.sort(compare)) {
    const { group, station } = item;
    if (station.count >= 5 || group.tally.links + group.extra.length >= 2000) item.decision = 'full';
    else {
      group.extra.push([station.line, item.url]);
      station.count++;
      item.decision = 'added';
      summary.appended++;
    }
  }
  for (const item of queue.sort(compare)) {
    const { category, stats, decision, grade, format, id, position, hops } = item;
    tick(stats.decision, decision);
    tick(summary.decision, decision);
    // Use input and row numbers, never addresses, query strings, headers or untrusted names.
    const blocked = rules && isBlocked(blocklist, item.url) || undefined;
    if (blocked) summary.blocklist.inputMatches++;
    inventory.push({ category, blocked, input: stats.input, destination: decision === 'added' ? item.destination : undefined, position, id: id || undefined, format, grade, hops, decision,
      matches: Object.keys(item.matches).length ? item.matches : undefined, order: item.order, score: item.score });
  }
  for (const [scope, group] of groups) {
    let text = baseline[scope];
    if (group.extra.length) {
      const newline = text.includes('\r\n') ? '\r\n' : '\n';
      if (!text.endsWith('\n')) text += newline;
      text += group.extra.flat().join(newline) + newline;
    }
    const result = validatePlaylist(text);
    if (!text.startsWith(baseline[scope]) || result.channels !== group.tally.channels ||
        result.links !== group.tally.links + group.extra.length || Buffer.byteLength(text) > 1048576)
      throw new Error('Output conflicts with the existing list');
    files[scope + '.m3u'] = text;
  }
  return { files, summary, stations, inventory: inventory.sort(compare).map(({ order, score, ...rest }) => rest) };
}

module.exports = { reviewSources };
