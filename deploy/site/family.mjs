import download from './download.mjs';

const apkType = 'application/vnd.android.package-archive';
const filePath = '/family/download';
const home = '/family/';

const closed = '<div id="family-closed">';
const opened = '<div id="family-open" hidden>';
const button = '<a class="button primary" id="family-apk">';

const unavailable = `<!doctype html>
<html lang="zh-CN">
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>暂未开放下载 · 看看电视</title>
<style>
body{margin:10vh auto;padding:0 1.4rem;max-width:34rem;background:#fff9f1;color:#14213d;font:1.15rem/1.8 system-ui,sans-serif}
h1{font-size:1.9rem}a{display:inline-block;margin:0 1rem .7rem 0;color:#14213d;font-weight:700;text-underline-offset:.25rem}
</style>
<h1>暂未开放下载</h1>
<p>看看电视公益版当前不可下载。你也可以使用黄色图标的看看TV 通用版，自行添加有权使用的频道。</p>
<p>软件免费，无需激活。请勿向他人支付激活费用。</p>
<nav><a href="/family/">回到公益版</a><a href="/">黄色通用版下载页</a></nav>
</html>`;

function deny(head, status = 403) {
    const headers = new Headers({
        'Content-Type': 'text/html; charset=utf-8',
        'Cache-Control': 'no-store, no-transform',
        'X-Content-Type-Options': 'nosniff'
    });
    if (status === 405) headers.set('Allow', 'GET, HEAD');
    return new Response(head ? null : unavailable, {status, headers});
}

function discard(response) {
    response?.body?.cancel().catch(() => {});
}

// The administrator configures one direct URL. Neither the page URL nor a
// visitor's request headers participate in selecting the upstream file.
function fileSource(env, site) {
    const enabled = env.FAMILY_DOWNLOAD_ENABLED;
    if (enabled !== 'true' && enabled !== true) return null;
    const raw = env.FAMILY_APK_URL;
    if (typeof raw !== 'string' || !/^https:\/\//i.test(raw.trim())) return null;
    try {
        const url = new URL(raw.trim());
        return validSource(url, site) ? url : null;
    } catch {
        return null;
    }
}

function validSource(url, site) {
    const host = url.hostname;
    return url.protocol === 'https:' && !url.port && !url.username && !url.password &&
        !url.href.includes('#') && host !== site.hostname && host.length <= 253 &&
        /^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z][a-z0-9-]+$/.test(host) &&
        !/\.(?:local|localhost|internal|lan|home|arpa|invalid|test|onion|example|corp|private)$/.test(host);
}

function allowedRedirect(from, target, site) {
    if (!validSource(target, site)) return false;
    if (from.origin === target.origin) return true;
    return from.hostname === 'github.com' &&
        /^\/[^/]+\/[^/]+\/releases\/(?:download\/[^/]+|latest\/download)\//.test(from.pathname) &&
        ['release-assets.githubusercontent.com', 'objects.githubusercontent.com',
            'github-releases.githubusercontent.com'].includes(target.hostname);
}

async function requestFile(source, method, partial, signal) {
    let url = source.url;
    const headers = {'Accept-Encoding': 'identity'};
    if (partial) headers.Range = 'bytes=0-3';
    for (let hops = 0; hops <= 3; hops++) {
        const response = await source.fetchPackage(new Request(url.href, {
            method, headers, redirect: 'manual', signal, cache: 'no-store'
        }));
        if (![301, 302, 303, 307, 308].includes(response.status)) return response;
        discard(response);
        const location = response.headers.get('location');
        if (!location || hops === 3) return null;
        const target = new URL(location, url);
        if (!allowedRedirect(url, target, source.site) || url.href === target.href) return null;
        url = target;
    }
    return null;
}

function fileInfo(response, partial) {
    if (!response || response.redirected || response.headers.has('location')) return null;
    const h = response.headers;
    const type = (h.get('content-type') || '').split(';')[0].trim().toLowerCase();
    if (type !== apkType && type !== 'application/octet-stream') return null;
    if ((h.get('content-encoding') || 'identity').toLowerCase() !== 'identity') return null;
    let size = h.get('content-length');
    if (partial && response.status === 206) {
        const range = /^bytes 0-3\/(\d+)$/i.exec(h.get('content-range') || '');
        if (!range || (size !== null && size !== '4')) return null;
        size = range[1];
    } else if (response.status !== 200 || h.has('content-range')) return null;
    if (size !== null && (!/^\d+$/.test(size) || !Number.isSafeInteger(Number(size)) || Number(size) < 4)) return null;
    return {size, etag: h.get('etag')};
}

