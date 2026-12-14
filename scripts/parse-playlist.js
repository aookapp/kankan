const { normalize, createMatcher, isStream, validatePlaylist, parseInfo } = require('./playlist');

function attribute(value = '') {
  return value.replace(/[\u0000-\u001f\u007f]/g, ' ').replaceAll('"', "'").trim();
}

function createPlaylist({ template, aliases = {}, blocklist = [], epgUrl = '' } = {}) {
  const channels = new Map();
  function station(key, name, group) {
    if (!channels.has(key)) channels.set(key, { name, group, urls: new Set(), id: '', logo: '' });
    return channels.get(key);
  }

  let group = '未分类';
  for (const raw of (template || '').split('\n')) {
    const name = raw.trim();
    if (!name || name.startsWith('//')) continue;
    if (name.startsWith('#')) {
      group = attribute(name.slice(1)) || '未分类';
    } else {
      const key = normalize(name);
      if (key) station(key, name, group);
    }
  }
  // Only an explicit template enables fuzzy matching and channel filtering.
  const match = template ? createMatcher(channels, aliases) : null;
  const labels = new Map();
  for (const [name, variants] of Object.entries(aliases)) {
    for (const label of [name, ...variants]) labels.set(normalize(label), name);
  }
  let blocked = 0;
  function add(name, group, url, info) {
    if (!name || !isStream(url)) return false;
    if (blocklist.some(keyword => url.includes(keyword))) {
      blocked++;
      return false;
    }
    const title = attribute(labels.get(normalize(name)) ?? name);
    if (!title) return false;
    const channel = match ? channels.get(match(name)) :
      station(JSON.stringify([group, title]), title, group);
    if (!channel) return false;
    channel.id ||= attribute(info?.id);
    if (isStream(info?.logo) && /^https?:/i.test(info.logo)) channel.logo ||= info.logo;
    channel.urls.add(url);
    return true;
  }

  function ingest(text) {
    let pending;
    let group = '未分类';
    let accepted = 0;
    for (const raw of text.split('\n')) {
      const line = raw.trim();
      if (!line) continue;
      if (/^#EXTM3U\b/i.test(line)) {
        // Do not import the subscription provider's EPG URL or request headers.
        pending = undefined;
      } else if (/^#EXTINF/i.test(line)) {
        pending = parseInfo(line);
      } else if (!line.startsWith('#')) {
        const info = pending;
        pending = undefined;
        if (/^[a-z][\w+.-]*:\/\//i.test(line)) {
          if (info && add(info.name, attribute(info.group) || group, line, info)) accepted++;
          continue;
        }
        const comma = line.indexOf(',');
        if (comma < 1) continue;
        const name = line.slice(0, comma).trim();
        const value = line.slice(comma + 1).trim();
        if (/^#genre#$/i.test(value)) {
          group = attribute(name) || '未分类';
          continue;
        }
        for (const candidate of value.split('#')) {
          if (add(name, group, candidate.split('$', 1)[0].trim())) accepted++;
        }
      }
    }
    return accepted;
  }

  function render(selectUrls = (_, channel) => channel.urls) {
    let output = '#EXTM3U' + (epgUrl ? ' x-tvg-url="' + epgUrl + '"' : '') + '\n';
    const stations = [];
    for (const [key, channel] of channels) {
      const { id, name, group, logo } = channel;
      const urls = [...selectUrls(key, channel)].slice(0, 5);
      if (!urls.length) continue;
      stations.push({ id, name });
      const idAttr = id ? ' tvg-id="' + id + '"' : '';
      const logoAttr = logo ? ' tvg-logo="' + logo + '"' : '';
      for (const url of urls) {
        output += '#EXTINF:-1' + idAttr + ' tvg-name="' + attribute(name) + '" group-title="' +
          group + '"' + logoAttr + ',' + attribute(name) + '\n' + url + '\n';
      }
    }
    return { output, blocked, stations, ...validatePlaylist(output) };
  }

  return { channels, ingest, render };
}

module.exports = { createPlaylist };
