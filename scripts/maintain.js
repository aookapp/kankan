'use strict';
// Single-operator console. No upload route, scheduler or public listener.
const fs = require('node:fs');
const path = require('node:path');
const http = require('node:http');
const { Workspace, MaintenanceError } = require('./maintenance-store');
const { listUpdates, stageUpdate, UpdateError } = require('./update-desk');

const maxBody = 1024 * 1024;
function openEditor(workspace, assets = path.resolve(__dirname, '../server'), updates = process.env.KANKAN_UPDATES) {
  const files = new Map([
    ['/', ['maintain.html', 'text/html']],
    ['/maintain.css', ['maintain.css', 'text/css']],
    ['/maintain.js', ['maintain.js', 'application/javascript']],
  ]);
  const service = http.createServer(async (request, response) => {
    const { url, method, headers } = request;
    const host = '127.0.0.1:' + service.address().port;
    const send = (status, payload, type = 'application/json') => {
      response.writeHead(status, {
        'Content-Type': type + '; charset=utf-8', 'Cache-Control': 'no-store',
        'X-Content-Type-Options': 'nosniff', 'Referrer-Policy': 'no-referrer', 'X-Frame-Options': 'DENY',
        'Content-Security-Policy': url === '/report' ?
          "default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'" :
          "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'",
      });
      response.end(type === 'application/json' ? JSON.stringify(payload) : payload);
    };
    if (headers.host !== host || (headers.origin && headers.origin !== 'http://' + host) ||
        (headers['sec-fetch-site'] && !['none', 'same-origin'].includes(headers['sec-fetch-site'])))
      return send(403, { error: '请从本机维护台进入。' });
    try {
      if (method === 'GET' && files.has(url)) {
        const [name, type] = files.get(url);
        return send(200, fs.readFileSync(path.join(assets, name)), type);
      }
      if (method === 'GET' && url === '/api/state') return send(200, workspace.state());
      if (method === 'GET' && url === '/api/updates') return send(200, await listUpdates(updates));
      if (method === 'GET' && url === '/report') {
        const item = workspace.last();
        if (!item) return send(404, { error: '请先生成预览。' });
        const file = path.join(item.folder, 'report.html');
        if (!fs.lstatSync(file).isFile()) return send(404, { error: '未找到报告。' });
        return send(200, fs.readFileSync(file), 'text/html');
      }
      if (url === '/favicon.ico') return send(204, {});
      if (method !== 'POST' || !['/api/save', '/api/restore', '/api/preview', '/api/guide', '/api/updates'].includes(url))
        return send(404, { error: '未找到页面。' });
      if (headers.origin !== 'http://' + host || headers['x-kankan-editor'] !== '1' ||
          !/^application\/json(?:\s*;|$)/i.test(headers['content-type'] || ''))
        return send(403, { error: '请在本机维护台操作。' });
      if (Number(headers['content-length']) > maxBody) return send(413, { error: '提交内容过大。' });
      const chunks = [];
      let size = 0;
      for await (const chunk of request) {
        if ((size += chunk.length) > maxBody) return send(413, { error: '提交内容过大。' });
        chunks.push(chunk);
      }
      let requestData;
      try { requestData = JSON.parse(Buffer.concat(chunks).toString('utf8')); }
      catch { return send(400, { error: '请检查输入内容。' }); }
      if (url === '/api/updates') return send(200, await stageUpdate(updates, workspace.output, requestData));
      return send(200, await workspace.change(url.slice(5), requestData));
    } catch (error) {
      if (error instanceof MaintenanceError || error instanceof UpdateError) return send(error.code, { error: error.message });
      if (url === '/api/updates') return send(400, { error: '未能读取或准备此版本。请刷新列表并检查构建结果。' });
      return send(500, { error: '无法完成操作，请检查配置、清单格式和目录权限。已保留上次可用版本。' });
    }
  });
  service.requestTimeout = 15000;
  service.headersTimeout = 10000;
  return new Promise((resolve, reject) => {
    service.once('error', reject);
    service.listen(0, '127.0.0.1', () => resolve({ service, url: 'http://127.0.0.1:' + service.address().port + '/' }));
  });
}

async function main(args) {
  let base, output, updates;
  const assets = fs.existsSync(path.join(__dirname, 'maintain.html')) ? __dirname : undefined;
  if (args[0] === '--local' && args.length === 1) {
    const settings = JSON.parse(fs.readFileSync(path.join(__dirname, 'paths.json'), 'utf8').replace(/^\uFEFF/, ''));
    base = settings.profile;
    output = settings.output;
    updates = settings.updates || null;
  } else {
    if (args.length !== 2) throw new MaintenanceError('用法为 npm run maintain -- <仓库外配置目录> <预览根目录>');
    [base, output] = args;
  }
  const { url } = await openEditor(new Workspace(base, output), assets, updates);
  console.log('看看电视维护台已在本机打开。关闭此窗口即可停止服务。');
  console.log(url);
  if (args[0] === '--local' && process.platform === 'win32') {
    const browser = require('node:child_process').spawn('explorer.exe', [url], {
      detached: true, stdio: 'ignore', windowsHide: true,
    });
    browser.on('error', () => console.log('请将上面的网址复制到本机浏览器。'));
    browser.unref();
  }
}

if (require.main === module) main(process.argv.slice(2)).catch(error => {
  console.error(error instanceof MaintenanceError ? error.message : '无法启动，请核对本机配置目录和预览目录。');
  process.exitCode = 1;
});
module.exports = { openEditor };
