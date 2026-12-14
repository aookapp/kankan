'use strict';

const { createHash } = require('node:crypto');
const { isIPv4, isIPv6 } = require('node:net');
const { streamId } = require('./home-quality');

const GROUPS = ['hosts', 'suffixes', 'prefixes', 'streams'];
const FIELDS = ['schema', 'revision', ...GROUPS];
const MAX_RULES = 512;
const MAX_FILE = 64 * 1024;
const DIGEST = /^[a-f0-9]{64}$/;
const DOMAIN = /^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z][a-z0-9-]{0,61}[a-z0-9]$/;

function check(valid) {
  // Never reflect a raw rule or a rejected URL in diagnostics.
  if (!valid) throw new TypeError('Invalid official blocklist');
}

function digest(value) {
  return createHash('sha256').update(value, 'utf8').digest('hex');
}

function domain(host) {
  return host.length <= 253 && DOMAIN.test(host);
}

// Match the raw authority, preserving path spelling and IPv6 spelling for streamId.
// Never resolve a host, infer a protocol or let a URL parser rewrite an address.
function endpoint(value) {
  if (typeof value !== 'string' || value.length > 8192 ||
      /[\s#<>"\\{}|^\x60\p{Cc}\p{Cs}]|%(?![a-fA-F0-9]{2})/u.test(value)) return null;
  const parts = /^https?:\/\/(\[[\da-f:.]+\]|[a-z\d.-]+)(?::(\d+))?(?=[/?]|$)/i.exec(value);
  if (!parts || (parts[2] && (+parts[2] < 1 || +parts[2] > 65535))) return null;
  const host = parts[1].toLowerCase();
  if (!isIPv4(host) && !domain(host) && !(host.startsWith('[') && isIPv6(host.slice(1, -1)))) return null;
  return host;
}

function validateBlocklist(data) {
  check(data && typeof data === 'object' && !Array.isArray(data) &&
    [Object.prototype, null].includes(Object.getPrototypeOf(data)) &&
    Object.keys(data).length === FIELDS.length && FIELDS.every(k => Object.hasOwn(data, k)));
  check(data.schema === 1 && Number.isSafeInteger(data.revision) && data.revision > 0);
  let count = 0;
  for (const group of GROUPS) {
    const values = data[group];
    check(Array.isArray(values) && values.length <= MAX_RULES - count);
    const seen = new Set();
    for (const hash of values) {
      check(typeof hash === 'string' && DIGEST.test(hash) && !seen.has(hash));
      seen.add(hash);
    }
    count += values.length;
  }
  check(Buffer.byteLength(JSON.stringify(data)) <= MAX_FILE);
  return count;
}

function compileBlocklist(rules, revision) {
  check(Array.isArray(rules) && rules.length <= MAX_RULES);
  const entries = { schema: 1, revision, hosts: [], suffixes: [], prefixes: [], streams: [] };
  for (const rule of rules) {
    check(typeof rule === 'string' && rule.length > 0 && rule.length <= 8192);
    if (/^https?:\/\//i.test(rule)) {
      check(!rule.includes('?') && endpoint(rule));
      entries.streams.push(streamId(rule));
      continue;
    }
    check(/^=?[a-zA-Z0-9.-]+$/.test(rule));
    const exact = rule.startsWith('=');
    const host = (exact ? rule.slice(1) : rule).toLowerCase();
    if (!exact && /^(?:\d{1,3}\.){2,3}$/.test(host)) {
      // Pad only for octet validation; the final dot is part of the hash.
      check(isIPv4(host + (host.split('.').length === 3 ? '0.0' : '0')));
      entries.prefixes.push(digest(host));
    } else {
      check(isIPv4(host) || domain(host));
      entries[exact || isIPv4(host) ? 'hosts' : 'suffixes'].push(digest(host));
    }
  }
  for (const group of GROUPS) entries[group] = [...new Set(entries[group])].sort();
  validateBlocklist(entries);
  return entries;
}

function isBlocked(data, url) {
  validateBlocklist(data);
  const host = endpoint(url);
  if (!host) return false;
  if (data.hosts.length && data.hosts.includes(digest(host))) return true;
  if (data.streams.length && !url.includes('?') && data.streams.includes(streamId(url))) return true;
  if (isIPv4(host)) {
    if (!data.prefixes.length) return false;
    const [a, b, c] = host.split('.');
    const prefix = a + '.' + b + '.';
    return data.prefixes.includes(digest(prefix)) || data.prefixes.includes(digest(prefix + c + '.'));
  }
  if (!data.suffixes.length || host.startsWith('[')) return false;
  // Only complete DNS labels qualify, never an arbitrary substring or URL path.
  const labels = host.split('.');
  for (let i = 0; i < labels.length - 1; i++) {
    if (data.suffixes.includes(digest(labels.slice(i).join('.')))) return true;
  }
  return false;
}

module.exports = { compileBlocklist, validateBlocklist, isBlocked };
