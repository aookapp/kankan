'use strict';

const assert = require('node:assert/strict');
const { spawnSync } = require('node:child_process');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const test = require('node:test');
const { gzipSync } = require('node:zlib');
const { run } = require('../deploy/content/entry');

const repo = path.resolve(__dirname, '..');
const entry = path.join(repo, 'deploy/content/entry.js');
const read = (dir, file) => fs.readFileSync(path.join(dir, file), 'utf8');
const write = (dir, file, value) => fs.writeFileSync(path.join(dir, file), value);
const now = Date.parse('2026-12-14T12:15:00+08:00');
const playlist = '#EXTM3U\n#EXTINF:-1 tvg-id="one",测试台\nhttps://example.org/first\n';
const xml = '<tv><channel id="one"><display-name>测试台</display-name></channel>' +
  '<programme channel="one" start="20261214120000 +0800" stop="20261214130000 +0800">' +
  '<title>午间新闻</title></programme>' +
  '<programme channel="one" start="20261215120000 +0800" stop="20261215130000 +0800">' +
  '<title>明日节目</title></programme></tv>';

function temporary(t) {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'content-test-'));
  t.after(() => fs.rmSync(directory, { recursive: true, force: true }));
  return directory;
}

function workspace(t, profile, filename = 'sources.json') {
  const root = temporary(t);
  const input = path.join(root, 'input'), output = path.join(root, 'output');
  fs.mkdirSync(input);
  fs.mkdirSync(output);
  write(input, filename, JSON.stringify(profile));
  write(input, 'cn.m3u', playlist);
  write(input, 'guide.xml.gz', gzipSync(xml));
  write(output, 'cn.m3u', 'previous playlist');
  write(output, 'epg.xml', 'previous guide');
  const calls = [];
  return { input, output, now, calls, request: async url => {
    calls.push(url);
    throw new Error('Only fixtures are allowed');
  } };
}

