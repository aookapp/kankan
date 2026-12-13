const fs = require('node:fs');
const path = require('node:path');
const { normalize, createMatcher, isStream, validatePlaylist, parseInfo } = require('./playlist');

function createPlaylist({ template, aliases = {}, blocklist = [], epg = '' }) {
  const channels = new Map();
  let group = '未分类';
  for (const raw of template.split('\n')) {
    const name = raw.trim();
    if (!name || name.startsWith('//')) continue;
    if (name.startsWith('#')) {
      group = name.slice(1).trim();
    } else {
      const key = normalize(name);
      if (key) channels.set(key, { name, group, urls: new Set(), id: '', logo: '' });
    }
  }
  const match = createMatcher(channels, aliases);
  const guides = new Set();
  function addGuides(value) {
    for (const url of value.split(',').map(v => v.trim())) {
      if (/^https?:/i.test(url) && isStream(url)) guides.add(url);
    }
  }
  addGuides(epg);
  let blocked = 0;

  function add(channel, url, info) {
    if (!channel || !isStream(url)) return;
    if (blocklist.some(keyword => url.includes(keyword))) {
      blocked++;
      return;
    }
    // Invalid, unmatched and blocked entries cannot supply channel metadata.
    channel.id ||= info?.id || '';
    channel.logo ||= info?.logo || '';
    channel.urls.add(url);
  }

  function ingest(text) {
    let pending;
    for (const raw of text.split('\n')) {
      const line = raw.trim();
      if (!line) continue;
      if (/^#EXTM3U\b/i.test(line)) {
        pending = undefined;
        addGuides(line.match(/\sx-tvg-url="([^"]+)"/i)?.[1] || '');
      } else if (/^#EXTINF/i.test(line)) {
        pending = parseInfo(line);
      } else if (!line.startsWith('#')) {
        // A record ends at the first data line, including malformed or TXT rows.
        const info = pending;
        pending = undefined;
        if (/^[a-z][\w+.-]*:\/\//i.test(line)) {
          if (info) add(channels.get(match(info.name)), line, info);
          continue;
        }
        const comma = line.indexOf(',');
        if (comma < 1) continue;
        const channel = channels.get(match(line.slice(0, comma)));
        if (!channel) continue;
        for (const candidate of line.slice(comma + 1).split('#')) {
          add(channel, candidate.split('$', 1)[0].trim());
        }
      }
    }
  }

  function render(selectUrls = (_, channel) => channel.urls) {
    const guide = guides.values().next().value;
    const now = new Date().toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai' });
    let output = '#EXTM3U' + (guide ? ' x-tvg-url="' + guide + '"' : '') +
      '\n# 自动更新时间: ' + now + '\n';
    for (const [key, channel] of channels) {
      const { id, name, group, logo } = channel;
      const idAttr = id ? ' tvg-id="' + id + '"' : '';
      const logoAttr = logo ? ' tvg-logo="' + logo + '"' : '';
      for (const url of [...selectUrls(key, channel)].slice(0, 5)) {
        output += '#EXTINF:-1' + idAttr + ' tvg-name="' + name + '" group-title="' +
          group + '"' + logoAttr + ',' + name + '\n' + url + '\n';
      }
    }
    return { output, blocked, guides: guides.size, ...validatePlaylist(output) };
  }

  return { channels, ingest, render };
}

function configuredPlaylist(epg) {
  return createPlaylist({
    template: fs.readFileSync(path.join(__dirname, 'template.txt'), 'utf8'),
    aliases: require('./alias'),
    blocklist: require('./blocklist'),
    epg,
  });
}

async function loadSource(task, index) {
  try {
    if (task.local) {
      const local = path.join(__dirname, task.url);
      return fs.readFileSync(fs.existsSync(local) ? local : path.join(__dirname, '..', task.url), 'utf8');
    }
    const res = await fetch(task.url, {
      signal: AbortSignal.timeout(15000),
      headers: { 'User-Agent': task.ua },
    });
    if (!res.ok) throw new Error('HTTP ' + res.status);
    return await res.text();
  } catch (error) {
    // Avoid logging private query strings from user-supplied source URLs.
    console.error('来源 ' + (index + 1) + ' 读取失败', /^HTTP \d+$/.test(error.message) ? error.message : error.name);
    return '';
  }
}

module.exports = { createPlaylist, configuredPlaylist, loadSource };
