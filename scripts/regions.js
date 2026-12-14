const { createHash } = require('node:crypto');
const { ProfileError } = require('./config');

const carriers = new Set(['mobile', 'telecom', 'unicom']);
const reserved = new Set(['cn', 'hn', 'extra', 'migu', 'channels']);
const regionCode = /^(?:1[1-5]|2[1-3]|3[1-7]|4[1-6]|5[0-4]|6[1-5]|71|81|82)$/;
const routeFields = ['region', 'carrier', 'name', 'id', 'url'];
const maxSize = 128 * 1024;

function check(ok, label) {
  if (!ok) throw new ProfileError('Invalid region directory: ' + label);
}

function fields(value, allowed, label) {
  check(value && typeof value === 'object' && !Array.isArray(value) &&
    Object.keys(value).every(key => allowed.includes(key)), label);
}

function routeUrl(value, id) {
  if (typeof value !== 'string' || !/^https:\/\/[a-z0-9.-]+(?:\/[a-zA-Z0-9._-]+)+$/.test(value)) return false;
  const parsed = URL.parse(value);
  return parsed && parsed.href === value && parsed.pathname.endsWith('/' + id + '.m3u');
}

// Same key as Android CarrierDirectory.pinned. Configuration contains explicit
// media origins only. Neither channel URLs nor media bodies are fetched here.
function pin(id, value) {
  const match = typeof value === 'string' &&
    /^(https?|rtsp):\/\/([a-z0-9.-]+|\[[a-f0-9:]+\])(?::([1-9]\d{0,4}))?\/?$/i.exec(value);
  const parsed = match && URL.parse(value);
  check(parsed && parsed.hostname.toLowerCase() === match[2].toLowerCase(), 'media origin');
  const scheme = match[1].toLowerCase();
  const port = match[3] || { http: 80, https: 443, rtsp: 554 }[scheme];
  return createHash('sha256').update(id + '|' + scheme + '://' + match[2].toLowerCase() + ':' + port).digest('hex');
}

function validateRows(data, input) {
  const { userAgent, routes, trimLabels = [] } = data;
  check(typeof userAgent === 'string' && /^[\x21-\x7e][\x20-\x7e]{0,127}$/.test(userAgent) && userAgent.trim(), 'userAgent');
  check(Array.isArray(routes) && routes.length > 0 && routes.length <= 102, 'routes');
  const ids = new Set();
  const areas = new Set();
  for (const [i, row] of routes.entries()) {
    const label = 'route #' + (i + 1);
    fields(row, input ? [...routeFields, 'origins'] : routeFields, label);
    const { region, carrier, name, id, url } = row;
    check(typeof region === 'string' && regionCode.test(region) && carriers.has(carrier), label);
    check(typeof id === 'string' && /^[a-z][a-z0-9_-]{1,31}$/.test(id) &&
      !reserved.has(id) && !id.startsWith('local-'), label);
    check(typeof name === 'string' && name.trim() && name.length <= 96 && !/[\x00-\x1f\x7f]/.test(name), label);
    check(routeUrl(url, id), label + ' URL');
    check(!ids.has(id) && !areas.has(region + '.' + carrier), 'duplicate route');
    ids.add(id);
    areas.add(region + '.' + carrier);
    if (input) check(Array.isArray(row.origins) && row.origins.length && row.origins.length <= 512, label + ' origins');
  }
  check(Array.isArray(trimLabels) && trimLabels.every(id => ids.has(id)) &&
    new Set(trimLabels).size === trimLabels.length, 'trimLabels');
}

function validateRegions(text) {
  check(Buffer.byteLength(text) <= maxSize, 'size');
  let data;
  try { data = JSON.parse(text); } catch { throw new ProfileError('Invalid regions.json'); }
  fields(data, ['schema', 'userAgent', 'routes', 'origins', 'trimLabels', 'source', 'purpose', 'migu'], 'fields');
  for (const field of ['source', 'purpose']) {
    if (field in data) check(typeof data[field] === 'string' && data[field].trim() &&
      data[field].length <= 256 && !/[\x00-\x1f\x7f]/.test(data[field]), field);
  }
  if ('migu' in data) {
    const url = typeof data.migu === 'string' && URL.parse(data.migu);
    check(url && url.href === data.migu && /^https:\/\/[a-z0-9.-]+\/[a-zA-Z0-9_./-]+\.m3u$/.test(data.migu), 'migu');
  }
  check(data.schema === 1, 'schema');
  validateRows(data, false);
  const { routes, origins } = data;
  // The mobile directory may include public-only routes. Missing pins do not authorize any origin.
  const publicRoutes = 'migu' in data || ('source' in data && 'purpose' in data);
  check(Array.isArray(origins) && (publicRoutes || origins.length >= routes.length) && origins.length <= 512 &&
    origins.every(value => typeof value === 'string' && /^[a-f0-9]{64}$/.test(value)) &&
    new Set(origins).size === origins.length, 'pins');
  return { routes: routes.length, origins: origins.length };
}

function buildRegions(config) {
  fields(config, ['userAgent', 'routes', 'trimLabels'], 'configuration');
  validateRows(config, true);
  const pins = new Set();
  const routes = config.routes.map(({ origins, ...route }) => {
    for (const value of origins) pins.add(pin(route.id, value));
    return route;
  });
  routes.sort((a, b) => (a.region + a.carrier).localeCompare(b.region + b.carrier, 'en'));
  const text = JSON.stringify({
    schema: 1, userAgent: config.userAgent, routes,
    origins: [...pins].sort(), trimLabels: [...(config.trimLabels || [])].sort(),
  }, null, 2) + '\n';
  validateRegions(text);
  return text;
}

module.exports = { buildRegions, validateRegions };

if (require.main === module) {
  const { runCli } = require('./update');
  runCli({ regionsOnly: true });
}
