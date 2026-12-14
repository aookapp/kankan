'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const { gzipSync } = require('node:zlib');
const { SaxesParser } = require('saxes');
const { supplementGuide } = require('../scripts/guide-supplement');

const now = Date.parse('2026-12-31T22:15:00+08:00');
const stations = [{ id: 'local', name: '新闻' }];
const prologue = '<?xml version="1.0" encoding="UTF-8"?>\r\n<!DOCTYPE tv SYSTEM "xmltv.dtd">\r\n';
const channel = (id, name) => '<channel id="' + id + '"><display-name>' + name + '</display-name></channel>';
const show = (id, start, stop, title = '节目') =>
  '<programme channel="' + id + '" start="' + start + '" stop="' + stop + '"><title>' + title + '</title></programme>';
const slot = (id, title = '新节目') => show(id, '20261231220000 +0800', '20261231230000 +0800', title);
const source = (shows = slot('x')) => '<tv>' + channel('x', '新闻') + shows + '</tv>';
const baseline = Buffer.from('<tv>' + channel('local', '新闻') + '</tv>');
function run(input, base = baseline, rows = stations) {
  const result = supplementGuide({ baseline: base, incoming: gzipSync(input), stations: rows, now });
  assert.ok(Buffer.isBuffer(result.xml));
  assert.ok(Object.values(result.stats).every(Number.isFinite));
  assert.equal(result.xml.length, result.stats.outputBytes);
  new SaxesParser().write(result.xml.toString()).close();
  return result;
}

test('keeps programme bytes, IDs and ordering and adds only complete gaps', () => {
  const a = show('existing', '20261231230000 +0800', '20261231233000 +0800', '原件 &amp; 备注');
  const b = show('existing', '20261231210000 +0800', '20261231220000 +0800', '<![CDATA[保留<文字>]]>');
  const base = Buffer.from(prologue + '<tv generator-info-name="local">' + a + b + channel('existing', '新闻') + '</tv>');
  const input = prologue + '<tv>' + slot('foreign', '填空') +
    show('foreign', '202612312130', '202612312230', '跨过已结束的旧档') +
    show('foreign', '202612312250', '202612312320', '重叠旧档') +
    show('foreign', '202612312330', '202701010010', '跨午夜') +
    show('foreign', '202612312335', '202701010020', '重叠新档') +
    slot('foreign', '填空') + channel('foreign', '新闻') + '</tv>';
  const { xml, stats } = run(input, base);
  const out = xml.toString();
  assert.equal(stats.addedPrograms, 2);
  assert.equal(stats.addedStations, 1);
  assert.equal(stats.overlappingPrograms, 3);
  assert.equal(stats.duplicatePrograms, 1);
  assert.equal(stats.beforeNow, 0);
  assert.equal(stats.afterNow, 1);
  assert.ok(out.includes(a + b));
  assert.ok(out.indexOf('<channel ') < out.indexOf('<programme '));
  assert.equal((out.match(/channel="existing"/g) || []).length, 4);
  assert.match(out, /填空/);
  assert.match(out, /跨午夜/);
  assert.doesNotMatch(out, /重叠|重复|跨过|channel="foreign"|id="local"/);
  assert.equal(run(input, xml).xml, xml);
});

test('maps a programme-only baseline, reordered declarations and self-closing channels', () => {
  const original = show('local', '20261231230000', '20261231235900', '旧节目');
  for (const base of ['<tv>' + original + '</tv>', '<tv>' + original + '<channel id="local"/></tv>']) {
    const { xml, stats } = run(source(), Buffer.from(base));
    assert.equal(stats.addedMappings, 1);
    assert.equal(stats.addedPrograms, 1);
    assert.ok(xml.toString().includes(original));
    assert.equal(xml.toString().split(channel('local', '新闻')).length, 2);
  }
  assert.equal(run(source(), Buffer.from('<tv/>')).stats.addedPrograms, 1);
});

test('uses display names only, ignoring incompatible IDs and preserving variants', () => {
  const labels = ['CCTV5', 'CCTV5+', 'CCTV5 4K', 'CCTV15'];
  const rows = labels.map((name, i) => ({ id: 's' + i, name }));
  const input = '<tv>' + channel('s0', '另一台') + slot('s0', '不能按来源 ID 对应') +
    channel('one', 'CCTV-5PLUS') + slot('one', '加号版') +
    channel('two', 'CCTV5 4K') + slot('two', '超高清版') +
    channel('three', 'CCTV5') + slot('three', '普通版') + '</tv>';
  const { xml, stats } = run(input, Buffer.from('<tv/>'), rows);
  assert.equal(stats.addedPrograms, 3);
  assert.equal(stats.addedMappings, 4);
  assert.ok(xml.toString().includes(slot('s0', '普通版')));
  assert.ok(xml.toString().includes(slot('s1', '加号版')));
  assert.ok(xml.toString().includes(slot('s2', '超高清版')));
  assert.doesNotMatch(xml.toString(), /不能按|channel="s3"/);
});

