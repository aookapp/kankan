const { createHash } = require('node:crypto');

const WEEK_MS = 7 * 24 * 60 * 60 * 1000;
const MAX_BYTES = 2 * 1024 * 1024;

// Match Catalog.urlKey exactly for Android streams. WHATWG URL would collapse
// dot segments, escape raw paths and compress IPv6 literals before hashing.
function streamId(url) {
  const parts = /^(https?):\/\/(\[[\da-f:.]+\]|[a-z\d.-]+)(?::(\d+))?(\/[^?#]*)?(\?[^#]*)?$/i.exec(url);
  if (!parts) return null;
  const [, protocol, host, port, path = '/', query = ''] = parts;
  const scheme = protocol.toLowerCase();
  const standard = scheme === 'https' ? 443 : 80;
  const suffix = port && Number(port) !== standard ? ':' + Number(port) : '';
  const key = scheme + '://' + host.toLowerCase() + suffix + path + query;
  return createHash('sha256').update(key).digest('hex');
}

async function readScores(response, now, http) {
  if (!response.ok || !response.body) throw new Error('Report unavailable');
  const chunks = [];
  let bytes = 0;
  for await (const chunk of response.body) {
    bytes += chunk.length;
    if (bytes > MAX_BYTES) throw new Error('Report too large');
    chunks.push(chunk);
  }
  const { samples } = JSON.parse(Buffer.concat(chunks).toString('utf8'));
  if (!Array.isArray(samples) || samples.length > 2000) throw new Error('Invalid report');
  // Older servers may ignore the query. Never label first-frame data as HTTP.
  if (http && (!samples.length || samples.every(row => Number.isInteger(row?.firstMs) &&
      !('status' in row) && !('responseMs' in row)))) return null;
  const scores = new Map();
  const ids = new Set();
  for (const row of samples) {
    const { id, time, ok, firstMs, status, responseMs, passes, samples: count } = row;
    if (typeof id !== 'string' || !/^[a-f0-9]{64}$/.test(id) || ids.has(id) ||
        !Number.isSafeInteger(time) || typeof ok !== 'boolean' ||
        !Number.isSafeInteger(count) || count < 1 ||
        !Number.isSafeInteger(passes) || passes < Number(ok) || passes > count) {
      throw new Error('Invalid sample');
    }
    if (http) {
      if ('firstMs' in row || 'width' in row || 'height' in row ||
          !Number.isInteger(status) || (status !== 0 && (status < 100 || status > 599)) ||
          ok !== (status === 200 || status === 206) ||
          !Number.isInteger(responseMs) || responseMs < 0 || responseMs > 60000) {
        throw new Error('Invalid HTTP sample');
      }
    } else if ('status' in row || 'responseMs' in row ||
               !Number.isInteger(firstMs) || (ok ? firstMs < 0 || firstMs > 15000 : firstMs !== -1)) {
      throw new Error('Invalid playback sample');
    }
    ids.add(id);
    if (!ok || time > now || now - time >= WEEK_MS) continue;
    const rate = Math.floor((passes + 1) * 100 / (count + 2));
    // One percentage point outweighs the full latency range, within each metric.
    const ceiling = http ? 60000 : 15000;
    const latency = http ? responseMs : firstMs;
    scores.set(id, 1 + rate * (http ? 60001 : 20000) + ceiling - latency);
  }
  return scores;
}

async function loadHomeQuality(env = process.env, request = fetch, warn = console.warn) {
  const base = env.KANKAN_HOME_URL?.trim();
  const token = env.KANKAN_HOME_READ_TOKEN?.trim();
  if (!base && !token) return new Map();
  try {
    if (!token || !/^https:\/\/[^/?#@\\\s]+\/?$/i.test(base)) throw new Error('Invalid configuration');
    // Both reads share the same deadline and origin. Never retry a rejected token.
    const signal = AbortSignal.timeout(10000);
    const read = path => request(new URL(path, base), {
      method: 'GET',
      redirect: 'error',
      signal,
      cache: 'no-store',
      headers: { Authorization: 'Bearer ' + token, Accept: 'application/json' },
    });
    const response = await read('/v1/quality?metric=http');
    if (response.status !== 404) {
      const scores = await readScores(response, Date.now(), true);
      // All-failed HTTP reports intentionally suppress stale playback successes.
      if (scores !== null) return scores;
    }
    return await readScores(await read('/v1/quality'), Date.now(), false);
  } catch {
    warn('家庭检测记录不可用，沿用原有筛选规则。');
    return new Map();
  }
}

// Apply home results before the eight-candidate limit, never inject server URLs.
function homeCandidates(urls, scores) {
  const candidates = [...urls].map(url => ({ url, score: scores.size ? scores.get(streamId(url)) || 0 : 0 }));
  if (scores.size) candidates.sort((a, b) => b.score - a.score);
  return candidates.slice(0, 8);
}

module.exports = { streamId, loadHomeQuality, homeCandidates };
