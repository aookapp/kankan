'use strict';

const DAY = 86400000;
const OFFSET = 8 * 3600000;
let convert;
function simplify(value) {
  if (!/[\u3400-\u9fff]/u.test(value)) return value;
  convert ||= require('opencc-js').Converter({ from: 't', to: 'cn' });
  return convert(value);
}

function dateKey(ms) {
  return new Date(ms + OFFSET).toISOString().slice(0, 10).replaceAll('-', '');
}

// Intersect the two civil days in Asia/Shanghai. A show already in progress
// at midnight belongs to the new listing until it ends, with its real start.
function twoDaysAt(now) {
  const start = Math.floor((+now + OFFSET) / DAY) * DAY - OFFSET;
  return { start, end: start + 2 * DAY, now: +now };
}
function inWindow(row, window) {
  return !window || (row.start < window.end &&
    (row.start >= window.start || (row.end > window.now && row.start < window.start)));
}
function stamp(time) {
  return new Date(time + OFFSET).toISOString().slice(0, 19).replace(/\D/g, '') + ' +0800';
}

// Use the same offset rules as the Android XMLTV reader.
function timestamp(raw) {
  if (!raw || raw.length > 28) return NaN;
  const match = /^(\d{4})(\d\d)(\d\d)(\d\d)(\d\d)(\d\d)? *(?:(Z|UTC|GMT)|([+-])(\d\d):?(\d\d))?$/i.exec(raw.trim());
  if (!match) return NaN;
  const [, year, month, day, hour, minute, second = '00', utc, sign, oh = '0', om = '0'] = match;
  if (+year < 1970 || +month < 1 || +month > 12 || +day < 1 || +hour > 23 || +minute > 59 ||
      +second > 59 || +oh > 18 || +om > 59 || (+oh === 18 && +om !== 0)) return NaN;
  const ms = Date.UTC(+year, +month - 1, +day, +hour, +minute, +second);
  if (new Date(ms).getUTCDate() !== +day) return NaN;
  const offset = utc ? 0 : sign ? (sign === '-' ? -1 : 1) * (+oh * 60 + +om) : 480;
  return ms - offset * 60000;
}

// Do not erase different stations such as CCTV4K, CCTV5+, or an international edition.
function key(value) {
  let text = simplify(value.normalize('NFKC')).toUpperCase().replace(/[\s_-]+/gu, '');
  text = text.replace(/[(【](4K|8K)[)】]$/u, '$1')
    .replace(/(?:[(【]?(?:超高清|超清|高清|标清|FHD|(?<!U)HD|SD|1080[IP]|720P)[)】]?)+$/u, '')
    .replace(/^(CCTV\d+)PLUS$/, '$1+');
  return text;
}

// Regional subscriptions are loaded by the client, separately from the two
// M3U files. Retain their main satellite schedules without adding any streams.
const SATELLITES = new Set(('北京 天津 上海 重庆 河北 山西 辽宁 吉林 黑龙江 江苏 浙江 安徽 福建 江西 山东 河南 湖北 湖南 广东 海南 四川 贵州 云南 陕西 甘肃 青海 内蒙古 广西 西藏 宁夏 新疆 ' +
  '东方 东南 深圳 厦门 三沙 兵团 康巴 延边 海峡 大湾区 南方 山东教育 农林 陕西农林 安多 黄河 西藏藏语 藏语 蒙语').split(' '));
function satelliteName(value) {
  const text = key(value);
  const m = /^(\p{Script=Han}{2,6})卫视(?:4K|8K)?$/u.exec(text);
  return m && SATELLITES.has(m[1]) ? text : '';
}

function usefulTitle(title) {
  return Boolean(title && title.trim() && !/^(?:(?:频道|頻道)?(?:尚未提供當日節目表|尚未提供当日节目表|暂无节目(?:单|信息)?|暫無節目(?:單|資訊)?|暂无数据|无节目单|无节目信息)|请欣赏.{1,24}精彩节目|no (?:program(?:me)?|information|data)(?: available)?)$/iu.test(title.trim()));
}

module.exports = { DAY, dateKey, twoDaysAt, inWindow, timestamp, stamp, key, satelliteName, simplify, usefulTitle };
