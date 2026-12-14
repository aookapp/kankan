const { test } = require('node:test');
const assert = require('node:assert/strict');
const { createCheck } = require('../scripts/remote-check');

const settings = { TENCENT_API_URL: 'https://example.org/check', KANKAN_PROBE_TOKEN: 'fixture' };

test('optional checks require a complete HTTPS configuration', () => {
  assert.equal(createCheck({}), null);
  assert.throws(() => createCheck({ KANKAN_PROBE_TOKEN: 'fixture' }), /both/);
  for (const url of ['http://example.org', 'https://user@example.org', 'broken']) {
    assert.throws(() => createCheck({ ...settings, TENCENT_API_URL: url }), /HTTPS/);
  }
});

test('authentication check sends no streams and does not follow redirects', async () => {
  let sent;
  const check = createCheck(settings, async (_, options) => {
    sent = options;
    return Response.json({ aliveUrls: [] });
  });
  assert.deepEqual(await check([]), []);
  assert.equal(sent.redirect, 'error');
  assert.deepEqual(JSON.parse(sent.body), { token: 'fixture', urls: [] });
});

test('authentication failures, unexpected URLs and invalid JSON cannot publish results', async () => {
  for (const response of [new Response('fixture', { status: 403 }), new Response('fixture'),
    Response.json({ aliveUrls: ['https://example.org/unexpected'] })]) {
    await assert.rejects(createCheck(settings, async () => response)([]), /HTTP 403|Unexpected/);
  }
  await assert.rejects(createCheck(settings, async () => { throw Error('fixture'); })([]),
    { message: 'Remote check unavailable' });
});
