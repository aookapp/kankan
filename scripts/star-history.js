// Run manually with Node 22+
// node scripts/star-history.js example/player <仓库外目录> [上次的 stars.svg]
// 将生成的图片放在目标 README 同级目录后，使用 ![GitHub Star 曲线](./stars.svg)
const fs = require('node:fs');
const path = require('node:path');
const { createHash, randomUUID } = require('node:crypto');
const { setTimeout: wait } = require('node:timers/promises');

const PAGE = 30;
const MAX_PAGES = 100;
const DAY = 86400000;
const dayNumber = ms => Math.floor(ms / DAY);
const date = day => new Date(day * DAY).toISOString().slice(0, 10);
class ChartError extends Error {}

function timestamp(text) {
  if (typeof text === 'string' && /^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d{1,3})?Z$/.test(text)) {
    const ms = Date.parse(text);
    if (Number.isFinite(ms) && new Date(ms).toISOString().slice(0, 19) === text.slice(0, 19)) return ms;
  }
  throw new ChartError('GitHub 返回的时间无效，已停止生成。');
}

async function collectHistory(repo, { request = fetch, pause = wait, now = Date.now() } = {}) {
  if (typeof repo !== 'string' || !/^[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,37}[a-zA-Z0-9])?\/[a-zA-Z0-9._-]{1,100}$/.test(repo)
      || /^\.\.?$/.test(repo.split('/')[1])) {
    throw new ChartError('请提供公开仓库的 owner/repo 名称，例如 example/player。');
  }
  const api = 'https://api.github.com/repos/' + repo;
  let remaining = Infinity;
  async function read(suffix, accept) {
    let response;
    try {
      response = await request(api + suffix, {
        redirect: 'manual', credentials: 'omit', signal: AbortSignal.timeout(15000),
        headers: { Accept: accept, 'User-Agent': 'public-star-history', 'X-GitHub-Api-Version': '2026-03-10' },
      });
    } catch {
      throw new ChartError('无法连接 GitHub API，请检查网络后重试。');
    }
    if ([403, 429].includes(response.status)) throw new ChartError('GitHub 拒绝请求或匿名额度已用完，请稍后重试。');
    if (response.status !== 200) throw new ChartError('GitHub 请求失败，HTTP ' + response.status + '。请检查公开仓库名称。');
    const quota = response.headers.get('x-ratelimit-remaining');
    if (quota !== null) remaining = Number(quota);
    try {
      return { data: await response.json(), more: /\brel="next"/i.test(response.headers.get('link') || '') };
    } catch {
      throw new ChartError('GitHub 响应无法解析，已停止生成。');
    }
  }

  const { data: meta } = await read('', 'application/vnd.github+json');
  if (!meta || meta.private !== false || meta.visibility !== 'public' ||
      typeof meta.full_name !== 'string' || meta.full_name.toLowerCase() !== repo.toLowerCase()) {
    throw new ChartError('未确认当前仓库公开，已停止生成。');
  }
  const count = meta.stargazers_count;
  const created = timestamp(meta.created_at);
  if (created > now || !Number.isSafeInteger(count) || count < 0) throw new ChartError('仓库数据无效。');
  // The public history feed already aggregates by GitHub calendar days. We do
  // not request, store or log individual users or their activity timestamps.
  const days = [];
  let priorWeek;
  let sum = 0;
  let first = dayNumber(created);
  let last = dayNumber(now);
  for (let page = 1; ; page++) {
    if (page > MAX_PAGES || remaining < 1) throw new ChartError('历史数据或接口额度不足，请稍后重试。');
    await pause(1000);
    const { data, more } = await read(
      `/stargazers/history?per_page=${PAGE}&page=${page}`, 'application/vnd.github+json');
    if (!Array.isArray(data) || data.length > PAGE || (more && !data.length))
      throw new ChartError('获星历史分页无效。');
    for (const row of data) {
      const week = dayNumber(row?.week * 1000);
      if (!Number.isSafeInteger(row?.week) || week < dayNumber(created) - 7 || week > dayNumber(now) + 1 ||
          (priorWeek !== undefined && priorWeek - week !== 7) || !Array.isArray(row.days) ||
          row.days.length !== 7 || row.days.some(n => !Number.isSafeInteger(n) || n < 0) ||
          !Number.isSafeInteger(row.total) || row.total !== row.days.reduce((n, value) => n + value, 0))
        throw new ChartError('获星周数据无效或不连续。');
      priorWeek = week;
      for (const [offset, n] of row.days.entries()) {
        if (!n) continue;
        const day = week + offset;
        if (day > dayNumber(now) + 1 || day < dayNumber(created) - 1) throw new ChartError('获星日期超出范围。');
        days.push([day, n]);
        first = Math.min(first, day);
        last = Math.max(last, day);
        sum += n;
      }
    }
    if (!more) break;
  }
  if (sum !== count) throw new ChartError('数量与获星历史暂不一致，已保留原图。');
  return { start: first, end: last, count, days: days.sort((a, b) => a[0] - b[0]) };
}