test('the image includes the exact module closure and public offline examples', () => {
  const docker = read(repo, 'deploy/content/Dockerfile').replaceAll('\r\n', '\n');
  const ignore = read(repo, '.dockerignore').split(/\r?\n/).filter(s => s && !s.startsWith('#'));
  assert.equal(ignore[0], '**');
  assert.match(docker, /^FROM node:22-bookworm-slim$/m);
  assert.match(docker, /RUN npm ci --omit=dev --ignore-scripts --no-audit --no-fund/);
  assert.match(docker, /^USER 10001:10001$/m);
  assert.match(docker, /ENTRYPOINT \["node", "--max-old-space-size=384", "--max-semi-space-size=8", /);
  assert.match(docker, /^CMD \["sample"\]$/m);
  assert.doesNotMatch(docker, /<<|^(ADD|ARG|ENV|EXPOSE|VOLUME)\b|--platform/m);
  const copies = docker.split('\n').filter(line => line.startsWith('COPY '))
    .flatMap(line => line.split(/\s+/).slice(1, -1));
  const wanted = new Set(['package.json', 'package-lock.json', 'config/example.json',
    'examples/channels.m3u', 'examples/local.txt', 'examples/guide.xml']);
  function visit(name) {
    if (wanted.has(name)) return;
    wanted.add(name);
    for (const [, dependency] of read(repo, name).matchAll(/require\('(\.[^']+)'\)/g)) {
      visit(path.posix.join(path.posix.dirname(name), dependency + '.js'));
    }
  }
  visit('deploy/content/entry.js');
  assert.deepEqual(copies.sort(), [...wanted].sort());
  const directories = ['config', 'deploy', 'deploy/content', 'examples', 'scripts'];
  const expected = ['.dockerignore', 'deploy/content/Dockerfile', ...directories, ...wanted].sort();
  assert.deepEqual(ignore.filter(s => s.startsWith('!')).map(s => s.slice(1)).sort(), expected);
  for (const dir of directories) assert.ok(ignore.includes(dir + '/**'));
  for (const file of wanted) {
    assert.ok(fs.statSync(path.join(repo, file)).isFile());
    if (file === 'package-lock.json') continue;
    for (const [, host] of read(repo, file).matchAll(/https?:\/\/([^/\s"']+)/g)) {
      assert.equal(host, 'example.org');
    }
  }
});

test('manual Compose mounts inputs read-only and bounds the one-shot process', () => {
  const compose = read(repo, 'deploy/content/compose.yaml').replaceAll('\r\n', '\n');
  assert.match(compose, /context: \.\.\/\.\.\n\s+dockerfile: deploy\/content\/Dockerfile/);
  const version = read(repo, 'android/AndroidManifest.xml').match(/android:versionName="(\d+\.\d+\.\d+)"/)?.[1];
  assert.ok(version, 'A matching application release version is required');
  assert.ok(compose.split('\n').some(line => line.trim() === 'image: kankan-content:' + version));
  assert.match(compose, /target: \/input\n\s+read_only: true/);
  assert.match(compose, /target: \/output\n\s+bind:/);
  assert.equal(compose.match(/create_host_path: false/g)?.length, 2);
  for (const key of ['INPUT', 'OUTPUT']) assert.ok(compose.includes('KANKAN_CONTENT_' + key + ':?'));
  assert.match(compose, /mem_limit: 640m\n\s+memswap_limit: 640m/);
  assert.match(compose, /restart: "no"/);
  assert.match(compose, /cap_drop: \[ALL\]/);
  assert.match(compose, /no-new-privileges:true/);
  assert.doesNotMatch(compose, /^\s*(ports|expose|privileged|env_file|command|environment|devices):|docker\.sock/m);
});

test('default CLI ignores inherited configuration and removes all offline scratch files', t => {
  const temp = temporary(t);
  const env = { ...process.env, TMPDIR: temp, TEMP: temp, TMP: temp,
    KANKAN_CONFIG: 'unused', KANKAN_CONFIG_JSON: 'invalid', KANKAN_OUTPUT: path.join(temp, 'unused') };
  const cli = (...args) => spawnSync(process.execPath, ['--max-old-space-size=384',
    '--max-semi-space-size=8', entry, ...args], { env, cwd: temp, encoding: 'utf8', timeout: 30000 });
  const result = cli();
  assert.equal(result.status, 0, result.stderr);
  const sample = JSON.parse(result.stdout);
  assert.equal(sample.mode, 'sample');
  assert.deepEqual(sample.files['epg.xml'], { channels: 3, programmes: 3 });
  assert.equal(sample.files['cn.m3u'].links, 2);
  assert.equal(sample.files['hn.m3u'].links, 3);
  assert.doesNotMatch(result.stdout, /https?:|unused/);
  for (const args of [['publish'], ['guide', '--publish']]) {
    const rejected = cli(...args);
    assert.equal(rejected.status, 2);
    assert.equal(rejected.stdout, '');
  }
  assert.deepEqual(fs.readdirSync(temp), []);
});

test('update fuses sources, validates private batches and leaves all originals in place', async t => {
  const config = { playlists: { cn: [{ file: 'cn.m3u' }, { file: 'extra.txt' },
    { file: 'optional.txt', optional: true }] }, epg: [{ file: 'guide.xml.gz' }], epgWindow: 'current' };
  const job = workspace(t, config);
  write(job.input, 'extra.txt', '示例,#genre#\n第二台,https://example.org/second\n');
  const first = await run('update', job);
  assert.match(first.folder, /^update-[A-Za-z0-9]+$/);
  assert.equal(first.files['cn.m3u'].channels, 2);
  assert.equal(first.files['epg.xml'].programmes, 2);
  assert.equal(first.warnings, 1);
  const batch = path.join(job.output, first.folder);
  const old = read(batch, 'cn.m3u');
  assert.match(old, /example\.org\/second/);
  write(job.input, 'extra.txt', '示例,#genre#\n第二台,https://example.org/changed\n');
  const second = await run('update', job);
  assert.notEqual(first.folder, second.folder);
  assert.equal(read(batch, 'cn.m3u'), old);
  assert.match(read(path.join(job.output, second.folder), 'cn.m3u'), /example\.org\/changed/);
  assert.equal(read(job.input, 'cn.m3u'), playlist);
  assert.equal(read(job.input, 'sources.json'), JSON.stringify(config));
  assert.equal(read(job.output, 'cn.m3u'), 'previous playlist');
  assert.equal(read(job.output, 'epg.xml'), 'previous guide');
  assert.deepEqual(job.calls, []);
  assert.doesNotMatch(JSON.stringify(first), /https?:|测试台|午间新闻/);
});

test('a playlist-only profile also works with no implicit guide or remote ranking', async t => {
  const job = workspace(t, { playlists: { cn: [{ file: 'cn.m3u' }] },
    ranking: { cn: { home: true, probe: true } } }, 'profile.json');
  const result = await run('update', job);
  assert.deepEqual(Object.keys(result.files), ['cn.m3u']);
  assert.deepEqual(job.calls, []);
});

test('guide only reads XMLTV and local channel names, reuses cache and never generates playlists', async t => {
  const source = 'https://example.org/listings.xml';
  const job = workspace(t, {
    playlists: { cn: [{ url: 'https://example.org/do-not-fetch.m3u' }] }, epg: [{ url: source }],
  });
  job.request = async url => {
    job.calls.push(url);
    assert.equal(url, source);
    return new Response(xml);
  };
  const first = await run('guide', job);
  assert.equal(first.nowPlaying, 1);
  assert.equal(first.tomorrow, 1);
  assert.equal(first.cached, 0);
  assert.match(first.folder, /^guide-\d+-[0-9a-f]+$/);
  const batch = path.join(job.output, first.folder);
  assert.deepEqual(fs.readdirSync(batch).sort(), ['epg.xml', 'report.json']);
  assert.match(read(batch, 'epg.xml'), /午间新闻/);
  const cache = path.join(job.output, 'guide-cache');
  const saved = path.join(cache, fs.readdirSync(cache)[0]);
  fs.utimesSync(saved, new Date(now - 1000), new Date(now - 1000));
  const second = await run('guide', job);
  assert.equal(second.cached, 1);
  assert.notEqual(first.folder, second.folder);
  assert.deepEqual(job.calls, [source]);
  assert.equal(read(job.input, 'cn.m3u'), playlist);
  assert.equal(read(job.output, 'cn.m3u'), 'previous playlist');
  assert.equal(read(job.output, 'epg.xml'), 'previous guide');
  assert.doesNotMatch(JSON.stringify(first) + read(batch, 'report.json'), /https?:|测试台|午间新闻/);
});

test('failed updates, missing sources and ambiguous or overlapping paths preserve existing batches', async t => {
  const job = workspace(t, { playlists: { cn: [{ file: 'cn.m3u' }] } });
  await assert.rejects(run('update', { ...job, output: job.input }));
  await assert.rejects(run('guide', { ...job, output: path.dirname(job.input) }));
  write(job.input, 'profile.json', '{}');
  await assert.rejects(run('update', job));
  fs.unlinkSync(path.join(job.input, 'profile.json'));
  for (const file of ['../output/cn.m3u', 'missing.m3u', 'bad.m3u']) {
    write(job.input, 'bad.m3u', 'no channels');
    write(job.input, 'sources.json', JSON.stringify({ playlists: { cn: [{ file }] } }));
    await assert.rejects(run('update', job));
  }
  assert.deepEqual(fs.readdirSync(job.output).sort(), ['cn.m3u', 'epg.xml']);
  assert.equal(read(job.output, 'cn.m3u'), 'previous playlist');
  assert.equal(read(job.output, 'epg.xml'), 'previous guide');
  assert.deepEqual(job.calls, []);
});

test('a linked subdirectory cannot redirect the processor outside the input mount', async t => {
  const job = workspace(t, { playlists: { cn: [{ file: 'link/cn.m3u' }] } });
  fs.symlinkSync(job.output, path.join(job.input, 'link'), process.platform === 'win32' ? 'junction' : 'dir');
  await assert.rejects(run('update', job), /Invalid input/);
  assert.equal(read(job.output, 'cn.m3u'), 'previous playlist');
});
