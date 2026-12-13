const fs = require('node:fs');
const path = require('node:path');
const { SaxesParser } = require('saxes');
const { validatePlaylist } = require('./playlist');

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

if (require.main === module) {
  for (const file of ['cn.m3u', 'hn.m3u', 'epg.xml']) {
    const text = fs.readFileSync(path.join(process.argv[2] || '.', file), 'utf8');
    console.log(file, file.endsWith('.xml') ? validateGuide(text) : validatePlaylist(text));
  }
}
module.exports = { validateGuide };