// Peek only at the ZIP header. A real APK still requires release-time signing
// checks. Do not buffer an entire installer or lose bytes spanning two chunks.
async function apkStream(body, probe, size) {
    if (!body) return null;
    const reader = body.getReader();
    const signature = [0x50, 0x4b, 0x03, 0x04];
    const first = [];
    let consumed = 0;
    let streaming = false;
    try {
        while (consumed < signature.length) {
            const {done, value} = await reader.read();
            if (done) return null;
            if (!value.byteLength) continue;
            first.push(value);
            for (let i = 0; i < value.byteLength && consumed < signature.length; i++) {
                if (value[i] !== signature[consumed]) return null;
                consumed++;
            }
        }
        if (probe) return true;
        const stream = new ReadableStream({
            start(controller) {
                for (const chunk of first) controller.enqueue(chunk);
                first.length = 0;
            },
            async pull(controller) {
                const {done, value} = await reader.read();
                if (done) controller.close();
                else controller.enqueue(value);
            },
            cancel(reason) { return reader.cancel(reason); }
        });
        const output = size !== null && typeof FixedLengthStream === 'function'
            ? stream.pipeThrough(new FixedLengthStream(Number(size))) : stream;
        streaming = true;
        return output;
    } finally {
        if (!streaming) reader.cancel().catch(() => {});
    }
}

async function probeFile(source) {
    if (!source.url) return null;
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), 5000);
    let response;
    try {
        response = await requestFile(source, 'HEAD', false, controller.signal);
        if (response?.status !== 405 && response?.status !== 501) return fileInfo(response, false);
        discard(response);
        response = await requestFile(source, 'GET', true, controller.signal);
        const info = fileInfo(response, true);
        return info && await apkStream(response.body, true, info.size) ? info : null;
    } catch {
        return null;
    } finally {
        clearTimeout(timer);
        if (!response?.body?.locked) discard(response);
    }
}

async function servePackage(source, head) {
    const probe = await probeFile(source);
    if (!probe) return deny(head);
    const headers = new Headers({
        'Cache-Control': 'no-store, no-transform',
        'Content-Type': apkType,
        'Content-Disposition': 'attachment; filename="KankanTV-Family.apk"',
        'X-Content-Type-Options': 'nosniff'
    });
    if (probe.size !== null) headers.set('Content-Length', probe.size);
    if (head) return new Response(null, {headers});

    // The timeout covers the upstream headers and first bytes only, so that a
    // slow phone can finish downloading after the stream has been handed off.
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), 15000);
    let response;
    try {
        response = await requestFile(source, 'GET', false, controller.signal);
        const file = fileInfo(response, false);
        if (!file || (probe.size && file.size && probe.size !== file.size) ||
            (probe.etag && file.etag && probe.etag !== file.etag)) return deny(false);
        const body = await apkStream(response.body, false, file.size ?? probe.size);
        if (!body) return deny(false);
        if (file.size !== null) headers.set('Content-Length', file.size);
        return new Response(body, {headers});
    } catch {
        return deny(false);
    } finally {
        clearTimeout(timer);
        if (!response?.body?.locked) discard(response);
    }
}

async function landing(request, env, head, source) {
    // Rebuild each response from the closed static page, even on conditional or range requests.
    const page = await env.ASSETS.fetch(new Request(request.url, {
        method: request.method, headers: {'Accept-Encoding': 'identity'}, redirect: 'manual'
    }));
    const headers = new Headers(page.headers);
    for (const key of ['content-length','content-encoding','etag','last-modified','content-md5',
        'content-range','accept-ranges','set-cookie','cdn-cache-control','cloudflare-cdn-cache-control']) {
        headers.delete(key);
    }
    headers.set('Cache-Control', 'no-store, no-transform');
    if (head || page.status !== 200) {
        if (head) discard(page);
        return new Response(head ? null : page.body, {status: page.status, headers});
    }
    let html = await page.text();
    const matches = [closed, opened, button].every(tag => html.includes(tag) && html.indexOf(tag) === html.lastIndexOf(tag));
    if (matches && await probeFile(source)) {
        html = html.replace(closed, '<div id="family-closed" hidden>')
            .replace(opened, '<div id="family-open">')
            .replace(button, '<a class="button primary" id="family-apk" href="/family/download">');
    }
    headers.set('Content-Type', 'text/html; charset=utf-8');
    return new Response(html, {headers});
}

export function createWorker(fetchPackage) {
    return {
        async fetch(request, env) {
            const site = new URL(request.url);
            const {pathname, search} = site;
            const head = request.method === 'HEAD';
            const asset = pathname === filePath || pathname.startsWith(filePath + '/');
            if (!asset && pathname !== '/family' && pathname !== home && pathname !== home + 'index.html') {
                return download.fetch(request, env);
            }
            if (!head && request.method !== 'GET') return deny(false, 405);
            const source = {url: fileSource(env, site), site, fetchPackage};
            if (asset) {
                if (search || (pathname !== filePath && pathname !== filePath + '/')) return deny(head);
                return servePackage(source, head);
            }
            return landing(request, env, head, source);
        }
    };
}
