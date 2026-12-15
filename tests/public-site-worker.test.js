'use strict';

const {test} = require('node:test');
const assert = require('node:assert/strict');
const {pathToFileURL} = require('node:url');
const path = require('node:path');
const fs = require('node:fs');
const worker = import(pathToFileURL(path.resolve(__dirname, '../deploy/site/public.mjs')).href);

const root = 'https://example.org';
const internal = 'https://release.internal/approved.apk';
const slug = '/family/download';
const mediaType = 'application/vnd.android.package-archive';
const content = Uint8Array.from([80, 75, 3, 4, 1, 2, 3, 4]);
const closed = '<div id="family-closed">';
const opened = '<div id="family-open" hidden>';
const anchor = '<a class="button primary" id="family-apk">';
const homepage = [
    '<!doctype html><main><div id="family-download">',
    closed + '暂未开放下载</div>',
    opened + anchor + '下载看看电视公益版</a></div>',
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

function setup() {
    const serviceCalls = [];
    const assetCalls = [];
    const env = {
        FAMILY_DOWNLOAD_ENABLED: 'true',
        FAMILY_RELEASE: {
            fetch(request) {
                serviceCalls.push(request);
                return binary(request.method);
            }
        },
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
    const send = async (route, method = 'GET', headers = {}) =>
        (await worker).default.fetch(new Request(root + route, {method, headers}), env, {});
    return {env, serviceCalls, assetCalls, send};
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
    assert.doesNotMatch(text, /approved\.apk|release\.internal|KankanTV-Family|do-not-forward/);
}

test('disabled and missing bindings never attempt a family download', async () => {
    for (const flag of [false,'false','0','TRUE','1','yes',1,undefined,null,'true ']) {
        const ctx = setup();
        ctx.env.FAMILY_DOWNLOAD_ENABLED = flag;
        const landing = await ctx.send('/family/?edition=family&enabled=true');
        assert.equal(landing.headers.get('cache-control'), 'no-store, no-transform');
        assert.equal(await landing.text(), homepage);
        await denied(await ctx.send(slug));
        await denied(await ctx.send(slug + '/', 'HEAD'), true);
        assert.equal(ctx.serviceCalls.length, 0);
        assert.equal(ctx.assetCalls.length, 1);
    }
    for (const binding of ['missing','not-bound','public-assets']) {
        const ctx = setup();
        ctx.env.FAMILY_RELEASE = binding === 'public-assets' ? ctx.env.ASSETS :
            binding === 'missing' ? undefined : {name: 'fixture'};
        assert.equal(await (await ctx.send('/family/')).text(), homepage);
        await denied(await ctx.send(slug));
        assert.equal(ctx.assetCalls.length, 1);
    }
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
    assert.deepEqual(ctx.serviceCalls.map(call => call.method),['HEAD','HEAD','HEAD','HEAD']);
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
        assert.equal(ctx.serviceCalls.length,0);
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
    assert.equal(ctx.serviceCalls.length,0);
    assert.equal(ctx.assetCalls.length,0);
});

test('GET and HEAD use only the approved file and a fresh, anonymous service request', async () => {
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
        for (const name of ['etag','set-cookie','authorization','x-internal-only','location']) {
            assert.equal(r.headers.get(name),null);
        }
        if (method==='HEAD') assert.equal(r.body,null);
        else assert.deepEqual(new Uint8Array(await r.arrayBuffer()), content);
    }
    assert.equal(ctx.assetCalls.length,0);
    assert.deepEqual(ctx.serviceCalls.map(call=>call.method),['HEAD','GET','HEAD']);
    for (const req of ctx.serviceCalls) {
        assert.equal(req.url,internal);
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
        const ctx=setup();
        ctx.env.FAMILY_RELEASE.fetch=failure;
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
        const ctx=setup();
        ctx.env.FAMILY_RELEASE.fetch=request=>request.method==='HEAD'?binary('HEAD'):failure();
        await denied(await ctx.send(slug));
    }
});

test('a valid stream of unknown length never acquires a fabricated length', async () => {
    const ctx=setup();
    ctx.env.FAMILY_RELEASE.fetch=req=>binary(req.method,200,{'content-type':mediaType,'content-length':null});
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
    assert.equal(ctx.serviceCalls.length,0);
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
    assert.equal(visible
        .replace('<div id="family-closed" hidden>',closed)
        .replace('<div id="family-open">',opened)
        .replace('id="family-apk" href="/family/download"','id="family-apk"'),published);
    assert.deepEqual(ctx.serviceCalls.map(req => req.method), ['HEAD']);
});
