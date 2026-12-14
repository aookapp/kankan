const { createHash } = require('node:crypto');
const { isIP } = require('node:net');
const { parseInfo } = require('./playlist');
const { streamId } = require('./home-quality');

const classes = ['local', 'national', 'migu', 'other'];
const categories = () => Object.fromEntries(classes.map(key => [key, 0]));
const nameKey = text => text.normalize('NFKC').toLowerCase().replace(/[\s_-]+/g, '');
const satellites = new Set(('北京 天津 河北 山西 内蒙古 辽宁 吉林 黑龙江 上海 江苏 浙江 安徽 福建 江西 山东 ' +
  '河南 湖北 湖南 广东 广西 海南 重庆 四川 贵州 云南 西藏 陕西 甘肃 青海 宁夏 新疆 台湾 香港 澳门 ' +
  '东方 东南 深圳 厦门 三沙 康巴 兵团 大湾区').split(' ').map(title => title + '卫视'));
const cctvLabels = new Map('综合 财经 综艺 中文国际 体育 电影 国防军事 电视剧 纪录 科教 戏曲 社会与法 新闻 少儿 音乐 奥林匹克 农业农村'
  .split(' ').map((title, i) => ['cctv' + (i + 1) + title, 'cctv' + (i + 1)]));
cctvLabels.set('cctv5+体育赛事', 'cctv5+');
const attribute = /(?:^|\s)(?:(?:http-)?(?:referr?er|user-agent|cookie|origin|authorization|headers?)|inputstream[\w.]*)\s*=/i;

// Do not use fuzzy name prefixes. A provincial station and another region's
// identically named news channel are not interchangeable.
function stationKey(info) {
  const exact = nameKey(info.name);
  const name = exact.replace(/plus/g, '+').replace(/(?:高清|标清|fhd|hd|sd)$/, '');
  if (/^cctv(?:[1-9]|1[0-7]|5\+|4k|8k)$/.test(name) || satellites.has(name)) return name;
  if (cctvLabels.has(name)) return cctvLabels.get(name);
  return JSON.stringify([nameKey(info.group || ''), exact]);
}

