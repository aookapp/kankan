'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const {test} = require('node:test');
const {Script} = require('node:vm');

const docs = path.resolve(__dirname, '../docs');
const home = new URL('https://aookapp.github.io/kankan/');
const pages = ['family/', 'family/cards/', 'family/practice/'];
const read = key => fs.readFileSync(path.join(docs, key), 'utf8');
const resolve = url => url.pathname.slice(home.pathname.length) +
    (url.pathname.endsWith('/') ? 'index.html' : '');

test('the family site is a self-contained guide and only links to the Community download page', () => {
    const intro = read('family/index.html');
    assert.match(intro, /橙色「看看电视」暂未开放下载/);
    assert.match(intro, /需自行添加/);
    assert.match(intro, /href="\.\.\/".*下载看看TV 通用版/);
    const download = read('index.html');
    assert.match(download, /href="family\/"/);
    assert.match(download, /family\/practice\/\?edition=community/);
    assert.match(download, /family\/cards\/\?edition=community/);
    for (const folder of pages) {
        const page = read(folder + 'index.html');
        const base = new URL(folder, home);
        assert.doesNotMatch(page, /\.(?:apk|m3u8?|xml|gz|zip)\b|<iframe|<form|<script[^>]*\bsrc="https?:/i);
        const ids = [...page.matchAll(/\bid="([^"]+)"/g)].map(m => m[1]);
        assert.equal(ids.length, new Set(ids).size);
        for (const [, attr, ref] of page.matchAll(/\b(href|src|srcset|content)="([^"]+)"/g)) {
            if (attr === 'content' && !ref.startsWith('https:')) continue;
            const url = new URL(ref, base);
            if (url.origin !== home.origin) {
                assert.equal(attr,'href');
                assert.equal(url.href, 'https://github.com/aookapp/kankan');
                continue;
            }
            assert.ok(url.pathname.startsWith(home.pathname));
            const file = resolve(url);
            assert.ok(fs.statSync(path.join(docs, file)).isFile(), ref);
            if (url.hash) assert.ok(read(file).includes('id="' + url.hash.slice(1) + '"'), ref);
        }
        const js = read(folder + folder.split('/').at(-2) + '.js');
        new Script(js);
        assert.doesNotMatch(js, /\b(?:fetch|sendBeacon|XMLHttpRequest|WebSocket|localStorage|sessionStorage|indexedDB|getUserMedia)\b|document\.cookie/);
        const css = read(folder + folder.split('/').at(-2) + '.css');
        assert.doesNotMatch(css, /@import\b|url\s*\(\s*['"]?https?:/i);
    }
});

test('practice and print expose the two editions and the same five real launcher designs', () => {
    const guide = read('family/practice/index.html');
    const cards = read('family/cards/index.html');
    for (const edition of ['family', 'community']) {
        for (const content of [guide, cards]) assert.ok(content.includes('value="' + edition + '"'));
        for (const icon of ['wink', 'sun', 'night', 'mint', 'retro']) {
            assert.ok(cards.includes('value="' + icon + '"'));
            assert.ok(guide.includes('data-icon="' + icon + '"'));
            for (const art of ['tv-' + icon, 'banner-' + edition + '-' + icon]) {
                const bytes = fs.readFileSync(path.join(docs, 'family/media', art + '.png'));
                assert.equal(bytes.toString('hex', 0, 8), '89504e470d0a1a0a');
                assert.ok(bytes.length > 1024);
            }
        }
    }
    assert.match(read('family/cards/cards.css'), /@page[\s\S]*A4/i);
    assert.match(read('family/practice/practice.js'), /localService/);
});
