'use strict';
const { SaxesParser } = require('saxes');
const { validateGuide } = require('./validate');
const { eachSource } = require('./sources');
const { ProfileError } = require('./config');
const { DAY, dateKey, twoDaysAt, inWindow, timestamp, stamp, key, satelliteName,
  simplify, usefulTitle } = require('./xmltv');

function getValidDates(now = new Date(), includeYesterday = false) {
  const dates = new Set();
  for (let i = includeYesterday ? -1 : 0; i <= 1; i++) dates.add(dateKey(+now + i * DAY));
  return dates;
}

function programmeDate(value) {
  const time = timestamp(value);
  return Number.isFinite(time) ? dateKey(time) : null;
}

function cleanContent(value) {
  return simplify(value).replace(/由[a-zA-Z0-9./:_-]+提供节目单服务|欢迎使用|关注微信公众号|更多节目请访问/gi, '');
}

function escapeXml(value) {
  return value.replaceAll('&', '&amp;').replaceAll('<', '&lt;')
    .replaceAll('>', '&gt;').replaceAll('"', '&quot;');
}

function openTag(name, attributes) {
  const attrs = Object.keys(attributes).sort()
    .map(k => ' ' + k + '="' + escapeXml(attributes[k]) + '"').join('');
  return '<' + name + attrs + '>';
}

function stationIndex(entries, profile, includeSatellite) {
  const stations = new Map(), names = new Map(), configured = new Map();
  const owners = new Map(), groups = new Map();
  function record(name, id) {
    const normalized = key(name);
    if (!normalized) return;
    if (!stations.has(id)) stations.set(id, name);
    if (!names.has(normalized)) names.set(normalized, id);
    else if (names.get(normalized) !== id) names.set(normalized, null);
  }
  // A national and a regional M3U may give the same station different tvg-ids.
  // Use a single display key for an exact shared title and reject reused IDs.
  for (const { name, id } of entries) {
    if (!groups.has(name)) groups.set(name, new Set());
    if (id) {
      groups.get(name).add(id);
      if (!owners.has(id)) owners.set(id, name);
      else if (owners.get(id) !== name) owners.set(id, null);
    }
  }
  for (const [name, ids] of groups) {
    const unique = [...ids].filter(id => owners.get(id) === name);
    const target = unique.length === 1 && !groups.has(unique[0]) ? unique[0] : name;
    record(name, target);
    for (const alias of unique) configured.set(alias, target);
  }
  for (const name of profile.epgChannels || []) if (!names.has(key(name))) record(name, name);
  for (const [name, variants] of Object.entries(profile.aliases || {})) {
    const id = names.get(key(name));
    if (id) for (const alias of variants) if (!names.has(key(alias))) names.set(key(alias), id);
  }
  function resolve(id, labels) {
    const primary = labels[0] || '';
    const explicit = configured.get(id);
    // Provider IDs (especially sequential numbers) are local to a feed.
    // A declared, recognizable display name takes precedence across sources.
    const matched = names.get(key(primary));
    if (matched) return { id: matched, name: stations.get(matched) };
    const satellite = satelliteName(primary || id);
    if (satellite) {
      if (includeSatellite && !names.has(satellite) && !stations.has(satellite))
        return { id: satellite, name: satellite };
      if (primary && !names.has(satellite)) return null;
    }
    if (!primary || (!satellite && !/^CCTV\d/u.test(key(primary)))) {
      const alternatives = new Set(labels.slice(1).map(label => names.get(key(label))).filter(Boolean));
      if (alternatives.size === 1) {
        const [alias] = alternatives;
        return { id: alias, name: stations.get(alias) };
      }
    }
    // Preserve explicit XMLTV IDs for opaque provider tags, even when the
    // display label is translated. Never turn a foreign numeric ID into a match.
    if (explicit && (!primary || !/^\d+$/.test(id)) &&
        !(primary && /^CCTV\d/u.test(key(primary)) && key(primary) !== key(stations.get(explicit))))
      return { id: explicit, name: stations.get(explicit) };
    if (primary) return null;
    const raw = names.get(key(id));
    return raw ? { id: raw, name: stations.get(raw) } : null;
  }
  return resolve;
}

