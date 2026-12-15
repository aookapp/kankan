'use strict';
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const {createHash} = require('node:crypto');
const {pathToFileURL} = require('node:url');

const worker = import(pathToFileURL(path.resolve(__dirname, '../deploy/site/download.mjs')).href);
const sample = Buffer.from('0123456789abcdefghijklmnopqrstuvwxyz');
const name = 'KankanCommunity-2.1.0.apk';
const origin = 'https://example.org';
const route = '/releases/2.1.0/' + name;
const metadata = {
    'content-type':'application/vnd.android.package-archive',
    'content-disposition':'attachment; filename="' + name + '"',
    'cache-control':'public, max-age=86400, immutable',
    'etag':'"release"',
    'last-modified':'Thu, 01 Jan 2026 00:00:00 GMT'
};

function bundle(bytes = sample, options = {}) {
    const calls = [];
    let cancelled = 0;
    const env = {ASSETS: {fetch(request) {
        calls.push(request);
        if (options.response) return options.response;
        const headers = new Headers(metadata);
        if (options.noTag) headers.delete('etag');
        if (!options.unknown) headers.set('content-length', String(bytes.length));
        if (options.replace && calls.length > 1) headers.set('etag', '"new"');
        let offset = 0;
        const body = request.method === 'HEAD' ? null : new ReadableStream({
            pull(controller) {
                if (offset === bytes.length) return controller.close();
                const part = bytes.subarray(offset, offset + (options.chunk ?? 5));
                offset += part.length;
                controller.enqueue(part);
            },
            cancel() { cancelled++; }
        });
        return new Response(body, {headers});
    }}};
    return {calls, get cancelled() { return cancelled; },
        async get(headers = {}, method = 'GET', url = origin + route) {
            return (await worker).default.fetch(new Request(url, {headers, method}), env);
        }
    };
}

function checkHeader(response) {
    for (const [key, value] of Object.entries(metadata)) assert.equal(response.headers.get(key), value, key);
    assert.equal(response.headers.get('accept-ranges'), 'bytes');
}

test('GET and HEAD preserve the APK metadata with or without a length', async () => {
    for (const unknown of [false, true]) {
        const assets = bundle(sample, {unknown});
        const full = await assets.get();
        assert.equal(full.status, 200);
        checkHeader(full);
        assert.equal(await full.text(), sample.toString());
        for (const headers of [{}, {range:'bytes=5-9'}]) {
            const head = await assets.get(headers, 'HEAD');
            assert.equal(head.status, 200);
            assert.equal(head.headers.get('content-length'), String(sample.length));
            assert.equal(head.body, null);
            checkHeader(head);
        }
    }
});

test('inclusive, open, suffix and clamped ranges return exactly the requested bytes', async () => {
    for (const unknown of [false, true]) {
        const assets = bundle(sample, {unknown});
        for (const [spec, first, last] of [['0-0',0,0], ['7-17',7,17], ['5-',5,35], ['-4',32,35],
            ['15-100',15,35], ['-500',0,35], ['35-35',35,35], ['0009-010',9,10]]) {
            const r = await assets.get({range:'bytes=' + spec});
            assert.equal(r.status, 206, spec);
            checkHeader(r);
            assert.equal(r.headers.get('content-range'), 'bytes ' + first + '-' + last + '/36');
            assert.equal(Number(r.headers.get('content-length')), last - first + 1);
            assert.deepEqual(Buffer.from(await r.arrayBuffer()), sample.subarray(first, last + 1));
        }
        assert.ok(assets.cancelled > 0, 'short downloads stop the source stream early');
    }
});

test('out-of-bounds, reversed, empty and zero-sized requests return 416', async () => {
    for (const size of [sample.length, 0]) {
        for (const range of ['bytes=36-', 'bytes=37-40', 'bytes=24-2', 'bytes=-0', 'bytes=99999999999999999999-']) {
            const response = await bundle(sample.subarray(0, size)).get({range});
            assert.equal(response.status, 416);
            assert.equal(response.headers.get('content-range'), 'bytes */' + size);
            assert.equal(response.headers.get('content-length'), '0');
            assert.equal(await response.text(), '');
        }
    }
});

