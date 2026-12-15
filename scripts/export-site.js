'use strict';

// node scripts/export-site.js --output <全新目录> --release <已验签的通用版目录>
// 可选 --base-url https://example.org/app/，配合 --qr <已核对该网址的二维码.png>。
// 部署到 Cloudflare 静态资源时，配合根域名使用 --cloudflare，生成下载响应头和缺页提示。
// 不传网址时，解压后从 index.html 打开。此脚本只生成文件，不联网、不上传。
const fs = require('node:fs');
const path = require('node:path');
const {createHash} = require('node:crypto');
const {parseArgs} = require('node:util');

const repo = fs.realpathSync.native(path.join(__dirname, '..'));
const docs = path.join(repo, 'docs');
const officialSite = 'https://kk.935999.xyz';
const releaseRepo = 'https://github.com/aookapp/kankan';
const sums = 'SHA256SUMS.txt';
const signer = 'CERTIFICATE-SHA256.txt';
const sha = bytes => createHash('sha256').update(bytes).digest('hex');
const pages = ['index.html', 'family/index.html', 'family/cards/index.html', 'family/practice/index.html'];

// Export the public pages only. Never walk the checkout, archived packages or the release tree.
const assets = [
    'icon.png', 'download/site.css', 'download/site.js',
    'screens/cover.jpg', 'screens/tv-channels.png', 'screens/tv-digits.png',
    'screens/phone-playing.png', 'screens/phone-add.png', 'screens/phone-faves.png',
    'family/family.css', 'family/family.js', 'family/cards/cards.css', 'family/cards/cards.js',
    'family/practice/practice.css', 'family/practice/practice.js', 'family/media/share.jpg',
    ...['living', 'living-small', 'panda', 'town', 'digits', 'list', 'large']
        .map(name => 'family/media/' + name + '.webp'),
    ...['wink', 'sun', 'retro', 'night', 'mint'].flatMap(icon =>
        ['tv-', 'banner-family-', 'banner-community-'].map(prefix => 'family/media/' + prefix + icon + '.png'))
];
const runtimeFiles = assets.filter(name => /\.(?:css|js)$/.test(name));