// Validate a complete provider document before accepting any of its rows. Keep
// programme and station records independent so declarations may follow listings.
function parseSource(xml, resolve, window, simplifyChinese) {
  const parser = new SaxesParser();
  const channels = new Map(), groups = new Map();
  let depth = 0, channel, displayName, programme, count = 0;
  parser.on('doctype', value => {
    // Saxes never loads external DTDs. Drop the XMLTV declaration and
    // reject internal subsets, custom entities and unrelated declarations.
    if (!/^\s*tv\s+SYSTEM\s+(['"])(?:https?:\/\/[a-zA-Z0-9._/-]+\/)?xmltv\.dtd\1\s*$/.test(value))
      throw new Error('Unexpected XMLTV declaration');
  });
  parser.on('opentag', ({ name, attributes: a }) => {
    if (++depth > 24) throw new Error('XMLTV nesting limit');
    if (depth === 1 && name !== 'tv') throw new Error('Expected XMLTV root');
    if (depth === 2 && name === 'channel') {
      if (!a.id || a.id.length > 256 || channels.size >= 16384) throw new Error('Invalid XMLTV station');
      channel = { id: a.id, labels: [] };
    } else if (depth === 3 && channel && name === 'display-name') displayName = '';
    else if (depth === 2 && name === 'programme') {
      if (++count > 600000) throw new Error('XMLTV programme limit');
      if (!a.channel || a.channel.length > 256 || !a.start || channels.get(a.channel) === null) return;
      const start = timestamp(a.start);
      if (!Number.isFinite(start) || (window && (start >= window.end || start < window.start - DAY))) return;
      const end = timestamp(a.stop);
      if (a.stop && (!Number.isFinite(end) || end <= start || end - start > DAY)) return;
      programme = { attributes: a, start, end, body: '', title: '', inTitle: false };
    } else if (programme) {
      if (depth === 3 && name === 'title') programme.inTitle = true;
      programme.body += openTag(name, a);
    }
  });
  function text(value) {
    if (displayName !== undefined) displayName += value;
    if (!programme) return;
    const clean = simplifyChinese && value.trim() ? cleanContent(value) : value;
    if (programme.inTitle) programme.title += clean;
    programme.body += escapeXml(clean);
  }
  parser.on('text', text);
  parser.on('cdata', text);
  parser.on('closetag', ({ name }) => {
    if (depth === 3 && displayName !== undefined && name === 'display-name') {
      if (displayName.trim() && displayName.length <= 256) channel.labels.push(displayName.trim());
      displayName = undefined;
    }
    if (depth === 2 && channel && name === 'channel') {
      const { id, labels } = channel;
      const station = resolve(id, labels);
      // Duplicate identical declarations are common. A collision excludes the
      // ambiguous ID alone, rather than discarding the rest of a valid file.
      if (channels.has(id) && channels.get(id)?.id !== station?.id) channels.set(id, null);
      else channels.set(id, station);
      channel = undefined;
    }
    if (programme && depth > 2) {
      if (depth === 3 && name === 'title') programme.inTitle = false;
      programme.body += '</' + name + '>';
    }
    if (depth === 2 && programme) {
      const id = programme.attributes.channel;
      if (usefulTitle(programme.title)) {
        if (!groups.has(id)) groups.set(id, []);
        groups.get(id).push(programme);
      }
      programme = undefined;
    }
    depth--;
  });
  parser.write(xml).close();

  const rows = [];
  for (const [id, list] of groups) {
    const station = channels.has(id) ? channels.get(id) : resolve(id, []);
    if (!station) continue;
    list.sort((a, b) => a.start - b.start);
    let next = Infinity, previous = Infinity;
    for (let i = list.length - 1; i >= 0; i--) {
      const row = list[i];
      if (row.start < previous) { next = previous; previous = row.start; }
      if (!Number.isFinite(row.end) && next - row.start <= DAY) row.end = next;
      row.station = station;
    }
    for (const row of list) if (inWindow(row, window)) rows.push(row);
  }
  return rows;
}

// The schedule is sorted and non-overlapping. A later source can fill any
// complete gap, including on a day for which an earlier source had just one row.
function insert(schedule, row, stats) {
  let low = 0, high = schedule.length;
  while (low < high) {
    const mid = (low + high) >>> 1;
    if (schedule[mid].start < row.start) low = mid + 1;
    else high = mid;
  }
  const next = schedule[low];
  if ((low && schedule[low - 1].end > row.start) || (next && next.start < row.end)) {
    if (next && next.start === row.start && next.end === row.end && next.title.trim() === row.title.trim())
      stats.duplicates++;
    else stats.overlaps++;
    return false;
  }
  schedule.splice(low, 0, row);
  stats.accepted++;
  return true;
}

function render(row) {
  const attributes = { ...row.attributes, channel: row.station.id };
  if (Number.isFinite(row.end)) {
    attributes.start = stamp(row.start);
    attributes.stop = stamp(row.end);
  }
  return '  ' + openTag('programme', attributes) + '\n' + row.body.trim() + '\n  </programme>';
}

async function mergeGuide(profile, entries, options = {}) {
  const window = profile.epgWindow === 'current' ? twoDaysAt(options.now ?? Date.now()) : null;
  const resolve = stationIndex(entries, profile, options.includeSatellite ?? profile.epgIncludeSatellite ?? Boolean(profile.template));
  const stations = new Map(), schedules = new Map(), unknown = new Map();
  await eachSource(profile.epg, 'epg', (xml, index) => {
    const rows = parseSource(xml, resolve, window, profile.simplifyChinese);
    const stats = { source: index + 1, matched: rows.length, accepted: 0, duplicates: 0, overlaps: 0 };
    for (const row of rows) {
      const { id } = row.station;
      if (options.requireStop && !Number.isFinite(row.end)) continue;
      if (!stations.has(id)) {
        stations.set(id, row.station);
        schedules.set(id, []);
      }
      if (Number.isFinite(row.end)) insert(schedules.get(id), row, stats);
      else {
        // XMLTV allows an omitted stop. If no next start or bounded programme
        // exists on that day, preserve the first feed's exact legacy records.
        const day = JSON.stringify([id, dateKey(row.start)]);
        if (!unknown.has(day)) unknown.set(day, { index, rows: new Map() });
        const group = unknown.get(day);
        if (index === group.index) group.rows.set(render(row), row);
      }
    }
    options.onSource?.(stats);
    return stats;
  }, options);

  const days = new Set();
  for (const [id, rows] of schedules) {
    for (const row of rows) days.add(JSON.stringify([id, dateKey(row.start)]));
  }
  for (const [day, group] of unknown) {
    if (days.has(day)) continue;
    for (const row of group.rows.values()) schedules.get(row.station.id).push(row);
  }
  const channels = [], programmes = [], selected = [];
  for (const [id, station] of stations) {
    const rows = schedules.get(id);
    if (!rows.length) continue;
    selected.push(station);
    channels.push('  <channel id="' + escapeXml(id) + '"><display-name>' + escapeXml(station.name) +
      '</display-name></channel>');
    rows.sort((a, b) => a.start - b.start);
    for (const row of rows) programmes.push(render(row));
  }
  if (!programmes.length) throw new ProfileError('No matching programmes for epg.xml');
  const xml = ['<?xml version="1.0" encoding="UTF-8"?>', '<tv generator-info-name="Kankan">',
    ...channels, ...programmes, '</tv>', ''].join('\n');
  validateGuide(xml);
  options.onStations?.(selected);
  options.onSchedules?.(schedules);
  return xml;
}

module.exports = { getValidDates, programmeDate, mergeGuide };
