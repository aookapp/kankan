'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const os = require('node:os');
const { runReview } = require('../scripts/review-sources');

const now = Date.parse('2026-12-14T12:00:00+08:00');
const station = (id, name) => '<channel id="' + id + '"><display-name>' + name + '</display-name></channel>';
const show = (id, title) => '<programme channel="' + id +
  '" start="20261214113000 +0800" stop="20261214123000 +0800"><title>' + title + '</title></programme>';

function fixture(t) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'review-guide-'));
  t.after(() => fs.rmSync(root, { recursive: true, force: true }));
  const put = (name, text) => {
    const file = path.join(root, name);
    fs.writeFileSync(file, text);
    return file;
  };
  const playlist = '#EXTM3U\n#EXTINF:-1 tvg-id="approved",河南卫视\nhttps://example.org/one\n' +
    '#EXTINF:-1 tvg-id="second",新闻台\nhttps://example.org/two\n';
  const config = { baseline: { cn: put('cn.m3u', playlist) }, feeds: [], guide: {
    baseline: put('prior.xml', '<tv>' + station('approved', '河南卫视') + station('second', '新闻台') +
      show('approved', '过时内容') + show('second', '旧表独有') + '</tv>'),
    proposal: put('proposal.xml', '<tv>' + station('newid', '河南卫视') + station('unapproved', '候选电影台') +
      show('newid', '新时段') + show('unapproved', '未审核频道') + '</tv>'),
  } };
  return { root, put, config, playlist };
}

test('proposal uses output playlist IDs, keeps old-only slots and excludes unapproved channels', async t => {
  const { root, config, playlist } = fixture(t);
  const original = fs.readFileSync(config.guide.baseline);
  const draft = fs.readFileSync(config.guide.proposal);
  const target = path.join(root, 'out');
  const summary = await runReview(config, target, { now, request: () => assert.fail('offline') });
  const guide = fs.readFileSync(path.join(target, 'epg.xml'), 'utf8');
  assert.equal(summary.guide.baselinePrograms, 2);
  assert.match(guide, /channel="approved"/);
  assert.match(guide, /新时段/);
  assert.match(guide, /旧表独有/);
  assert.doesNotMatch(guide, /未审核频道|过时内容|newid|unapproved/);
  assert.equal(fs.readFileSync(path.join(target, 'cn.m3u'), 'utf8'), playlist);
  assert.deepEqual(fs.readFileSync(config.guide.baseline), original);
  assert.deepEqual(fs.readFileSync(config.guide.proposal), draft);
});

test('failed supplementary parsing still returns the projected draft, not the superseded baseline', async t => {
  const { root, config, put } = fixture(t);
  config.guide.file = put('unusable.gz', 'not gzip');
  const target = path.join(root, 'out');
  const summary = await runReview(config, target, { now });
  assert.equal(summary.guide.invalidInput, 1);
  const guide = fs.readFileSync(path.join(target, 'epg.xml'), 'utf8');
  assert.match(guide, /新时段/);
  assert.doesNotMatch(guide, /过时内容/);
});

test('review projection keeps in-progress overnight shows, today and tomorrow, not the following morning', async t => {
  const { root, config, put } = fixture(t);
  const slot = (start, end, title) => '<programme channel="newid" start="' + start
    + ' +0800" stop="' + end + ' +0800"><title>' + title + '</title></programme>';
  config.guide.proposal = put('midnight.xml', '<tv>' + station('newid', '河南卫视')
    + slot('20261213210000', '20261213220000', '昨晚历史')
    + slot('20261213233000', '20261214003000', '跨日直播')
    + slot('20261214010000', '20261214020000', '今日清晨')
    + slot('20261215100000', '20261215110000', '明日上午')
    + slot('20261216050000', '20261216060000', '后天节目') + '</tv>');
  const target = path.join(root, 'midnight');
  await runReview(config, target, { now: Date.parse('2026-12-14T00:10:00+08:00') });
  const guide = fs.readFileSync(path.join(target, 'epg.xml'), 'utf8');
  assert.match(guide, /跨日直播/);
  assert.match(guide, /今日清晨/);
  assert.match(guide, /明日上午/);
  assert.doesNotMatch(guide, /昨晚历史|后天节目/);
});

test('a corrupt candidate falls back to the previous valid guide without altering either input', async t => {
  const { root, config, put } = fixture(t);
  config.guide.proposal = put('bad.xml', '<tv><channel');
  const target = path.join(root, 'preserved');
  const summary = await runReview(config, target, { now });
  assert.equal(summary.guide.proposalFallback, 1);
  assert.deepEqual(fs.readFileSync(path.join(target, 'epg.xml')), fs.readFileSync(config.guide.baseline));
  assert.equal(fs.readFileSync(config.guide.proposal, 'utf8'), '<tv><channel');
});
