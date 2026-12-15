'use strict';

const {test} = require('node:test');
const assert = require('node:assert/strict');
const {pathToFileURL} = require('node:url');
const path = require('node:path');
const fs = require('node:fs');
const worker = import(pathToFileURL(path.resolve(__dirname, '../deploy/site/family.mjs')).href);

const root = 'https://example.org';
const packageUrl = 'https://files.example.org/stable.apk?version=2&format=android';
const slug = '/family/download';
const mediaType = 'application/vnd.android.package-archive';
const content = Uint8Array.from([80, 75, 3, 4, 1, 2, 3, 4]);
const closed = '<div id="family-closed">';
const opened = '<div id="family-open" hidden>';
const anchor = '<a class="button primary" id="family-apk">';
const homepage = [
    '<!doctype html><main><div id="family-download">',
    closed + '暂未开放下载</div>',
    opened + anchor + '免费下载</a></div>',
    '</div><p>软件免费，无需激活。</p></main>'
].join('');

function binary(method, status = 200, metadata = {}) {
    const headers = new Headers({
        'Content-Type': 'application/octet-stream',
        'Content-Length': String(content.length),
        'Content-Disposition': 'attachment; filename="unapproved.bin"',
        'Cache-Control': 'public, max-age=86400',
        'ETag': '"package-one"',
        'Set-Cookie': 'fixture=private',
        'X-Internal-Only': 'do-not-forward'
    });
    for (const [name, value] of Object.entries(metadata)) {
        if (value === null) headers.delete(name);
        else headers.set(name, value);
    }
    return new Response(method === 'HEAD' ? null : content, {headers, status});
}

function setup(packageRequest = request => binary(request.method)) {
    const packageCalls = [];
    const assetCalls = [];
    const env = {
        FAMILY_DOWNLOAD_ENABLED: 'true',
        FAMILY_APK_URL: packageUrl,
        ASSETS: {
            fetch(request) {
                assetCalls.push(request);
                return new Response(request.method === 'HEAD' ? null : homepage, {headers:{
                    'Content-Type': 'text/html; charset=utf-8',
                    'Content-Length': String(Buffer.byteLength(homepage)),
                    'Content-Security-Policy': "default-src 'self'",
                    'Set-Cookie': 'static=test',
                    'ETag': '"page"',
                    'Last-Modified': 'Mon, 05 Jan 2026 00:00:00 GMT',
                    'Cache-Control': 'public, max-age=300'
                }});
            }
        }
    };
    const handler = worker.then(({createWorker}) => createWorker(request => {
        packageCalls.push(request);
        return packageRequest(request);
    }));
    const send = async (route, method = 'GET', headers = {}) =>
        (await handler).fetch(new Request(root + route, {method, headers}), env, {});
    return {env, packageCalls, assetCalls, send};
}

async function denied(response, head = false) {
    assert.equal(response.status, 403);
    assert.equal(response.headers.get('cache-control'), 'no-store, no-transform');
    assert.equal(response.headers.get('location'), null);
    assert.equal(response.headers.get('set-cookie'), null);
    assert.equal(response.headers.get('content-disposition'), null);
    assert.match(response.headers.get('content-type'), /^text\/html;/);
    if (head) return assert.equal(response.body, null);
    const text = await response.text();
    assert.match(text, /暂未开放下载/);
    assert.match(text, /href="\/family\/"/);
    assert.match(text, /href="\/"/);
    assert.match(text, /免费.*激活.*请勿向他人支付/);
    assert.doesNotMatch(text, /stable\.apk|files\.example\.org|KankanTV-Family|do-not-forward/);
}

test('the switch must be explicitly enabled and cannot be changed by the visitor', async () => {
    for (const flag of [false,'false','0','TRUE','1','yes',1,undefined,null,'true ']) {
        const ctx = setup();
        ctx.env.FAMILY_DOWNLOAD_ENABLED = flag;
        const landing = await ctx.send('/family/?edition=family&enabled=true');
        assert.equal(landing.headers.get('cache-control'), 'no-store, no-transform');
        assert.equal(await landing.text(), homepage);
        await denied(await ctx.send(slug));
        await denied(await ctx.send(slug + '/', 'HEAD'), true);
        assert.equal(ctx.packageCalls.length, 0);
        assert.equal(ctx.assetCalls.length, 1);
    }
});

