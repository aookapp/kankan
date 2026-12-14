'use strict';

const { entries, classes, categories } = require('./review-catalog');
const { streamId } = require('./home-quality');

const waiting = new Set(['reviewScope', 'needHistory', 'needMedia']);
const candidates = new Set([...waiting, 'full', 'failed', 'added']);
const grade = { played: '有出画记录', reachable: 'HTTP 可达', failed: '检测失败', unknown: '暂无记录' };
const category = { local: '本地', national: '全国', migu: '咪咕', other: '其他' };
const validCount = value => Number.isSafeInteger(value) && value >= 0;
const fmt = value => validCount(value) ? value.toLocaleString('zh-CN') : '—';

function beijingTime(text) {
  const time = typeof text === 'string' && /^\d{4}-\d\d-\d\dT.+(?:Z|[+-]\d\d:\d\d)$/.test(text) ? Date.parse(text) : NaN;
  return Number.isFinite(time) ?
    new Date(time + 8 * 3600000).toISOString().slice(0, 16).replace('T', ' ') + ' 北京时间' : '未记录时间';
}

// Never render an upstream title, group, identifier or address. Existing
// station labels are also untrusted, so only retain common broadcast names.
function stationLabel({ name, group }, index) {
  const clean = name.normalize('NFKC').trim();
  const channel = /^(?:CCTV[- ]?(?:[1-9]|1[0-7])(?:\+|PLUS|K)?|CHC|[48]K)?[\u3400-\u9fff]{0,12}(?:[48]K|HD)?$/i;
  const sensitive = /用户|地址|密钥|帐号|账号|密码|口令|凭据|令牌|验证|联系|手机|微信|邮箱|电话|客服|加群|网址|域名|密令|姓名|身份证|订阅|私密|个人/;
  const fallback = '频道 ' + index;
  if (!clean || sensitive.test(clean)) return fallback;
  // A children's channel may be named for the programme rather than a broadcaster.
  if (group === '动画' && /^(?:[\u3400-\u9fff]{4,8}|[\u3400-\u9fff]{2}A[\u3400-\u9fff])$/.test(clean)) return clean;
  if (channel.test(clean) &&
      (/^CCTV/i.test(clean) || /(?:台|卫视|电影|剧场|频道|卡通|动画|少儿|戏曲|影院|新闻|综合|影视|体育|综艺|财经|科教|广播|音乐|纪实|纪录|教育|电视|法治|生活|都市|文化|国际|高清|家庭|剧|赛事|儿童|戏剧|时尚|地理|游戏)(?:[48]K|HD)?$/i.test(clean))) return clean;
  return fallback;
}

function collect(baseline, inventory) {
  const indexes = new Map(), channels = new Map(), owners = new Map();
  const types = categories();
  const quality = { played: 0, reachable: 0, failed: 0, unknown: 0 };
  for (const scope of ['cn', 'hn']) {
    if (baseline[scope] === undefined) continue;
    let position = 0;
    for (const { info, url } of entries(baseline[scope])) {
      const key = JSON.stringify([info.group, info.name]);
      if (!channels.has(key)) {
        const index = channels.size + 1;
        channels.set(key, { index, name: stationLabel(info, index), ids: new Set(), types: categories(),
          pending: 0, added: 0, blocked: 0, inputHits: 0, peers: new Set(), grades: new Set() });
      }
      const ch = channels.get(key), id = streamId(url);
      if (!id) throw new Error('Unexpected baseline type');
      indexes.set(scope + ':' + (++position), { ch, id });
      ch.ids.add(id);
      if (!owners.has(id)) owners.set(id, new Set());
      owners.get(id).add(ch);
    }
  }
  let inputs = 0, pending = 0, added = 0, ambiguous = 0, mobile = 0, mobileNotes = 0;
  const addressCount = indexes.size;
  const sourceRows = new Map(indexes);
  for (const row of inventory) {
    if (row.scope) {
      const key = row.scope + ':' + row.position;
      const entry = sourceRows.get(key);
      if (!entry || entry.id !== row.id || !classes.includes(row.category)) throw new Error('Mismatched review index');
      sourceRows.delete(key);
      const { ch } = entry;
      types[row.category]++;
      ch.types[row.category]++;
      if (row.blocked === true) ch.blocked++;
      const state = Object.hasOwn(grade, row.grade) ? row.grade : 'unknown';
      quality[state]++;
      ch.grades.add(state);
      continue;
    }
    inputs++;
    if (row.category === 'migu' && row.format === 'mobileOnly') mobile++;
    if (row.category === 'migu' && row.format === 'notice') mobileNotes++;
    if (!candidates.has(row.decision)) continue;
    const action = waiting.has(row.decision) ? 'pending' : row.decision;
    if (action === 'pending') pending++;
    if (action === 'added') added++;
    // One candidate can point to both lists. Assign it only once, and
    // leave genuinely ambiguous cross-list labels out of the station table.
    const targets = new Set();
    for (const scope of ['hn', 'cn']) {
      const hit = indexes.get(scope + ':' + row.matches?.[scope]);
      if (hit) targets.add(hit.ch);
    }
    if (targets.size !== 1) { ambiguous++; continue; }
    const [ch] = targets;
    if (action === 'pending' || action === 'added') ch[action]++;
    if (row.blocked === true) ch.inputHits++;
  }
  if (sourceRows.size) throw new Error('Incomplete review index');
  let conflicts = 0;
  for (const users of owners.values()) {
    if (users.size < 2) continue;
    conflicts++;
    for (const ch of users) {
      for (const peer of users) {
        if (ch.peers.size >= 4) break;
        if (peer !== ch) ch.peers.add(String(peer.index).padStart(2, '0'));
      }
    }
  }
  const stations = [...channels.values()];
  for (const ch of stations) {
    ch.flags = ['all'];
    if (ch.pending) ch.flags.push('pending');
    if (ch.ids.size === 1) ch.flags.push('single');
    if (ch.peers.size) ch.flags.push('shared');
    if (ch.blocked || ch.inputHits) ch.flags.push('hit');
    if (ch.grades.has('failed')) ch.flags.push('failed');
    if (ch.added) ch.flags.push('added');
  }
  return { stations, types, quality, conflicts, distinct: owners.size, addressCount, inputs,
    pending, added, ambiguous, mobile, mobileNotes };
}