// A cache version belongs to the public URL only. Never use a URL (or its
// query string) as a filesystem path, or accept a different script host.
function runtimeLinks(html, page, hosted) {
    return html.replace(/<(script|link)\b[^>]*>/gi, (tag, kind) => {
        const script = kind.toLowerCase() === 'script';
        if (!script && !/\srel\s*=\s*(?:"[^"]*\bstylesheet\b[^"]*"|'[^']*\bstylesheet\b[^']*'|stylesheet\b)/i.test(tag)) return tag;
        const ref = tag.match(script ? /\ssrc\s*=\s*(["'])(.*?)\1/i : /\shref\s*=\s*(["'])(.*?)\1/i);
        const match = ref && /^([a-z0-9_-]+(?:\/[a-z0-9_-]+)*\.(css|js))(?:\?v=[a-zA-Z0-9_-]{1,24})?$/.exec(ref[2]);
        requireValid(match && match[2] === (script ? 'js' : 'css') &&
            runtimeFiles.includes(path.posix.join(path.posix.dirname(page), match[1])),
            '样式和脚本只能使用本站清单内的文件及可选的短版本号');
        return hosted ? tag : tag.replace(ref[2], match[1]);
    });
}

function requireValid(condition, message) {
    if (!condition) throw new Error(message);
}

function inside(root, file) {
    const rel = path.relative(root, file);
    return !path.isAbsolute(rel) && rel !== '..' && !rel.startsWith('..' + path.sep);
}

function readFile(file, maxSize, root) {
    const stat = fs.lstatSync(file);
    requireValid(stat.isFile() && stat.size > 0 && stat.size <= maxSize, '仅接受非空、大小合适的普通文件');
    if (root) requireValid(inside(root, fs.realpathSync.native(file)), '文件不得指向其他目录');
    return fs.readFileSync(file);
}

function baseUrl(raw) {
    if (raw === undefined) return '';
    requireValid(/^https:\/\/[a-z0-9.-]+(?::[0-9]+)?(?:\/[a-z0-9._~-]+)*\/?$/i.test(raw) &&
        !/\/\.{1,2}(?:\/|$)/.test(raw), '请提供不带凭据、参数和片段的 HTTPS 站点目录');
    const url = new URL(raw);
    requireValid(url.hostname.includes('.') && !url.hostname.endsWith('.'), '请使用完整站点域名');
    return url.href.endsWith('/') ? url.href : url.href + '/';
}

// The release is already verified by the signing pipeline. Independently check that
// the accompanying public certificate fingerprint belongs to this exact APK.
function certificateHash(apk) {
    const valid = condition => requireValid(condition, '未找到有效的通用版签名信息');
    const end = apk.length - 22;
    valid(end > 32 && apk.readUInt32LE(end) === 0x06054b50 && apk.readUInt16LE(end + 20) === 0);
    const central = apk.readUInt32LE(end + 16);
    valid(central >= 32 && central < end && apk.toString('ascii', central - 16, central) === 'APK Sig Block 42');
    const limit = central - 24;
    const size = apk.readBigUInt64LE(limit);
    const begin = central - Number(size) - 8;
    valid(begin >= 0 && begin + 8 < limit && apk.readBigUInt64LE(begin) === size);
    function field(buffer, offset = 0) {
        valid(offset + 4 <= buffer.length);
        const end = offset + 4 + buffer.readUInt32LE(offset);
        valid(end > offset + 4 && end <= buffer.length);
        return buffer.subarray(offset + 4, end);
    }
    for (let pos = begin + 8; pos < limit;) {
        valid(pos + 12 <= limit);
        const next = pos + 8 + Number(apk.readBigUInt64LE(pos));
        valid(next >= pos + 12 && next <= limit);
        if (apk.readUInt32LE(pos + 8) === 0x7109871a) {
            const signers = field(apk.subarray(pos + 12, next));
            const first = field(signers);
            valid(first.length + 4 === signers.length);
            const data = field(first);
            const certificates = field(data, field(data).length + 4);
            return sha(field(certificates));
        }
        pos = next;
    }
    throw new Error('缺少 APK v2 签名信息');
}

function releaseInfo(html) {
    const match = html.match(/\bid="apk" href="(https:\/\/[^\/"\s]+\/releases\/(\d+\.\d+\.\d+)\/(KankanCommunity-\2\.apk))"/);
    const digest = html.match(/v(\d+\.\d+\.\d+) 文件 SHA-256<code>([a-f0-9]{64})<\/code>/);
    requireValid(match && match[1].startsWith(officialSite + '/releases/') && digest && digest[1] === match[2] && html.includes('>v' + match[2] + '</a>') &&
        html.split('id="apk"').length === 2,
        '下载页的版本、文件名和校验信息不一致');
    const [, primary, version, name] = match;
    const link = releaseRepo + '/releases/download/v' + version + '/' + name;
    requireValid(html.includes('id="github-apk" href="' + link + '"') &&
        html.split('id="github-apk"').length === 2 && html.split('/releases/download/').length === 2,
        '备用下载必须指向同版本的 GitHub 正式安装包');
    return {primary, link, version, name, hash: digest[2]};
}

function readRelease(dir, release) {
    const expected = [release.name, sums, signer];
    const files = fs.readdirSync(dir);
    requireValid(files.length === expected.length && expected.every(name => files.includes(name)),
        '发行目录中只能有对应通用版 APK、SHA256SUMS.txt 和 CERTIFICATE-SHA256.txt');
    const apk = readFile(path.join(dir, release.name), 128 * 1024 * 1024, dir);
    const checksum = readFile(path.join(dir, sums), 256, dir);
    const cert = readFile(path.join(dir, signer), 128, dir);
    requireValid(sha(apk) === release.hash &&
        checksum.toString('utf8').replace(/\r?\n$/, '') === release.hash + '  ' + release.name,
        'APK 或 SHA256SUMS.txt 与下载页不一致');
    requireValid(cert.toString('utf8').replace(/\r?\n$/, '') === certificateHash(apk),
        'CERTIFICATE-SHA256.txt 与 APK 签名证书不一致');
    return new Map([[release.name, apk], [sums, checksum], [signer, cert]]);
}

function readQr(filename) {
    const png = readFile(filename, 2 * 1024 * 1024);
    requireValid(png.length > 44 && png.subarray(0, 8).toString('hex') === '89504e470d0a1a0a' &&
        png.toString('ascii', 12, 16) === 'IHDR' && png.readUInt32BE(16) >= 100 &&
        png.readUInt32BE(16) === png.readUInt32BE(20) && png.subarray(-8).toString('hex') === '49454e44ae426082',
        '请提供已解码核对的正方形 PNG 二维码');
    return png;
}

function metadata(html, origin, base) {
    return html.replace(/^ *<(?:link rel="canonical" href|meta property="og:(?:url|image)" content)="([^"]+)">\r?\n/gm,
        (line, original) => {
            if (!base) return '';
            requireValid(original.startsWith(origin), '页面元数据与站点入口不一致');
            return line.replace(original, base + original.slice(origin.length));
        });
}

