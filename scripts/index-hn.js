const fs = require('fs');
const { configuredPlaylist, loadSource } = require('./parse-playlist');

const TASKS = [
  { url: "https://live.lizanyang.top/hn.m3u", ua: "Mozilla/5.0" },
  { url: "https://itv.aptv.app/china-iptv/hnyd.m3u", ua: "AptvPlayer/1.2.5(iPhone)" },
  { url: "https://itv.5iclub.dpdns.org/MiGu.m3u", ua: "AptvPlayer/1.2.5(iPhone)" },
  { url: "http://82.156.243.185:33389/fwc.m3u", ua: "AptvPlayer/1.2.5(iPhone)" },
  { url: "ss.m3u", local: true },
  { url: "https://raw.githubusercontent.com/develop202/migu_video/refs/heads/main/interface.txt", ua: "Mozilla/5.0" },
  { url: "https://bit.ly/iptv-aptv", ua: "Mozilla/5.0" },
  { url: "https://live.445569.xyz/live.m3u", ua: "Mozilla/5.0" },
  { url: "https://develop202.github.io/migu_video/interface.txt", ua: "Mozilla/5.0" },
  { url: "https://bit.ly/itvlist", ua: "Mozilla/5.0" },
  { url: "https://bit.ly/suxuang-v4", ua: "Mozilla/5.0" },
  { url: "https://raw.githubusercontent.com/suxuang/myIPTV/main/ipv4.m3u", ua: "Mozilla/5.0" }
];

const CUSTOM_EPG = "https://kan.935999.xyz/epg.xml";

const { createCheck } = require('./remote-check');
const { loadHomeQuality, homeCandidates } = require('./home-quality');

async function main() {
  const check = createCheck();
  const playlist = configuredPlaylist(CUSTOM_EPG);
  const [results, scores] = await Promise.all([Promise.all(TASKS.map(loadSource)), loadHomeQuality()]);
  results.forEach(playlist.ingest);

  const candidates = new Map();
  const pending = new Set();
  const accepted = new Set();
  for (const [key, channel] of playlist.channels) {
    const ranked = homeCandidates(channel.urls, scores);
    candidates.set(key, ranked.map(item => item.url));
    for (const { url, score } of ranked) {
      // Carrier-specific streams may only be reachable from the subscriber's network.
      const host = new URL(url).hostname;
      if (score || !check || /(^|\.)chinamobile\.com$|hnyd|telecom/i.test(host)) accepted.add(url);
      else pending.add(url);
    }
  }

  const urls = [...pending];
  for (let i = 0; i < urls.length; i += 50) {
    for (const url of await check(urls.slice(i, i + 50))) accepted.add(url);
  }
  const { output, channels, links, blocked, guides } = playlist.render(key =>
    candidates.get(key).filter(url => accepted.has(url))
  );
  fs.writeFileSync('hn.m3u', output);
  console.log({ channels, links, blocked, guides, checked: urls.length });
}

main().catch(error => {
  console.error(error.message);
  process.exitCode = 1;
});
