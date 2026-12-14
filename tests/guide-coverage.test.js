'use strict';

const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const os = require('node:os');
const { gzipSync } = require('node:zlib');
const { mergeGuide } = require('../scripts/epg-merge');
const { refreshGuide } = require('../scripts/refresh-guide');
const { validateGuide } = require('../scripts/validate');
const { loadProfile } = require('../scripts/config');
const { key } = require('../scripts/xmltv');

const now = new Date('2026-12-31T16:05:00Z');
const station = (id, name) => '<channel id="' + id + '"><display-name>' + name + '</display-name></channel>';
const show = (id, a, b, title) => '<programme channel="' + id + '" start="' + a + '"' +
  (b ? ' stop="' + b + '"' : '') + '><title>' + title + '</title></programme>';
const slot = (id, start, end, title) => show(id, '20270101' + start, end && '20270101' + end, title);
const source = (...rows) => '<tv>' + rows.join('') + '</tv>';
const local = [{ name: '河南卫视', id: 'hn' }];
function merge(feeds, entries = local, profile = {}, options = {}) {
  const epg = feeds.map((_, i) => ({ url: 'https://example.org/' + i, optional: true }));
  return mergeGuide({ epg, epgWindow: 'current', epgIncludeSatellite: true, ...profile }, entries, {
    now, warn() {}, request: async url => new Response(feeds[Number(url.split('/').at(-1))]), ...options,
  });
}

test('fills separate holes within one day without overriding an earlier interval', async () => {
  const first = source(station('a', '河南卫视'), slot('a', '0800', '0900', '早间'),
    slot('a', '2100', '2240', '晚间'));
  const other = source(station('22', '河南衛視高清'), slot('22', '2100', '2240', '冲突'),
    slot('22', '0830', '1000', '半截重叠'), slot('22', '0900', '1030', '上午'),
    slot('22', '1800', '1900', '新闻'), slot('22', '0800', '0900', '早间'));
  const stats = [];
  const result = await merge([first, other], local, {}, { onSource: s => stats.push(s) });
  assert.deepEqual(validateGuide(result), { channels: 1, programmes: 4 });
  assert.match(result, /早间[\s\S]+上午[\s\S]+新闻[\s\S]+晚间/);
  assert.doesNotMatch(result, /半截重叠|冲突/);
  assert.equal(stats[1].duplicates, 1);
  assert.equal(stats[1].overlaps, 2);
});

test('two Beijing calendar days include an ongoing overnight programme and expire it afterwards', async () => {
  const xml = source(station('x', '河南卫视'),
    show('x', '202612312300 +08:00', '202701010023 +0800', '跨年节目'),
    show('x', '202612312000 +0800', '202701010005 +0800', '已经结束'),
    show('x', '202701011600Z', '202701011700 UTC', '明日零点'),
    show('x', '202701022359 +0800', '202701030100 +0800', '明晚跨日'),
    show('x', '202701030100 +0800', '202701030200 +0800', '后天'));
  const result = await merge([xml]);
  assert.match(result, /跨年节目/);
  assert.match(result, /20270102000000 \+0800/);
  assert.match(result, /明晚跨日/);
  assert.doesNotMatch(result, /已经结束|后天/);
  assert.doesNotMatch(await merge([xml], local, {}, { now: new Date('2027-01-01T01:00:00+08:00') }), /跨年节目/);
});

test('only satellite stations and configured extra labels may extend the guide without adding addresses', async () => {
  const xml = source(station('27','甘肃卫视HD'), station('28','青海卫视'), station('4','河南都市'),
    station('5','未审电影台'), station('6','湖南卫视国际'), slot('27','0800','0930','甘肃'),
    slot('28','0800','0930','青海'), slot('4','0800','0930','地方新闻'),
    slot('5','0800','0930','未审电影'), slot('6','0800','0930','海外节目'));
  const result = await merge([xml], local, { epgChannels:['河南都市频道'], aliases:{ 河南都市频道:['河南都市'] } });
  assert.deepEqual(validateGuide(result), { channels:3, programmes:3 });
  assert.match(result,/甘肃卫视/);
  assert.doesNotMatch(result, /未审电影|海外节目/);
  await assert.rejects(merge([xml], local, {epgIncludeSatellite:false}),/No matching/);
});

test('a 4K secondary label is never treated as a dedicated 4K schedule', async () => {
  const mixed = source('<channel id="1"><display-name>湖南卫视</display-name><display-name>湖南卫视4K</display-name></channel>',
    slot('1','2000','2100','普通版本'));
  const dedicated = source(station('1','湖南衛視（４Ｋ）'), slot('1','2000','2110','独立版本'));
  const result = await merge([mixed,dedicated], [{ name:'湖南卫视4K' },{name:'湖南卫视'}]);
  assert.deepEqual(validateGuide(result), {channels:2,programmes:2});
  assert.match(result,/channel="湖南卫视4K"[^>]*>\s*<title>独立版本/);
  assert.doesNotMatch(await merge([mixed]),/湖南卫视4K/);
  assert.notEqual(key('CCTV-4K'),key('CCTV-4'));
  assert.notEqual(key('CCTV-5 PLUS'),key('CCTV-5'));
  assert.equal(key('广东卫视4K超高清'),key('广东卫视-4K'));
});