function localLinks(text) {
    return text.replace(/\bhref="((?:(?:\.{1,2}|family|practice|cards)\/)+)(?=["?])/g, 'href="$1index.html')
        .replace(/'(\.\.\/(?:practice\/|cards\/)?)' \+ (query|suffix)/g, "'$1index.html' + $2");
}

function downloadPage(html, release, folder, base, qr) {
    const apk = folder + release.name;
    const latest = release.link.split('/releases/')[0] + '/releases/latest';
    html = html.replace('href="' + release.primary + '"', 'href="' + apk + '" download')
        .replace(/<details><summary>微信里点了下载没反应，怎么办？<\/summary>[\s\S]*?<\/details>/,
            base ? '<details><summary>微信里点了下载没反应，怎么办？</summary>\n' +
                '            <p>在右上角菜单选择「在浏览器中打开」，再点下载。也可以用电脑在本页下载安装包，复制到 U 盘。</p>\n          </details>' : '')
        .replace(/<details><summary>如何更新或核对安装包？<\/summary>\s*<p>.*?<\/p>/,
            '<details id="verify"><summary>如何更新或核对安装包？</summary>\n' +
            '            <p>请核对<a href="' + folder + sums + '">文件摘要</a>和<a href="' + folder + signer +
            '">签名证书指纹</a>。升级请使用同一签名的新版覆盖安装。播放器免费，无需会员或激活码。</p>')
        .replace('href="' + latest + '">版本记录', 'href="' + folder + sums + '">文件摘要')
        .replace('href="' + latest + '">v', 'href="#verify">v');
    if (qr) {
        html = html.replace(/<a href="https:\/\/[^"]+" class="address">[^<]+<\/a>/,
            '<a href="' + base + '" class="address">' + base.slice(8) + '</a>');
    } else {
        html = html.replace(/ *<a class="scan" id="open-qr"[\s\S]*?<\/a>\r?\n/, '')
            .replace(/ *<dialog id="qr"[\s\S]*?<\/dialog>\r?\n/, '')
            .replace('网页上的码用于打开下载页。', '');
        if (base) html = html.replace('<p id="wechat"', '<p>把 <a class="address" href="' + base +
            '">' + base.slice(8) + '</a> 发给家人，就能打开下载页。</p>\n          <p id="wechat"');
    }
    if (!base) {
        html = html.replace(/ *<a class="backup" id="github-apk"[\s\S]*?<\/a>\r?\n/, '')
            .replace(/ *<p id="wechat"[^<]*<\/p>\r?\n/, '')
            .replaceAll('下载安卓版 APK', '打开安卓安装包')
            .replace('用电脑下载 APK，复制到 U 盘。', '解压整个文件夹，把 releases 目录下的 APK 复制到 U 盘。')
            .replace('用手机浏览器点「打开安卓安装包」，打开下载的文件，按系统提示安装。',
                '先解压整个文件夹，在文件管理器中打开 releases 目录下的 APK，按系统提示安装。');
    }
    requireValid(html.includes('id="apk" href="' + apk + '"') && html.includes('href="' + folder + sums + '"')
        && html.includes('href="' + folder + signer + '"') && !html.includes('/releases/latest') &&
        (base ? html.includes('id="github-apk" href="' + release.link + '"') : !html.includes('/releases/download/')) &&
        Boolean(qr) === html.includes('download/qr.png') &&
        (!qr || html.includes('href="' + base + '" class="address"')), '请检查下载页的链接模板');
    return html;
}

