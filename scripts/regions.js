'use strict';

// Read only the publisher's public directory. No playlist bodies, subscriber
// addresses, account data or media URLs are copied to the repository.
const fs = require('node:fs');
const path = require('node:path');
const index = 'https://profile.aptv.app/';
const provinces = new Map([
  ['北京','11'],['天津','12'],['河北','13'],['山西','14'],['内蒙古','15'],
  ['辽宁','21'],['吉林','22'],['黑龙江','23'],['上海','31'],['江苏','32'],
  ['浙江','33'],['安徽','34'],['福建','35'],['江西','36'],['山东','37'],
  ['河南','41'],['湖北','42'],['湖南','43'],['广东','44'],['广西','45'],
  ['海南','46'],['重庆','50'],['四川','51'],['贵州','52'],['云南','53'],
  ['西藏','54'],['陕西','61'],['甘肃','62'],['青海','63'],['宁夏','64'],
  ['新疆','65'],['台湾','71'],['香港','81'],['澳门','82'],
]);
const carriers = new Map([['移动','mobile'],['电信','telecom'],['联通','unicom']]);
const code = { mobile:'yd', telecom:'dx', unicom:'lt' };

function entries(html) {
  const candidates = [];
  for (const block of html.split(/<div\b[^>]*class=["']source-item["'][^>]*>/gi).slice(1)) {
    const item = block.split(/<\/div\s*>/i,1)[0];
    const label = item.match(/<span>\s*([^<>]+?)\s*<\/span>/i)?.[1];
    if (!label || /失效|移除|停用|不可用/.test(label)) continue;
    const title = label.match(/^([\u4e00-\u9fff]{2,3})(移动|电信|联通)$/);
    if (!title || !provinces.has(title[1])) continue;
    const href = item.match(/\bhref=["'](?:https:\/\/add\.aptv\.app\/)?(https:\/\/itv\.aptv\.app\/china-iptv\/([a-z0-9_-]{3,32})\.m3u)["']/);
    if (!href) continue;
    const carrier = carriers.get(title[2]);
    const id = href[2];
    // APTV has published the same Telecom address under two different labels.
    // A contradictory suffix must never send a subscriber to the wrong provider.
    if (/(yd|dx|lt)$/.test(id) && !id.endsWith(code[carrier])) continue;
    candidates.push({ region:provinces.get(title[1]), carrier, name:label, id, url:href[1] });
  }
  const routes = new Map(), used = new Set();
  for (const record of candidates) {
    const key = record.region + '.' + record.carrier;
    const old = routes.get(key);
    if (old?.id === record.id) continue;
    if (old || used.has(record.id)) throw new Error('Ambiguous regional subscription');
    used.add(record.id);
    routes.set(key,record);
  }
  return [...routes.values()].sort((a,b) => (a.region+a.carrier).localeCompare(b.region+b.carrier,'en'));
}

function build(html, previous) {
  if (previous.schema !== 1 || !Array.isArray(previous.routes)) throw new Error('Invalid baseline');
  const routes = entries(html);
  if (routes.length < Math.max(30, Math.ceil(previous.routes.length*.85))) throw new Error('Incomplete directory');
  for (const c of carriers.values()) {
    const prior = previous.routes.filter(r=>r.carrier===c).length;
    if (routes.filter(r=>r.carrier===c).length < Math.max(1,Math.ceil(prior*.7))) throw new Error('Provider disappeared');
  }
  // A new public route can appear automatically. Any additional dedicated
  // network origins still need review; these are hashes, not playable links.
  return { ...previous, routes };
}
async function load() {
  const response = await fetch(index,{redirect:'error',signal:AbortSignal.timeout(15000)});
  if (!response.ok || !response.headers.get('content-type')?.includes('text/html')) throw new Error('Publisher unavailable');
  const html = await response.text();
  if (Buffer.byteLength(html) > 1024*1024) throw new Error('Unexpected size');
  return html;
}
async function refresh(file, fetchIndex=load) {
  const old = fs.readFileSync(file,'utf8');
  const manifest = build(await fetchIndex(),JSON.parse(old));
  const text = JSON.stringify(manifest,null,2)+'\n';
  if (old.replace(/\r\n/g,'\n') === text) return false;
  const temp=file+'.'+process.pid+'.tmp';
  fs.writeFileSync(temp,text,{flag:'wx'});
  try {fs.renameSync(temp,file);}finally {fs.rmSync(temp,{force:true});}
  return true;
}
if (require.main===module) {
  refresh(path.resolve(__dirname,'..','regions.json')).then(changed=>{
    console.log(changed?'Region directory refreshed':'Region directory unchanged');
  }).catch(()=>{
    // The existing playlist and EPG job remains independent of this source.
    console.warn('::warning::Region catalogue update skipped. Keeping the previous verified file.');
  });
}
module.exports={entries,build,refresh,load};
