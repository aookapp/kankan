'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const {test} = require('node:test');
const {Script} = require('node:vm');

const root = path.join(__dirname, '..');
const docs = path.join(root, 'docs');
const page = fs.readFileSync(path.join(docs, 'index.html'), 'utf8');
const readme = name => fs.readFileSync(path.join(root, name), 'utf8');

test('the public download is the same versioned Community APK as both READMEs', () => {
    const apk = page.match(/id="apk" href="([^"]+)"/)?.[1];
    assert.ok(apk, 'the download must work without JavaScript');
    const release = /^https:\/\/github\.com\/aookapp\/kankan\/releases\/download\/v(\d+\.\d+\.\d+)\/KankanCommunity-\1\.apk$/.exec(apk);
    assert.ok(release, 'link to the signed public release');
    assert.ok(page.includes('>v' + release[1] + '</a>'));
    for (const filename of ['README.md', 'README.en.md']) {
        assert.ok(readme(filename).includes('(' + apk + ')'), filename);
    }
    assert.match(page, /通用版不内置频道/);
    assert.match(page, /SHA-256<code>[0-9a-f]{64}<\/code>/);
    assert.doesNotMatch(page, /https?:\/\/[^" '<>]+\.(?:m3u8?|xml)(?:["?#<\s]|$)/i);
});

test('every in-page link, control and local asset resolves under the project path', () => {
    const ids = new Set([...page.matchAll(/\bid="([^"]+)"/g)].map(match => match[1]));
    const base = new URL(page.match(/rel="canonical" href="([^"]+)"/)[1]);
    assert.equal(base.protocol, 'https:');
    assert.ok(base.pathname.endsWith('/'));
    for (const [, id] of page.matchAll(/\baria-(?:controls|labelledby)="([^"]+)"/g)) {
        assert.ok(ids.has(id), id);
    }
    for (const [, attr, target] of page.matchAll(/\b(href|src)="([^"]+)"/g)) {
        if (target.startsWith('#')) {
            assert.ok(ids.has(target.slice(1)), target);
            continue;
        }
        const url = new URL(target, base);
        assert.equal(url.protocol, 'https:');
        if (url.origin !== base.origin) {
            assert.equal(attr, 'href', 'keep runtime assets local');
            assert.equal(url.host, 'github.com');
            continue;
        }
        assert.ok(url.pathname.startsWith(base.pathname), target);
        const file = url.pathname.slice(base.pathname.length);
        if (file) assert.ok(fs.statSync(path.join(docs, file)).isFile(), target);
    }
    new Script(fs.readFileSync(path.join(docs, 'download', 'site.js'), 'utf8'));
});
