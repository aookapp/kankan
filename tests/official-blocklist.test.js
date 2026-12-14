'use strict';

const { test } = require('node:test');
const assert = require('node:assert/strict');
const { createHash } = require('node:crypto');
const { streamId } = require('../scripts/home-quality');
const { compileBlocklist, validateBlocklist, isBlocked } = require('../scripts/official-blocklist');

const revision = Date.UTC(2026, 0, 1);
const compile = rules => compileBlocklist(rules, revision);
const hash = text => createHash('sha256').update(text).digest('hex');

test('the publisher emits deterministic JSON with only digest values and numeric metadata', () => {
  const rules = ['EXAMPLE.ORG', '=tv.example.net', '192.0.2.3', '198.51.', 'https://example.com/Live'];
  const data = compile(rules);
  assert.deepEqual(data, {
    schema: 1, revision,
    hosts: [hash('tv.example.net'), hash('192.0.2.3')].sort(),
    suffixes: [hash('example.org')], prefixes: [hash('198.51.')],
    streams: [streamId('https://example.com/Live')],
  });
  assert.equal(validateBlocklist(JSON.parse(JSON.stringify(data))), 5);
  assert.doesNotMatch(JSON.stringify(data), /example|192\.0|198\.51|https|Live/);
  assert.deepEqual(compile([...rules].reverse().concat(['example.org', '=TV.Example.net',
    'https://EXAMPLE.COM:443/Live', '=192.0.2.3', '198.51.'])), data);
  assert.equal(validateBlocklist(compile([])), 0);
});

test('suffixes include the root and proper subdomains only', () => {
  const list = compile(['example.org']);
  for (const host of ['example.org', 'Sub.EXAMPLE.ORG', 'x.y.example.org:8443']) {
    assert.equal(isBlocked(list, 'https://' + host + '/stream?variant=hd'), true);
  }
  for (const host of ['notexample.org', 'x-example.org', 'example.org.example.net']) {
    assert.equal(isBlocked(list, 'https://' + host + '/example.org?next=example.org'), false);
  }
  const exact = compile(['=example.org']);
  assert.equal(isBlocked(exact, 'http://EXAMPLE.ORG:8080/'), true);
  assert.equal(isBlocked(exact, 'http://tv.example.org/'), false);
});

test('IPv4 exact rules and two- or three-octet prefixes match only canonical IP hosts', () => {
  const data = compile(['192.0.2.1', '198.51.', '203.0.113.']);
  assert.deepEqual(data.prefixes, [hash('198.51.'), hash('203.0.113.')].sort());
  for (const host of ['192.0.2.1', '198.51.100.7', '203.0.113.255']) {
    assert.ok(isBlocked(data, 'http://' + host + ':8080/live'));
  }
  for (const host of ['192.0.2.10', '198.5.100.7', '198.51.example.org', '203.0.11.3',
    '203.0.113.example.org', '198.051.0.1', '198.51.999.7']) {
    assert.equal(isBlocked(data, 'http://' + host + '/198.51.'), false);
  }
});

test('stream IDs preserve raw path spelling, explicit ports, protocol and query boundaries', () => {
  const data = compile(['https://example.org/A/../B', 'http://a.example.org',
    'https://example.net:8443/%41', 'http://[2001:db8::2]/x']);
  for (const url of ['HTTPS://EXAMPLE.ORG:443/A/../B', 'http://a.example.org:80/',
    'https://example.net:8443/%41', 'HTTP://[2001:DB8::2]/x']) assert.ok(isBlocked(data, url));
  for (const url of ['https://example.org/B', 'http://example.org/A/../B', 'https://example.org/a/../B',
    'https://example.org/A/../B?quality=hd', 'https://example.net/%41', 'https://example.net:8443/A',
    'https://example.org/A/../B#fragment']) assert.equal(isBlocked(data, url), false);
});

test('reject invalid or private rule material without reflecting any of it in diagnostic text', () => {
  const malformed = [null, 42, true, {}, ['example.org'], '', ' example.org', 'example.org\n', 'localhost', 'K.example.org',
    'example.org:443', '*.example.org', '=.example.org', '=example..org', '==example.org', '.example.org',
    'example.org.', 'name@host.example.org', '192.', '192.0.2.1.', '=192.0.', '192.0.2', '192.00.',
    '256.1.', '123.4.999.', '256.0.2.8', 'ftp://example.org/live', 'https://user:private@example.org/live',
    'https://@example.org/stream', 'http://example.org/live?temporary=private', 'https://example.org/live?',
    'https://example.org/live#meta', 'https://example.org:0', 'https://example.org:65536',
    'https://example.org/stray%', 'https://example.org/line\nbreak', 'https://example.org\\next',
    'http://[2001:xyz]/stream', 'https://example.org/' + 'a'.repeat(8192)];
  for (const value of malformed) {
    assert.throws(() => compile([value]), error =>
      error instanceof TypeError && !/private|example|192\.|temporary/.test(error.message));
  }
  const list = compile(['example.org']);
  for (const url of [null, [], {}, 12, 'example.org', 'https://@example.org', 'not-a-stream',
    'https://hidden@example.org/a', 'http://example.org:70000/x']) assert.equal(isBlocked(list, url), false);
});

test('validate strict schema, revisions, digest spelling, missing and duplicate fields', () => {
  const valid = compile(['=example.org']);
  for (const revision of [0, -1, 1.5, NaN, Infinity, Number.MAX_SAFE_INTEGER + 1, '100', null]) {
    assert.throws(() => compileBlocklist([], revision), TypeError);
    assert.throws(() => validateBlocklist({ ...valid, revision }), TypeError);
  }
  for (const rules of [undefined, null, {}, 'example.org', new Array(1)]) {
    assert.throws(() => compile(rules), TypeError);
  }
  for (const data of [null, false, {}, [], JSON.stringify(valid), { ...valid, schema: '1' },
    { ...valid, schema: 2 }, { ...valid, comment: 'unexpected' }, { ...valid, revision: undefined },
    { ...valid, streams: null }, { ...valid, hosts: new Set() }, { ...valid, hosts: valid.hosts.concat(valid.hosts) }]) {
    assert.throws(() => validateBlocklist(data), TypeError);
  }
  for (const value of ['a'.repeat(63), 'a'.repeat(65), 'A'.repeat(64), 'g'.repeat(64), 0, null, {}, []]) {
    assert.throws(() => validateBlocklist({ ...valid, streams: [value] }), TypeError);
  }
});

test('applies the combined count limit across the four lists and keeps encoded JSON bounded', () => {
  const rules = Array.from({ length: 509 }, (_, i) => '=host' + i + '.example.org');
  rules.push('example.net', '192.0.2.', 'https://example.com/live');
  const full = compile(rules);
  assert.equal(validateBlocklist(full), 512);
  assert.ok(Buffer.byteLength(JSON.stringify(full)) < 65536);
  assert.throws(() => compile([...rules, 'other.example.org']), TypeError);
  assert.throws(() => validateBlocklist({ ...full, streams: [...full.streams, hash('extra')] }), TypeError);
});