test('an absent or invalid download URL stays closed without contacting any file host', async () => {
    for (const url of [
        undefined, null, false, 42, {}, '', '  ', '/relative.apk', 'not a URL',
        'http://files.example.org/stable.apk', 'https://files.example.org:8443/stable.apk',
        'https://name@files.example.org/stable.apk', 'https://files.example.org/stable.apk#download',
        'https://localhost/stable.apk', 'https://storage.local/stable.apk',
        'https://127.0.0.1/stable.apk', 'https://[::1]/stable.apk',
        root + '/family/download', root + '/different.apk'
    ]) {
        const ctx = setup();
        ctx.env.FAMILY_APK_URL = url;
        assert.equal(await (await ctx.send('/family/')).text(), homepage);
        await denied(await ctx.send(slug));
        await denied(await ctx.send(slug,'HEAD'),true);
        assert.equal(ctx.assetCalls.length, 1);
        assert.equal(ctx.packageCalls.length, 0);
    }
});

test('changing the address updates one stable link, and clearing it disables old buttons', async () => {
    const ctx = setup();
    const second = 'https://cdn.example.org/next.apk';
    for (const url of [packageUrl, second]) {
        ctx.env.FAMILY_APK_URL = url;
        const landing = await ctx.send('/family/?from=poster&url=https://ignored.example.org/');
        const html = await landing.text();
        assert.ok(html.includes('id="family-apk" href="/family/download">免费下载'));
        assert.ok(!html.includes(new URL(url).hostname));
        const result = await ctx.send(slug);
        assert.equal(result.status, 200);
        assert.deepEqual(new Uint8Array(await result.arrayBuffer()),content);
        assert.deepEqual(ctx.packageCalls.slice(-3).map(req => req.url), [url,url,url]);
    }
    ctx.env.FAMILY_APK_URL = '';
    await denied(await ctx.send(slug));
    assert.equal(await (await ctx.send('/family/')).text(), homepage);
    assert.equal(ctx.packageCalls.length, 6);
});

test('the HTML gate changes only the three agreed opening tags, without a page cache', async () => {
    const ctx = setup();
    const expected = homepage.replace(closed, '<div id="family-closed" hidden>')
        .replace(opened, '<div id="family-open">')
        .replace(anchor, '<a class="button primary" id="family-apk" href="/family/download">');
    for (const route of ['/family','/family/','/family/?from=poster','/family/index.html']) {
        const response = await ctx.send(route,'GET',{'if-none-match':'"page"',range:'bytes=0-1'});
        assert.equal(response.status,200);
        assert.equal(await response.text(),expected);
        assert.equal(response.headers.get('cache-control'),'no-store, no-transform');
        assert.equal(response.headers.get('content-security-policy'),"default-src 'self'");
        for (const name of ['etag','content-length','last-modified','set-cookie']) {
            assert.equal(response.headers.get(name),null);
        }
    }
    assert.deepEqual(ctx.packageCalls.map(call => call.method),['HEAD','HEAD','HEAD','HEAD']);
    const head=await ctx.send('/family/?edition=family','HEAD');
    assert.equal(head.status,200);
    assert.equal(head.body,null);
    assert.equal(head.headers.get('cache-control'),'no-store, no-transform');
    ctx.env.FAMILY_DOWNLOAD_ENABLED = 'false';
    assert.equal(await (await ctx.send('/family/')).text(),homepage);
    await denied(await ctx.send(slug));
});

test('missing or duplicated placeholders cannot partially open a download', async () => {
    for (const body of [homepage.replace(anchor,''), homepage + closed]) {
        const ctx = setup();
        ctx.env.ASSETS.fetch = () => new Response(body);
        assert.equal(await (await ctx.send('/family/')).text(),body);
        assert.equal(ctx.packageCalls.length,0);
    }
});

