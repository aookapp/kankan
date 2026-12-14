'use strict';

const { test } = require('node:test');
const assert = require('node:assert/strict');
const { reviewSources } = require('../scripts/source-review');
const { renderReport } = require('../scripts/review-report');

const m3u = (...records) => '\ufeff#EXTM3U\r\n' + records.map(([name, path, group = '分组']) =>
  '#EXTINF:-1 group-title="' + group + '",' + name + '\r\nhttps://example.org/' + path + '.m3u8\r\n').join('');
const data = (baseline, feeds = []) => ({ baseline, ...reviewSources({ baseline, feeds }) });
const rows = html => [...html.matchAll(/<tr class="([^"]+)">([\s\S]*?)<\/tr>/g)]
  .map(([, flags, body]) => ({ flags: flags.split(' '), body }));
const metric = (html, title, n) => assert.ok(html.includes('<div>' + title + '<b>' + n + '</b>'), title);

test('report merges exact stations across scopes and counts a shared candidate only once', () => {
  const model = data({
    cn: m3u(['CCTV5+', 'a'], ['示例卫视', 'b']),
    hn: m3u(['CCTV5+', 'a'], ['CCTV5+', 'c'], ['示例卫视', 'b', '分组二'], ['CCTV5', 'd']),
  }, [{ kind: 'other', text: m3u(['CCTV-5PLUS', 'candidate'], ['CCTV-5PLUS', 'candidate']) }]);
  model.inventory.find(row => row.scope === 'hn' && row.position === 2).category = 'local';
  model.inventory.reverse();
  const html = renderReport(model);
  metric(html, '原有频道', 4);
  metric(html, '待核线路', 1);
  metric(html, '单线路频道', 3);
  metric(html, '本批补入线路', 0);
  const list = rows(html);
  assert.equal(list.length, 4);
  assert.equal(list.filter(item => item.flags.includes('shared')).length, 2);
  assert.match(list[1].body, /与 03 同址/);
  assert.match(list[2].body, /与 02 同址/);
  assert.equal(list.filter(item => item.flags.includes('pending')).length, 1);
  assert.match(list[0].body, /CCTV5\+/);
  assert.match(list[0].body, /class="num">2<\/td>/);
  for (const kind of ['全国', '本地', '其他']) assert.ok(list[0].body.includes('data-label="' + kind + '">1<'));
  assert.match(html, /原清单去重后共 4 个地址，其中 1 个对应多个频道/);
  assert.match(html, /重复输入 1 行/);
  assert.doesNotMatch(html, /example\.org|[a-f0-9]{64}/);
});

test('known aliases with different groups stay separate, without multiplying pending counts', () => {
  const model = data({
    cn: m3u(['CCTV1', 'a', '全国']),
    hn: m3u(['CCTV-1', 'b', '本地']),
  }, [{ kind: 'other', text: m3u(['CCTV1', 'c']) }]);
  const html = renderReport(model);
  metric(html, '待核线路', 1);
  assert.equal(rows(html).length, 2);
  assert.ok(rows(html).every(row => !row.flags.includes('pending')));
  assert.match(html, /1 条候选无法唯一定位/);
});

test('rule hits are advisory, and mobile playlists exclude the guide record', () => {
  const model = data({ cn: m3u(['新闻台', 'old']) }, [
    { kind: 'migu', text: m3u(['Github「使用说明」', 'help'], ['体育频道', 'sport']) },
    { kind: 'national', text: m3u(['新闻台', 'new']) },
  ]);
  for (const row of model.inventory) if (row.category === 'national') row.blocked = true;
  model.summary.blocklist = { rules: 10, existingMatches: 1, inputMatches: 1 };
  const html = renderReport(model);
  assert.match(html, /10 条规则/);
  assert.match(html, /原清单命中 1 行，新输入命中 1 行/);
  assert.match(html, /移动咪咕<\/small><b>1 行单列/);
  assert.match(html, /已排除 1 行说明/);
  const [row] = rows(html);
  assert.ok(row.flags.includes('hit'));
  assert.match(row.body, /原清单命中 1 行/);
  assert.match(row.body, /候选命中 1 行/);
  metric(html, '单线路频道', 1);
  metric(html, '待核线路', 1);
  metric(html, '本批补入线路', 0);
});