function guideText(guide) {
  if (!guide) return ['未配置', '没有提供补充节目单。'];
  if (guide.invalidInput || guide.oversized) return ['沿用原表', '补充节目单无效或过大，原有节目已保留。'];
  return ['补入 ' + fmt(guide.addedPrograms) + ' 档',
    '本批补充 ' + fmt(guide.addedStations) + ' 台。节目单现播覆盖 ' +
    fmt(guide.beforeNow) + ' → ' + fmt(guide.afterNow) + ' 台。'];
}

function ruleText(rules) {
  if (!rules) return ['未配置', '本批没有对照官方黑名单。'];
  return [fmt(rules.rules) + ' 条规则', '原清单命中 ' + fmt(rules.existingMatches) + ' 行，新输入命中 ' +
    fmt(rules.inputMatches) + ' 行。用户开启才会过滤。'];
}

function rowHtml(ch) {
  const badges = [
    ch.ids.size === 1 ? '单线路' : '',
    ch.peers.size ? '与 ' + [...ch.peers].slice(0, 3).join('、') + (ch.peers.size > 3 ? ' 等' : '') + ' 同址' : '',
    ch.blocked ? '原清单命中 ' + ch.blocked + ' 行' : '',
    ch.inputHits ? '候选命中 ' + ch.inputHits + ' 行' : '',
  ].filter(Boolean).map(text => '<span class="badge">' + text + '</span>').join('');
  const state = Object.keys(grade).filter(k => ch.grades.has(k)).map(k => grade[k]).join(' · ');
  const cells = ['local', 'national', 'other'].map(key =>
    '<td data-label="' + category[key] + '">' + fmt(ch.types[key]) + '</td>').join('');
  return `<tr class="${ch.flags.join(' ')}">
    <th scope="row"><small>${String(ch.index).padStart(2, '0')}</small>${ch.name}${badges}</th>
    <td data-label="原有线路" class="num">${fmt(ch.ids.size)}</td>${cells}
    <td data-label="待核" class="${ch.pending ? 'blue' : ''}">${fmt(ch.pending)}</td>
    <td data-label="已补入">${fmt(ch.added)}</td><td data-label="原线路记录" class="state">${state}</td>
  </tr>`;
}