test('rejects ambiguous names on either side and a conflicting local channel declaration', () => {
  const duplicate = '<tv>' + channel('x', '新闻') + channel('y', '新闻') + slot('x') + slot('y') + '</tv>';
  assert.equal(run(duplicate).xml, baseline);
  assert.equal(run(source(), baseline, [...stations, { id: 'elsewhere', name: '新闻' }]).xml, baseline);
  assert.equal(run(source(), baseline, [...stations, { id: 'local', name: '另一台' }]).xml, baseline);
  const conflict = Buffer.from('<tv>' + channel('local', '另一台') + '</tv>');
  assert.equal(run(source(), conflict).xml, conflict);
  const multiple = '<tv><channel id="x"><display-name>新闻</display-name><display-name>文艺</display-name></channel>' +
    slot('x') + '</tv>';
  assert.equal(run(multiple, baseline, [...stations, { id: 'other', name: '文艺' }]).xml, baseline);
});

test('prefers a unique exact name over a looser spelling', () => {
  const input = '<tv>' + channel('x', 'CCTV-5') + slot('x', '规范名') +
    channel('y', 'CCTV5') + slot('y', '原名') + '</tv>';
  const { xml } = run(input, Buffer.from('<tv/>'), [{ id: 's1', name: 'CCTV5' }]);
  assert.ok(xml.toString().includes(slot('s1', '原名')));
  assert.doesNotMatch(xml.toString(), /规范名/);
});

test('validates calendar dates and offsets and excludes expired or out-of-range rows', () => {
  const bad = [
    ['20260230000000', '20270101010000'], ['20261231240000', '20270101010000'],
    ['20261231220060', '20270101010000'], ['20261231220000 +0860', '20270101010000'],
    ['20261231220000 -1801', '20270101010000'], ['20261231230000', '20261231220000'],
    ['20261231230000', '20261231220000'], ['20261231230000', ''],
    ['bad', '20270101010000'], ['2026123122', '20270101010000'],
  ];
  const rows = bad.map(([start, end]) => show('x', start, end, '坏数据')).join('') +
    slot('x', '  ') + show('x', '20261231210000', '20261231221500', '已结束') +
    show('x', '20270102221500', '20270102231500', '超出窗口') +
    show('x', '202612311400Z', '202612310730 -0800', '正在播') +
    show('x', '20270101003000 +09:00', '20270101010000 +0800', '明日');
  const { xml, stats } = run(source(rows));
  assert.equal(stats.invalidPrograms, bad.length + 1);
  assert.equal(stats.expiredPrograms, 1);
  assert.equal(stats.outsidePrograms, 1);
  assert.equal(stats.addedPrograms, 2);
  assert.match(xml.toString(), /20261231220000 \+0800" stop="20261231233000 \+0800/);
  assert.match(xml.toString(), /20261231233000 \+0800" stop="20270101010000 \+0800/);
  assert.doesNotMatch(xml.toString(), /坏数据|已结束|超出窗口/);
});

test('drops supplied attributes, icons, urls and extensions and escapes XML exactly once', () => {
  const input = '<tv><channel id="f"><display-name>甲 &amp; 乙</display-name><icon src="ignored"/></channel>' +
    '<programme channel="f" start="202612312200" stop="202612312300" extra="ignored">' +
    '<title><![CDATA[体育 & <比赛> "甲"]]></title><url>ignored</url><misc>ignored</misc></programme></tv>';
  const base = Buffer.from('<?xml version="1.0" encoding="UTF-8"?><tv></tv>');
  const { xml, stats } = run(input, base, [{ id: 'a&"b', name: '甲 & 乙' }]);
  assert.equal(stats.addedPrograms, 1);
  assert.match(xml.toString(), /channel="a&amp;&quot;b"/);
  assert.match(xml.toString(), /体育 &amp; &lt;比赛&gt; &quot;甲&quot;/);
  assert.doesNotMatch(xml.toString(), /ignored|<icon|<url|<misc|&amp;amp;/);
});

test('preserves the original on truncation, unknown entities, malformed gzip or empty/stale input', () => {
  for (const bad of [source().slice(0, -2), source().replace('新节目', '&unknown;'),
    '<!DOCTYPE tv [<!ENTITY custom "expanded">]>' + source(),
    '<!DOCTYPE tv SYSTEM "another.dtd">' + source(), '<root/>', '<tv/>', '', source(slot('x', '  ')),
    source(show('x', '202601010000', '202601010100')), Buffer.from([0xff, 0xfe, 0x01])]) {
    assert.equal(run(bad).xml, baseline);
  }
  const broken = gzipSync(source()).subarray(0, -3);
  assert.equal(supplementGuide({ baseline, incoming: broken, stations, now }).xml, baseline);
  const malformed = Buffer.from('<tv>' + slot('local'));
  assert.equal(supplementGuide({ baseline: malformed, incoming: gzipSync(source()), stations, now }).xml, malformed);
});

