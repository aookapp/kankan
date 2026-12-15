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
const apk = page.match(/<a [^>]*\bid="apk" href="([^"]+)"/)?.[1];
const backup = page.match(/<a [^>]*\bid="github-apk" href="([^"]+)"/)?.[1];

test('the public download is the same versioned Community APK as both READMEs', () => {
    assert.ok(apk && backup, 'both APK links must work without JavaScript');
    const release = /^https:\/\/kk\.935999\.xyz\/releases\/(\d+\.\d+\.\d+)\/(KankanCommunity-\1\.apk)$/.exec(apk);
    assert.ok(release, 'the primary APK is on the official website');
    assert.equal(backup, 'https://github.com/aookapp/kankan/releases/download/v' + release[1] + '/' + release[2]);
    assert.match(page, /id="github-apk"[^>]*>[\s\S]*?GitHub 备用下载\s*<\/a>/);
    assert.ok(page.indexOf(backup) > page.indexOf(apk) && page.indexOf(backup) < page.indexOf('id="features"'));
    assert.ok(page.includes('>v' + release[1] + '</a>'));
    for (const filename of ['README.md', 'README.en.md']) {
        assert.ok(readme(filename).includes('(' + apk + ')'), filename);
        assert.ok(readme(filename).includes('(' + backup + ')'), filename);
    }
    assert.match(page, /通用版不内置频道/);
    assert.ok(page.includes('v' + release[1] + ' 文件 SHA-256<code>'));
    if (process.env.KANKAN_RELEASE_APK) {
        const file = process.env.KANKAN_RELEASE_APK;
        const bytes = fs.readFileSync(file);
        const digest = require('node:crypto').createHash('sha256').update(bytes).digest('hex');
        assert.equal(path.basename(file), new URL(apk).pathname.split('/').pop());
        assert.ok(page.includes('<span>' + (bytes.length / 1048576).toFixed(1) + ' MiB</span>'));
        assert.ok(page.includes('<code>' + digest + '</code>'));
    }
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
            assert.ok([apk, backup, 'https://github.com/aookapp/kankan/tree/release/community',
                'https://github.com/aookapp/kankan/releases/latest'].includes(url.href), target);
            continue;
        }
        assert.ok(url.pathname.startsWith(base.pathname), target);
        const file = url.pathname.slice(base.pathname.length);
        if (file) {
            const local = file.endsWith('/') ? file + 'index.html' : file;
            assert.ok(fs.statSync(path.join(docs, local)).isFile(), target);
        }
    }
    new Script(fs.readFileSync(path.join(docs, 'download', 'site.js'), 'utf8'));
});

test('both language guides keep the primary download on the website and match the fallback APK', () => {
    const [,version,filename] = backup.match(/download\/v([\d.]+)\/([^/]+)$/);
    for (const name of ['README.md','README.en.md']) {
        const md = readme(name);
        const official = md.match(/\]\((https:\/\/[^()\s]+\/releases\/[\d.]+\/[^()\s]+\.apk)\)/g);
        assert.equal(official?.length, 1, name);
        const home = new URL(md.match(/\]\((https:\/\/[^/()\s]+\/)\)/)[1]);
        assert.equal(official[0], '](' + new URL('releases/' + version + '/' + filename, home).href + ')');
    }
    assert.match(page, /请不要付款/);
    assert.match(page, /无需会员或激活码/);
});

function guideSession(userAgent, narrow) {
    const elements = new Map(['tv-guide', 'mobile-guide', 'wechat', 'apple']
        .map(name => [name, {hidden: true}]));
    const options = ['tv-guide', 'mobile-guide'].map(id => ({
        getAttribute: attr => attr === 'aria-controls' ? id : null,
        setAttribute(key, value) { this[key] = value; },
        addEventListener(key, handler) { this[key] = handler; }
    }));
    const tabs = {hidden: true, querySelectorAll: () => options};
    const parent = {insertBefore(a,b) { assert.equal(a, elements.get('guide')); assert.equal(b, elements.get('features')); this.moved = true; }};
    elements.set('features', {parentNode: parent});
    elements.set('guide', {parentNode: parent});
    const classes = new Set();
    const document = {
        getElementById: name => elements.get(name) || null,
        documentElement: {classList: classes},
        querySelector: selector => selector === '.switch' && tabs
    };
    const script = new Script(fs.readFileSync(path.join(docs, 'download', 'site.js'), 'utf8'));
    script.runInNewContext({document, window: {matchMedia: () => ({matches: narrow})}, navigator: {userAgent}});
    return {tabs, options, classes, elements, parent};
}

test('a phone gets an immediately accessible mobile guide even when there is no QR dialog', () => {
    for (const [agent,narrow,phone] of [
        ['Android 8.1.0 Mobile MicroMessenger',true,true],
        ['Android 10 Mobile',false,true], ['iPhone',false,true],
        ['Desktop',true,true], ['Desktop',false,false], ['Android TV Mobile',true,false]
    ]) {
        const {tabs, options, classes, elements, parent} = guideSession(agent, narrow);
        assert.equal(!tabs.hidden, true);
        assert.equal(!!parent.moved, phone);
        assert.equal(classes.has('handheld'), phone);
        assert.equal(!elements.get('mobile-guide').hidden, phone);
        assert.equal(!elements.get('tv-guide').hidden, !phone);
        assert.equal(!elements.get('wechat').hidden, agent.includes('MicroMessenger'));
        assert.equal(!elements.get('apple').hidden, agent.includes('iPhone'));
        for (const active of [0,1,0]) {
            options[active].click();
            assert.equal(options[active]['aria-pressed'], 'true');
            assert.equal(options[1-active]['aria-pressed'], 'false');
            assert.equal(elements.get('mobile-guide').hidden, active === 0);
            assert.equal(elements.get('tv-guide').hidden, active !== 0);
        }
    }
});

test('mobile landing offers installation instructions and keeps the direct Android download', () => {
    assert.match(page, /class="install" href="#guide"/);
    assert.match(page, /id="apple" hidden/);
    assert.match(page, /id="wechat" hidden/);
    for (const section of ['guide','mobile-guide','tv-guide','features']) {
        assert.equal(page.split('id="' + section + '"').length, 2);
    }
});