test('candidates distinguish actual additions, failures and full stations from items awaiting review', () => {
  const model = data({ cn: m3u(['新闻台', 'a'], ['体育台', 'b'], ['娱乐台', 'c']) }, [
    { kind: 'national', text: m3u(['新闻台', 'd'], ['体育台', 'e'], ['娱乐台', 'f']) },
  ]);
  for (const row of model.inventory) {
    if (row.scope) row.grade = ['played', 'reachable', 'failed'][row.position - 1];
    else row.decision = ['added', 'failed', 'full'][row.position - 1];
  }
  model.summary.decision = { added: 1, failed: 1, full: 1 };
  const html = renderReport(model);
  metric(html, '本批补入线路', 1);
  metric(html, '待核线路', 0);
  const list = rows(html);
  assert.ok(list[0].flags.includes('added'));
  assert.match(list[0].body, /有出画记录/);
  assert.match(list[1].body, /HTTP 可达/);
  assert.ok(list[2].flags.includes('failed'));
  assert.match(html, /HTTP 可达不保证能播放/);
  assert.match(html, /没有空位 1 行/);
});

test('guide fallback, Beijing time and unknown data are explicit', () => {
  const model = data({ hn: m3u(['示例台', 'one']) });
  delete model.summary.blocklist;
  const empty = renderReport(model);
  assert.match(empty, /未记录时间/);
  assert.match(empty, /暂无记录/);
  assert.match(empty, /没有提供补充节目单/);
  assert.match(empty, /本批没有对照官方黑名单/);
  model.summary.asOf = '2025-12-31T16:23:00.000Z';
  model.summary.guide = { addedPrograms: 1212, addedStations: 7, beforeNow: 3, afterNow: 8 };
  const report = renderReport(model);
  assert.match(report, /2026-01-01 00:23 北京时间/);
  assert.match(report, /补入 1,212 档/);
  assert.match(report, /本批补充 7 台/);
  for (const field of ['invalidInput', 'oversized']) {
    model.summary.guide = { [field]: 1 };
    assert.match(renderReport(model), /沿用原表/);
  }
});

test('HTML renders no credentials or upstream text, and filtering requires neither network nor script', () => {
  const malicious = ['<img src=x onerror=alert(1)>', 'https://example.org', 'owner@example.org',
    '12345678912345', '私密账号', 'javascript:one', 'TV-A/private', 'token=SECRET', 'a'.repeat(64), '微信频道'];
  const model = data({ cn: m3u(...malicious.map((title, index) => [title, String(index), 'privateGroup'])) },
    [{ kind: 'other', text: m3u(['untrustedTitle', 'q']) }]);
  model.summary.asOf = '<script>alert(1)</script>';
  model.summary.blocklist = { rules: '<iframe>', inputMatches: 'secretValue' };
  model.summary.guide = { addedPrograms: '<style>body{}</style>' };
  const html = renderReport(model);
  assert.match(html, /<html lang="zh-CN">/);
  assert.match(html, /default-src 'none'/);
  assert.match(html, /@media\(max-width:445px\)/);
  assert.match(html, /id="single"><label for="single"/);
  assert.match(html, /#single:checked~table tbody tr:not\(\.single\)/);
  assert.doesNotMatch(html, /https?:|javascript:|<script|<img|<iframe|<link|url\(|secret|private|untrusted|owner@|alert\(|body\{\}/i);
  assert.ok(rows(html).every(item => item.body.includes('</small>频道 ')));
  for (const item of malicious) assert.ok(!html.includes(item));
  for (const item of model.inventory) assert.ok(!html.includes(item.id));
});

test('a missing, duplicate or stale index cannot generate a reassuring but wrong report', () => {
  const model = data({ cn: m3u(['测试台', 'old']) });
  assert.throws(() => renderReport({ ...model, inventory: [] }), /Incomplete review index/);
  assert.throws(() => renderReport({ ...model, inventory: model.inventory.concat(model.inventory) }), /Mismatched/);
  assert.throws(() => renderReport({ ...model, baseline: { cn: m3u(['测试台', 'changed']) } }), /Mismatched/);
});

test('short programme names in the cartoon group remain readable without relaxing redaction', () => {
  const report = renderReport(data({ cn: m3u(
    ['星光森林', 'a', '动画'], ['星光森林', 'b', '分组'], ['私密账号', 'c', '动画'],
    ['sample.js', 'd', '动画'], ['CCTV-5+', 'e', '央视']) }));
  const list = rows(report);
  assert.match(list[0].body, /星光森林/);
  assert.match(list[1].body, /频道 2/);
  assert.match(list[4].body, /CCTV-5\+/);
  assert.doesNotMatch(report, /私密账号|sample\.js/);
});