function* entries(text) {
  const lines = text.trim().split(/\r\n?|\n/);
  if (!/^#EXTM3U(?:\s|$)/i.test(lines[0]) || lines.some(line => /^#EXT-X-/i.test(line.trim())))
    throw new Error('Expected a multi-station M3U');
  const globalOptions = attribute.test(lines[0]);
  let pending = null, option = false, count = 0;
  for (const raw of lines.slice(1)) {
    const line = raw.trim();
    if (!line) continue;
    if (/^#EXTINF:/i.test(line)) {
      if (pending) throw new Error('Missing station address');
      const info = line.length <= 8192 && parseInfo(line);
      if (!info || info.name.length > 256 || /[\x00-\x1f\x7f]/.test(info.name)) throw new Error('Invalid station');
      pending = { info, line, custom: globalOptions || option || attribute.test(line) };
      option = false;
    } else if (line.startsWith('#')) {
      if (/^#(?:EXTVLCOPT|KODIPROP|EXTHTTP|EXTOPT|HTTP[-:]|EXT-X-|EXTM3U|EXTGRP|EXTINF)/i.test(line)) {
        if (pending) pending.custom = true;
        else option = true;
      }
    } else {
      if (!pending || ++count > 50000) throw new Error('Invalid station count or metadata');
      yield { ...pending, url: line };
      pending = null;
    }
  }
  if (pending || !count) throw new Error('Incomplete playlist');
}

function regionalMatch(directory, route) {
  if (!directory && !route) return () => null;
  const rows = directory?.routes;
  if (!Array.isArray(rows) || rows.length > 102 || !rows.some(r => r.id === route) ||
      !rows.every(r => /^[a-z][a-z0-9_-]{1,31}$/.test(r.id) && /^\d\d$/.test(r.region) &&
        ['mobile', 'telecom', 'unicom'].includes(r.carrier)) || new Set(rows.map(r => r.id)).size !== rows.length ||
      !Array.isArray(directory.origins) || directory.origins.length > 512 ||
      !directory.origins.every(s => /^[a-f0-9]{64}$/.test(s))) throw new Error('Invalid regional directory');
  const digests = new Set(directory.origins), memo = new Map();
  return raw => {
    const match = /^(https?|rtsp):\/\/([a-z0-9.-]+|\[[a-f0-9:]+\])(?::([1-9]\d{0,4}))?(?:[/?]|$)/i.exec(raw);
    const parsed = match && URL.parse(raw);
    if (!parsed || parsed.hostname !== match[2].toLowerCase() || parsed.username || parsed.password) return null;
    const protocol = match[1].toLowerCase();
    const port = match[3] || { http: 80, https: 443, rtsp: 554 }[protocol];
    const origin = protocol + '://' + parsed.hostname + ':' + port;
    if (!memo.has(origin)) {
      if (memo.size >= 10000) throw new Error('Too many distinct origins');
      const matches = rows.filter(r => digests.has(createHash('sha256').update(r.id + '|' + origin).digest('hex')));
      // hn is the legacy Henan Mobile list. All other regional catalogues stay separate.
      const first = matches[0];
      const hn = matches.length === 1 && first.id === route && first.region === '41' && first.carrier === 'mobile';
      memo.set(origin, !first ? null : hn ? 'hn' : 'separate');
    }
    return memo.get(origin);
  };
}

function classify(kind, region) {
  if (kind === 'migu') return 'migu';
  if (kind === 'webview') return 'other';
  if (region) return 'local';
  return kind === 'national' ? 'national' : 'other';
}

// Static triage only. No DNS lookups or media requests and no rewrites of
// queries, signed paths, redirect targets, headers or non-native protocols.
function inspect({ url, custom, info }, kind) {
  if (kind === 'webview' || /^webview:/i.test(url)) return 'webview';
  if (/^(?:javascript|js|data):/i.test(url)) return 'script';
  if (/^(?:\{|\[)/.test(url)) return 'placeholder';
  if (/^(?:github「使用说明」|使用说明|更新时间)$/i.test(info.name)) return 'notice';
  if (custom || /[|$]/.test(url)) return 'options';
  if (!/^https?:\/\//i.test(url)) return 'otherProtocol';
  if (url.length > 8192 || /[\s#<>"\\{}\x00-\x1f\x7f]/.test(url) || !streamId(url)) return 'invalid';
  const link = URL.parse(url);
  if (!link || link.username || link.password || link.port === '0') return 'invalid';
  if (kind === 'migu') return 'mobileOnly';
  // Do not promote numeric endpoints, local names, rewrites or nonstandard ports.
  const host = link.hostname;
  if (isIP(host) || host.startsWith('[') || host.length > 253 || !host.includes('.') ||
      !host.split('.').every(s => /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/.test(s)) ||
      !/\.[a-z][a-z0-9-]+$/.test(host) || /\.(?:localhost|local|lan|home|internal|arpa|onion|test|invalid)$/.test(host))
    return 'restrictedHost';
  if (link.port) return 'customPort';
  if (url.includes('?')) return 'parameters';
  if (url.includes('%') || !/^\/[A-Za-z0-9_./+~-]+$/.test(link.pathname) ||
      /(?:^|\/)(?:\.{1,2}\/|[^/]{80}|[A-Fa-f0-9]{24,}|(?:token|auth|sign|expires?)[-_]?\/)/i.test(url) ||
      /\/(?:redirect|proxy|forward|jump|go|url|relay|https?:)(?:\/|\.|$)/i.test(link.pathname)) return 'dynamic';
  if (!/\.(?:m3u8|flv|ts)$/i.test(link.pathname)) return 'unconfirmedType';
  return link.protocol === 'https:' ? 'https' : 'http';
}

const day = 86400000;
// A scope represents a trusted report for a specific audience. Unscoped
// server probes and community totals cannot be treated as local playback.
function qualityRows(report, now) {
  const map = new Map();
  if (!report) return map;
  const rows = Array.isArray(report) ? report : report.samples;
  if (!Array.isArray(rows) || rows.length > 20000) throw new Error('Expected scoped quality rows');
  for (const row of rows) {
    const { id, time, samples, passes, ok, responseMs, status, firstMs } = row;
    const http = Number.isInteger(status);
    if (typeof id !== 'string' || !/^[a-f0-9]{64}$/.test(id) || map.has(id) ||
        ('redirects' in row && (!Number.isInteger(row.redirects) || row.redirects < 0 || row.redirects > 3)) ||
        !Number.isSafeInteger(time) || !Number.isSafeInteger(samples) || samples < 1 || samples > 10000000 ||
        !Number.isSafeInteger(passes) || typeof ok !== 'boolean' || passes < Number(ok) ||
        passes > samples - Number(!ok) ||
        (http ? 'firstMs' in row || (status !== 0 && (status < 100 || status > 599)) ||
          ok !== [200, 206].includes(status) || !Number.isInteger(responseMs) || responseMs < 0 || responseMs > 60000 :
          'status' in row || 'responseMs' in row || !Number.isInteger(firstMs) ||
          (ok ? firstMs < 0 || firstMs > 15000 : firstMs !== -1))) throw new Error('Invalid quality row');
    const age = now - time;
    const rate = Math.floor((passes + 1) * 100 / (samples + 2));
    const latency = http ? responseMs : firstMs;
    const current = age >= 0 && age < 7 * day;
    const score = !current ? 0 : !ok ? -1 : (http ? 1 : 2) * 10000000 + rate * 60001 + 60000 - latency;
    map.set(id, { score, hops: current ? row.redirects : undefined, reliable: current && age < day && ok && samples >= 5 && passes * 10 >= samples * 9,
      grade: !current ? 'unknown' : !ok ? 'failed' : http ? 'reachable' : 'played' });
  }
  return map;
}

function verifiedMedia(rows = [], now) {
  const map = new Map();
  if (!Array.isArray(rows) || rows.length > 20000) throw new Error('Expected media checks');
  for (const { id, station, time, chain, media, scope } of rows) {
    if (typeof id !== 'string' || !/^[a-f0-9]{64}$/.test(id) || map.has(id) ||
        typeof station !== 'string' || !station.trim() || station.length > 256 ||
        !Number.isSafeInteger(time) || !Array.isArray(chain) || chain.length < 1 || chain.length > 16 ||
        !chain.every(Number.isInteger)) throw new Error('Invalid media check');
    const verified = now >= time && now - time < day && ['hls', 'flv', 'ts'].includes(media) &&
      chain.length <= 4 && [200, 206].includes(chain.at(-1)) &&
      chain.slice(0, -1).every(status => [301, 302, 303, 307, 308].includes(status));
    map.set(id, { verified, station, media, scope, hops: chain.length - 1 });
  }
  return map;
}

module.exports = { classes, categories, entries, stationKey, regionalMatch, classify, inspect, qualityRows, verifiedMedia };
