const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const os = require('node:os');
const { update } = require('../scripts/update');

test('late failures preserve all files and a valid batch replaces all three', t => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'kankan-update-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const names = ['cn.m3u', 'hn.m3u', 'epg.xml'];
  const read = () => names.map(name => fs.readFileSync(path.join(dir, name), 'utf8'));
  for (const name of names) fs.writeFileSync(path.join(dir, name), 'old');
  const generate = (script, stage) => {
    const name = { 'index-cn.js': 'cn.m3u', 'index-hn.js': 'hn.m3u', 'epg-merge.js': 'epg.xml' }[script];
    if (name) fs.writeFileSync(path.join(stage, name), name);
  };
  assert.throws(() => update(dir, (script, stage) => {
    if (script === 'validate.js') throw new Error('bad guide');
    generate(script, stage);
  }), /bad guide/);
  assert.deepEqual(read(), names.map(() => 'old'));
  update(dir, generate);
  assert.deepEqual(read(), names);
});
