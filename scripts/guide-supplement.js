'use strict';

const { gunzipSync } = require('node:zlib');
const { SaxesParser } = require('saxes');

const MAX_FILE = 8 * 1024 * 1024;
const MAX_XML = 64 * 1024 * 1024;
// Allow all-day listings and overnight programmes, but never let a bad stop
// time occupy the rest of the guide. Both limits apply to incoming rows only.
const MAX_DURATION = 24 * 60 * 60 * 1000;
const WINDOW = 2 * MAX_DURATION;
const MAX_STATIONS = 4095;
const MAX_PROGRAMS = 80000;
const decoder = new TextDecoder('utf-8', { fatal: true });
class Limit extends Error {}

function check(ok) {
  if (!ok) throw new Error('Invalid local XMLTV data');
}

const { timestamp, stamp, key, twoDaysAt, inWindow, satelliteName, usefulTitle } = require('./xmltv');

function label(value) {
  return typeof value === 'string' && value.trim() && value.length <= 256 &&
    !/[\p{Cc}\p{Cs}\uFFFE\uFFFF]|:\/\//u.test(value);
}

function escapeXml(s) {
  return s.replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;')
    .replaceAll('"', '&quot;').replaceAll("'", '&apos;');
}

function include(map, name, id) {
  if (!map.has(name)) map.set(name, new Set());
  map.get(name).add(id);
}

