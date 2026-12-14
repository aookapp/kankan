const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { collectHistory, renderSvg, outputDirectory, writeChart } = require('../scripts/star-history');
const { SaxesParser } = require('saxes');

const name = 'example/player';
const created = '2026-03-01T07:00:00Z';
const today = Date.parse('2026-03-14T09:00:00Z');
const week = Date.parse('2026-03-01T00:00:00Z') / 1000;
const earlier = { week, total: 1, days: [1, 0, 0, 0, 0, 0, 0] };
const later = { week: week + 604800, total: 2, days: [0, 0, 0, 0, 0, 1, 1] };

function fake(count, pages, meta = {}) {
  const responses = [
    new Response(JSON.stringify({ private: false, visibility: 'public', full_name: name,
      stargazers_count: count, created_at: created, ...meta })),
    ...pages.map((value, i) => value instanceof Response ? value :
      new Response(JSON.stringify(value), { headers: i === pages.length - 1 ? {} :
        { Link: '<https://example.org/not-used>; rel="next"' } })),
  ];
  let calls = 0;
  return { now: today, pause: async () => {}, request: async (url, opts) => {
    assert.equal(opts.credentials, 'omit');
    assert.equal(opts.headers.Authorization, undefined);
    assert.equal(opts.redirect, 'manual');
    const endpoint = 'https://api.github.com/repos/' + name;
    assert.equal(url, calls === 0 ? endpoint : endpoint + '/stargazers/history?per_page=30&page=' + calls);
    return responses[calls++];
  } };
}

function workspace(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'kankan-stars-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const file = path.join(dir, 'stars.svg');
  return { dir, file, read: () => fs.readFileSync(file, 'utf8') };
}

test('uses aggregate calendar days and makes no request for stargazer identities', async () => {
  const result = await collectHistory(name, fake(3, [[later], [earlier]]));
  assert.deepEqual(result.days, [[0,1],[12,1],[13,1]].map(([d,n]) => [week/86400+d,n]));
  const svg = renderSvg(result);
  assert.match(svg, /2026-03-14 累计 3/);
  assert.doesNotMatch(svg, /example\/player|<script|href=|NaN|Infinity/i);
  new SaxesParser().write(svg).close();
});

test('zero and high counts yield valid charts', async () => {
  const item = await collectHistory(name, fake(0, [[]]));
  assert.match(renderSvg(item), /暂无保留/);
  for (const count of [1, 2390, 1000000]) {
    const svg = renderSvg({ start: 2, end: 2, count, days: [[2,count]] });
    assert.doesNotMatch(svg, /NaN|Infinity/);
    new SaxesParser().write(svg).close();
  }
});

test('does not silently publish incomplete, duplicated or inconsistent aggregates', async () => {
  for (const fixture of [
    fake(4, [[later, earlier]]),
    fake(2, [[earlier], [earlier]]),
    fake(3, [[{ ...later, total: 3 }]]),
    fake(2, [[{ ...later, days: [1, 1] }]]),
    fake(0, [new Response('', {status: 429})]),
    fake(0, [[]], { private: true }),
  ]) await assert.rejects(collectHistory(name, fixture));
  await assert.rejects(collectHistory('../player', fake(0, [[]])));
  assert.throws(() => outputDirectory(__dirname));
});

test('an optional previous chart keeps the date only when the daily history agrees', async t => {
  const { dir, file, read } = workspace(t);
  const nextDay = today + 86400000;
  assert.equal(await writeChart([name, dir], fake(3, [[later, earlier]])), 3);
  const previous = read();
  const reference = path.join(dir, 'old.svg');
  fs.writeFileSync(reference, previous.replaceAll('\n', '\r\n'));
  await writeChart([name, dir, reference], { ...fake(3, [[later], [earlier]]), now: nextDay });
  assert.equal(read(), previous);
  await writeChart([name, dir], { ...fake(3, [[later, earlier]]), now: nextDay });
  assert.match(read(), /至 2026-03-15/);
  const corrected = { ...later, days: [0, 0, 0, 0, 1, 0, 1] };
  await writeChart([name, dir, reference], { ...fake(3, [[corrected, earlier]]), now: nextDay });
  assert.match(read(), /至 2026-03-15/);
  assert.match(read(), /2026-03-12 累计 2/);
  assert.doesNotMatch(read(), /2026-03-13 累计 2/);
  const current = read();
  await assert.rejects(writeChart([name, dir, reference], fake(4, [[later, earlier]])), /暂不一致/);
  assert.equal(read(), current);
});

test('first run, zero stars on one day and a later count change', async t => {
  const { dir, file, read } = workspace(t);
  await writeChart([name, dir, file], { ...fake(0, [[]]), now: Date.parse(created) });
  const initial = read();
  assert.match(initial, /2026-03-01，按 GitHub/);
  await writeChart([name, dir, file], fake(0, [[]]));
  assert.equal(read(), initial);
  await writeChart([name, dir, file], fake(1, [[earlier]]));
  assert.match(read(), /至 2026-03-14/);
  assert.match(read(), /当前 1 个/);
});

test('untrusted SVG content and out-of-range periods cannot be reused', async t => {
  const { dir, file, read } = workspace(t);
  const history = await collectHistory(name, fake(1, [[earlier]]));
  const fresh = renderSvg(history);
  const previous = renderSvg({ ...history, end: history.end - 1 });
  for (const text of [
    previous.replace('</svg>', '<script>alert(1)</script></svg>'),
    previous.replace('2026-03-13', '2026-02-31'),
    renderSvg({ ...history, end: history.end + 1 }),
    renderSvg({ ...history, start: history.start - 1, end: history.end - 1 }),
    '<svg><a href="https://example.org">old</a></svg>',
  ]) {
    fs.writeFileSync(file, text);
    await writeChart([name, dir, file], fake(1, [[earlier]]));
    assert.equal(read(), fresh);
  }
});

test('rounded coordinates do not hide small changes to high-count daily totals', async t => {
  const { dir, file, read } = workspace(t);
  const first = { ...earlier, total: 1000006, days: [1000000, 1, 1, 1, 1, 1, 1] };
  const last = { ...later, total: 8, days: [2, 1, 1, 1, 1, 1, 1] };
  const changed = { ...last, days: [1, 2, 1, 1, 1, 1, 1] };
  const fixture = row => fake(first.total + last.total, [[row, first]]);
  await writeChart([name, dir], fixture(last));
  const original = read();
  const corrected = renderSvg(await collectHistory(name, fixture(changed)));
  const curve = svg => svg.match(/<path d="([^"]+)" class="line"/)[1];
  assert.equal(curve(original), curve(corrected));
  assert.notEqual(original, corrected);
  const tomorrow = today + 86400000;
  await writeChart([name, dir, file], { ...fixture(last), now: tomorrow });
  assert.equal(read(), original);
  await writeChart([name, dir, file], { ...fixture(changed), now: tomorrow });
  assert.match(read(), /至 2026-03-15/);
  new SaxesParser().write(read()).close();
});
