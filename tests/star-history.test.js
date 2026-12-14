const test = require('node:test');
const assert = require('node:assert/strict');
const { collectHistory, renderSvg, outputDirectory } = require('../scripts/star-history');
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