test('the public route never accepts a source path, query or mutating method', async () => {
    const ctx = setup();
    for (const route of [slug + '?v=1',slug + '/?source=custom',slug + '/another.apk',slug + '//']) {
        await denied(await ctx.send(route));
    }
    for (const method of ['POST','PUT','DELETE','OPTIONS']) {
        const r=await ctx.send(slug,method);
        assert.equal(r.status,405);
        assert.equal(r.headers.get('allow'),'GET, HEAD');
        assert.equal(r.headers.get('cache-control'),'no-store, no-transform');
    }
    assert.equal(ctx.packageCalls.length,0);
    assert.equal(ctx.assetCalls.length,0);
});

test('GET and HEAD use only the configured URL and a fresh, anonymous request', async () => {
    const ctx=setup();
    ctx.env.FAMILY_DOWNLOAD_ENABLED=true;
    const input = {cookie:'test=1',authorization:'fixture','x-fixture':'extra',
        range:'bytes=0-2','if-none-match':'"package-one"'};
    for (const [route, method] of [[slug,'GET'],[slug+'/','HEAD']]) {
        const r=await ctx.send(route,method,input);
        assert.equal(r.status,200);
        assert.equal(r.headers.get('content-type'),mediaType);
        assert.equal(r.headers.get('content-disposition'),'attachment; filename="KankanTV-Family.apk"');
        assert.equal(r.headers.get('content-length'),String(content.length));
        assert.equal(r.headers.get('cache-control'),'no-store, no-transform');
        assert.equal(r.headers.get('x-content-type-options'),'nosniff');
        assert.doesNotMatch(JSON.stringify([...r.headers]), /files\.example\.org|version=2|format=android/);
        for (const name of ['etag','set-cookie','authorization','x-internal-only','location']) {
            assert.equal(r.headers.get(name),null);
        }
        if (method==='HEAD') assert.equal(r.body,null);
        else assert.deepEqual(new Uint8Array(await r.arrayBuffer()), content);
    }
    assert.equal(ctx.assetCalls.length,0);
    assert.deepEqual(ctx.packageCalls.map(call=>call.method),['HEAD','GET','HEAD']);
    for (const req of ctx.packageCalls) {
        assert.equal(req.url,packageUrl);
        assert.equal(req.redirect,'manual');
        assert.equal(req.body,null);
        assert.equal(req.headers.get('accept-encoding'),'identity');
        for (const key of Object.keys(input)) assert.equal(req.headers.get(key),null);
    }
});

test('missing, redirected, partial, empty or unusable packages keep the gate closed', async () => {
    for (const failure of [
        () => { throw new Error('do-not-forward'); },
        () => Response.redirect(root + '/other',302),
        () => binary('HEAD',404), () => binary('HEAD',503), () => binary('HEAD',206),
        ...['0','-2','5.2','9007199254740992'].map(length=>()=>binary('HEAD',200,{'content-length':length})),
        () => binary('HEAD',200,{'content-type':'text/html; charset=utf-8'}),
        () => binary('HEAD',200,{'content-encoding':'gzip'}),
        () => binary('HEAD',200,{'content-range':'bytes 0-7/8'})
    ]) {
        const ctx=setup(failure);
        assert.equal(await (await ctx.send('/family/')).text(),homepage);
        await denied(await ctx.send(slug));
        await denied(await ctx.send(slug,'HEAD'),true);
    }
});

test('the package can be withdrawn between an affirmative check and GET', async () => {
    for (const failure of [
        () => {throw new Error('do-not-forward');},
        () => binary('GET',404), () => Response.redirect(root + '/different.apk'),
        () => binary('GET',200,{'content-type':'text/html'}),
        () => binary('GET',200,{'content-length':'100'}),
        () => binary('GET',200,{etag:'"replaced"'}),
        () => new Response(null,{headers:{'content-type':mediaType}})
    ]) {
        const ctx=setup(request=>request.method==='HEAD'?binary('HEAD'):failure());
        await denied(await ctx.send(slug));
    }
});

