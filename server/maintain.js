'use strict';

const el = id => document.getElementById(id);
const kinds = { local: '本地', national: '全国', migu: '咪咕', other: '其他', guide: '节目单', webview: '网页' };
const provinces = {
  11: '北京', 12: '天津', 13: '河北', 14: '山西', 15: '内蒙古', 21: '辽宁', 22: '吉林', 23: '黑龙江',
  31: '上海', 32: '江苏', 33: '浙江', 34: '安徽', 35: '福建', 36: '江西', 37: '山东',
  41: '河南', 42: '湖北', 43: '湖南', 44: '广东', 45: '广西', 46: '海南', 50: '重庆', 51: '四川',
  52: '贵州', 53: '云南', 54: '西藏', 61: '陕西', 62: '甘肃', 63: '青海', 64: '宁夏', 65: '新疆',
  71: '台湾', 81: '香港', 82: '澳门',
};
const carriers = { mobile: '移动', telecom: '电信', unicom: '联通', other: '其他' };
const results = { downloaded: '已刷新', local: '本机清单', fallback: '沿用缓存', missing: '未取得' };
const needsReview = result => result === 'fallback' || result === 'missing';
const num = n => Number.isSafeInteger(n) && n >= 0 ? n.toLocaleString('zh-CN') : '—';
const countEnabled = items => items.filter(item => item.enabled).length;
const stamp = value => {
  if (!Number.isSafeInteger(value) || value <= 0 || value > 8640000000000000) return '时间未记录';
  return new Date(value).toLocaleString('zh-CN', { dateStyle: 'medium', timeStyle: 'medium', hour12: false });
};
const nameOf = (item, index) => {
  const label = item.label.trim().normalize('NFKC');
  return label && !/[.@/\\?#=&:%<>\u3002]|[a-z0-9_-]{25}|\d{7}/i.test(label)
    ? label : (kinds[item.kind] || '订阅') + ' ' + (index + 1);
};
const purpose = item => item.usage === 'directory' ? '运营商目录' :
  item.usage === 'review' ? '候选审核' : item.kind === 'guide' ? '节目订阅' : '频道订阅';
function element(tag, text, classes) {
  const node = document.createElement(tag);
  if (text !== undefined) node.textContent = text;
  if (classes) node.className = classes;
  return node;
}
function action(label, handler, description) {
  const node = element('button', label, 'text');
  node.type = 'button';
  node.addEventListener('click', handler);
  if (description) node.setAttribute('aria-label', description);
  return node;
}
function message(text = '', problem = false, retry = false) {
  el('notice').hidden = !text;
  el('notice').classList.toggle('problem', problem);
  el('message').textContent = text;
  el('dismiss').hidden = !state || busy;
  el('reload').hidden = !retry;
}
function showError(id, text = '') {
  el(id).textContent = text;
  el(id).hidden = !text;
}
function metrics(id, data) {
  const children = data.map(([title, value]) => {
    const block = element('div');
    block.append(element('dt', title), element('dd', num(value)));
    return block;
  });
  el(id).replaceChildren(...children);
}
function cell(tr, value, label = '') {
  const td = tr.insertCell();
  if (label) td.dataset.label = label;
  if (value instanceof Node) td.append(value);
  else td.textContent = value;
  return td;
}

let state, draft, busy = false, editing = -1, filter = 'all', confirmAction;
const latest = new Map();
const changed = index => JSON.stringify(draft.items[index]) !== JSON.stringify(state.items[index]);
const rulesChanged = () => JSON.stringify(draft.rules) !== JSON.stringify(state.rules);
const dirty = () => !!(state && (rulesChanged() || draft.items.some((item, i) => changed(i))));
function updateActions() {
  const editingDraft = dirty();
  el('save').disabled = busy || !editingDraft;
  el('preview').disabled = busy || !state;
  el('update-guide').disabled = busy || !state?.items.some(i => i.kind === 'guide' && i.enabled);
  el('discard').hidden = !editingDraft;
  el('discard').disabled = busy;
  el('workspace').inert = busy;
  el('workspace').setAttribute('aria-busy', String(busy));
  const label = el('saved-state');
  label.classList.toggle('changed', editingDraft);
  if (state) label.textContent = editingDraft ? '有未保存的修改' : '已保存 · ' + stamp(state.revision);
  else if (!busy) label.textContent = '暂未读取配置';
}

function renderSnapshot() {
  const last = state.last;
  latest.clear();
  if (last?.revision === state.revision && Array.isArray(last.results)) {
    for (const row of last.results) {
      if (Object.hasOwn(results, row.result)) latest.set(row.id, row.result);
    }
  }
  el('report').hidden = last?.report !== '/report';
  el('copy-folder').hidden = !last?.folder;
  el('copy-proposed').hidden = !last?.proposedFolder;
  el('copy-input').hidden = !last?.inputFolder;
  el('skipped').hidden = !(last?.skipped > 0);
  if (last?.skipped > 0) {
    el('skip-count').textContent = num(last.skipped) + (last.online ? ' 项未能刷新，其中 ' + num(last.cached) +
      ' 项沿用缓存。' : ' 项缺少可用的本机文件。') + '正在使用的订阅未改动。';
    el('inspect').hidden = !state.items.some(item => needsReview(latest.get(item.id)));
  }
  if (last) {
    el('snap-title').textContent = '上次整理';
    el('snap-meta').textContent = stamp(last.time) + (last.rebuild ? ' · 订阅重建候选' : last.online ? ' · 刷新公开来源' : ' · 本机清单') +
      (last.revision === state.revision ? '' : ' · 配置已更新，请重新生成');
    metrics('metrics', [['原有频道', last.stations], ['原清单行数', last.rows], ['候选线路', last.candidates],
      ['补入线路', last.added], ['补入节目', last.programmes], ['黑名单命中', last.blocked]]);
    el('metrics').lastElementChild.title = '新输入中命中官方黑名单的行数';
  } else {
    el('snap-title').textContent = '已保存的配置';
    el('snap-meta').textContent = '还没有整理报告。点“生成预览”检查清单与规则。';
    metrics('metrics', [['订阅总数', state.items.length], ['已启用', countEnabled(state.items)],
      ['黑名单规则', state.rules.length]]);
  }
}

function renderGuide() {
  const guide = state.guide;
  const enabled = state.items.some(i => i.kind === 'guide' && i.enabled);
  el('guide-time').textContent = guide ? stamp(guide.time) +
    (guide.revision === state.revision ? '' : ' · 配置已更改') : '';
  el('copy-guide').hidden = el('guide-location').hidden = !guide?.folder;
  el('guide-folder').textContent = guide?.folder || '';
  const summary = [];
  if (guide) {
    summary.push(num(guide.channels) + ' 个频道', num(guide.programmes) + ' 档节目',
      '更新时在播 ' + num(guide.nowPlaying) + ' 台');
    if (Number.isSafeInteger(guide.tomorrow)) summary.push('次日有节目 ' + num(guide.tomorrow) + ' 台');
    summary.push('采用 ' + num(guide.used) + ' 个来源');
    if (guide.cached) summary.push('沿用缓存 ' + num(guide.cached) + ' 项');
    if (guide.skipped) summary.push('跳过 ' + num(guide.skipped) + ' 项');
  }
  if (!enabled) summary.push('请在订阅列表中添加或启用节目单并保存。');
  else if (!guide) summary.push('只更新已启用的节目单，保留原播放列表。');
  el('guide-summary').textContent = summary.join(' · ');
}

function renderSources() {
  const query = el('query').value.trim().toLowerCase();
  const selected = el('enabled-filter').value;
  const table = el('sources');
  const fragment = document.createDocumentFragment();
  let total = 0;
  draft.items.forEach((item, index) => {
    const title = nameOf(item, index);
    const result = latest.get(item.id);
    if ((filter !== 'all' && filter !== item.kind) ||
        (selected === 'enabled' && !item.enabled) || (selected === 'disabled' && item.enabled) ||
        (selected === 'review' && !needsReview(result)) ||
        (selected === 'changed' && !changed(index)) ||
        ![title, purpose(item), kinds[item.kind]].join(' ').toLowerCase().includes(query)) return;
    total++;
    const tr = element('tr', undefined, item.enabled ? '' : 'off');
    const th = element('th');
    th.scope = 'row';
    th.append(element('span', String(index + 1).padStart(2, '0'), 'ordinal'), title);
    if (changed(index)) th.append(element('span', item.id ? '已修改' : '新增', 'badge'));
    tr.append(th);
    cell(tr, element('span', kinds[item.kind], 'tag ' + item.kind));
    const use = cell(tr, purpose(item));
    if (result) use.append(element('small', '上次 · ' + results[result], needsReview(result) ? 'outdated' : 'updated'));
    const label = element('label', undefined, 'switch');
    const toggle = element('input');
    toggle.type = 'checkbox';
    toggle.id = 'flag-' + index;
    toggle.checked = item.enabled;
    toggle.setAttribute('aria-label', '启用' + title);
    toggle.addEventListener('change', () => {
      item.enabled = toggle.checked;
      renderSources();
      updateActions();
      (el(toggle.id) || el('enabled-filter')).focus({ preventScroll: true });
    });
    label.append(toggle, element('span', item.enabled ? '已启用' : '已停用'));
    cell(tr, label);
    const edit = action('编辑', () => editItem(index), '编辑' + title);
    edit.id = 'edit-' + index;
    cell(tr, edit);
    fragment.append(tr);
  });
  table.replaceChildren(fragment);
  const all = draft.items.length;
  el('item-count').textContent = '共 ' + all + ' 项，已启用 ' + countEnabled(draft.items) +
    ' 项' + (total !== all ? '。当前显示 ' + total + ' 项' : '');
  el('providers').hidden = !total;
  el('no-sources').hidden = total > 0;
  el('clear').hidden = !all;
  el('no-results').textContent = !all ? '暂无订阅。点“新增订阅”添加第一项。' :
    selected === 'review' && !latest.size ? '请为当前版本生成预览后再查看。' : '没有符合条件的订阅。';
}

function setKind(kind) {
  filter = kind;
  for (const button of el('kinds').children)
    button.setAttribute('aria-pressed', String(button.dataset.kind === kind));
  renderSources();
}
function showAll() {
  el('query').value = '';
  el('enabled-filter').value = 'all';
  setKind('all');
}
function renderRules() {
  const rules = draft.rules;
  el('rule-count').textContent = '共 ' + rules.length + ' 条' + (rulesChanged() ? ' · 有未保存的修改' : '');
  const last = state.last;
  if (last && Number.isSafeInteger(last.blocked))
    el('rule-count').textContent += ' · 上次新输入命中 ' + num(last.blocked) + ' 行';
  showError('ignored', state.ignored > 0 ? '有 ' + num(state.ignored) + ' 条旧规则格式不支持，请核对后补充。' : '');
  const groups = [0, 0, 0, 0];
  for (const rule of rules) {
    if (/^https?:\/\//i.test(rule)) groups[3]++;
    else if (/^=?[\d.]+$/.test(rule)) groups[2]++;
    else if (rule.startsWith('=')) groups[1]++;
    else groups[0]++;
  }
  metrics('rule-types', ['域名及子域', '精确域名', 'IP 与网段', '单条线路'].map((label, i) => [label, groups[i]]));
}

function renderQuality() {
  const quality = state.quality;
  const rows = quality?.regions || [];
  el('quality-time').textContent = quality ? '更新于 ' + stamp(quality.generatedAt) : '等待地区汇总';
  el('quality-info').textContent = rows.length ? '按地区和运营商分别统计。评分满分 100 分，HTTP 可达不保证能播放。'
    : '还没有可用的地区质量记录。拿到新的汇总后，点“刷新数据”重新读取。';
  el('region-table').hidden = !rows.length;
  const body = el('regions');
  body.replaceChildren();
  for (const row of rows) {
    const tr = body.insertRow();
    const area = (provinces[row.region] || '未知地区') + ' · ' + (carriers[row.carrier] || '未知运营商');
    tr.append(element('th', area));
    cell(tr, num(row.normal), '正常');
    cell(tr, num(row.cooldown), '冷却中');
    cell(tr, num(row.recovering), '恢复中');
    const score = row.average;
    if (Number.isFinite(score) && score >= 0 && score <= 100) {
      const meter = element('meter');
      meter.max = 100;
      meter.value = score;
      meter.setAttribute('aria-label', area + '平均分');
      cell(tr, meter, '平均分').append(String(Math.round(score * 10) / 10));
    } else cell(tr, '—', '平均分');
  }
}

function renderHistory() {
  const list = state.history;
  el('history-table').hidden = !list.length;
  el('no-history').hidden = !!list.length;
  const body = el('versions');
  body.replaceChildren();
  for (const version of list) {
    const tr = body.insertRow();
    const date = stamp(version.revision);
    tr.append(element('th', date));
    cell(tr, num(version.enabled), '已启用');
    cell(tr, num(version.rules), '黑名单规则');
    if (version.revision === state.revision) cell(tr, '当前版本');
    else cell(tr, action('还原此版', () => confirmChange('还原此版',
      '将本机配置还原到 ' + date + '，启用 ' + num(version.enabled) + ' 项，保留该版本的 ' +
      num(version.rules) + ' 条规则。' + (dirty() ? '这会放弃当前未保存的修改。' : '') + '线上订阅保持不变。',
      '确认还原', () => exchange('restore', { target: version.revision })), '还原 ' + date + ' 的版本'));
  }
}
function render() {
  renderSnapshot();
  renderGuide();
  renderSources();
  renderRules();
  renderQuality();
  renderHistory();
  el('workspace').hidden = false;
}


function confirmChange(title, text, label, callback) {
  confirmAction = callback;
  el('confirm-title').textContent = title;
  el('confirm-message').textContent = text;
  el('confirm-button').textContent = label;
  el('confirm-editor').showModal();
}

function parseAddress(raw) {
  if (!/^https?:\/\/[^/?#\\]/i.test(raw) || /[\s\\?#<>]/.test(raw)) return null;
  try {
    const value = new URL(raw);
    return value.hostname && !value.username && !value.password ? value : null;
  } catch { return null; }
}
function validateAddress(raw, item) {
  const url = parseAddress(raw);
  if (!url || raw.length > 2048 || raw.includes('"')) return '请填写完整的 HTTP 或 HTTPS 地址，不含账号、密码、查询参数或片段，最多 2048 字。';
  if (item.usage === 'directory') {
    const old = parseAddress(item.url);
    if (!old || url.protocol !== 'https:' || url.origin !== old.origin || url.href !== raw ||
        !/^\/[a-z0-9_./-]+\.m3u$/i.test(url.pathname) ||
        url.pathname.split('/').pop() !== old.pathname.split('/').pop()) return '请保持原主机与清单文件名，使用 HTTPS 地址。';
  }
  if (item.usage === 'review') {
    const rawSite = url.host === 'raw.githubusercontent.com';
    if (url.protocol !== 'https:' || url.href !== raw || (!rawSite && !['github.com', 'gitee.com'].includes(url.host)) ||
        !/^\/[\w.-]+\/[\w.-]+\/(?:raw\/)?(?:refs\/heads\/)?(?:master|main)\/(?:[\w.-]+\/)*[\w.-]+$/.test(url.pathname) ||
        rawSite === (url.pathname.split('/')[3] === 'raw') || !(item.kind === 'guide' ? /\.gz$/i : /\.m3u$/i).test(url.pathname))
      return '请使用 GitHub 或 Gitee 的 main 或 master 分支公开原始文件。';
  }
  return '';
}
function blankItem() {
  const kind = el('item-kind').value;
  const usage = kind === 'other' || kind === 'webview' ? 'review' : 'subscription';
  return { id: '', label: '', kind, usage, url: '', enabled: true, optional: true, locked: false };
}
function hintForItem() {
  const item = draft.items[editing]?.id ? draft.items[editing] : blankItem();
  el('edit-meta').textContent = kinds[item.kind] + ' · ' + purpose(item) + (item.optional ? ' · 可选' : ' · 必需');
  let hint = '仅支持不带账号、密码、查询参数或片段的 HTTP(S) 地址。';
  if (item.locked) hint = '该项地址固定，可修改名称或停用。';
  else if (item.usage === 'directory') hint = '使用原主机的 HTTPS 地址，保留原清单文件名。';
  else if (item.usage === 'review') hint = '选择 GitHub 或 Gitee 的 main 或 master 分支公开 ' +
    (item.kind === 'guide' ? '.gz' : '.m3u') + ' 文件。';
  el('url-hint').textContent = hint;
  const origin = state.items[editing]?.url;
  const shared = origin && !item.locked ? state.items.filter(other => other.url === origin).length : 0;
  showError('shared', shared > 1 ? '有 ' + shared + ' 项共用这个地址。保存时会同步更新原先共用地址的项目。' : '');
}
function editItem(index) {
  editing = index;
  const entry = draft.items[index];
  el('edit-title').textContent = entry ? '编辑订阅' : '新增订阅';
  el('new-kind').hidden = !!entry?.id;
  el('item-kind').value = entry?.kind || (['local', 'national', 'other', 'guide', 'webview'].includes(filter) ? filter : 'national');
  el('item-name').value = entry?.label || '';
  el('url-field').hidden = !!entry?.locked;
  el('item-url').disabled = !!entry?.locked;
  el('item-url').value = entry?.locked ? '' : entry?.url || '';
  el('item-enabled').checked = entry?.enabled ?? true;
  el('remove').hidden = !entry || !!entry.id;
  showError('item-error');
  hintForItem();
  el('item-editor').showModal();
}
function applyItem(event) {
  event.preventDefault();
  const entry = draft.items[editing];
  const item = entry?.id ? { ...entry } : blankItem();
  const label = el('item-name').value.trim();
  if (!label || label.length > 36 || /[\\/@?#<>]|:\/\//.test(label)) return showError('item-error', '请填写 1 至 36 字的名称，勿包含地址。');
  item.label = label;
  item.enabled = el('item-enabled').checked;
  if (!item.locked) {
    const url = el('item-url').value.trim();
    const problem = validateAddress(url, item);
    if (problem && (!entry || url !== entry.url)) return showError('item-error', problem);
    item.url = url;
  }
  const index = entry ? editing : draft.items.length;
  if (entry) draft.items[editing] = item;
  else draft.items.push(item);
  el('item-editor').close();
  if (entry) renderSources();
  else showAll();
  updateActions();
  message(dirty() ? '订阅已修改。点“保存修改”后才会写入本机。' : '');
  (el('edit-' + index) || el('query')).focus({ preventScroll: !!entry });
}

function ruleLines() {
  return el('rule-lines').value.split(/\r?\n/).map(value => value.trim()).filter(Boolean);
}
function ruleHint() {
  el('rule-tip').textContent = '已填写 ' + ruleLines().length + ' 条。留空并保存会清空官方黑名单。';
}
function validRule(raw) {
  if (/^https?:\/\//i.test(raw)) return !!parseAddress(raw);
  const text = raw.replace(/^=/, '');
  if (/^[0-9.]+$/.test(text)) {
    const prefix = text.endsWith('.');
    const octets = (prefix ? text.slice(0, -1) : text).split('.');
    return (prefix ? raw === text && [2, 3].includes(octets.length) : octets.length === 4)
      && octets.every(s => /^(?:0|[1-9]\d{0,2})$/.test(s) && +s < 256);
  }
  return text.length <= 253 && /^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z][a-z0-9-]{0,61}[a-z0-9]$/i.test(text);
}
function applyRules(event) {
  event.preventDefault();
  const list = ruleLines();
  if (list.length > 512) return showError('rule-error', '最多保留 512 条规则。');
  const invalid = list.findIndex(raw => !validRule(raw));
  if (invalid >= 0) return showError('rule-error', '第 ' + (invalid + 1) + ' 条规则无效。请按示例填写，不要添加参数。');
  draft.rules = [...new Set(list)];
  el('rule-editor').close();
  renderRules();
  updateActions();
  message(dirty() ? '规则已修改。点“保存修改”后才会写入本机。' : '');
}

function resetDraft() {
  draft = { items: state.items.map(item => ({ ...item })), rules: [...state.rules] };
}
function safeIssue(body) {
  const text = body?.error;
  return typeof text === 'string' && text.length <= 140 && /[\u3400-\u9fff]/.test(text)
    && !/[\\/@=?.]|[a-z0-9_-]{22}|\d{7}/i.test(text) ? text : '操作失败。请检查本机配置和输入文件。';
}
async function exchange(task, body = {}) {
  if (busy) return;
  const read = task === 'state';
  const keep = dirty() && !body.reset && (read || task === 'preview' || task === 'guide');
  busy = true;
  updateActions();
  message({ state: '正在读取本机配置…', save: '正在保存修改…', restore: '正在还原版本…',
    guide: '正在更新节目单，不会连接播放线路…',
    preview: '正在整理清单和节目单，请保留此页面…' }[task]);
  let text = '', problem = false, retry = false;
  try {
    const options = { mode: 'same-origin', credentials: 'same-origin', redirect: 'error', cache: 'no-store' };
    if (!read) {
      options.method = 'POST';
      options.headers = { 'Content-Type': 'application/json', 'X-Kankan-Editor': '1' };
      options.body = JSON.stringify({ revision: state.revision, ...body });
    }
    const response = await fetch('./api/' + task, options);
    const value = await response.json();
    if (response.status !== 200) {
      problem = true;
      retry = response.status === 409 || !state;
      text = safeIssue(value);
      if (dirty()) text += '未保存的修改已保留。';
    } else if (!Array.isArray(value.items) || !Array.isArray(value.rules) || !Array.isArray(value.history)
        || !Number.isSafeInteger(value.revision)) {
      throw new Error('Invalid local data');
    } else if (keep && state.revision !== value.revision) {
      problem = retry = true;
      text = '配置已在其他窗口更新。未保存的修改已保留，请核对后重新读取。';
    } else {
      const initial = !state;
      state = value;
      if (!keep) resetDraft();
      render();
      if (task === 'guide') text = state.guide
        ? '节目单已保存到独立目录，可复制目录查看 epg.xml 和 report.json。播放列表未改动。'
        : '未找到节目单文件，请重新读取。';
      if (task === 'preview') text = '预览已生成。可打开报告查看详情，线上订阅未改动。';
      if (task === 'save') text = '已保存到本机。生成预览后可查看新报告。';
      if (task === 'restore') text = '已还原本机配置。请重新生成预览。';
      if (read && !initial) text = '已重新读取本机记录。';
    }
  } catch {
    problem = retry = true;
    text = '暂时无法读取维护服务。请检查本机维护入口是否正在运行。';
  } finally {
    busy = false;
    updateActions();
    message(text, problem, retry);
  }
}
async function copyDirectory(name) {
  const path = name === 'guide' ? state.guide?.folder : state.last?.[name];
  if (!path) return;
  try {
    await navigator.clipboard.writeText(path);
    message('本机目录已复制。');
  } catch {
    el('folder-title').textContent = {
      folder: '预览目录', inputFolder: '配置目录', proposedFolder: '重建目录', guide: '节目单目录',
    }[name];
    el('output-path').value = path;
    el('location-editor').showModal();
    el('output-path').select();
  }
}

// Update preparation is independent of subscription drafts and never submits
// a file or destination path. Keep per-build notes in this page only.
const editions = { community: '通用版', personal: '自用版', custom: '定制版' };
const notesByBuild = new Map();
let versions = [], updateBusy = false, updateLoaded = false, prepared, versionStatus = '';
function selectedBuild() {
  return versions.find(v => v.packageName === el('update-package').value &&
    String(v.versionCode) === el('update-version').value);
}
function buildKey(v) {
  return [v.packageName, v.versionCode, v.sha256].join(':');
}
function updateReady() {
  const selected = selectedBuild();
  const current = selected && prepared && prepared.key === buildKey(selected) && prepared.notes === el('update-notes').value;
  el('update-ready').hidden = !current;
  el('update-copy-state').textContent = '';
  el('update-status').textContent = current ? '文件已在本机准备好，线上版本未改变。' : versionStatus;
  if (current) {
    el('ready-apk').textContent = prepared.apk;
    el('ready-manifest').textContent = prepared.manifest;
  }
}

function showBuild() {
  const build = selectedBuild();
  if (!build) return;
  const key = buildKey(build);
  el('update-apk').textContent = build.apk;
  el('update-size').textContent = (build.size / 1048576).toFixed(2) + ' MiB · ' + num(build.size) + ' 字节';
  el('update-sdk').textContent = 'Android 6.0 · API ' + build.minSdk;
  el('update-hash').textContent = build.sha256;
  showError('update-private', build.edition === 'personal' ?
    '自用版可能含有私人订阅和服务配置。请仅在受控范围内分发，勿上传到公开站点。' :
    build.edition === 'custom' ? '定制版请核对应用包名、内置内容和分发范围。' : '');
  const notes = notesByBuild.get(key)?.value ?? build.notes;
  el('update-notes').value = notes;
  el('note-length').textContent = notes.length + ' / 500';
  showError('update-error');
  updateReady();
}
function choosePackage(preferred) {
  const options = versions.filter(v => v.packageName === el('update-package').value);
  el('update-version').replaceChildren(...options.map((v, i) =>
    new Option(v.versionName + ' · 版本号 ' + v.versionCode + (i ? '' : ' · 本机最新'), v.versionCode)));
  if (preferred && options.some(v => v.versionCode === preferred)) el('update-version').value = String(preferred);
  showBuild();
}
function showVersions(result) {
  const before = selectedBuild();
  versions = result.versions;
  const packages = new Map(versions.map(v => [v.packageName, v.edition]));
  const select = el('update-package');
  select.replaceChildren(...[...packages].map(([key, edition]) =>
    new Option(edition === 'custom' ? editions[edition] + ' · ' + key : editions[edition], key)));
  el('update-form').hidden = !versions.length;
  el('update-ready').hidden = true;
  showError('update-skipped', result.skipped ? num(result.skipped) +
    ' 个构建目录未通过清单、大小或 SHA-256 检查，已跳过。请重新构建后刷新。' : '');
  versionStatus = !result.configured ? '尚未配置安装包目录。请先关联本机更新目录，其他维护功能仍可使用。' :
    !versions.length ? '当前目录没有可用版本。构建完成后点“刷新版本”。' :
      '找到 ' + packages.size + ' 个应用、' + versions.length + ' 个版本。安装包大小和 SHA-256 与本机清单一致。';
  el('update-status').textContent = versionStatus;
  if (versions.length) {
    const current = before && packages.has(before.packageName);
    select.value = current ? before.packageName :
      (versions.find(v => v.edition === 'community') || versions[0]).packageName;
    choosePackage(current ? before.versionCode : null);
  }
  updateLoaded = true;
}

async function updateRequest(payload) {
  if (updateBusy) return;
  updateBusy = true;
  el('refresh-updates').disabled = true;
  el('update-form').inert = true;
  el('updates').setAttribute('aria-busy', 'true');
  el('update-ready').hidden = true;
  showError('update-error');
  el('update-status').textContent = payload ? '正在核对文件并生成本机发布目录…' : '正在核对已构建版本的文件大小和 SHA-256…';
  try {
    const options = { mode: 'same-origin', credentials: 'same-origin', redirect: 'error', cache: 'no-store' };
    if (payload) {
      options.method = 'POST';
      options.headers = { 'Content-Type': 'application/json', 'X-Kankan-Editor': '1' };
      options.body = JSON.stringify(payload);
    }
    const response = await fetch('./api/updates', options);
    const result = await response.json();
    if (response.status !== 200) {
      el('update-status').textContent = '请检查所选版本后重试。';
      showError('update-error', safeIssue(result));
      if (!payload || response.status === 409) {
        el('update-form').hidden = true;
        updateLoaded = false;
      }
    } else if (!payload) {
      showVersions(result);
    } else {
      const build = selectedBuild();
      if (!build || build.packageName !== result.packageName || build.versionCode !== result.versionCode ||
          build.sha256 !== result.sha256 || result.size !== build.size || build.apk !== result.apk ||
          result.manifest !== build.packageName + '.json' || !result.folder) throw new Error('Version changed');
      const key = buildKey(build);
      notesByBuild.set(key, { value: payload.notes, staged: payload.notes });
      prepared = { ...result, key, notes: payload.notes };
      updateReady();
      el('update-ready').scrollIntoView({ block: 'nearest' });
    }
  } catch {
    el('update-status').textContent = '未能完成本次操作。';
    showError('update-error', '请检查本机维护服务。刷新版本后可重试。');
    if (!payload) el('update-form').hidden = true;
    updateLoaded = false;
  } finally {
    updateBusy = false;
    el('refresh-updates').disabled = false;
    el('update-form').inert = false;
    el('updates').setAttribute('aria-busy', 'false');
  }
}
el('refresh-updates').addEventListener('click', () => updateRequest());
el('update-package').addEventListener('change', () => choosePackage());
el('update-version').addEventListener('change', showBuild);
el('update-notes').addEventListener('input', () => {
  const build = selectedBuild();
  if (!build) return;
  const key = buildKey(build), value = el('update-notes').value;
  const staged = notesByBuild.get(key)?.staged ?? build.notes;
  notesByBuild.set(key, { value, staged });
  el('note-length').textContent = value.length + ' / 500';
  showError('update-error');
  updateReady();
});
el('update-form').addEventListener('submit', event => {
  event.preventDefault();
  const build = selectedBuild();
  if (build && !el('update-form').hidden) {
    const { packageName, versionCode, sha256 } = build;
    updateRequest({ packageName, versionCode, sha256, notes: el('update-notes').value });
  }
});
el('copy-update').addEventListener('click', async () => {
  if (!prepared || el('update-ready').hidden) return;
  const result = el('update-copy-state');
  try {
    await navigator.clipboard.writeText(prepared.folder);
    result.textContent = '已复制本机更新目录，可粘贴到文件管理器中。';
  } catch {
    result.textContent = '复制失败。请允许本机页面使用剪贴板后再试。';
  }
});

function selectArea(updates) {
  document.querySelector('.actions').hidden = updates;
  el('saved-state').hidden = updates;
  el('release-mode').hidden = !updates;
  document.querySelector('.snapshot').hidden = updates;
  el('guide-card').hidden = updates;
  document.querySelector('.explain').hidden = updates;
  if (updates && !updateLoaded) updateRequest();
}

const tabs = Array.from(document.querySelectorAll('[role=tab]'));
for (const [i, tab] of tabs.entries()) {
  tab.addEventListener('click', () => {
    if (!el('notice').classList.contains('problem') && !busy) message();
    for (const other of tabs) {
      const current = tab === other;
      other.setAttribute('aria-selected', String(current));
      other.tabIndex = current ? 0 : -1;
      el(other.getAttribute('aria-controls')).hidden = !current;
    }
    selectArea(tab.id === 'tab-updates');
    if (window.innerWidth <= 760) tab.closest('.tabs').scrollIntoView({ block: 'start' });
  });
  tab.addEventListener('keydown', event => {
    const next = { ArrowLeft: i - 1, ArrowRight: i + 1, Home: 0, End: tabs.length - 1 }[event.key];
    if (!Number.isInteger(next)) return;
    event.preventDefault();
    const to = tabs[(next + tabs.length) % tabs.length];
    to.focus();
    to.click();
  });
}
for (const [value, label] of Object.entries({ all: '全部', ...kinds })) {
  const button = action(label, () => setKind(value));
  button.className = '';
  button.dataset.kind = value;
  button.setAttribute('aria-pressed', String(value === 'all'));
  el('kinds').append(button);
}
for (const node of document.querySelectorAll('[data-close]'))
  node.addEventListener('click', () => node.closest('dialog').close());
el('item-editor').addEventListener('close', () => {
  el('item-form').reset();
  editing = -1;
});
el('rule-editor').addEventListener('close', () => { el('rule-lines').value = ''; });
el('location-editor').addEventListener('close', () => { el('output-path').value = ''; });
el('query').addEventListener('input', renderSources);
el('enabled-filter').addEventListener('change', renderSources);
el('clear').addEventListener('click', showAll);
el('inspect').addEventListener('click', () => {
  el('tab-items').click();
  el('query').value = '';
  el('enabled-filter').value = 'review';
  setKind('all');
  el('items').scrollIntoView({ block: 'start' });
  el('enabled-filter').focus({ preventScroll: true });
});
el('item-name').addEventListener('input', () => showError('item-error'));
el('item-url').addEventListener('input', () => showError('item-error'));
el('rule-lines').addEventListener('input', () => showError('rule-error'));
el('add').addEventListener('click', () => editItem(-1));
el('item-kind').addEventListener('change', hintForItem);
el('item-form').addEventListener('submit', applyItem);
el('remove').addEventListener('click', () => {
  if (editing < 0 || draft.items[editing]?.id) return;
  draft.items.splice(editing, 1);
  el('item-editor').close();
  renderSources();
  updateActions();
  message('已移除尚未保存的新增项。');
});
el('edit-rules').addEventListener('click', () => {
  el('rule-lines').value = draft.rules.join('\n');
  showError('rule-error');
  ruleHint();
  el('rule-editor').showModal();
});
el('rule-lines').addEventListener('input', ruleHint);
el('rule-form').addEventListener('submit', applyRules);
el('copy-guide').addEventListener('click', () => copyDirectory('guide'));
el('update-guide').addEventListener('click', () => {
  if (!dirty()) return exchange('guide');
  confirmChange('使用已保存的节目单订阅？', '本次使用上次保存的配置。页面上的修改会保留，播放列表不变。',
    '更新节目单', () => exchange('guide'));
});
el('preview').addEventListener('click', () => {
  el('preview-form').reset();
  el('preview-draft').hidden = !dirty();
  el('preview-editor').showModal();
});
el('preview-form').addEventListener('submit', event => {
  event.preventDefault();
  const mode = new FormData(event.currentTarget).get('mode');
  el('preview-editor').close();
  exchange('preview', { online: mode !== 'offline', rebuild: mode === 'rebuild' });
});
el('confirm-form').addEventListener('submit', event => {
  event.preventDefault();
  el('confirm-editor').close();
  confirmAction?.();
  confirmAction = null;
});
el('copy-proposed').addEventListener('click', () => copyDirectory('proposedFolder'));
el('copy-folder').addEventListener('click', () => copyDirectory('folder'));
el('copy-input').addEventListener('click', () => copyDirectory('inputFolder'));
el('dismiss').addEventListener('click', () => message());
el('refresh').addEventListener('click', () => exchange('state'));
el('reload').addEventListener('click', () => {
  if (!dirty()) return exchange('state');
  confirmChange('重新读取配置', '将放弃未保存的修改，重新读取已保存版本。', '重新读取', () => exchange('state', { reset: true }));
});
el('discard').addEventListener('click', () => confirmChange('撤销修改', '放弃本页未保存的订阅和规则修改？', '撤销修改', () => {
  resetDraft();
  render();
  updateActions();
  message('已撤销未保存的修改。');
}));
el('save').addEventListener('click', () => {
  if (!dirty()) return;
  const save = () => exchange('save', draft);
  if (state.rules.length && !draft.rules.length)
    confirmChange('清空官方黑名单', '保存后，本机版本中的官方规则将全部清空。个人屏蔽记录不受影响。', '确认保存', save);
  else save();
});
window.addEventListener('beforeunload', event => {
  if (!dirty() && ![...notesByBuild.values()].some(note => note.value !== note.staged)) return;
  event.preventDefault();
  event.returnValue = true;
});
exchange('state');
