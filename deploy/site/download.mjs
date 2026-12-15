// Bind ASSETS and run this worker first only for /releases/*.
// All reads stay in the deployed asset bundle. No upstream URL is accepted.
const apk = /^\/releases\/(\d+\.\d+\.\d+)\/(KankanCommunity-\1\.apk)$/;

function matchesValidator(value, headers) {
    if (value === null) return true;
    if (value.startsWith('"') && value.endsWith('"')) return value === headers.get('etag');
    return value === headers.get('last-modified') && Number.isFinite(Date.parse(value));
}

function interval(match, size) {
    const [, left, right] = match;
    const start = left ? Number(left) : Math.max(0, size - Number(right));
    const end = left && right ? Math.min(Number(right), size - 1) : size - 1;
    return start <= end ? {start, end} : null;
}

function contentLength(headers) {
    const raw = headers.get('content-length');
    return raw !== null && /^\d+$/.test(raw) && Number.isSafeInteger(Number(raw)) ? Number(raw) : null;
}

async function countBytes(body) {
    const reader = body.getReader();
    let total = 0;
    for (;;) {
        const {done, value} = await reader.read();
        if (done) return total;
        total += value.byteLength;
    }
}

// Consume only up to the end of the requested interval. Never allocate an APK-sized buffer.
function slice(body, skip, remaining) {
    const reader = body.getReader();
    const sliced = new ReadableStream({
        async pull(controller) {
            for (;;) {
                const {done, value} = await reader.read();
                if (done) throw new Error('Incomplete APK response');
                if (skip >= value.byteLength) {
                    skip -= value.byteLength;
                    continue;
                }
                const part = value.subarray(skip, skip + remaining);
                skip = 0;
                remaining -= part.byteLength;
                controller.enqueue(part);
                if (!remaining) {
                    controller.close();
                    await reader.cancel().catch(() => {});
                }
                return;
            }
        },
        cancel(reason) { return reader.cancel(reason); }
    });
    // Workers determines Content-Length from the body type, not just the header.
    return typeof FixedLengthStream === 'function' ? sliced.pipeThrough(new FixedLengthStream(remaining)) : sliced;
}

function full(asset, headers, head) {
    return new Response(head ? null : asset.body, {headers});
}

export default {
    async fetch(request, env) {
        const file = apk.exec(new URL(request.url).pathname);
        const head = request.method === 'HEAD';
        if (!file || (!head && request.method !== 'GET')) return env.ASSETS.fetch(request);

        // Resolve conditions on the original representation. The worker handles Range itself.
        const forwarded = new Headers({'accept-encoding':'identity'});
        for (const key of ['if-match', 'if-none-match', 'if-modified-since', 'if-unmodified-since']) {
            if (request.headers.has(key)) forwarded.set(key, request.headers.get(key));
        }
        const read = method => env.ASSETS.fetch(new Request(request.url, {
            method, headers:forwarded, redirect:'manual'
        }));
        let asset = await read(request.method);
        if (asset.status !== 200) return asset;

        const headers = new Headers(asset.headers);
        if (headers.has('content-encoding') && headers.get('content-encoding') !== 'identity') return asset;
        headers.set('accept-ranges', 'bytes');
        if (!headers.has('content-type')) headers.set('content-type', 'application/vnd.android.package-archive');
        if (!headers.has('content-disposition')) headers.set('content-disposition', 'attachment; filename="' + file[2] + '"');

        let size = contentLength(headers);
        if (head) {
            if (size === null) {
                const source = await read('GET');
                if (source.status === 200 && source.body && source.headers.get('etag') === headers.get('etag')) {
                    headers.set('content-length', String(await countBytes(source.body)));
                } else await source.body?.cancel();
            }
            return full(asset, headers, true);
        }

        // Malformed, unsupported and multipart ranges are ignored, as are stale If-Range values.
        const match = /^bytes=(\d*)-(\d*)$/i.exec(request.headers.get('range') || '');
        if (!match || (!match[1] && !match[2]) || !matchesValidator(request.headers.get('if-range'), headers)) {
            return full(asset, headers, false);
        }
        if (size === null) {
            // Some ASSETS responses omit the length. Count chunks and reopen the same immutable
            // asset instead of retaining a copy of every download in the isolate.
            size = asset.body ? await countBytes(asset.body) : 0;
            asset = await read('GET');
            if (asset.status !== 200 || asset.headers.get('etag') !== headers.get('etag') ||
                    asset.headers.get('content-encoding') !== headers.get('content-encoding')) return asset;
            size = contentLength(asset.headers) ?? size;
        }
        const range = interval(match, size);
        for (const key of ['transfer-encoding', 'content-md5', 'content-digest', 'digest']) headers.delete(key);
        if (!range || !asset.body) {
            await asset.body?.cancel();
            headers.set('content-range', 'bytes */' + size);
            headers.set('content-length', '0');
            headers.set('cache-control', 'no-store');
            return new Response(null, {status:416, headers});
        }
        const length = range.end - range.start + 1;
        headers.set('content-range', 'bytes ' + range.start + '-' + range.end + '/' + size);
        headers.set('content-length', String(length));
        return new Response(slice(asset.body, range.start, length), {status:206, headers});
    }
};