test('a valid stream of unknown length never acquires a fabricated length', async () => {
    const ctx=setup(req=>binary(req.method,200,{'content-type':mediaType,'content-length':null}));
    const response=await ctx.send(slug);
    assert.equal(response.headers.get('content-length'),null);
    assert.deepEqual(new Uint8Array(await response.arrayBuffer()),content);
});

test('the original worker still handles community ranges and other static content', async () => {
    const ctx=setup();
    ctx.env.ASSETS.fetch=()=>binary('GET',200,{'content-type':mediaType});
    const response=await ctx.send('/releases/2.1.0/KankanCommunity-2.1.0.apk','GET',{range:'bytes=1-3'});
    assert.equal(response.status,206);
    assert.deepEqual(new Uint8Array(await response.arrayBuffer()),content.slice(1,4));
    const other=await ctx.send('/family/cards/?edition=community');
    assert.equal(other.status,200);
    assert.deepEqual(new Uint8Array(await other.arrayBuffer()),content);
    assert.equal(ctx.packageCalls.length,0);
});

test('the deployed landing template defaults closed and changes no text outside the download controls', async () => {
    const ctx = setup();
    const published = fs.readFileSync(path.join(__dirname, '../docs/family/index.html'), 'utf8');
    ctx.env.ASSETS.fetch = () => new Response(published, {headers:{'Content-Type':'text/html'}});
    assert.ok(published.includes(closed) && published.includes(opened) && published.includes(anchor));
    assert.ok(!published.includes('href="/family/download"'));
    ctx.env.FAMILY_DOWNLOAD_ENABLED = false;
    assert.equal(await (await ctx.send('/family/?from=home')).text(),published);
    ctx.env.FAMILY_DOWNLOAD_ENABLED = true;
    const visible = await (await ctx.send('/family/?from=home')).text();
    assert.ok(visible.includes('<div id="family-closed" hidden>'));
    assert.ok(visible.includes('<div id="family-open">'));
    assert.ok(visible.includes('id="family-apk" href="/family/download"'));
    assert.match(visible, /id="family-apk"[^>]*>[^<]*免费下载/);
    assert.doesNotMatch(visible,/files\.example\.org|version=2|format=android/);
    // Keep the reminder visible when either button is hidden.
    for (const page of [published,visible]) {
        assert.match(page, /id="family-apk"[^>]*>免费下载<\/a>\s*<\/div>\s*<p class="caption">公益版免费，无需购买或找人激活。<\/p>/);
    }
    assert.equal(visible
        .replace('<div id="family-closed" hidden>',closed)
        .replace('<div id="family-open">',opened)
        .replace('id="family-apk" href="/family/download"','id="family-apk"'),published);
    assert.deepEqual(ctx.packageCalls.map(req => req.method), ['HEAD']);
});

test('the production entry keeps downloads closed by default and makes no upstream request', async t => {
    const outside = t.mock.method(globalThis, 'fetch', () => { throw new Error('Unexpected request'); });
    const entry = await import(pathToFileURL(path.resolve(__dirname, '../deploy/site/public.mjs')).href);
    const {ASSETS} = setup().env;
    for (const env of [
        {ASSETS},
        {ASSETS,FAMILY_APK_URL:packageUrl},
        {ASSETS,FAMILY_APK_URL:'',FAMILY_DOWNLOAD_ENABLED:'true'},
        {ASSETS,FAMILY_APK_URL:packageUrl,FAMILY_DOWNLOAD_ENABLED:'false'}
    ]) {
        const page = await entry.default.fetch(new Request(root + '/family/'),env,{});
        assert.equal(await page.text(),homepage);
        await denied(await entry.default.fetch(new Request(root + slug),env,{}));
    }
    assert.equal(outside.mock.callCount(),0);
});

