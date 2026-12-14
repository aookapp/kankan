const fs = require('node:fs');
const path = require('node:path');
const { isStream } = require('./playlist');

// Only these messages may be shown by the CLI. Native errors can contain paths,
// header values, access tokens or a fragment of the input document.
class ProfileError extends Error {}

function check(ok, reason) {
  if (!ok) throw new ProfileError(reason);
}

function record(value, keys, label) {
  check(value && typeof value === 'object' && !Array.isArray(value) &&
    (!keys || Object.keys(value).every(key => keys.includes(key))), 'Invalid ' + label);
}

function strings(values) {
  return Array.isArray(values) && values.every(v => typeof v === 'string' && v.trim());
}

function validUrl(url) {
  return isStream(url) && /^https?:\/\//i.test(url);
}

function sources(items, root, label) {
  check(Array.isArray(items) && items.length > 0, label + ' must list at least one input');
  return items.map((item, index) => {
    const where = label + ' #' + (index + 1);
    const fields = ['url', 'file', 'headers', 'optional'];
    if (label === 'epg') fields.push('cacheHours');
    record(item, fields, where);
    if ('cacheHours' in item) check('url' in item && Number.isInteger(item.cacheHours) &&
      item.cacheHours >= 1 && item.cacheHours <= 24, 'Invalid cache period in ' + where);
    check(item.optional === undefined || typeof item.optional === 'boolean', 'Invalid optional in ' + where);
    check(('file' in item) !== ('url' in item), 'Choose file or url in ' + where);
    if ('file' in item) {
      check(typeof item.file === 'string' && item.file.trim() && !('headers' in item) &&
        !/^(?:[a-z]+:\/\/|[\\/]{2})/i.test(item.file), 'Invalid file in ' + where);
      return { ...item, file: path.resolve(root, item.file) };
    }
    check(validUrl(item.url), 'Invalid URL in ' + where);
    if ('headers' in item) {
      record(item.headers, null, where + ' headers');
      for (const [name, value] of Object.entries(item.headers)) {
        check(/^[a-z0-9-]+$/i.test(name) && typeof value === 'string' && !/[\r\n\0]/.test(value),
          'Invalid header in ' + where);
      }
    }
    return item;
  });
}

function parseProfile(input, root) {
  record(input, ['playlists', 'epg', 'epgUrl', 'epgWindow', 'epgIncludeSatellite', 'epgChannels', 'simplifyChinese',
    'template', 'aliases', 'blocklist', 'officialBlocklist', 'ranking', 'regions'], 'profile');
  const groups = input.playlists === undefined && input.regions ? {} : input.playlists;
  record(groups, ['cn', 'hn'], 'playlists');
  const names = Object.keys(groups);
  check(names.length || (input.regions && !('epg' in input)), 'Configure cn or hn in playlists');
  if ('regions' in input) record(input.regions, null, 'regions');
  const playlists = {};
  for (const name of names) playlists[name] = sources(groups[name], root, name);
  const epg = 'epg' in input ? sources(input.epg, root, 'epg') : [];
  if ('epgIncludeSatellite' in input) check(typeof input.epgIncludeSatellite === 'boolean', 'Invalid epgIncludeSatellite');
  if ('epgChannels' in input) check(strings(input.epgChannels) && input.epgChannels.length <= 4095 &&
    input.epgChannels.every(n => n.length <= 256 && !/[\p{Cc}\p{Cs}\uFFFE\uFFFF]|:\/\//u.test(n)), 'Invalid epgChannels');
  if ('epgUrl' in input) check(validUrl(input.epgUrl), 'Invalid epgUrl');
  if ('epgWindow' in input) check(['all', 'current'].includes(input.epgWindow), 'Invalid epgWindow');
  if ('simplifyChinese' in input) check(typeof input.simplifyChinese === 'boolean', 'Invalid simplifyChinese');
  if ('template' in input) check(typeof input.template === 'string' && input.template.trim(), 'Invalid template');
  if ('blocklist' in input) check(strings(input.blocklist), 'Invalid blocklist');
  if ('officialBlocklist' in input) {
    check(strings(input.officialBlocklist), 'Invalid subscription rules');
    try { require('./official-blocklist').compileBlocklist(input.officialBlocklist, 1); }
    catch { throw new ProfileError('Invalid subscription rules'); }
  }
  if ('aliases' in input) {
    record(input.aliases, null, 'aliases');
    check(Object.values(input.aliases).every(strings), 'Invalid aliases');
  }
  if ('ranking' in input) {
    record(input.ranking, names, 'ranking');
    for (const rule of Object.values(input.ranking)) {
      record(rule, ['home', 'probe', 'preserveHosts'], 'ranking options');
      for (const key of ['home', 'probe']) {
        if (key in rule) check(typeof rule[key] === 'boolean', 'Invalid ranking setting');
      }
      if ('preserveHosts' in rule) check(strings(rule.preserveHosts), 'Invalid preserveHosts');
    }
  }
  return { ...input, playlists, epg };
}

function loadProfile(env = process.env, example = false) {
  const file = example ? path.join(__dirname, '../config/example.json') : env.KANKAN_CONFIG;
  const inline = !example && env.KANKAN_CONFIG_JSON;
  check(Boolean(file) !== Boolean(inline), 'Set exactly one of KANKAN_CONFIG or KANKAN_CONFIG_JSON, or run npm run example');
  let input;
  try {
    const raw = file ? fs.readFileSync(file, 'utf8') : inline;
    input = JSON.parse(raw.replace(/^\uFEFF/, ''));
  } catch {
    throw new ProfileError('Cannot read the JSON profile');
  }
  const root = file ? path.dirname(path.resolve(file)) : process.cwd();
  return parseProfile(input, root);
}

function outputDirectory(env, example = false) {
  return path.resolve(env.KANKAN_OUTPUT || (example ? 'out/example' : 'out'));
}

function expectedFiles(profile) {
  const files = Object.keys(profile.playlists).map(name => name + '.m3u');
  if (profile.epg.length) files.push('epg.xml');
  if (profile.regions) files.push('regions.json');
  if (profile.officialBlocklist) files.push('blocklist.json');
  return files;
}

module.exports = { ProfileError, loadProfile, outputDirectory, expectedFiles };
