'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const os = require('node:os');
const { spawnSync } = require('node:child_process');

const server = path.resolve(__dirname, '..', 'server');
const load = name => fs.readFileSync(path.join(server, 'deploy', name), 'utf8').replaceAll('\r\n', '\n');
const docker = load('quality.Dockerfile');
const compose = load('compose.yaml');
const standby = load('compose.standby.yaml');
const code = load('start.py');

test('quality build copies only runtime files and uses a native architecture Python image', () => {
  assert.match(docker, /^FROM python:3\.10-slim-bookworm$/m);
  assert.equal(load('requirements.txt').trim(), 'gunicorn==27.0.1');
  assert.doesNotMatch(docker, /^ADD |--platform|^ARG |^EXPOSE /m);
  assert.deepEqual(docker.split('\n').filter(line => line.startsWith('COPY ')), [
    'COPY deploy/requirements.txt ./requirements.txt',
    'COPY quality.py regional_quality.py region_db.py index.html report.js ./',
    'COPY deploy/start.py ./start.py',
  ]);
  for (const item of ['quality.py', 'regional_quality.py', 'region_db.py', 'index.html', 'report.js']) {
    assert.ok(fs.statSync(path.join(server, item)).isFile());
  }
  assert.ok(code);
  assert.match(docker, /^USER 10001:10001$/m);
  assert.match(docker, /^ENTRYPOINT \["python", "-B", "\/app\/start.py"\]$/m);
});

test('Compose isolates the service and fails closed on missing external mounts', () => {
  assert.match(compose, /services:\n  quality:\n    build:\n      context: \.\.\n      dockerfile: deploy\/quality\.Dockerfile/);
  assert.match(compose, /network_mode: host/);
  assert.doesNotMatch(compose, /^\s*(ports|privileged|container_name|devices|platform|cap_add):|docker\.sock|HOME_(READ|WRITE)_TOKEN/m);
  for (const name of ['ENV_FILE', 'STATE_DIR', 'REGION_FILE', 'CATALOG_FILE']) {
    assert.ok(compose.includes('${KANKAN_QUALITY_' + name + ':?'), name);
  }
  assert.equal(compose.match(/create_host_path: false/g)?.length, 3);
  assert.equal(compose.match(/read_only: true/g)?.length, 3);
  for (const file of ['regions.bin', 'rank-catalog.json']) {
    assert.ok(compose.includes('target: /app/' + file + '\n        read_only: true'));
  }
  assert.ok(compose.includes('target: /state\n        bind:'));
  assert.ok(compose.includes('KANKAN_DB: /state/quality.sqlite'));
  assert.ok(compose.includes('${KANKAN_QUALITY_UID:-10001}:${KANKAN_QUALITY_GID:-10001}'));
  assert.ok(compose.includes('${KANKAN_QUALITY_INIT:-0}'));
  assert.match(compose, /cap_drop: \[ALL\]/);
  assert.match(compose, /no-new-privileges:true/);
  assert.match(compose, /noexec,size=16m/);
  assert.match(compose, /driver: local[\s\S]*max-size: "5m"[\s\S]*max-file: "3"/);
  assert.ok(compose.includes('${KANKAN_QUALITY_HEALTH_INTERVAL:-60s}'));
  assert.ok(compose.includes('test: ["CMD", "python", "-B", "/app/start.py", "health"]'));
});

function offline(t, checks) {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'quality-deploy-'));
  t.after(() => fs.rmSync(directory, { recursive: true, force: true }));
  const python = process.platform === 'win32' ? 'python.exe' : 'python3';
  const command = [
    'import os, sys, sqlite3, json, http.client',
    'from pathlib import Path',
    'from unittest.mock import patch',
    'sys.path.insert(0, sys.argv[1])',
    'root = Path.cwd()',
    "scope = {'__name__': 'quality_entrypoint'}",
    "exec(compile(sys.stdin.buffer.read(), 'start.py', 'exec'), scope)",
    checks,
  ].join('\n');
  const env = { PATH: process.env.PATH, TEMP: directory, TMP: directory, TMPDIR: directory };
  if (process.platform === 'win32') env.SystemRoot = process.env.SystemRoot;
  const run = spawnSync(python, ['-B', '-I', '-c', command, server], {
    cwd: directory, env, input: code, timeout: 20000, encoding: 'utf8',
  });
  if (run.error?.code === 'ENOENT') return t.skip('Python 3 required for container preflight tests');
  assert.ifError(run.error);
  assert.equal(run.status, 0, run.stderr);
}

