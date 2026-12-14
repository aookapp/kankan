const normalize = name => name.toLowerCase().replace(/[-_\s]/g, '');

function createMatcher(channels, aliases) {
  // Match the most specific name first (CCTV5+ vs CCTV5, CCTV4K vs CCTV4).
  const keys = [...channels.keys()].sort((a, b) => b.length - a.length);
  const rules = Object.entries(aliases).flatMap(([name, variants]) =>
    [name, ...variants].map(v => [normalize(v), normalize(name)])
  ).filter(([alias, key]) => alias && channels.has(key))
    .sort(([a], [b]) => b.length - a.length);
  return name => {
    const clean = normalize(name);
    if (channels.has(clean)) return clean;
    const simple = clean.replace(/fhd|hd|1080p|1080i|720p|超清|高清/g, '');
    if (channels.has(simple)) return simple;
    for (const [alias, key] of rules) {
      if (clean.includes(alias)) return key;
    }
    return keys.find(key => simple.startsWith(key) &&
      !(/^cctv\d+$/.test(key) && /^\d/.test(simple.slice(key.length)))) ?? null;
  };
}

function isStream(value) {
  if (typeof value !== 'string' || !/^(?:https?|rtmps?|rtsps?):\/\/[^/?#\\]/i.test(value) ||
      /[\s"<>\\\x00-\x1f\x7f]/.test(value)) return false;
  const parsed = URL.parse(value);
  return Boolean(parsed?.hostname && !parsed.username && !parsed.password);
}

// The delimiter is the first unquoted comma, not a comma inside a logo URL or title.
function parseInfo(line) {
  if (!/^#EXTINF:/i.test(line)) return null;
  let quoted = false;
  for (let i = 8; i < line.length; i++) {
    if (line[i] === '"') quoted = !quoted;
    if (quoted || line[i] !== ',') continue;
    const name = line.slice(i + 1).trim();
    if (!name) return null;
    const attrs = line.slice(0, i);
    return {
      name,
      group: attrs.match(/\sgroup-title="([^"]+)"/i)?.[1],
      id: attrs.match(/\stvg-id="([^"]+)"/i)?.[1],
      logo: attrs.match(/\stvg-logo="([^"]+)"/i)?.[1],
    };
  }
  return null;
}

function validatePlaylist(text) {
  const lines = text.split(/\r?\n/).map(line => line.trim()).filter(Boolean);
  if (!/^#EXTM3U(?:\s|$)/.test(lines[0])) throw new Error('Missing #EXTM3U');
  const channels = new Map();
  let count = 0;
  for (let i = 1; i < lines.length; i++) {
    const line = lines[i];
    if (line.startsWith('#') && !line.startsWith('#EXTINF')) continue;
    const info = parseInfo(line);
    if (!info || !isStream(lines[++i])) throw new Error('Invalid playlist entry near line ' + i);
    const key = JSON.stringify([info.group, info.name]);
    const urls = channels.get(key) ?? new Set();
    if (urls.has(lines[i]) || urls.size >= 5) throw new Error('Duplicate or excess URL near line ' + i);
    urls.add(lines[i]);
    channels.set(key, urls);
    count++;
  }
  if (!count) throw new Error('Empty playlist');
  return { channels: channels.size, links: count };
}

module.exports = { parseInfo, normalize, createMatcher, isStream, validatePlaylist };
