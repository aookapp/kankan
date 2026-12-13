const fs = require('node:fs');
const path = require('node:path');
const os = require('node:os');
const { execFileSync } = require('node:child_process');

const files = ['cn.m3u', 'hn.m3u', 'epg.xml'];

function run(script, cwd) {
  const env = { ...process.env };
  if (script !== 'index-hn.js') {
    delete env.KANKAN_PROBE_TOKEN;
    delete env.TENCENT_API_URL;
    delete env.KANKAN_HOME_URL;
    delete env.KANKAN_HOME_READ_TOKEN;
  }
  execFileSync(process.execPath, [path.join(__dirname, script)], { cwd, env, stdio: 'inherit' });
}

function update(destination, generate = run) {
  const stage = fs.mkdtempSync(path.join(os.tmpdir(), 'kankan-'));
  try {
    for (const script of ['index-hn.js', 'index-cn.js', 'epg-merge.js', 'validate.js']) {
      generate(script, stage);
    }
    // Read all outputs before replacing any file. Keep the previous batch for rollback.
    const changes = files.map(name => {
      const file = path.join(destination, name);
      const previous = fs.existsSync(file) ? fs.readFileSync(file) : null;
      const next = fs.readFileSync(path.join(stage, name));
      return { file, previous, next };
    });
    const written = [];
    const replace = (file, contents) => {
      const temp = file + '.' + path.basename(stage) + '.tmp';
      fs.writeFileSync(temp, contents, { flag: 'wx' });
      try {
        fs.renameSync(temp, file);
      } finally {
        fs.rmSync(temp, { force: true });
      }
    };
    try {
      for (const change of changes) {
        replace(change.file, change.next);
        written.push(change);
      }
    } catch (error) {
      for (const { file, previous } of written.reverse()) {
        if (previous) replace(file, previous);
        else fs.rmSync(file, { force: true });
      }
      throw error;
    }
  } finally {
    fs.rmSync(stage, { recursive: true, force: true });
  }
}

if (require.main === module) update(process.cwd());
module.exports = { update };
