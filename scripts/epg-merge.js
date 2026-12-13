const fs = require('fs');
const path = require('path');
const zlib = require('zlib');
const { normalize, createMatcher } = require('./playlist');
const { validateGuide } = require('./validate');
const { SaxesParser } = require('saxes');

const AUTHOR_NAME = "aook";
const INCLUDE_YESTERDAY = false;
const converter = require('opencc-js').Converter({ from: 't', to: 'cn' });
const AD_KEYWORDS = [
  /由[a-zA-Z0-9\.\/:-_]+提供节目单服务/gi,  // 拦截如 "由https://epg...提供"
  /欢迎使用.*?/gi,
  /关注微信公众号.*?/gi,
  /更多节目请访问.*?/gi
];

const TASKS = [
  { url: "https://epg.aptv.app/xml", ua: "AptvPlayer/1.2.5(iPhone)" },
  { url: "http://exml.51zmt.top:11111/download2.php?f=e.xml.gz", ua: "Mozilla/5.0" },
  { url: "http://epg.51zmt.top:8000/e1.xml.gz", ua: "Mozilla/5.0" },
  { url: "https://epg.cdn.loc.cc/xml", ua: "Mozilla/5.0" },
  { url: "https://itv.sspai.indevs.in/erw.xml.gz", ua: "Mozilla/5.0" },
  { url: "http://47.119.24.76:59093/playback.xml", ua: "Mozilla/5.0" },
  { url: "https://epg.aptv.app/pp.xml.gz", ua: "AptvPlayer/1.2.5(iPhone)" }

];

const TEMPLATE_PATH = path.join(__dirname, 'template.txt');
function initTemplate(template) {
  const templateChannels = new Map();
  const lines = template.split('\n');
  for (let line of lines) {
    line = line.trim();
    if (!line || line.startsWith('#') || line.startsWith('//')) continue;
    const key = normalize(line);
    templateChannels.set(key, line);
  }
  console.log(`成功加载模板，共 ${templateChannels.size} 个目标频道。`);
  return templateChannels;
}

const MINUTE_MS = 60_000;
const BEIJING_OFFSET = 8 * 60;

function beijingDate(timestamp) {
  return new Date(timestamp + BEIJING_OFFSET * MINUTE_MS)
    .toISOString().slice(0, 10).replaceAll('-', '');
}

function getValidDates(now = new Date(), includeYesterday = INCLUDE_YESTERDAY) {
  const dates = new Set();
  for (let i = includeYesterday ? -1 : 0; i <= 1; i++) {
    dates.add(beijingDate(now.getTime() + i * 86_400_000));
  }
  return dates;
}

// 常用 XMLTV 时间格式。没有时区的本地节目源沿用北京时间。
function programmeDate(start) {
  const match = /^(\d{4})(\d{2})(\d{2})(\d{2})(\d{2})(\d{2})?\s*(?:([+-])(\d{2})(\d{2})|(Z|UTC|GMT))?$/i.exec(start.trim());
  if (!match) return null;
  const [, y, m, d, hour, min, sec = '00', sign, zh, zm, utc] = match;
  const time = Date.UTC(+y, +m - 1, +d, +hour, +min, +sec);
  // Date.UTC 会自动滚动无效日期，例如 2 月 30 日。
  const expected = [y, m, d].join('-') + 'T' + [hour, min, sec].join(':');
  if (new Date(time).toISOString().slice(0, 19) !== expected) return null;
  let offset = utc ? 0 : BEIJING_OFFSET;
  if (sign) {
    if (+zh > 23 || +zm > 59) return null;
    offset = (sign === '-' ? -1 : 1) * (+zh * 60 + +zm);
  }
  return beijingDate(time - offset * MINUTE_MS);
}

async function fetchAndDecompress(task) {

  try {
    const res = await fetch(task.url, { headers: { "User-Agent": task.ua }, signal: AbortSignal.timeout(15_000) });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);

    const arrayBuffer = await res.arrayBuffer();
    const buffer = Buffer.from(arrayBuffer);

    if (buffer[0] === 0x1f && buffer[1] === 0x8b) {
      return zlib.gunzipSync(buffer, { maxOutputLength: 128 * 1024 * 1024 }).toString('utf-8');
    } else {
      return buffer.toString('utf-8');
    }
  } catch (err) {
    console.error('EPG source unavailable', err.name);
    return null;
  }
}

function cleanContent(content) {
  let cleaned = content;

  cleaned = converter(cleaned);

  for (const regex of AD_KEYWORDS) {
    cleaned = cleaned.replace(regex, '');
  }
  return cleaned;
}

function escapeXml(value) {
  return value.replaceAll('&', '&amp;').replaceAll('<', '&lt;')
    .replaceAll('>', '&gt;').replaceAll('"', '&quot;');
}

function openTag(name, attributes) {
  const attrs = Object.keys(attributes).sort()
    .map(key => ` ${key}="${escapeXml(attributes[key])}"`).join('');
  return `<${name}${attrs}>`;
}