const css = `
*{box-sizing:border-box}
:root{--ink:#152737;--muted:#4c6172;--line:#dce6eb;--blue:#155ead;--accent:#087967}
body{margin:0;background:#f1f5f7;color:var(--ink);font:15px/1.6 system-ui,"Microsoft YaHei",sans-serif;font-variant-numeric:tabular-nums}
main{max-width:1160px;margin:auto;padding:32px 24px}
h1,h2,p{margin:0}h1{font-size:clamp(23px,4vw,30px);letter-spacing:-.02em}h2{font-size:19px}
header{display:flex;justify-content:space-between;align-items:center;flex-wrap:wrap;gap:8px;margin:0 0 20px}
header small,footer,small,.muted{color:var(--muted);font-size:13px}
h1:before{content:"";display:inline-block;vertical-align:0;width:.87em;height:.58em;border:.12em solid var(--accent);border-radius:.23em;margin-right:.45em;box-shadow:0 .29em 0 -.21em var(--accent)}
section,article{background:#fff;border:1px solid var(--line);border-radius:20px}
section{padding:23px}.grid{display:grid;gap:12px;grid-template-columns:repeat(3,minmax(0,1fr));margin:14px 0}
.hero{background:#122f41;color:#fff;border:0;padding:26px}.hero small{color:#c9dce8}
.numbers{display:grid;grid-template-columns:repeat(4,1fr);gap:18px}
.numbers b{display:block;font-weight:600;font-size:clamp(30px,5vw,42px);line-height:1.28}
.numbers div:first-child b{color:#84edde}
.track{height:9px;display:flex;gap:2px;overflow:hidden;border-radius:5px;margin:24px 0 10px}
.key{display:flex;flex-wrap:wrap;gap:8px 20px;font-size:14px}
.key span:before{content:"";display:inline-block;width:10px;height:10px;border-radius:50%;background:var(--paint);margin-right:6px}
.local{--paint:#73e3ce}.national{--paint:#8cbdfa}.other{--paint:#e5ce92}.migu{--paint:#c8b6ff}
.track span{background:var(--paint)}.hero p{font-size:13px;color:#c9dce8;margin-top:10px}
article{padding:18px 20px}article p,.hint p{font-size:14px;color:var(--muted);margin-top:5px}
article b{display:block;font-size:21px;margin-top:2px}
.hint{margin-bottom:14px;padding:16px 22px;background:#e8f5f3;border-color:#beded9}
.hint p{color:#234a4b}.hint b{color:#0b6055}
input{position:absolute;opacity:0;width:1px;height:1px}
label{display:inline-block;cursor:pointer;margin:6px 5px 0 0;padding:9px 13px;background:#eef3f7;border-radius:12px;color:#334c60;font-weight:500;font-size:14px}
input:checked+label{color:white;background:var(--blue)}
input:focus-visible+label{outline:3px solid #dd8325;outline-offset:2px}
#pending:checked~table tbody tr:not(.pending),#single:checked~table tbody tr:not(.single),#shared:checked~table tbody tr:not(.shared),
#hit:checked~table tbody tr:not(.hit),#failed:checked~table tbody tr:not(.failed),#added:checked~table tbody tr:not(.added){display:none}
table{border-collapse:collapse;width:100%;margin-top:14px;text-align:right}
th,td{padding:11px 9px;border-bottom:1px solid #e7eff3;font-size:14px}
tr:hover{background:#f6f9fb}
thead th{background:#f2f6f8;color:var(--muted);font-weight:600;white-space:nowrap}
th:first-child{text-align:left}th small{display:inline-block;margin-right:12px;min-width:22px;font-weight:400}
.badge{display:inline-block;border-radius:6px;font-size:12px;color:#824211;background:#fff1dd;padding:1px 6px;margin-left:6px;font-weight:500}
.num,.blue{font-weight:700}.blue{color:var(--blue)}.state{color:var(--muted);font-size:13px;max-width:190px}
.note{margin-top:4px;margin-bottom:8px}
details{margin-top:13px;font-size:14px}summary{cursor:pointer;color:var(--blue);font-weight:600;padding:6px 0}
footer{padding:12px 4px}
@media(max-width:820px){
main{padding:18px 12px}.grid{grid-template-columns:1fr;gap:8px}article,section,.hero,.hint{padding:15px 16px;border-radius:16px}
article b{display:inline;margin-left:12px;font-size:17px}article p{font-size:13px}
.numbers{grid-template-columns:1fr 1fr;gap:12px}.track{margin-top:17px}.key{gap:6px 12px}
label{padding:10px 12px}thead{position:absolute;clip-path:inset(50%);width:1px;height:1px;overflow:hidden}
table,tbody{display:block}tbody tr{display:grid;grid-template-columns:repeat(6,minmax(0,1fr));text-align:left;padding:12px 0;gap:8px 4px;border-top:1px solid var(--line)}
td,th{padding:0;border:0;text-align:center}th,.state{grid-column:1/-1;max-width:100%;text-align:left}th{font-size:16px}
td:before{content:attr(data-label);display:block;font-size:12px;color:var(--muted);font-weight:400}.state:before{display:inline;margin-right:12px}
}
@media(max-width:445px){tbody tr{grid-template-columns:repeat(3,1fr)}.hero small{font-size:12px}.key{font-size:13px}}
@media print{body{background:white}main{padding:0}input,label{display:none}.hero{print-color-adjust:exact}tr,article{break-inside:avoid}}
`;

