'use strict';

const assert = require('node:assert/strict');
const {test} = require('node:test');
const {createHash} = require('node:crypto');
const {spawnSync} = require('node:child_process');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const {Script} = require('node:vm');
const {exportSite, renderSite, releaseInfo, readRelease, runtimeLinks} = require('../scripts/export-site');

const root = path.resolve(__dirname, '..');
const home = fs.readFileSync(path.join(root, 'docs/index.html'), 'utf8');
const canonical = home.match(/rel="canonical" href="([^"]+)"/)[1];
const approved = releaseInfo(home);
const code = approved.link.split('/releases/')[0] + '/tree/release/community';
const sha = bytes => createHash('sha256').update(bytes).digest('hex');

function workspace(t) {
    const temp = fs.realpathSync.native(os.tmpdir());
    const parent = fs.mkdtempSync(path.join(temp, 'export-site-'));
    t.after(() => {
        assert.equal(path.dirname(parent), temp);
        assert.ok(path.basename(parent).startsWith('export-site-'));
        fs.rmSync(parent, {recursive:true, force:true});
    });
    return parent;
}

function checkLinks(site, prefix) {
    const {files, release, folder} = site;
    const targets = new Set([...files.keys(), folder + release.name, folder + 'SHA256SUMS.txt',
        folder + 'CERTIFICATE-SHA256.txt']);
    assert.equal(folder, 'releases/' + approved.version + '/');
    const links = [];
    let pages = 0;
    for (const [name, text] of files) {
        assert.doesNotMatch(name, /\.(?:md|m3u8?|xml|json|apk|zip|pem|p12|jks)$/i);
        if (name.endsWith('.js')) new Script(text);
        if (!name.endsWith('.html')) continue;
        pages++;
        const withBackup = site.base && name === 'index.html';
        const other = withBackup ? text.replace('id="github-apk" href="' + release.link + '"', '') : text;
        assert.doesNotMatch(other, /\/releases\/(?:latest|download\/)|\.m3u8?\b|\.xml\b|KankanNode-/i);
        if (!withBackup) assert.doesNotMatch(text, /github-apk|GitHub 备用下载/);
        if (prefix !== canonical && !prefix.startsWith(canonical)) assert.ok(!text.includes(canonical));
        const location = new URL(name, prefix);
        for (const [, attr, raw] of text.matchAll(/\b(href|src|srcset|content)="([^"]+)"/g)) {
            const ref = raw.replaceAll('&amp;', '&');
            if (attr === 'content' && !ref.startsWith('https:')) continue;
            if (ref.startsWith('#')) {
                assert.ok(text.includes('id="' + ref.slice(1) + '"'), ref);
                continue;
            }
            const url = new URL(ref, location);
            if (!url.href.startsWith(prefix)) {
                assert.equal(attr, 'href');
                assert.ok(url.href === code || (withBackup && url.href === release.link), name + ' → ' + ref);
                links.push(url.href);
                continue;
            }
            let file = url.href.slice(prefix.length).split(/[?#]/)[0];
            if (file.endsWith('/') || !file) {
                assert.equal(location.protocol, 'https:', 'file links need an explicit index.html');
                file += 'index.html';
            }
            assert.ok(targets.has(file), name + ' → ' + file);
        }
    }
    assert.equal(pages, files.has('404.html') ? 5 : 4);
    assert.equal(links.filter(url => url === code).length, 3);
    assert.equal(links.filter(url => url === release.link).length, site.base ? 1 : 0);
    const main = files.get('index.html');
    assert.ok(main.includes('id="apk" href="' + folder + release.name + '" download'));
    assert.ok(!main.includes(release.primary));
    if (site.base) {
        assert.ok(main.includes('id="github-apk" href="' + release.link + '"'));
        assert.ok(main.includes('GitHub 备用下载'));
    }
    assert.ok(main.includes(release.hash));
    assert.ok(main.includes('href="' + folder + 'CERTIFICATE-SHA256.txt"'));
    assert.ok(main.includes('href="' + folder + 'SHA256SUMS.txt"'));
    assert.match(main, /通用版不内置频道/);
    assert.match(files.get('family/index.html'), /暂未开放下载/);
    assert.match(files.get('download/site.js').toString(), /chooseGuide\(choices\[phone\s*\?\s*1\s*:\s*0\]\);/);
}

test('short cache versions are URL-only and cannot redirect the stylesheet or script', () => {
    const html = '<link rel="stylesheet" href="download/site.css?v=211m1">\n' +
        '<script defer src="download/site.js?v=211m1"></script>';
    assert.equal(runtimeLinks(html, 'index.html', true), html);
    assert.equal(runtimeLinks(html, 'index.html', false), html.replaceAll('?v=211m1', ''));
    assert.throws(() => runtimeLinks('<link rel=stylesheet href="//other.invalid/test.css?v=211m1">', 'index.html', true));
    assert.throws(() => runtimeLinks('<script src="https://other.invalid/site.js?v=211m1"></script>', 'index.html', false));
    for (const prefix of ['https://other.invalid/', '//other.invalid/', '../../', '/', 'data:', 'file:///']) {
        for (const attr of ['href', 'src']) {
            const link = html.replace(attr + '="', attr + '="' + prefix);
            assert.throws(() => runtimeLinks(link, 'index.html', true), /样式和脚本/);
        }
    }
    for (const change of ['?v=', '?v=1&host=other.invalid', '?s=1', '?v=1#x', '?v=%2f', '?v=' + 'a'.repeat(25)]) {
        assert.throws(() => runtimeLinks(html.replace('?v=211m1', change), 'index.html', false), /样式和脚本/);
    }
    for (const invalid of ['download/missing.css', 'download/site.js', 'assets/../download/site.css']) {
        assert.throws(() => runtimeLinks(html.replace('download/site.css', invalid), 'index.html', true), /样式和脚本/);
    }
});

test('public exports retain page-specific cache versions and file exports use local filenames', () => {
    const variants = [
        renderSite({}),
        renderSite({'base-url':'https://example.org/folder/'}),
        renderSite({'base-url':'https://example.org/', cloudflare:true}),
        renderSite({'base-url':canonical, qr:path.join(root, 'docs/download/qr.png')})
    ];
    const all = ['index.html','family/index.html','family/practice/index.html','family/cards/index.html'];
    for (const site of variants) {
        const seen = new Set();
        for (const name of all) {
            const source = fs.readFileSync(path.join(root, 'docs', name), 'utf8');
            const html = site.files.get(name);
            const refs = [...source.matchAll(/\b(?:href|src)="([^"]+\.(?:css|js)\?v=[a-zA-Z0-9_-]{1,24})"/g)];
            assert.equal(refs.length, 2);
            for (const [, link] of refs) {
                const file = link.split('?')[0];
                const relative = path.posix.join(path.posix.dirname(name), file);
                assert.ok(site.files.has(relative));
                assert.ok(html.includes('="' + (site.base ? link : file) + '"'));
                seen.add(relative);
            }
        }
        assert.equal(seen.size, 8);
        assert.ok([...site.files.keys()].every(file => !file.includes('?')));
    }
});

test('portable pages support file URLs, moving the folder, and both launcher designs without a QR', () => {
    const site = renderSite({});
    assert.equal(site.files.size, 42);
    checkLinks(site, 'file:///portable/site/');
    checkLinks(site, 'file:///D:/portable/another/site/');
    const home = site.files.get('index.html');
    assert.doesNotMatch(home, /canonical|og:image|download\/qr\.png|扫码打开下载页|微信里|open-qr/);
    assert.match(home, /解压整个文件夹/);
    assert.doesNotMatch(site.files.get('download/site.js'), /open-qr|showModal|MicroMessenger/);
    assert.match(home, /family\/practice\/index\.html\?edition=community/);
    assert.match(site.files.get('family/family.js'), /a\[href="practice\/index\.html"\]/);
    assert.match(site.files.get('family/practice/practice.js'), /'\.\.\/cards\/index\.html' \+ suffix/);
    assert.match(site.files.get('family/cards/cards.js'), /'\.\.\/practice\/index\.html' \+ query/);
    for (const name of ['practice', 'cards']) {
        assert.match(site.files.get('family/' + name + '/' + name + '.js'), /'\.\.\/index\.html' \+ /);
    }
});

test('a hosted site can move between the root and subdirectories without a QR', () => {
    const oldDomain = new URL(canonical).origin;
    for (const prefix of ['https://example.org/', 'https://example.org/mobile/app/', oldDomain + '/another/']) {
        const site = renderSite({'base-url':prefix.slice(0, -1)});
        checkLinks(site, prefix);
        const index = site.files.get('index.html');
        assert.ok(index.includes('rel="canonical" href="' + prefix + '"'));
        assert.ok(index.includes(prefix + 'screens/cover.jpg'));
        assert.ok(index.includes('>' + prefix.slice(8) + '</a>'));
        assert.doesNotMatch(index, /download\/qr\.png|扫码打开下载页|open-qr/);
        assert.doesNotMatch(site.files.get('download/site.js'), /showModal/);
        assert.match(site.files.get('download/site.js'), /MicroMessenger/);
        const family = site.files.get('family/index.html');
        assert.ok(family.includes(prefix + 'family/media/share.jpg'));
        assert.ok(family.includes(prefix + 'family/"'));
    }
});

test('only a supplied PNG is used for hosted QR elements', () => {
    const qr = path.join(root, 'docs/download/qr.png');
    const site = renderSite({'base-url':canonical, qr});
    checkLinks(site, canonical);
    assert.equal(site.files.size, 43);
    assert.deepEqual(site.files.get('download/qr.png'), fs.readFileSync(qr));
    assert.ok(site.files.get('index.html').includes('href="' + canonical + '" class="address"'));
    assert.match(site.files.get('download/site.js'), /showModal/);
    assert.throws(() => renderSite({qr}), /--base-url/);
    assert.throws(() => renderSite({'base-url':canonical, qr:path.join(root, 'docs/index.html')}), /PNG/);
});

test('malformed URLs, credentials and mismatched public version metadata fail closed', () => {
    for (const bad of ['https://user:pass@example.org/', 'http://example.org', 'https://example.org/?a=1',
        'https://example.org/#test', 'https://example.org/../hello', 'https://example.org/%2e%2e/',
        'https://example.org/"><script>', 'https://example.org/one\\two']) {
        assert.throws(() => renderSite({'base-url':bad}));
    }
    assert.throws(() => releaseInfo(home.replace(approved.name, 'KankanNode-1.0.0.apk')));
    assert.throws(() => releaseInfo(home.replace(approved.hash, 'unknown')));
    assert.throws(() => releaseInfo(home.replace('v' + approved.version + ' 文件', 'v0.0.0 文件')));
});

test('only the matching official APK may be the hosted backup', () => {
    const wrong = approved.version + '.1';
    for (const invalid of [
        approved.link.replace('github.com', 'mirror.example.org'),
        approved.link.replace('/aookapp/kankan/', '/example/kankan/'),
        approved.link.replace('v' + approved.version, 'v' + wrong),
        approved.link.replace(approved.name, 'KankanCommunity-' + wrong + '.apk'),
        approved.link.replace(approved.name, 'KankanNode-' + approved.version + '.apk'),
        approved.link + '?mirror=1', approved.primary, ''
    ]) {
        assert.throws(() => releaseInfo(home.replace(approved.link, invalid)), /备用下载/);
    }
    assert.throws(() => releaseInfo(home.replace(approved.primary,
        'https://mirror.example.org/releases/' + approved.version + '/' + approved.name)));
    assert.throws(() => releaseInfo(home + '<a href="' + approved.link + '">other</a>'), /备用下载/);
    assert.throws(() => releaseInfo(home.replace('id="github-apk"', 'id="other"')), /备用下载/);
});

test('invalid release materials, reused destinations and path overlap never publish a folder', t => {
    const temp = workspace(t);
    const release = path.join(temp, 'community');
    const output = path.join(temp, 'new-site');
    fs.mkdirSync(release);
    const run = () => exportSite({release, output});
    assert.throws(run, /发行目录/);
    assert.throws(() => exportSite({release, output:temp}), /已存在/);
    assert.throws(() => exportSite({release, output:path.join(release, 'nested')}), /之外/);
    assert.throws(() => exportSite({release, output:path.join(root, 'docs', 'nested')}), /之外/);
    assert.throws(() => exportSite({release:root, output}), /仓库外/);
    const redirect = path.join(temp, 'indirect');
    fs.symlinkSync(release, redirect, process.platform === 'win32' ? 'junction' : 'dir');
    assert.throws(() => exportSite({release, output:path.join(redirect, 'nested')}), /之外/);
    const data = Buffer.from('unapproved');
    fs.writeFileSync(path.join(release, approved.name), data);
    fs.writeFileSync(path.join(release, 'CERTIFICATE-SHA256.txt'), 'f'.repeat(64));
    fs.writeFileSync(path.join(release, 'SHA256SUMS.txt'), sha(data) + '  ' + approved.name + '\n');
    assert.throws(run, /不一致/);
    assert.throws(() => readRelease(release, {...approved, hash:sha(data)}), /签名/);
    fs.writeFileSync(path.join(release, 'unrelated.txt'), 'not public');
    assert.throws(run, /发行目录/);
    assert.ok(!fs.existsSync(output));
});

const official = process.env.KANKAN_RELEASE_APK;
test('exported files match the verified Community APK, digest and certificate', {skip: !official}, t => {
    const parent = workspace(t);
    const release = path.dirname(official);
    const output = path.join(parent, 'copy', 'web');
    const run = (...args) => spawnSync(process.execPath, [path.join(root, 'scripts/export-site.js'),
        '--release', release, '--output', output, ...args], {encoding:'utf8'});
    assert.notEqual(run('--output', output).status, 0);
    const result = run();
    assert.equal(result.status, 0, result.stderr);
    assert.equal(JSON.parse(result.stdout).files, 45);
    assert.notEqual(run().status, 0);
    const copied = path.join(output, 'releases', approved.version);
    assert.deepEqual(fs.readFileSync(path.join(copied, approved.name)), fs.readFileSync(official));
    assert.equal(sha(fs.readFileSync(path.join(copied, approved.name))), approved.hash);
    fs.writeFileSync(path.join(copied, 'CERTIFICATE-SHA256.txt'), 'f'.repeat(64));
    assert.throws(() => readRelease(copied, approved), /签名证书/);
    fs.writeFileSync(path.join(copied, 'SHA256SUMS.txt'), approved.hash + '  other.apk');
    assert.throws(() => readRelease(copied, approved), /不一致/);
});

test('Cloudflare exports have explicit APK headers and a missing page instead of SPA fallback', () => {
    const page = renderSite({'base-url':'https://example.org/', cloudflare:true});
    checkLinks(page, 'https://example.org/');
    const headers = page.files.get('_headers');
    assert.ok(headers.includes('/' + page.folder + page.release.name + '\n'));
    assert.ok(headers.includes('Content-Disposition: attachment; filename="' + page.release.name + '"'));
    assert.match(headers, /Content-Type: application\/vnd\.android\.package-archive/);
    const runtime = [...page.files.keys()].filter(name => /\.(?:css|js)$/.test(name));
    assert.equal(runtime.length, 8);
    for (const pathname of ['/', '/family/', '/family/cards/', '/family/practice/', ...runtime.map(name => '/' + name)]) {
        assert.ok(headers.includes('\n' + pathname + '\n  Cache-Control: public, max-age=0, must-revalidate, no-transform'));
    }
    assert.ok(!headers.includes('?v='));
    assert.match(headers, /Cache-Control: public, max-age=31536000, immutable, no-transform/);
    assert.match(page.files.get('404.html'), /href="\/"/);
    assert.throws(() => renderSite({cloudflare:true}), /根目录/);
    assert.throws(() => renderSite({cloudflare:true, 'base-url':'https://example.org/prefix/'}), /根目录/);
    assert.equal(renderSite({}).files.has('_headers'),false);
});
