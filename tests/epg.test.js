const { test } = require('node:test');
const assert = require('node:assert/strict');
const { getValidDates, programmeDate, mergeGuide } = require('../scripts/epg-merge');

async function main({ now, template, load, write }) {
  const epg = Array.from({ length: 4 }, (_, i) => ({ url: 'https://example.org/' + i, optional: true }));
  const xml = await mergeGuide({ epg, template, epgWindow: 'current' }, [{ name: template }], {
    now, request: async () => new Response(await load()), warn() {},
  });
  write('epg.xml', xml);
}

const now = new Date('2026-12-31T16:00:00Z');

test('Beijing midnight changes the date window across New Year', () => {
  assert.deepEqual([...getValidDates(new Date(+now - 1))], ['20261231', '20270101']);
  assert.deepEqual([...getValidDates(now, true)], ['20261231', '20270101', '20270102']);
});

test('programme dates use Beijing time and reject invalid calendar values', () => {
  assert.equal(programmeDate('20261231160000 +0000'), '20270101');
  assert.equal(programmeDate('20261231150000 -0500'), '20270101');
  assert.equal(programmeDate('20270101003000 +0900'), '20261231');
  assert.equal(programmeDate('20261231160000'), '20261231');
  assert.equal(programmeDate('20260230000000 +0800'), null);
  assert.equal(programmeDate('20260101070000 +0861'), null);
});

function feed(start, title) {
  return '<tv><channel id="x"><display-name>CCTV-1 FHD</display-name></channel>' +
    '<programme channel="x" start="' + start + '"><title>' + title + '</title></programme></tv>';
}

test('first valid source wins per Beijing channel-day, later days can be filled', async () => {
  const sources = [
    null,
    feed('20261231160000 +0000', 'first'),
    feed('20270101030000 +0800', 'duplicate'),
    feed('20270102010000 +0800', 'tomorrow'),
  ];
  let output;
  await main({
    now, template: 'CCTV1', load: async () => sources.shift(),
    write: (file, xml) => { assert.equal(file, 'epg.xml'); output = xml; },
  });
  assert.match(output, /channel="CCTV1"/);
  assert.match(output, /first/);
  assert.doesNotMatch(output, /duplicate/);
  assert.match(output, /tomorrow/);
});

test('unavailable, truncated and stale inputs never replace the previous XMLTV file', async () => {
  const sources = [null, feed('20270101010000 +0800', 'broken').slice(0, -5), feed('20260101010000 +0800', 'old')];
  await assert.rejects(main({
    now, template: 'CCTV1', load: async () => sources.shift(),
    write: () => assert.fail('unexpected write'),
  }), /epg\.xml/);
});

test('a malformed document cannot claim a day before a valid fallback', async () => {
  const bad = feed('20270101010000 +0800', 'partial').replace('</tv>', '<broken></tv>');
  const sources = [bad, feed('20270101010000 +0800', ' '), feed('20270101010000 +0800', 'fallback')];
  let result;
  await main({
    now, template: 'CCTV1', load: async () => sources.shift(),
    write: (_, xml) => { result = xml; },
  });
  assert.match(result, /fallback/);
  assert.doesNotMatch(result, /partial/);
});

test('escaped channel IDs, CDATA and nested metadata survive exact programme deduplication', async () => {
  const entry = '<programme start="20270101010000 +0800" channel="a&amp;b">' +
    '<title><![CDATA[A & B < C]]></title><credits><actor role="A &amp; B">Jane</actor></credits></programme>';
  const sources = [
    "<tv><channel id='a&amp;b'><display-name>A &amp; B &quot;HD&quot;</display-name></channel>" +
    entry + entry + entry.replace('Jane', 'John') + '</tv>',
  ];
  let result;
  await main({
    now, template: 'A & B "HD"', load: async () => sources.shift(),
    write: (_, xml) => { result = xml; },
  });
  assert.equal(result.match(/<programme /g).length, 2);
  assert.match(result, /channel="A &amp; B &quot;HD&quot;"/);
  assert.match(result, /<title>A &amp; B &lt; C<\/title>/);
  assert.match(result, /role="A &amp; B">Jane/);
  assert.match(result, /John/);
});