test('same station with multiple tvg-ids merges once, foreign numeric IDs cannot claim a title', async () => {
  const result = await merge([
    source(station('33','云南卫视'),slot('33','1230','1330','云南')),
    source(station('u','优漫卡通'),slot('u','1230','1330','动画')),
    source(station('33','河南卫视'),slot('33','1230','1330','河南')),
  ],[{name:'优漫卡通',id:'one'},{name:'优漫卡通',id:'two'},{name:'河南卫视',id:'33'}]);
  assert.deepEqual(validateGuide(result),{channels:3,programmes:3});
  assert.match(result,/channel="云南卫视"[^>]*>\s*<title>云南/);
  assert.match(result,/channel="33"[^>]*>\s*<title>河南/);
  assert.match(result,/channel="优漫卡通"[^>]*>\s*<title>动画/);
});

test('supports late station declarations and named programme-only XMLTV, skipping conflicting duplicate IDs', async () => {
  const xml = source(slot('x','0800','1000','青海'),station('x','青海卫视'),
    station('d','天津卫视'),station('d','宁夏卫视'),slot('d','0800','1000','冲突的编号'),
    station('repeat','甘肃卫视'),station('repeat','甘肃卫视'),slot('repeat','1100','1200','甘肃'),
    slot('河南卫视','0800','1000','无声明河南'));
  const result = await merge([xml]);
  assert.doesNotMatch(result, /冲突的编号/);
  assert.deepEqual(validateGuide(result),{channels:3,programmes:3});
});

test('empty titles and invalid intervals never reserve a slot; a missing stop may use the next start', async () => {
  const result = await merge([source(station('x','河南卫视'),
    slot('x','1200',null,'午间'), slot('x','1300','1400','下午'),
    slot('x','1400','1430','暂无节目单'), slot('x','1430','1445',' '),
    slot('x','1500','1400','倒置'), slot('x','1700',null,'未结束')),
    source(station('y','河南卫视'),slot('y','1400','1500','有效'))],local,{}, {requireStop:true});
  assert.match(result,/stop="20270101130000 \+0800">\s*<title>午间/);
  assert.match(result,/有效/);
  assert.doesNotMatch(result,/倒置|暂无节目单|未结束/);
  assert.equal(validateGuide(result).programmes,3);
});

test('untrusted document declarations are ignored only for the inert XMLTV DTD and never fetched', async () => {
  const body=source(station('x','河南卫视'),slot('x','0800','0900','早间'));
  const result=await merge(['<!DOCTYPE tv SYSTEM "https://example.org/xmltv.dtd">'+body]);
  assert.doesNotMatch(result,/DOCTYPE|https:/);
  await assert.rejects(merge(['<!DOCTYPE tv [<!ENTITY title "test">]>'+body]),/No matching/);
});

test('guide-only command uses local channel names and rejects an expired result without touching existing files', async t => {
  const root=fs.mkdtempSync(path.join(os.tmpdir(),'guide-refresh-'));
  t.after(()=>fs.rmSync(root,{recursive:true,force:true}));
  const dir=path.join(root,'inputs'),output=path.join(root,'out');
  fs.mkdirSync(dir);
  const list='#EXTM3U\n#EXTINF:-1,新闻频道\nhttps://example.org/stream\n';
  fs.writeFileSync(path.join(dir,'cn.m3u'),list);
  const url='https://example.org/list.xml.gz';
  const profile=loadProfile({KANKAN_CONFIG_JSON:JSON.stringify({playlists:{cn:[{url:'https://example.org/list.m3u'}]},epg:[{url,cacheHours:12}]})});
  const xml=source(station('n','新闻频道'),slot('n','0100','0200','新闻'));
  let count=0;
  const request=async address=>{
    assert.equal(address,url);count++;
    return new Response(gzipSync(xml));
  };
  const a=await refreshGuide({profile,catalog:dir,output,now:+now,request});
  const b=await refreshGuide({profile,catalog:dir,output,now:+now+60000,request});
  assert.notEqual(a.folder,b.folder);assert.equal(count,1);assert.equal(b.cached,1);
  assert.deepEqual(fs.readdirSync(a.folder).sort(),['epg.xml','report.json']);
  const original=fs.readFileSync(path.join(a.folder,'epg.xml'),'utf8');
  assert.doesNotMatch(fs.readFileSync(path.join(a.folder,'report.json'),'utf8'),/https|example\.org/);
  await assert.rejects(refreshGuide({profile,catalog:dir,output,now:+now+2*86400000,request}),/No matching/);
  assert.equal(fs.readFileSync(path.join(a.folder,'epg.xml'),'utf8'),original);
  assert.equal(fs.readFileSync(path.join(dir,'cn.m3u'),'utf8'),list);
});
