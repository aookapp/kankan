import download from './download.mjs';

const packageUrl = 'https://release.internal/approved.apk';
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

function releaseReady(response) {
    if (response.status !== 200 || response.redirected || response.headers.has('location')) return false;
    const headers = response.headers;
    const type = (headers.get('content-type') || '').split(';')[0].trim().toLowerCase();
    if (type !== apkType && type !== 'application/octet-stream') return false;
    if (headers.has('content-range') || (headers.get('content-encoding') || 'identity') !== 'identity') return false;
    const size = headers.get('content-length');
    return size === null || (/^\d+$/.test(size) && Number.isSafeInteger(Number(size)) && Number(size) > 0);
}

// Construct a fresh service-binding request. No caller-controlled URL, headers or credentials.
async function readPackage(env, method) {
    const service = env.FAMILY_RELEASE;
    if ((env.FAMILY_DOWNLOAD_ENABLED !== 'true' && env.FAMILY_DOWNLOAD_ENABLED !== true) ||
        !service || service === env.ASSETS || typeof service.fetch !== 'function') return null;

    let response;
    try {
        response = await service.fetch(new Request(packageUrl, {
            method,
            headers: {'Accept-Encoding': 'identity'},
            redirect: 'manual',
            ...(method === 'HEAD' ? {signal: AbortSignal.timeout(5000)} : {})
        }));
        if (releaseReady(response) && (method === 'HEAD' || response.body)) return response;
    } catch {
        // Missing package, unavailable binding and transport errors all leave the gate closed.
    }
    discard(response);
    return null;
}

async function servePackage(env, head) {
    const probe = await readPackage(env, 'HEAD');
    if (!probe) return deny(head);
    discard(probe);
    const file = head ? probe : await readPackage(env, 'GET');
    if (!file) return deny(head);

    // A release may have been withdrawn or replaced between HEAD and GET.
    for (const key of ['content-length', 'etag']) {
        if (probe.headers.has(key) && file.headers.has(key) && probe.headers.get(key) !== file.headers.get(key)) {
            discard(file);
            return deny(head);
        }
    }
    const headers = new Headers({
        'Cache-Control': 'no-store, no-transform',
        'Content-Type': apkType,
        'Content-Disposition': 'attachment; filename="KankanTV-Family.apk"',
        'X-Content-Type-Options': 'nosniff'
    });
    const size = file.headers.get('content-length') ?? probe.headers.get('content-length');
    if (size !== null) headers.set('Content-Length', size);
    return new Response(head ? null : file.body, {headers});
}

async function landing(request, env, head) {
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
    if (matches) {
        const probe = await readPackage(env, 'HEAD');
        if (probe) {
            discard(probe);
            html = html.replace(closed, '<div id="family-closed" hidden>')
                .replace(opened, '<div id="family-open">')
                .replace(button, '<a class="button primary" id="family-apk" href="/family/download">');
        }
    }
    headers.set('Content-Type', 'text/html; charset=utf-8');
    return new Response(html, {headers});
}

export default {
    async fetch(request, env, ctx) {
        const {pathname, search} = new URL(request.url);
        const head = request.method === 'HEAD';
        const asset = pathname === filePath || pathname.startsWith(filePath + '/');
        if (!asset && pathname !== '/family' && pathname !== home && pathname !== home + 'index.html') {
            return download.fetch(request, env, ctx);
        }
        if (!head && request.method !== 'GET') return deny(false, 405);
        if (asset) {
            if (search || (pathname !== filePath && pathname !== filePath + '/')) return deny(head);
            return servePackage(env, head);
        }
        return landing(request, env, head);
    }
};