test('rejects oversized compressed files, expanded XML and merged output without any partial write', () => {
  const incoming = Buffer.alloc(8 * 1024 * 1024 + 1);
  assert.equal(supplementGuide({ baseline, incoming, stations, now }).stats.oversized, 1);
  const block = gzipSync(Buffer.alloc(1024 * 1024, 32), { level: 1 });
  const expanded = Buffer.concat(Array(65).fill(block));
  const over = supplementGuide({ baseline, incoming: expanded, stations, now });
  assert.equal(over.xml, baseline);
  assert.equal(over.stats.oversized, 1);
  const full = Buffer.from('<tv><!--' + 'a'.repeat(8 * 1024 * 1024 - 20) + '--></tv>');
  const result = run(source(), full);
  assert.equal(result.xml, full);
  assert.equal(result.stats.oversized, 1);
  assert.equal(result.stats.addedPrograms, 0);
  assert.equal(result.stats.addedMappings, 0);
});

test('accepts UTF-8 BOM, fixed DTD, non-ASCII names and leaves unusable legacy rows untouched', () => {
  const bad = show('local', '202612312300', '202612312200', '📰 原节目');
  const legacy = Buffer.from('\uFEFF' + prologue + '<tv>' + bad + '</tv>');
  const { xml, stats } = run('\uFEFF' + prologue + source(), legacy);
  assert.equal(stats.baselineInvalidPrograms, 1);
  assert.equal(stats.addedPrograms, 1);
  assert.ok(xml.toString().includes(bad));
  assert.ok(xml.toString().includes(slot('local')));
  assert.doesNotMatch(xml.toString(), /DOCTYPE/);
});

test('unrelated future schedules cannot make an expired matched station rewrite its programme-only baseline', () => {
  const old = Buffer.from('<tv>' + slot('local', '原节目') + '</tv>');
  const feed = '<tv>' + channel('x', '新闻') + channel('y', '其他') +
    show('x', '202612311000', '202612311100') + slot('y') + '</tv>';
  assert.equal(run(feed, old).xml, old);
});

test('rejects unbounded supplementary stops but preserves legacy intervals and valid overnight gaps', () => {
  const old = show('historic', '202612010000', '202712010000', '原有档期');
  const base = Buffer.from('<tv>' + channel('historic', '保留') + old + '</tv>');
  const input = show('x', '202612312100', '202712312100', '坏结束时间') +
    show('x', '202612312115', '20270101211501', '超过一天一秒') +
    show('x', '202612312200', '202701012200', '全天节目') +
    show('x', '202701012300', '202701020030', '跨午夜') +
    show('x', '202701022100', '202701022215', '恰好截止') +
    show('x', '202701022215', '202701022216', '窗口之后');
  const { xml, stats } = run(source(input), base);
  assert.equal(stats.invalidPrograms, 2);
  assert.equal(stats.baselineInvalidPrograms, 0);
  assert.equal(stats.outsidePrograms, 1);
  assert.equal(stats.addedPrograms, 3);
  assert.ok(xml.toString().includes(old));
  assert.match(xml.toString(), /全天节目/);
  assert.match(xml.toString(), /跨午夜/);
  assert.match(xml.toString(), /恰好截止/);
  assert.doesNotMatch(xml.toString(), /坏结束时间|超过一天|窗口之后/);
  const nearEnd = show('x', '202701022200', '202701022300', '越过窗口');
  assert.equal(run(source(nearEnd)).xml, baseline);
});

test('rejects every title in a conflicted slot and deduplicates exact repeats regardless of order', () => {
  const a = slot('x', '版本甲');
  const b = show('x', '202612311400Z', '202612311500+0000', '版本乙');
  const c = show('x', '202612312215', '202612312245', '有效节目');
  const other = channel('y', '体育') + slot('y', '同档另一台');
  const rows = [...stations, { id: 'sports', name: '体育' }];
  const forward = run(source([a, a, b, c, c, other].join('')), baseline, rows);
  const reverse = run(source([other, c, c, b, a, a].join('')), baseline, rows);
  assert.deepEqual(forward.xml, reverse.xml);
  assert.equal(forward.stats.conflictingPrograms, 3);
  assert.equal(forward.stats.duplicatePrograms, 1);
  assert.equal(forward.stats.addedPrograms, 2);
  assert.equal((forward.xml.toString().match(/有效节目/g) || []).length, 1);
  assert.match(forward.xml.toString(), /同档另一台/);
  assert.doesNotMatch(forward.xml.toString(), /版本甲|版本乙/);
  const blank = Buffer.from('<tv/>');
  assert.equal(run(source(a + b), blank).xml, blank);
});
