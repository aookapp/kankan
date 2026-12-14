'use strict';
const assert=require('node:assert/strict');
const {test}=require('node:test');
const {entries,build,refresh}=require('../scripts/regions');
const baseline=require('../regions.json');
const path=require('node:path');
const fs=require('node:fs');
const os=require('node:os');

const card=(name,id)=>'<div class="source-item"><a href="https://add.aptv.app/https://itv.aptv.app/china-iptv/'+id+'.m3u">订阅</a><span>'+name+'</span></div>';
const valid=baseline.routes.map(r=>card(r.name,r.id)).join('\n');
test('manifest is deterministic with unique region-carrier pairs and HTTPS subscriptions only',()=>{
  assert.deepEqual(build(valid,baseline),baseline);
  assert.ok(baseline.routes.length>=30);
  assert.equal(new Set(baseline.routes.map(r=>r.id)).size,baseline.routes.length);
  assert.ok(baseline.origins.every(value=>/^[0-9a-f]{64}$/.test(value)));
  assert.match(baseline.userAgent,/^AptvPlayer\/[\d.]+$/);
  assert.match(baseline.migu,/^https:\/\/raw\.githubusercontent\.com\/YanG-1989\/m3u\/[a-z/]+\/Migu\.m3u$/);
});
test('do not derive province abbreviations, guess routes, or cross providers',()=>{
  const sample=[['河南移动','hnyd'],['湖南移动','hunyd'],['山西移动','shxyd'],['陕西移动','sxyd'],
    ['河北移动','hebyd'],['湖北移动','hbyd'],['黑龙江电信','hljdx'],['黑龙江联通','hljdx']];
  const records=entries(sample.map(row=>card(...row)).join('')+card('已失效 全国移动','zgyd'));
  assert.equal(records.length,7);
  assert.deepEqual(records.map(r=>r.region),['13','14','23','41','42','43','61']);
  assert.ok(!records.some(r=>r.carrier==='unicom'));
  assert.equal(entries(card('吉林联通','jllt').replace('itv.aptv.app/','example.org/')).length,0);
});
test('new entries and changes come from the directory, duplicate/conflicting feeds are rejected',()=>{
  assert.throws(()=>entries(card('山东移动','sdyd')+card('山东移动','other-yd')));
  assert.equal(entries(card('江西联通','jxlt')+card('江西联通','jxlt')).length,1);
  assert.equal(entries(card('北京移动','new-bjyd'))[0].id,'new-bjyd');
  assert.throws(()=>build(valid.replaceAll(/<div[^>]*>.*联通<\/span><\/div>/g,''),baseline));
});
test('bad HTML or failed network leaves the last known catalogue unchanged',async t=>{
  const dir=fs.mkdtempSync(path.join(os.tmpdir(),'kankan-region-'));
  t.after(()=>fs.rmSync(dir,{recursive:true,force:true}));
  const file=path.join(dir,'regions.json');
  const original=JSON.stringify(baseline,null,2)+'\n';
  fs.writeFileSync(file,original);
  await assert.rejects(refresh(file,async()=>'<html>error</html>'));
  await assert.rejects(refresh(file,async()=>{throw Error('offline');}));
  assert.equal(fs.readFileSync(file,'utf8'),original);
  assert.equal(await refresh(file,async()=>valid),false);
  const before=baseline.routes[0];
  assert.equal(await refresh(file,async()=>valid.replace('/'+before.id+'.m3u','/next-feed.m3u')),true);
  assert.equal(JSON.parse(fs.readFileSync(file,'utf8')).routes[0].id,'next-feed');
});