// Channel declarations can follow programmes. Retain raw baseline spans, but
// only accept the title, station key and interval from the supplementary feed.
function parse(xml, base, now, window) {
  const channels = new Map(), programs = [], references = new Set();
  const parser = new SaxesParser();
  const doc = { channels, programs, references, total: 0, invalid: 0, expired: 0, outside: 0 };
  let depth = 0, channel, program, field;
  const allNames = new Set();
  parser.on('xmldecl', decl => check(decl.version === '1.0' && (!decl.encoding || /^utf-?8$/i.test(decl.encoding))));
  parser.on('doctype', value => {
    check(/^\s*tv\s+SYSTEM\s+(['"])xmltv\.dtd\1\s*$/.test(value));
    // DTD resolution is never enabled. Remove even the fixed declaration in
    // a regenerated document so clients accepting only plain XML can read it.
    doc.dtd = [xml.lastIndexOf('<!DOCTYPE', parser.position - 1), parser.position];
  });
  parser.on('opentag', ({ name, attributes: a, isSelfClosing }) => {
    if (++depth > 24) throw new Limit();
    if (depth === 1) {
      check(name === 'tv');
      doc.open = parser.position;
      doc.empty = isSelfClosing;
    } else if (depth === 2 && name === 'channel') {
      check(label(a.id) && !channels.has(a.id));
      if (channels.size >= MAX_STATIONS) throw new Limit();
      channel = { id: a.id, names: new Set(), start: xml.lastIndexOf('<', parser.position - 1),
        open: parser.position, empty: isSelfClosing };
      channels.set(a.id, channel);
    } else if (depth === 2 && name === 'programme') {
      if (++doc.total > 400000) throw new Limit();
      if (base) {
        check(label(a.channel));
        references.add(a.channel);
        if (references.size > MAX_STATIONS) throw new Limit();
      }
      program = { id: a.channel, start: timestamp(a.start), end: timestamp(a.stop), title: '' };
    } else if (depth === 3 && ((channel && name === 'display-name') || (program && name === 'title'))) {
      field = '';
    }
  });
  function read(value) {
    if (depth === 3 && field !== undefined && field.length <= 256) field += value.slice(0, 257);
  }
  parser.on('text', read);
  parser.on('cdata', read);
  parser.on('closetag', () => {
    if (depth === 3 && field !== undefined) {
      const name = field.trim();
      if (channel && label(name)) {
        channel.names.add(name);
        allNames.add(name);
        if (allNames.size > 24000) throw new Limit();
      }
      if (program && !program.title && label(name)) program.title = name;
      field = undefined;
    } else if (depth === 2 && channel) {
      channel.end = parser.position;
      channel = undefined;
    } else if (depth === 2 && program) {
      const { start, end, title, id } = program;
      if (!label(id) || !(start > 0 && end > start) ||
          (!base && (!usefulTitle(title) || end - start > MAX_DURATION))) doc.invalid++;
      else if (!base && (window ? !inWindow(program, window) : end <= now)) doc.expired++;
      else if (!base && !window && end > now + WINDOW) doc.outside++;
      else {
        if (programs.length >= MAX_PROGRAMS) throw new Limit();
        programs.push(program);
      }
      program = undefined;
    } else if (depth === 1) doc.close = xml.lastIndexOf('<', parser.position - 1);
    depth--;
  });
  parser.write(xml).close();
  check(doc.open && doc.close !== undefined && !depth);
  doc.allNames = allNames;
  return doc;
}

// Ambiguity in either direction (same name, multiple IDs or vice versa)
// disqualifies the match. An existing baseline ID always takes precedence.
function matchStations(stations, base, feed, stats) {
  const local = new Map(), owners = new Map(), labels = new Map(), old = new Map();
  const exact = new Map(), incoming = new Map();
  check(Array.isArray(stations));
  for (const { id, name } of stations) {
    check(label(name) && label(id || name));
    const k = key(name);
    check(k);
    const code = id || name;
    include(local, k, code);
    include(owners, code, k);
    labels.set(k, name.trim());
    if (local.size > MAX_STATIONS || owners.size > MAX_STATIONS) throw new Limit();
  }
  stats.stationNames = local.size;
  for (const [id, channel] of base.channels) {
    for (const text of channel.names) include(old, key(text), id);
    if (!channel.names.size) include(old, key(id), id);
  }
  for (const id of base.references) if (!base.channels.has(id)) include(old, key(id), id);
  for (const [id, channel] of feed.channels) {
    for (const text of channel.names) {
      include(exact, text, id);
      include(incoming, key(text), id);
    }
  }

  const resolved = new Map(), candidates = new Map(), sources = new Map();
  for (const [k, ids] of local) {
    const [configured] = ids;
    const known = old.get(k);
    const [target] = known || ids;
    if (ids.size !== 1 || owners.get(configured).size !== 1 || known?.size > 1 ||
        (target !== configured && (base.channels.has(configured) || base.references.has(configured))) ||
        (owners.has(target) && !owners.get(target).has(k)) ||
        (!known && base.channels.get(target)?.names.size)) continue;
    include(candidates, target, k);
    resolved.set(k, target);
  }
  const aliases = new Map();
  for (const [k, id] of resolved) {
    if (candidates.get(id).size !== 1) continue;
    aliases.set(id, labels.get(k));
    // Prefer an exact spelling before folding separators. Never guess between identical labels.
    const matches = exact.get(labels.get(k)) || incoming.get(k);
    if (matches?.size === 1) include(sources, [...matches][0], id);
  }
  stats.ambiguousStations = local.size - aliases.size;
  const routes = new Map();
  for (const [source, ids] of sources) {
    if (ids.size === 1) routes.set(source, [...ids][0]);
  }
  stats.matchedStations = routes.size;
  return { aliases, routes };
}

// Each candidate must fit in one whole gap. Never clip an existing programme
// or admit a second incoming event over an accepted one.
function fill(base, feed, routes, stats) {
  const byId = new Map();
  for (const id of routes.values()) byId.set(id, { busy: [], candidates: [] });
  for (const row of base.programs) if (usefulTitle(row.title)) byId.get(row.id)?.busy.push(row);
  for (const row of feed.programs) byId.get(routes.get(row.id))?.candidates.push(row);
  const added = [];
  for (const [id, { busy, candidates }] of byId) {
    busy.sort((a, b) => a.start - b.start);
    candidates.sort((a, b) => a.start - b.start || a.end - b.end);
    let last = -Infinity, cursor = 0;
    for (let i = 0; i < candidates.length;) {
      const first = i;
      const row = candidates[i++];
      let conflict = false;
      // Decide the entire slot before accepting any title, independent of source order.
      while (i < candidates.length && candidates[i].start === row.start && candidates[i].end === row.end) {
        if (candidates[i++].title !== row.title) conflict = true;
      }
      if (conflict) {
        stats.conflictingPrograms += i - first;
        continue;
      }
      stats.duplicatePrograms += i - first - 1;
      while (cursor < busy.length && busy[cursor].end <= row.start) cursor++;
      if (row.start < last || (cursor < busy.length && busy[cursor].start < row.end)) {
        stats.overlappingPrograms++;
        continue;
      }
      added.push({ ...row, id });
      last = row.end;
    }
  }
  return added;
}

function render(xml, base, aliases, added, stats) {
  const names = new Set([...base.allNames, ...base.channels.keys(), ...base.references,
    ...aliases.keys(), ...aliases.values()]);
  if (names.size >= 24000) throw new Limit();
  const channels = [], body = [];
  let cursor = base.open;
  for (const [id, channel] of base.channels) {
    body.push(xml.slice(cursor, channel.start));
    let declaration = xml.slice(channel.start, channel.end);
    const name = aliases.get(id);
    if (name && !channel.names.has(name)) {
      const tag = '<display-name>' + escapeXml(name) + '</display-name>';
      declaration = channel.empty ? declaration.slice(0, -2) + '>' + tag + '</channel>' :
        xml.slice(channel.start, channel.open) + tag + xml.slice(channel.open, channel.end);
      stats.addedMappings++;
    }
    channels.push(declaration);
    cursor = channel.end;
  }
  body.push(xml.slice(cursor, base.close));
  const missing = new Set([...base.references, ...aliases.keys()]);
  for (const id of missing) {
    if (base.channels.has(id)) continue;
    const label = escapeXml(aliases.get(id) || id);
    channels.push('<channel id="' + escapeXml(id) + '"><display-name>' + label + '</display-name></channel>');
    stats.addedMappings++;
  }
  if (channels.length > MAX_STATIONS || added.length + base.programs.length > MAX_PROGRAMS) throw new Limit();
  if (!added.length && !stats.addedMappings) return xml;
  let start = base.empty ? xml.slice(0, base.open - 2) + '>' : xml.slice(0, base.open);
  if (base.dtd) start = start.slice(0, base.dtd[0]) + start.slice(base.dtd[1]);
  const end = base.empty ? '</tv>' + xml.slice(base.open) : xml.slice(base.close);
  let bytes = 0;
  const extra = added.map(p => {
    const row = '<programme channel="' + escapeXml(p.id) + '" start="' + stamp(p.start) +
      '" stop="' + stamp(p.end) + '"><title>' + escapeXml(p.title) + '</title></programme>';
    bytes += Buffer.byteLength(row);
    if (bytes > MAX_FILE) throw new Limit();
    return row;
  });
  return [start, ...channels, body.join('').trim(), ...extra, end].join('\n');
}

function supplementGuide({ baseline, incoming, stations, now = Date.now(), twoDays = false, includeSatellite = false }) {
  if (!Buffer.isBuffer(baseline)) throw new TypeError('Expected baseline Buffer');
  const stats = { baselinePrograms: 0, baselineInvalidPrograms: 0, incomingPrograms: 0, invalidPrograms: 0,
    expiredPrograms: 0, outsidePrograms: 0, stationNames: 0, ambiguousStations: 0, matchedStations: 0,
    duplicatePrograms: 0, conflictingPrograms: 0, overlappingPrograms: 0,
    addedPrograms: 0, addedStations: 0, addedMappings: 0,
    beforeNow: 0, afterNow: 0, outputBytes: baseline.length, invalidInput: 0, oversized: 0 };
  try {
    if (baseline.length > MAX_FILE || incoming?.length > MAX_FILE) throw new Limit();
    check(Buffer.isBuffer(incoming) && Number.isFinite(+now));
    const time = +now;
    const raw = decoder.decode(baseline);
    const base = parse(raw, true, time);
    const feed = parse(decoder.decode(gunzipSync(incoming, { maxOutputLength: MAX_XML })), false, time,
      twoDays ? twoDaysAt(time) : null);
    if (includeSatellite) {
      const seen = new Set(stations.map(row => key(row.name)));
      const extra = [];
      for (const row of feed.programs) {
        const channel = feed.channels.get(row.id);
        const name = channel && satelliteName([...channel.names][0] || '');
        if (name && !seen.has(name)) {
          seen.add(name);
          extra.push({ name });
        }
      }
      stations = stations.concat(extra);
    }
    Object.assign(stats, { baselinePrograms: base.total, baselineInvalidPrograms: base.invalid,
      incomingPrograms: feed.total, invalidPrograms: feed.invalid, expiredPrograms: feed.expired,
      outsidePrograms: feed.outside });
    const { aliases, routes } = matchStations(stations, base, feed, stats);
    const visible = new Set(base.programs.filter(p => p.start <= time && p.end > time && p.title).map(p => p.id));
    stats.beforeNow = stats.afterNow = visible.size;
    if (!feed.programs.some(row => routes.has(row.id))) return { xml: baseline, stats };
    const added = fill(base, feed, routes, stats);
    if (!added.length && !stats.overlappingPrograms) return { xml: baseline, stats };
    const merged = render(raw, base, aliases, added, stats);
    if (merged === raw) return { xml: baseline, stats };
    if (Buffer.byteLength(merged) > MAX_FILE) throw new Limit();
    const xml = Buffer.from(merged);
    for (const row of added) if (row.start <= time) visible.add(row.id);
    Object.assign(stats, { afterNow: visible.size, outputBytes: xml.length, addedPrograms: added.length,
      addedStations: new Set(added.map(p => p.id)).size });
    return { xml, stats };
  } catch (error) {
    stats.addedMappings = 0;
    if (error instanceof Limit || error?.code === 'ERR_BUFFER_TOO_LARGE') stats.oversized = 1;
    else stats.invalidInput = 1;
    return { xml: baseline, stats };
  }
}

// Existing Android snapshots can be valid with programme IDs only. A rebuilt
// XMLTV document gets full cross-reference validation before it is staged.
function validateBaseline(bytes, now) {
  check(Buffer.isBuffer(bytes) && bytes.length <= MAX_FILE);
  const base = parse(decoder.decode(bytes), true, now);
  check(base.programs.length);
  return base.total;
}

module.exports = { supplementGuide, validateBaseline };