test('same-origin file moves and release CDN redirects stay behind the fixed download link', async () => {
    for (const [url,location] of [
        [packageUrl, '/versions/example.apk'],
        ['https://github.com/example/player/releases/download/v1/app.apk',
            'https://release-assets.githubusercontent.com/github-production-release-asset/1/2?version=3']
    ]) {
        const target = new URL(location,url).href;
        const ctx = setup(req => req.url === url
            ? new Response(null,{status:302,headers:{Location:location,'Set-Cookie':'fixture=ignore'}})
            : binary(req.method,200,{'Content-Type':mediaType}));
        ctx.env.FAMILY_APK_URL = url;
        const page = await (await ctx.send('/family/')).text();
        assert.ok(page.includes('href="/family/download"'));
        for (const source of [url,target]) assert.ok(!page.includes(new URL(source).hostname));
        const res = await ctx.send(slug,'GET',{cookie:'a=b',authorization:'fixture'});
        assert.equal(res.status,200);
        assert.deepEqual(new Uint8Array(await res.arrayBuffer()),content);
        assert.equal(res.headers.get('location'),null);
        assert.equal(res.headers.get('set-cookie'),null);
        assert.ok(ctx.packageCalls.some(req => req.url === target && req.method === 'GET'));
        for (const request of ctx.packageCalls) {
            assert.ok(request.url === target || request.url === url);
            assert.equal(request.redirect,'manual');
            assert.equal(request.headers.get('cookie'),null);
            assert.equal(request.headers.get('authorization'),null);
        }
    }
});

test('unexpected redirects keep the button disabled without contacting the destination', async () => {
    for (const location of [
        'https://another.example.org/public.apk', root + slug, 'http://files.example.org/moved.apk',
        'https://release-assets.githubusercontent.com/unrelated.apk'
    ]) {
        const ctx = setup(() => Response.redirect(location,302));
        assert.equal(await (await ctx.send('/family/')).text(),homepage);
        await denied(await ctx.send(slug));
        assert.deepEqual(ctx.packageCalls.map(r => r.url),[packageUrl,packageUrl]);
    }
});

test('the response starts after the split file signature and streams the untouched remainder', async () => {
    let upstream;
    const ctx = setup(req => {
        if (req.method === 'HEAD') return binary('HEAD');
        const stream = new ReadableStream({
            start(controller) {
                upstream = controller;
                controller.enqueue(content.slice(0,1));
                controller.enqueue(content.slice(1,3));
                controller.enqueue(content.slice(3,6));
            }
        });
        return new Response(stream,{headers:binary('HEAD').headers});
    });
    const res = await ctx.send(slug);
    assert.equal(res.status,200);
    // The Worker must not wait for the entire package to arrive before responding.
    upstream.enqueue(content.slice(6));
    upstream.close();
    assert.deepEqual(new Uint8Array(await res.arrayBuffer()),content);
});

test('files with missing, truncated, or incorrect ZIP signatures are not served as APKs', async () => {
    for (const bytes of [
        Uint8Array.of(), Uint8Array.of(80,75,3), Uint8Array.of(80,75,3,0,1,2,3,4),
        new TextEncoder().encode('<html>no')
    ]) {
        const ctx = setup(req => req.method === 'HEAD'
            ? binary('HEAD')
            : new Response(bytes,{headers:binary('HEAD').headers}));
        await denied(await ctx.send(slug));
    }
});

test('hosts without HEAD support are checked by a four-byte GET, then downloaded in full', async () => {
    for (const status of [405,501]) {
        const ctx = setup(req => {
            if (req.method === 'HEAD') return new Response(null,{status});
            if (!req.headers.has('range')) return binary('GET');
            return new Response(content.slice(0,4),{status:206,headers:{
                'Content-Type':mediaType,'Content-Range':'bytes 0-3/8','Content-Length':'4',
                'ETag':'"package-one"'
            }});
        });
        const page = await (await ctx.send('/family/')).text();
        assert.ok(page.includes('href="/family/download"'));
        const file = await ctx.send(slug,'GET',{range:'bytes=1-3'});
        assert.equal(file.status,200);
        assert.equal(file.headers.get('content-range'),null);
        assert.equal(file.headers.get('content-length'),String(content.length));
        assert.deepEqual(new Uint8Array(await file.arrayBuffer()),content);
        assert.deepEqual(ctx.packageCalls.map(req => [req.method,req.headers.get('range')]),[
            ['HEAD',null],['GET','bytes=0-3'],['HEAD',null],['GET','bytes=0-3'],['GET',null]
        ]);
    }
});