test('startup preserves legacy samples, refuses an accidental empty database and permits deliberate setup', t => {
  offline(t, `
from quality import Store
check = scope['check_database']
file = root / 'quality.sqlite'
def denied():
    try:
        check(file, False)
    except (SystemExit, sqlite3.DatabaseError):
        return
    raise AssertionError('invalid database accepted')
denied()
assert not file.exists()
check(file, True)
assert not file.exists()
file.write_bytes(b'not sqlite')
denied()
file.unlink()
with sqlite3.connect(file) as db:
    db.execute('CREATE TABLE unrelated (x INTEGER)')
denied()
with db:
    db.execute('CREATE TABLE samples (id TEXT, time INTEGER, ok INTEGER, firstMs INTEGER, width INTEGER, height INTEGER, PRIMARY KEY(id,time))')
    db.execute("INSERT INTO samples VALUES ('old',1,1,500,640,360)")
db.close()
before = file.read_bytes()
check(file, False)
assert file.read_bytes() == before
Store(str(file), 'w' * 32, 'r' * 32)
with sqlite3.connect(file) as db:
    assert db.execute('SELECT id FROM samples').fetchall() == [('old',)]
    names = {r[0] for r in db.execute("SELECT name FROM sqlite_master WHERE type='table'")}
    assert {'samples', 'community', 'http_samples', 'http_community', 'regional_votes', 'regional_salts'} <= names
db.close()
`);
});

test('loopback health check uses a read-only HTTP route, and the worker respects the rehearsal port', t => {
  offline(t, `
for invalid in ['0', '65536', '22', '3000,4000', 'test']:
    os.environ['KANKAN_QUALITY_PORT'] = invalid
    try:
        scope['port']()
    except SystemExit:
        continue
    raise AssertionError('bad port accepted')
del os.environ['KANKAN_QUALITY_PORT']
assert scope['port']() == 18761
os.environ['KANKAN_QUALITY_PORT'] = '28761'
with patch.object(http.client, 'HTTPConnection') as http_mock, patch.object(sqlite3, 'connect') as sql:
    client = http_mock.return_value
    reply = client.getresponse.return_value
    reply.status = 200
    reply.read.return_value = b'{"region":"00","carrier":"unknown"}'
    scope['health']()
    http_mock.assert_called_once_with('127.0.0.1', 28761, timeout=3)
    client.request.assert_called_once_with('GET', '/v1/region')
    sql.assert_not_called()
    reply.status = 503
    try:
        scope['health']()
    except SystemExit:
        pass
    else:
        raise AssertionError('failed response accepted')
os.environ['GUNICORN_CMD_ARGS'] = '--workers 4'
scope['check_mounts'] = lambda: None
with patch.object(os, 'execv') as launch:
    scope['start']()
    command = launch.call_args.args[1]
    assert command[-1] == 'quality:create_app()'
    assert command[command.index('--bind')+1] == '127.0.0.1:28761'
    assert command[command.index('--workers')+1] == '1'
    assert command[command.index('--threads')+1] == '2'
    assert 'GUNICORN_CMD_ARGS' not in os.environ
`);
});

test('service identity, private database directory and both external data files are required before launch', t => {
  offline(t, `
import region_db, regional_quality, stat
from types import SimpleNamespace
check = scope['check_mounts']
os.environ['KANKAN_DB'] = str(root / 'quality.sqlite')
os.environ['KANKAN_RANK_CATALOG'] = str(root / 'rank-catalog.json')
owner = SimpleNamespace(st_uid=10001, st_gid=10001, st_mode=stat.S_IFDIR | 0o700)
real_stat = Path.stat
def fake_stat(path, *args, **kwargs):
    return owner if path == root else real_stat(path, *args, **kwargs)
def denied():
    try:
        check()
    except SystemExit:
        return
    raise AssertionError('preflight accepted invalid state')
with patch.object(Path, 'stat', fake_stat), patch.object(os, 'geteuid', create=True, return_value=10001) as uid, \\
        patch.object(os, 'getegid', create=True, return_value=10001), \\
        patch.object(region_db, '_read', return_value=None) as regions, \\
        patch.object(regional_quality, 'catalog', return_value=None) as catalog:
    scope['check_database'] = lambda db, init: None
    denied()
    regions.return_value = (b'', 1, 1)
    denied()
    catalog.return_value = object()
    check()
    owner.st_mode = stat.S_IFDIR | 0o755
    denied()
    owner.st_mode = stat.S_IFDIR | 0o700
    uid.return_value = 0
    denied()
`);
});