function renderSvg({ start, end, count, days }) {
  const left = 58, right = 802, top = 92, bottom = 232;
  const span = end - start + 1;
  const unit = Math.max(1, Math.ceil(count / 4));
  const power = 10 ** Math.floor(Math.log10(unit));
  const step = [1, 2, 5, 10].find(n => n * power >= unit) * power;
  const max = Math.max(1, Math.ceil(count / step)) * step;
  const x = day => +(left + (day - start + 0.5) * (right - left) / span).toFixed(2);
  const y = amount => +(bottom - amount * (bottom - top) / max).toFixed(2);
  const grid = [];
  for (let n = 0; n <= max; n += step) {
    grid.push(`<path class="grid" d="M${left} ${y(n)}H${right}"/><text x="46" y="${y(n) + 5}" text-anchor="end">${n}</text>`);
  }
  const intervals = Math.min(5, span - 1);
  for (let i = 0; i <= intervals; i++) {
    const day = start + Math.round(i * (span - 1) / (intervals || 1));
    const pos = x(day);
    const align = i === 0 && intervals ? 'start' : i === intervals && intervals ? 'end' : 'middle';
    grid.push(`<text x="${pos}" y="256" text-anchor="${align}">${date(day).slice(date(start).slice(0,4) === date(end).slice(0,4) ? 5 : 0)}</text>`);
  }

  let curve = `M${left} ${bottom}`, total = 0;
  const markers = [];
  // Dense charts omit the exact daily markers. Distinct histories can otherwise
  // produce identical paths when the coordinates round to hundredths of a pixel.
  const dense = days.length > 12;
  const series = dense ? ' data-series="' + createHash('sha256').update(JSON.stringify(days)).digest('hex') + '"' : '';
  for (const [day, added] of days) {
    total += added;
    curve += `H${x(day)}V${y(total)}`;
    if (!dense) markers.push(`<circle cx="${x(day)}" cy="${y(total)}" r="4" class="point"><title>${date(day)} 累计 ${total}</title></circle>`);
  }
  curve += 'H' + right;
  const period = start === end ? date(start) : `${date(start)} 至 ${date(end)}`;
  const note = '根据 GitHub 公开获星记录累计。取消 Star 后，历史曲线可能变化。';
  return `<svg xmlns="http://www.w3.org/2000/svg" width="840" height="316" viewBox="0 0 840 316" role="img" aria-labelledby="title description"${series}>
<title id="title">GitHub Star 变化，当前 ${count} 个</title>
<desc id="description">${period}，按 GitHub 日期分组。${note}</desc>
<style>
text{font-family:system-ui,"PingFang SC","Microsoft YaHei",sans-serif;font-size:14px;fill:#526174;font-variant-numeric:tabular-nums}
.card{fill:#fff;stroke:#dce3ec}.heading,.count{font-size:23px;font-weight:650;fill:#172437}.count{font-size:30px}
.grid{stroke:#dce3ec;stroke-dasharray:4 5}.line{stroke:#2269d1;fill:none;stroke-width:3;stroke-linejoin:round;stroke-linecap:round}
.point{fill:#2269d1;stroke:#fff;stroke-width:2}
@media(prefers-color-scheme:dark){text{fill:#b5c3d5}.card{fill:#10161f;stroke:#2b3848}.heading,.count{fill:#f0f5fb}.grid{stroke:#304053}.line{stroke:#75b5ff}.point{fill:#75b5ff;stroke:#10161f}}
</style>
<defs><linearGradient id="area" x1="0" y1="0" x2="0" y2="1"><stop stop-color="#448ff3" stop-opacity=".21"/><stop offset="1" stop-color="#448ff3" stop-opacity=".025"/></linearGradient></defs>
<rect class="card" x=".5" y=".5" width="839" height="315" rx="16"/>
<text x="30" y="38" class="heading">GitHub Star 变化</text>
<text x="31" y="64">${period}　·　按 GitHub 日期分组</text>
<text x="771" y="48" class="count" text-anchor="end">${count}</text>
<path fill="#eba318" d="M794 24l4.4 9 10 1.4-7.2 7 1.7 10-8.9-4.7-8.9 4.7 1.7-10-7.2-7 10-1.4z"/>
${grid.join('\n')}
${count ? `<path d="${curve}V${bottom}Z" fill="url(#area)"/>` : '<text x="430" y="162" text-anchor="middle">暂无保留的 Star</text>'}
<path d="${curve}" class="line"/>
${markers.join('\n')}
<text x="31" y="293">${note}</text>
</svg>
`;
}

