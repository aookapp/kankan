const regions = {
  '00': '未知', 11: '北京', 12: '天津', 13: '河北', 14: '山西', 15: '内蒙古',
  21: '辽宁', 22: '吉林', 23: '黑龙江', 31: '上海', 32: '江苏', 33: '浙江',
  34: '安徽', 35: '福建', 36: '江西', 37: '山东', 41: '河南', 42: '湖北',
  43: '湖南', 44: '广东', 45: '广西', 46: '海南', 50: '重庆', 51: '四川',
  52: '贵州', 53: '云南', 54: '西藏', 61: '陕西', 62: '甘肃', 63: '青海',
  64: '宁夏', 65: '新疆', 71: '台湾', 81: '香港', 82: '澳门',
};
const carriers = { mobile: '移动', unicom: '联通', telecom: '电信', other: '其他', unknown: '未知' };
const profiles = { hn: '河南', cn: '全国', all: '本省+全国', custom: '本地导入' };
const el = selector => document.querySelector(selector);
const dateTime = new Intl.DateTimeFormat('zh-CN', { dateStyle: 'medium', timeStyle: 'medium' });
const rate = (passes, count) => count ? (100 * passes / count).toFixed(1) + '%' : '—';

function addRow(body, values) {
  const row = body.insertRow();
  for (const value of values) row.insertCell().textContent = value;
  return row;
}

function renderHome(body, { samples }, http) {
  const action = http ? '请求' : '试播';
  if (!samples.length) return '近 7 天暂无家庭' + action + '记录。';
  if (samples.some(s => http
    ? (!Number.isInteger(s.status) || !Number.isInteger(s.responseMs) || 'firstMs' in s ||
       s.ok !== (s.status === 200 || s.status === 206))
    : (!Number.isInteger(s.firstMs) || 'responseMs' in s))) {
    throw new Error('Unexpected report metric');
  }
  let good = 0, count = 0, passes = 0;
  for (const s of samples) {
    count += s.samples;
    passes += s.passes;
    if (s.ok) good++;
    const details = http
      ? [s.status || '无响应', s.responseMs + ' ms']
      : [s.ok ? s.firstMs + ' ms' : '—', s.ok ? s.width + ' × ' + s.height : '—'];
    const result = http ? (s.ok ? '可达' : '未通过') : (s.ok ? '可播' : '未通过');
    const tr = addRow(body, [s.id.slice(0, 12), result,
      s.passes + ' / ' + s.samples, ...details, dateTime.format(s.time)]);
    tr.cells[1].className = s.ok ? 'good' : 'miss';
  }
  const metrics = [samples.length, good, rate(passes, count)];
  document.querySelectorAll('#home strong').forEach((node, i) => node.textContent = metrics[i]);
  return '共 ' + count + ' 次' + action + '，按最近时间排列。';
}

function renderCommunity(body, { groups }, http) {
  if (!groups.length) return http ? '近 7 天暂无社区请求记录。' : '近 7 天暂无社区试播记录。';
  for (const g of groups) {
    addRow(body, [profiles[g.profile] ?? '未知', regions[g.region] ?? '未知',
      carriers[g.carrier] ?? '未知', g.addresses, g.latestOk,
      g.passes + ' / ' + g.samples, rate(g.passes, g.samples), dateTime.format(g.time)]);
  }
  return '共 ' + groups.length + ' 组。每组按地址去重，最近结果按各地址最后一次记录统计。';
}

async function loadReport(panel, url, token, render, http) {
  const status = panel.querySelector('p');
  const data = panel.querySelector('.data');
  const body = panel.querySelector('tbody');
  data.hidden = true;
  body.replaceChildren();
  status.textContent = '正在读取…';
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), 20000);
  try {
    const res = await fetch(url + (http ? '?metric=http' : ''), {
      headers: { Authorization: 'Bearer ' + token }, redirect: 'error', cache: 'no-store',
      signal: controller.signal,
    });
    if (res.status === 401) {
      status.textContent = '请核对只读令牌。';
      return;
    }
    if (!res.ok) throw Error();
    status.textContent = render(body, await res.json(), http);
    data.hidden = body.rows.length === 0;
  } catch {
    status.textContent = '暂时无法读取，请稍后重试。';
  } finally {
    clearTimeout(timer);
  }
}

const metric = el('#metric');
const headings = [...document.querySelectorAll('[data-playback]')].map(node => [node, node.textContent]);
const httpDescription = el('#description').textContent;
function resetReport() {
  el('main').hidden = true;
  document.querySelectorAll('tbody').forEach(body => body.replaceChildren());
  document.querySelectorAll('#home strong').forEach(node => node.textContent = '');
  const http = metric.value === 'http';
  for (const [node, label] of headings) node.textContent = http ? label : node.dataset.playback;
  el('#description').textContent = http ? httpDescription :
    '最近 7 天的历史试播。首帧时间包含取样和解码。通过率不代表观看人数。';
  el('#state').textContent = '令牌仅用于本次查询。时间按浏览器所在时区显示。';
}
metric.addEventListener('change', resetReport);
resetReport();

el('#query').addEventListener('submit', async event => {
  event.preventDefault();
  const token = el('#key').value.trim();
  el('#key').value = '';
  resetReport();
  const http = metric.value === 'http';
  if (!token) {
    el('#state').textContent = '请输入只读令牌。';
    return;
  }
  metric.disabled = el('button').disabled = true;
  el('#state').textContent = '时间按浏览器所在时区显示。刷新页面可清除显示。';
  el('main').hidden = false;
  try {
    await Promise.all([
      loadReport(el('#home'), '/v1/quality', token, renderHome, http),
      loadReport(el('#community'), '/v1/community', token, renderCommunity, http),
    ]);
  } finally {
    metric.disabled = el('button').disabled = false;
  }
});