test('invalid and multipart requests fall back to a complete download', async () => {
    for (const range of ['items=1-3', 'bytes=1-2,4-6', 'bytes=-', 'bytes=a-b', 'bytes=0-1-2']) {
        const r = await bundle().get({range});
        assert.equal(r.status, 200);
        assert.equal(r.headers.get('content-range'), null);
        assert.equal(await r.text(), sample.toString());
    }
});

test('If-Range requires a matching strong ETag or exact Last-Modified', async () => {
    for (const [value, expected] of [['"release"',206], [metadata['last-modified'],206], ['"stale"',200],
        ['W/"release"',200], ['garbage',200], ['Thu, 01 Jan 2026 00:00:01 GMT',200]]) {
        const response = await bundle().get({range:'bytes=2-4', 'if-range':value});
        assert.equal(response.status, expected);
        assert.equal(await response.text(), expected === 206 ? '234' : sample.toString());
    }
    for (const options of [{noTag:true}, {replace:true, unknown:true}]) {
        const r = await bundle(sample, options).get({range:'bytes=2-', 'if-range':'"release"'});
        assert.equal(r.status, 200);
        assert.equal(await r.text(), sample.toString());
    }
});

test('asset reads do not use client forwarding or redirect headers', async () => {
    const assets = bundle();
    const r = await assets.get({range:'bytes=0-1', 'if-range':'"release"', 'if-none-match':'"older"',
        'x-forwarded-host':'other.invalid', 'x-rewrite-url':'https://other.invalid/',
        'cookie':'sample=value', 'accept-encoding':'gzip'}, 'GET', origin + route + '?src=web');
    assert.equal(await r.text(), '01');
    assert.equal(assets.calls.length, 1);
    const forwarded = assets.calls[0];
    assert.equal(forwarded.url, origin + route + '?src=web');
    assert.equal(forwarded.redirect, 'manual');
    assert.deepEqual(Object.fromEntries(forwarded.headers), {'accept-encoding':'identity', 'if-none-match':'"older"'});
});

test('assets with other names and upstream 304, 404 or error responses pass through', async () => {
    for (const status of [304, 404, 503]) {
        const response = new Response(null, {status});
        assert.equal(await bundle(sample,{response}).get({range:'bytes=3-5'}), response);
    }
    for (const [method, url] of [['POST',route], ['GET','/other.apk'], ['GET','/releases/2.1.0/SHA256SUMS.txt'],
        ['GET','/releases/2.2.0/' + name], ['GET','/releases/2.1.0/Other-2.1.0.apk']]) {
        const response = new Response(sample);
        const assets = bundle(sample,{response});
        assert.equal(await assets.get({range:'bytes=2-3'}, method, origin + url), response);
        assert.equal(assets.calls[0].headers.get('range'), 'bytes=2-3');
    }
});

test('the Worker fixed-length path advertises the clipped output size', async t => {
    const lengths = [];
    globalThis.FixedLengthStream = class extends TransformStream {
        constructor(n) { super(); lengths.push(n); }
    };
    t.after(() => { delete globalThis.FixedLengthStream; });
    const r = await bundle().get({range:'bytes=3-15'});
    assert.equal(await r.text(), '3456789abcdef');
    assert.deepEqual(lengths, [13]);
});

const official = process.env.KANKAN_RELEASE_APK;
test('three independent downloads reconstruct the signed Community APK', {skip: !official}, async () => {
    const bytes = fs.readFileSync(official);
    const manifest = fs.readFileSync(path.join(path.dirname(official), 'SHA256SUMS.txt'), 'utf8').trim();
    assert.ok(manifest.endsWith('  ' + path.basename(official)));
    const assets = bundle(bytes, {chunk:65536});
    const hash = createHash('sha256');
    for (const range of ['bytes=0-32766', 'bytes=32767-4194318', 'bytes=4194319-']) {
        const part = await assets.get({range});
        assert.equal(part.status, 206);
        for await (const data of part.body) hash.update(data);
    }
    assert.equal(hash.digest('hex'), manifest.split(' ')[0]);
});