function outputDirectory(destination) {
  if (typeof destination !== 'string' || !destination.trim()) throw new ChartError('请指定仓库外目录。');
  const root = fs.realpathSync(path.join(__dirname, '..'));
  const target = path.resolve(destination);
  const check = folder => {
    const rel = path.relative(root, folder);
    if (!path.isAbsolute(rel) && rel !== '..' && !rel.startsWith('..' + path.sep)) {
      throw new ChartError('输出目录必须位于仓库外。');
    }
  };
  check(target);
  let existing = target;
  while (!fs.existsSync(existing)) {
    const parent = path.dirname(existing);
    if (existing === parent) throw new ChartError('找不到输出目录所在的磁盘。');
    existing = parent;
  }
  check(fs.realpathSync(existing));
  return target;
}

function unchangedChart(history, previousFile) {
  if (!previousFile) return null;
  const stat = fs.lstatSync(previousFile, { throwIfNoEntry: false });
  if (!stat?.isFile() || stat.size > 2 * 1024 * 1024) return null;
  const previous = fs.readFileSync(previousFile, 'utf8').replaceAll('\r\n', '\n');
  const period = /^<desc id="description">(\d{4}-\d\d-\d\d)(?: 至 (\d{4}-\d\d-\d\d))?，/m.exec(previous);
  if (!period || period[1] !== date(history.start)) return null;
  const end = dayNumber(Date.parse((period[2] || period[1]) + 'T00:00:00Z'));
  const lastStar = history.days.at(-1)?.[0] ?? history.start;
  if (!Number.isInteger(end) || end < lastStar || end > history.end) return null;
  // Only the end date is a hint. Always emit our own render of fresh, validated data.
  const candidate = renderSvg({ ...history, end });
  return previous === candidate ? candidate : null;
}

async function writeChart(args, options) {
  if (args.length !== 2 && args.length !== 3)
    throw new ChartError('用法为 node scripts/star-history.js example/player <仓库外目录> [上次的 stars.svg]');
  const folder = outputDirectory(args[1]);
  const history = await collectHistory(args[0], options);
  const svg = unchangedChart(history, args[2]) ?? renderSvg(history);
  fs.mkdirSync(folder, { recursive: true });
  const output = path.join(outputDirectory(folder), 'stars.svg');
  const temp = path.join(folder, '.stars-' + randomUUID() + '.tmp');
  fs.writeFileSync(temp, svg, { flag: 'wx' });
  try { fs.renameSync(temp, output); }
  catch (error) { fs.unlinkSync(temp); throw error; }
  return history.count;
}

module.exports = { collectHistory, renderSvg, outputDirectory, writeChart };
if (require.main === module) {
  writeChart(process.argv.slice(2)).then(count => {
    console.log(`已生成 stars.svg，当前保留 ${count} 个 Star。将图片放到 README 同级目录后可引用 ![GitHub Star 曲线](./stars.svg)`);
  }).catch(error => {
    console.error(error instanceof ChartError ? error.message : '无法写入图片，请检查目录权限。');
    process.exitCode = 1;
  });
}