function renderReport({ summary, inventory, baseline }) {
  const { stations, types, quality, conflicts, distinct, addressCount, inputs,
    pending, added, ambiguous, mobile, mobileNotes } = collect(baseline, inventory);
  const count = key => stations.filter(ch => ch.flags.includes(key)).length;
  const filters = { all: '全部', single: '单线路', pending: '有待核线路', shared: '同址多台',
    hit: '命中规则', failed: '有检测失败', added: '已补入' };
  const selector = Object.entries(filters).map(([key, label]) => {
    const n = count(key);
    return n || key === 'all' ? `<input type="radio" name="filter" id="${key}"${key === 'all' ? ' checked' : ''}><label for="${key}">${label} ${fmt(n)}</label>` : '';
  }).join('');
  const bars = classes.filter(key => types[key]).map(key =>
    `<span class="${key}" style="flex:${types[key]}"></span>`).join('');
  const legend = classes.filter(key => key !== 'migu' || types[key]).map(key =>
    `<span class="${key}">${category[key]} ${fmt(types[key])} 行</span>`).join('');
  const metrics = [
    ['原有频道', stations.length, '原始记录 ' + fmt(addressCount) + ' 行'],
    ['单线路频道', count('single'), '同址多台涉及 ' + fmt(count('shared')) + ' 台'],
    ['待核线路', pending, '已定位到 ' + fmt(count('pending')) + ' 台'],
    ['本批补入线路', added, '保留原清单顺序'],
  ];
  const mobileText = inventory.some(row => row.category === 'migu' && !row.scope)
    ? [fmt(mobile) + ' 行单列', '仅限移动网络，需单独开启。已排除 ' + fmt(mobileNotes) + ' 行说明。']
    : ['未提供', '移动专用清单独立维护。'];
  const boxes = [['移动咪咕', mobileText], ['节目补档', guideText(summary.guide)],
    ['官方黑名单', ruleText(summary.blocklist)]];
  const decisions = summary.decision || {};
  const statuses = { reviewScope: '待核范围', needHistory: '缺少历史记录', needMedia: '待核媒体',
    failed: '检测失败', full: '没有空位', added: '已补入', separate: '单独保留', otherRegion: '其他地区',
    existing: '原有地址', duplicate: '重复输入', conflict: '归属冲突', unmatched: '没有匹配频道' };
  const breakdown = Object.entries(statuses).filter(([k]) => validCount(decisions[k]) && decisions[k] > 0)
    .map(([k, text]) => text + ' ' + fmt(decisions[k]) + ' 行').join(' · ');
  return `<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>看看电视 · 线路体检</title><style>${css}</style></head>
<body><main>
<header><h1>看看电视 · 线路体检</h1><small>离线报告　${beijingTime(summary.asOf)}</small></header>
<section class="hero" aria-label="本批概览">
<div class="numbers">${metrics.map(([title, n, note]) => `<div>${title}<b>${fmt(n)}</b><small>${note}</small></div>`).join('')}</div>
<div class="track" aria-hidden="true">${bars}</div><div class="key">${legend}</div>
<p>原清单去重后共 ${fmt(distinct)} 个地址，其中 ${fmt(conflicts)} 个对应多个频道。待核线路不计入原有线路。</p>
</section>
<div class="grid">${boxes.map(([label, [metric, note]]) =>
    `<article><small>${label}</small><b>${metric}</b><p>${note}</p></article>`).join('')}</div>
<section class="hint"><b>维护建议</b>
<p>${conflicts ? '先核对同址多台的实际节目，避免把同一个地址当成两个台。' : ''}${count('single') ? '优先给单线路频道寻找备用线路。' : ''}用对应地区和运营商的播放记录验证候选，HTTP 可达不保证能播放。</p>
<details><summary>查看新输入的处理结果 · ${fmt(inputs)} 行</summary>
<p>${breakdown || '没有输入记录。'}${ambiguous ? ' 其中 ' + fmt(ambiguous) + ' 条候选无法唯一定位，未计入频道明细。' : ''}</p></details>
</section>
<section><h2>按频道查看</h2>
<p class="muted note">同组同名合并。原有线路按台去重，分类按原清单行数统计。序号仅用于本表。</p>
${selector}
<table aria-label="频道线路明细"><thead><tr><th>频道</th><th>原有线路</th><th>本地</th><th>全国</th><th>其他</th><th>待核</th><th>已补入</th><th>原线路记录</th></tr></thead>
<tbody>${stations.map(rowHtml).join('\n')}</tbody></table>
<footer>${Object.keys(quality).map(k => grade[k] + ' ' + fmt(quality[k]) + ' 行').join(' · ')}。记录仅反映本次输入，缺少记录时无法判断质量。</footer>
</section>
</main></body></html>`;
}

module.exports = { renderReport };
