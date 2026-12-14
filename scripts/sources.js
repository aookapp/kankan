const fs = require('node:fs/promises');
const { gunzipSync } = require('node:zlib');
const { ProfileError } = require('./config');

const MAX_PLAYLIST = 16 * 1024 * 1024;
const MAX_GUIDE = 128 * 1024 * 1024;

async function readBytes(input, limit, request) {
  if (input.file) {
    const stat = await fs.stat(input.file);
    if (!stat.isFile() || stat.size > limit) throw new Error('Invalid input file');
    return fs.readFile(input.file);
  }
  // Never forward user-supplied credentials with a redirect.
  const sensitive = Object.keys(input.headers || {}).some(key => !/^user-agent$/i.test(key));
  const response = await request(input.url, {
    headers: input.headers,
    redirect: sensitive ? 'error' : 'follow',
    signal: AbortSignal.timeout(15000),
  });
  if (!response.ok || !response.body || Number(response.headers.get('content-length')) > limit) {
    await response.body?.cancel();
    throw new Error('Invalid response');
  }
  const chunks = [];
  let bytes = 0;
  for await (const chunk of response.body) {
    bytes += chunk.length;
    if (bytes > limit) throw new Error('Input too large');
    chunks.push(chunk);
  }
  return Buffer.concat(chunks);
}

async function readText(input, guide, request) {
  const limit = guide ? MAX_GUIDE : MAX_PLAYLIST;
  let bytes = await readBytes(input, limit, request);
  if (bytes.length > limit) throw new Error('Input too large');
  if (bytes[0] === 0x1f && bytes[1] === 0x8b) {
    bytes = gunzipSync(bytes, { maxOutputLength: limit });
  }
  const text = new TextDecoder('utf-8', { fatal: true }).decode(bytes);
  if (!text.trim() || /^\s*<(?:!DOCTYPE\s+html|html)\b/i.test(text)) throw new Error('Invalid source');
  return text;
}

// Process inputs in configuration order, including after a previous source
// succeeds. A broken required source must never promote a partial batch.
async function eachSource(inputs, name, consume, { request = fetch, warn = console.warn, loadGuide } = {}) {
  for (const [index, input] of inputs.entries()) {
    try {
      if (name === 'epg' && loadGuide) await loadGuide(input, index, text => consume(text, index));
      else consume(await readText(input, name === 'epg', request), index);
    } catch {
      const message = name + ' source #' + (index + 1) + ' is unavailable or invalid';
      if (!input.optional) throw new ProfileError(message);
      warn(message + ' (optional, skipped)');
    }
  }
}

module.exports = { eachSource, readText };
