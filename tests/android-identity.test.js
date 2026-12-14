'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.join(__dirname, '..', 'android');
const read = file => fs.readFileSync(path.join(root, file), 'utf8');
const manifest = read('AndroidManifest.xml');
const namespace = 'app.kankantv.player';

test('Android sources, reflection and update providers resolve to the same namespace', () => {
  assert.ok(manifest.includes('package="' + namespace + '"'));
  assert.ok(read('vstv/build.gradle').includes("namespace '" + namespace + "'"));
  const base = namespace.replaceAll('.', '/');
  for (const dir of ['src/', 'vstv/src/']) {
    const files = fs.readdirSync(path.join(root, dir, base)).filter(name => /\.(?:java|kt)$/.test(name));
    assert.ok(files.length);
    for (const name of files) {
      const declared = read(dir + base + '/' + name).match(/^package\s+([\w.]+)/m);
      assert.equal(declared?.[1], namespace, name);
    }
  }
  assert.ok(read('src/' + base + '/LiveActivity.java').includes('Class.forName("' + namespace + '.VsPanel")'));
  const update = read('vstv/updates/AndroidManifest.xml');
  assert.ok(update.includes('android:name="' + namespace + '.UpdateFiles"'));
  assert.ok(update.includes('android:authorities="${applicationId}.updates"'));
});

test('each edition has a separate identity and both launchers use the same aliases', () => {
  const build = read('build.ps1');
  for (const suffix of ['', '.community', '.custom']) {
    assert.ok(build.includes("'" + namespace + suffix + "'"));
  }
  const aliases = [...manifest.matchAll(/<activity-alias\s+android:name="([^"]+)"[\s\S]*?<\/activity-alias>/g)];
  const launcher = read('src/' + namespace.replaceAll('.', '/') + '/LauncherIcon.java');
  assert.equal(aliases.filter(([entry]) => entry.includes('android:enabled="true"')).length, 1);
  assert.equal(new Set(aliases.map(([, name]) => name)).size, aliases.length);
  for (const [entry, name] of aliases) {
    assert.ok(name.startsWith(namespace + '.Launch'));
    assert.ok(launcher.includes('"' + name.split('.').at(-1) + '"'));
    for (const category of ['LAUNCHER', 'LEANBACK_LAUNCHER']) {
      assert.ok(entry.includes('"android.intent.category.' + category + '"'));
    }
  }
});