test('standby uses the same image and a separate project with no mounted state or credential sources', () => {
  assert.doesNotMatch(docker, /<<|^# syntax=/m);
  assert.match(compose, /KANKAN_QUALITY_STANDBY: "0"/);
  assert.match(standby, /^name: kankan-quality-standby$/m);
  assert.match(standby, /KANKAN_QUALITY_STANDBY: "1"/);
  assert.equal(standby.match(/^    image: .+$/m)[0], compose.match(/^    image: .+$/m)[0]);
  assert.match(standby, /network_mode: host/);
  assert.match(standby, /deploy\/quality\.Dockerfile/);
  assert.doesNotMatch(standby, /env_file|volumes:|secrets:|configs:|TOKEN|_FILE|_DIR|_DB|_INIT|_CATALOG|ports:/);
  assert.equal(standby.slice(standby.indexOf('    read_only: true\n    tmpfs:')),
    compose.slice(compose.indexOf('    read_only: true\n    tmpfs:')));
});

test('standby launches without imports, tokens, data or database initialization; invalid modes fail closed', t => {
  offline(t, `
os.environ['KANKAN_QUALITY_STANDBY'] = '1'
os.environ['KANKAN_QUALITY_INIT'] = '1'
def no_data():
    raise AssertionError('called database preflight')
scope['check_mounts'] = no_data
with patch.object(os, 'geteuid', return_value=10001, create=True) as uid, \\
        patch.object(os, 'getegid', return_value=10001, create=True), patch.object(os, 'execv') as launch:
    scope['start']()
    command = launch.call_args.args[1]
    assert command[-1] == 'start:standby'
    assert command[command.index('--bind')+1] == '127.0.0.1:18761'
    uid.return_value = 0
    try:
        scope['start']()
    except SystemExit:
        pass
    else:
        raise AssertionError('standby accepted root')
    uid.return_value = 10001
    os.environ['KANKAN_QUALITY_STANDBY'] = 'yes'
    try:
        scope['start']()
    except SystemExit:
        pass
    else:
        raise AssertionError('unknown mode started')
    launch.assert_called_once()
assert not {'quality', 'region_db', 'regional_quality'}.intersection(sys.modules)
assert not list(root.iterdir())
`);
});

test('loopback standby probe is mode-specific; reports, writes and static routes all return 503', t => {
  offline(t, `
import threading
from contextlib import closing
from wsgiref.simple_server import make_server, WSGIRequestHandler
class Handler(WSGIRequestHandler):
    def log_message(self, *args):
        pass
    def address_string(self):
        return self.client_address[0]
def fixture(env, respond):
    # wsgiref closes a socket with unread POST bytes before the client can
    # receive 503 on Windows. Only the loopback harness drains its own fixture.
    size = int(env.get('CONTENT_LENGTH') or 0)
    assert size == (2 if env['REQUEST_METHOD'] == 'POST' else 0)
    assert env['wsgi.input'].read(size) == (b'{}' if size else b'')
    return scope['standby'](env, respond)
with make_server('127.0.0.1', 0, fixture, handler_class=Handler) as service:
    os.environ['KANKAN_QUALITY_PORT'] = str(service.server_port)
    os.environ['KANKAN_QUALITY_STANDBY'] = '1'
    thread = threading.Thread(target=service.serve_forever, args=(0.02,), daemon=True)
    thread.start()
    try:
        with patch.object(sqlite3, 'connect', side_effect=AssertionError('database touched')):
            scope['health']()
            for method, route in [('GET', '/'), ('GET', '/report.js'), ('GET', '/v1/region'),
                    ('GET', '/v1/nearby'), ('GET', '/v1/quality?metric=http'), ('GET', '/v1/community'),
                    ('POST', '/v1/community'), ('POST', '/v1/report'), ('POST', '/healthz'),
                    ('GET', '/healthz?x=1')]:
                with closing(http.client.HTTPConnection('127.0.0.1', service.server_port, timeout=3)) as client:
                    client.request(method, route, body=b'{}' if method == 'POST' else None)
                    response = client.getresponse()
                    assert response.status == 503, (method, route, response.status)
                    assert response.getheader('Cache-Control') == 'no-store'
                    assert json.loads(response.read()) == {'mode': 'standby'}
            os.environ['KANKAN_QUALITY_STANDBY'] = '0'
            try:
                scope['health']()
            except SystemExit:
                pass
            else:
                raise AssertionError('active probe accepted a standby service')
    finally:
        service.shutdown()
        thread.join(3)
assert not list(root.iterdir())
`);
});