// Make old or mistyped download links return a real 404, never the home page.
function addCloudflareFiles(files, folder, release, base) {
    requireValid(base && new URL(base).pathname === '/', 'Cloudflare 独立站需提供域名根目录');
    files.set('_headers', [
        '/*',
        '  Referrer-Policy: no-referrer',
        '  X-Content-Type-Options: nosniff',
        // Revalidate HTML, CSS and JS together. Header rules match paths without the version query.
        ...[...pages, ...runtimeFiles].flatMap(name => ['/' + name.replace(/index\.html$/, ''),
            '  Cache-Control: public, max-age=0, must-revalidate, no-transform']),
        '/404.html',
        '  Cache-Control: public, max-age=0, no-transform',
        '/' + folder + release.name,
        '  Content-Type: application/vnd.android.package-archive',
        '  Content-Disposition: attachment; filename="' + release.name + '"',
        '  Cache-Control: public, max-age=31536000, immutable, no-transform',
        ''
    ].join('\n'));
    files.set('404.html', [
        '<!doctype html><html lang="zh-CN"><head><meta charset="utf-8">',
        '<meta name="viewport" content="width=device-width, initial-scale=1">',
        '<title>链接已失效 · 看看TV</title><meta name="robots" content="noindex">',
        '<style>body{font:18px/1.7 system-ui,sans-serif;margin:12vh auto;max-width:34em;padding:1em;color:#081846;background:#fffaf3}img{border-radius:14px}a{background:#ffdb42;color:inherit;padding:.7em 1.2em;border-radius:14px;display:inline-block;font-weight:650}</style></head>',
        '<body><main><img src="/icon.png" alt="" width="64" height="64"><h1>这个链接已失效</h1>',
        '<p>请回到下载页获取最新版。看看TV 免费使用，无需会员或激活码。</p>',
        '<a href="/">回到下载页</a></main></body></html>\n'
    ].join(''));
}