test('a failed fallback probe never exposes an unverified package', async () => {
    for (const reply of [
        () => new Response(null,{status:503}),
        () => new Response('oops',{status:206,headers:{
            'content-type':mediaType,'content-range':'bytes 0-3/8','content-length':'4'}}),
        () => new Response(content.slice(0,4),{status:206,headers:{
            'content-type':mediaType,'content-range':'bytes 1-4/8','content-length':'4'}})
    ]) {
        const ctx=setup(req => req.method === 'HEAD' ? new Response(null,{status:405}) : reply());
        assert.equal(await (await ctx.send('/family/')).text(),homepage);
        await denied(await ctx.send(slug));
        assert.ok(!ctx.packageCalls.some(req => req.method==='GET' && !req.headers.has('range')));
    }
});

test('a maximum of three upstream redirects are followed for each file request', async () => {
    const chain = [packageUrl, ...[1,2,3,4].map(n => 'https://files.example.org/v' + n + '.apk')];
    for (const moves of [3,4]) {
        const ctx = setup(request => {
            const index = chain.indexOf(request.url);
            return index === moves ? binary(request.method) : Response.redirect(chain[index + 1],307);
        });
        const page = await (await ctx.send('/family/')).text();
        assert.equal(page.includes('href="/family/download"'), moves === 3);
        assert.doesNotMatch(page, /files\.example\.org|version=2|format=android/);
        assert.deepEqual(ctx.packageCalls.map(r => r.url),chain.slice(0,4));
        const response = await ctx.send(slug);
        if (moves === 4) {
            await denied(response);
            assert.equal(ctx.packageCalls.length,8);
        } else {
            assert.equal(response.status,200);
            assert.deepEqual(new Uint8Array(await response.arrayBuffer()),content);
            assert.deepEqual(ctx.packageCalls.filter(r => r.method==='GET').map(r => r.url),chain.slice(0,4));
        }
    }
});

test('when a server ignores the four-byte range, stop reading after a valid signature', async () => {
    let cancelled = 0;
    const ctx = setup(req => {
        if (req.method === 'HEAD') return new Response(null,{status:405});
        if (!req.headers.has('range')) return binary('GET');
        const body = new ReadableStream({
            start(controller) { controller.enqueue(content.slice(0,4)); },
            cancel() { cancelled++; }
        });
        return new Response(body,{status:200,headers:binary('HEAD').headers});
    });
    const response = await ctx.send(slug,'HEAD');
    assert.equal(response.status,200);
    assert.equal(response.body,null);
    assert.equal(response.headers.get('content-length'),String(content.length));
    assert.equal(cancelled,1);
});

test('ordinary site deployments preserve both dashboard settings and route only public entry points', () => {
    const config = JSON.parse(fs.readFileSync(path.join(__dirname, '../deploy/site/wrangler.example.jsonc'), 'utf8'));
    assert.equal(config.keep_vars, true);
    for (const key of ['FAMILY_APK_URL','FAMILY_DOWNLOAD_ENABLED']) {
        assert.equal(Object.hasOwn(config.vars || {}, key), false);
    }
    assert.equal(config.assets.binding,'ASSETS');
    assert.equal(config.workers_dev,false);
    assert.equal(config.preview_urls,false);
    assert.ok(!config.services && !config.routes && !config.route);
    assert.deepEqual(config.assets.run_worker_first, [
        '/releases/*','/family','/family/','/family/index.html','/family/download','/family/download/*'
    ]);
});
