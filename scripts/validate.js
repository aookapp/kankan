const fs = require('node:fs');
const path = require('node:path');
const { validateRegions } = require('./regions');
const { expectedFiles, loadProfile, outputDirectory } = require('./config');
const { SaxesParser } = require('saxes');
const { validatePlaylist } = require('./playlist');
const { validateBlocklist } = require('./official-blocklist');

function validateGuide(xml) {
  const channels = new Set();
  const referenced = new Set();
  let programmes = 0;
  let depth = 0;
  const parser = new SaxesParser();
  parser.on('opentag', ({ name, attributes: a }) => {
    depth++;
    if (depth === 1 && name !== 'tv') throw new Error('Expected XMLTV root');
    if (depth !== 2) return;
    if (name === 'channel') {
      if (!a.id || channels.has(a.id)) throw new Error('Missing or duplicate channel ID');
      channels.add(a.id);
    }
    if (name === 'programme') {
      if (!a.channel || !a.start) throw new Error('Incomplete programme');
      referenced.add(a.channel);
      programmes++;
    }
  });
  parser.on('closetag', () => depth--);
  parser.write(xml).close();
  if (!programmes) throw new Error('Empty guide');
  for (const id of referenced) {
    if (!channels.has(id)) throw new Error('Unknown channel: ' + id);
  }
  return { channels: channels.size, programmes };
}

function validateFile(name, text) {
  if (name === 'blocklist.json') {
    if (Buffer.byteLength(text) > 65536) throw new Error('Oversized blocklist');
    return { rules: validateBlocklist(JSON.parse(text)) };
  }
  if (name === 'regions.json') return validateRegions(text);
  return name === 'epg.xml' ? validateGuide(text) : validatePlaylist(text);
}

function validateDirectory(directory, profile) {
  const names = profile ? expectedFiles(profile) :
    ['cn.m3u', 'hn.m3u', 'epg.xml', 'regions.json', 'blocklist.json'].filter(name => fs.existsSync(path.join(directory, name)));
  if (!names.some(name => name.endsWith('.m3u') || name === 'regions.json')) throw new Error('No outputs found');
  const result = {};
  for (const name of names) {
    const file = path.join(directory, name);
    if (!fs.lstatSync(file).isFile()) throw new Error('Expected a regular file');
    result[name] = validateFile(name, fs.readFileSync(file, 'utf8'));
  }
  return result;
}

if (require.main === module) {
  try {
    const env = process.env;
    const profile = env.KANKAN_CONFIG || env.KANKAN_CONFIG_JSON ? loadProfile(env) : null;
    console.log('Validated', validateDirectory(process.argv[2] || outputDirectory(env), profile));
  } catch {
    console.error('Validation failed. Check output files and profile');
    process.exitCode = 1;
  }
}
module.exports = { validateGuide, validateFile, validateDirectory };