function renderSite(options) {
    const base = baseUrl(options['base-url']);
    requireValid(!options.qr || base, '提供二维码时还要指定 --base-url');
    requireValid(!fs.lstatSync(docs).isSymbolicLink(), '网站目录不能是链接');

    const source = file => readFile(path.join(docs, file), 8 * 1024 * 1024, docs);
    const home = source(pages[0]).toString('utf8');
    const canonical = home.match(/<link rel="canonical" href="(https:\/\/[^"]+\/)">/)?.[1];
    requireValid(canonical, '下载页缺少规范入口');
    const release = releaseInfo(home);
    const folder = 'releases/' + release.version + '/';
    const project = release.link.split('/releases/')[0];
    const sourceLink = project + '/tree/release/community';
    const files = new Map();
    if (options.qr) files.set('download/qr.png', readQr(options.qr));

    for (const file of [...pages, ...assets]) {
        let data = file === pages[0] ? home : source(file);
        if (file.endsWith('.html') || file.endsWith('.js')) {
            data = data.toString('utf8');
            if (file === pages[0]) data = downloadPage(data, release, folder, base, options.qr);
            if (file.endsWith('.html')) {
                data = runtimeLinks(data, file, Boolean(base));
                data = metadata(data, canonical, base).replaceAll('href="' + project + '"', 'href="' + sourceLink + '"');
                for (const [, attr, url] of data.matchAll(/\b(src|href|srcset|content)="((?:https?:)?\/\/[^"]+)"/gi)) {
                    const backup = base && file === pages[0] && url === release.link;
                    requireValid((base && url.startsWith(base)) || (attr === 'href' && (url === sourceLink || backup)),
                        '外部链接仅限通用版源码和对应的 GitHub 备用安装包');
                }
            }
            if (file === 'download/site.js' && !options.qr) {
                data = data.replace(/const opener = [\s\S]+?(?=if \(\/MicroMessenger)/, '');
                if (!base) data = data.replace(/if \(\/MicroMessenger[\s\S]*$/, '');
                requireValid(!data.includes('open-qr') && data.includes('chooseGuide('), '请检查扫码逻辑');
            }
            if (!base) data = localLinks(data);
            requireValid(!(base ? data.replaceAll(base, '') : data).includes(canonical), '仍有原站点的绝对链接');
        }
        files.set(file, data);
    }
    if (options.cloudflare) addCloudflareFiles(files, folder, release, base);
    return {files, folder, release, base};
}

function exportSite(options) {
    requireValid(options.output && options.release, '请指定 --output 和 --release');
    const releaseDir = fs.realpathSync.native(options.release);
    requireValid(!inside(repo, releaseDir), '发行文件须放在仓库外');
    const output = path.resolve(options.output);
    let ancestor = output;
    while (!fs.lstatSync(ancestor, {throwIfNoEntry: false})) {
        const parent = path.dirname(ancestor);
        requireValid(parent !== ancestor, '找不到输出目录所在的磁盘');
        ancestor = parent;
    }
    requireValid(ancestor !== output, '输出目录已存在，请使用全新目录');
    const real = fs.realpathSync.native(ancestor);
    requireValid(!inside(repo, real) && !inside(releaseDir, real), '输出目录须在仓库和发行目录之外');

    const {files, folder, release, base} = renderSite(options);
    for (const [name, data] of readRelease(releaseDir, release)) files.set(folder + name, data);

    // Build beside the destination, only making the complete tree visible after all writes succeed.
    const parent = path.dirname(output);
    fs.mkdirSync(parent, {recursive:true});
    const stage = fs.mkdtempSync(path.join(parent, '.kankan-site-'));
    try {
        for (const [name, data] of files) {
            const target = path.join(stage, name);
            fs.mkdirSync(path.dirname(target), {recursive:true});
            fs.writeFileSync(target, data, {flag:'wx'});
        }
        requireValid(!fs.lstatSync(output, {throwIfNoEntry:false}), '输出目录已存在');
        fs.renameSync(stage, output);
    } catch (error) {
        if (path.dirname(stage) === parent && path.basename(stage).startsWith('.kankan-site-')) {
            fs.rmSync(stage, {recursive:true, force:true});
        }
        throw error;
    }
    return {version: release.version, sha256: release.hash, files: files.size, online: Boolean(base), qr: Boolean(options.qr)};
}

if (require.main === module) {
    try {
        const options = Object.fromEntries(['output', 'release', 'base-url', 'qr'].map(key => [key, {type:'string'}]));
        options.cloudflare = {type:'boolean'};
        const {values, tokens} = parseArgs({options, tokens:true});
        requireValid(tokens.length === Object.keys(values).length && Object.values(values).every(value => value === true || value.trim()),
            '参数不能重复或为空');
        console.log(JSON.stringify(exportSite(values)));
    } catch (error) {
        console.error(error.message);
        process.exitCode = 1;
    }
}

module.exports = {exportSite, renderSite, releaseInfo, readRelease, runtimeLinks};