// 每个源独立解析。只有读完整份 XMLTV 后才会占用对应的频道日期。
// XMLTV 的 channel 在 programme 前。只保存匹配的节目，避免为整份源构造 DOM。
function parseSource(xml, { templateChannels, matchChannel, validDates, fulfilledChannelDates }) {
  const parser = new SaxesParser();
  const idMap = new Map();
  const days = new Set();
  const channels = new Set();
  const programmes = new Set();
  let depth = 0;
  let channelId;
  let displayName;
  let programme;

  parser.on('opentag', ({ name, attributes }) => {
    depth++;
    if (depth === 1 && name !== 'tv') throw new Error('Expected XMLTV root');
    if (depth === 2 && name === 'channel') channelId = attributes.id;
    if (depth === 3 && channelId && name === 'display-name') displayName = '';
    if (depth === 2 && name === 'programme') {
      const key = idMap.get(attributes.channel);
      if (!key || !attributes.start) return;
      const date = programmeDate(attributes.start);
      const day = `${key}_${date}`;
      if (!validDates.has(date) || fulfilledChannelDates.has(day)) return;
      const tag = openTag(name, { ...attributes, channel: templateChannels.get(key) });
      programme = { key, day, tag, body: '', hasTitle: false };
    } else if (programme) {
      if (depth === 3 && name === 'title') programme.inTitle = true;
      programme.body += openTag(name, attributes);
    }
  });

  function text(value) {
    if (displayName !== undefined) displayName += value;
    if (programme) {
      const cleaned = value.trim() ? cleanContent(value) : value;
      if (programme.inTitle && cleaned.trim()) programme.hasTitle = true;
      programme.body += escapeXml(cleaned);
    }
  }
  parser.on('text', text);
  parser.on('cdata', text);
  parser.on('closetag', ({ name }) => {
    if (depth === 3 && displayName !== undefined && name === 'display-name') {
      const key = matchChannel(displayName.trim());
      if (key && !idMap.has(channelId)) idMap.set(channelId, key);
      displayName = undefined;
    }
    if (depth === 2 && name === 'channel') channelId = undefined;
    if (programme && depth > 2) {
      if (depth === 3 && name === 'title') programme.inTitle = false;
      programme.body += `</${name}>`;
    }
    if (depth === 2 && programme) {
      if (programme.hasTitle) {
        const { key, day, tag, body } = programme;
        channels.add(key);
        days.add(day);
        programmes.add(`  ${tag}\n${body.trim()}\n  </programme>`);
      }
      programme = undefined;
    }
    depth--;
  });
  parser.write(xml).close();
  return { channels, days, programmes };
}

async function main({
  now = new Date(),
  load = fetchAndDecompress,
  write = fs.writeFileSync,
  template = fs.readFileSync(TEMPLATE_PATH, 'utf8'),
} = {}) {
  const validDates = getValidDates(now);
  const templateChannels = initTemplate(template);
  const matchChannel = createMatcher(templateChannels, {});
  console.log(`当前允许保留的节目日期:`, Array.from(validDates));

  const fulfilledChannels = new Set();
  const fulfilledChannelDates = new Set();
  const outputChannels = [];
  const outputProgrammes = [];

  const targetFulfillmentCount = templateChannels.size * validDates.size;

  for (const task of TASKS) {
    if (fulfilledChannelDates.size >= targetFulfillmentCount) break;

    let source;
    try {
      const xmlText = await load(task);
      if (!xmlText) continue;
      source = parseSource(xmlText, { templateChannels, matchChannel, validDates, fulfilledChannelDates });
    } catch (error) {
      console.warn('跳过无效节目源', error.name);
      continue;
    }
    for (const key of source.channels) fulfilledChannels.add(key);
    for (const day of source.days) fulfilledChannelDates.add(day);
    for (const item of source.programmes) outputProgrammes.push(item);
    console.log(`提取 ${source.days.size} 组频道日期，共 ${source.programmes.size} 条节目。`);
  }

  for (const matchedKey of fulfilledChannels) {
    const templateName = escapeXml(templateChannels.get(matchedKey));
    outputChannels.push(`  <channel id="${templateName}">\n    <display-name lang="zh">${templateName}</display-name>\n  </channel>`);
  }

  const finalXml = `<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE tv SYSTEM "xmltv.dtd">
<tv generator-info-name="${AUTHOR_NAME}" generator-info-url="https://github.com">
${outputChannels.join('\n')}
${outputProgrammes.join('\n')}
</tv>`;

  if (!outputProgrammes.length) {
    throw new Error('没有有效节目，保留原有 epg.xml。');
  }
  validateGuide(finalXml);
  write('epg.xml', finalXml);

  console.log(`\nEPG 聚合完成！共收录 ${fulfilledChannels.size}/${templateChannels.size} 个频道。`);
  console.log(`生成文件大小: ${(Buffer.byteLength(finalXml) / 1024 / 1024).toFixed(2)} MB`);
}

if (require.main === module) {
  main().catch(error => {
    console.error(error.message);
    process.exitCode = 1;
  });
}

module.exports = { getValidDates, programmeDate, main };
