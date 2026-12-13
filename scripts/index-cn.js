const fs = require('fs');
const { configuredPlaylist, loadSource } = require('./parse-playlist');
const TASKS = [
 { url: "https://itv.5iclub.dpdns.org/MiGu.m3u", ua: "AptvPlayer/1.2.5(iPhone)" },
 { url: "https://raw.githubusercontent.com/develop202/migu_video/refs/heads/main/interface.txt", ua: "Mozilla/5.0" },
 { url: "https://raw.githubusercontent.com/Kimentanm/aptv/master/m3u/iptv.m3u", ua: "Mozilla/5.0" },
 { url: "https://m.im5k.fun/mcp.m3u", ua: "AptvPlayer/1.2.5(iPhone)" },
 { url: "https://im5k.fun/iptv.m3u", ua: "AptvPlayer/1.2.5(iPhone)" },
 { url: "https://gitee.com/xxy002/zhiboyuan/raw/master/dsy", ua: "AptvPlayer/1.2.5(iPhone)" },
 { url: "https://raw.githubusercontent.com/YueChan/Live/main/IPTV.m3u", ua: "AptvPlayer/1.2.5(iPhone)" },
 { url: "https://raw.githubusercontent.com/ssili126/tv/refs/heads/main/itvlist.txt", ua: "Mozilla/5.0" },
 { url: "https://raw.githubusercontent.com/iptv-org/iptv/gh-pages/countries/cn.m3u", ua: "AptvPlayer/1.2.5(iPhone)" },
 { url: "https://raw.githubusercontent.com/iptv-org/iptv/master/streams/cn.m3u", ua: "AptvPlayer/1.2.5(iPhone)" }
];

const CUSTOM_EPG = "https://kan.935999.xyz/epg.xml";

async function main() {
  const playlist = configuredPlaylist(CUSTOM_EPG);
  const results = await Promise.all(TASKS.map(loadSource));
  results.forEach(playlist.ingest);
  const { output, channels, links, blocked, guides } = playlist.render();
  fs.writeFileSync('cn.m3u', output);
  console.log({ channels, links, blocked, guides });
}

main().catch(error => {
  console.error(error.message);
  process.exitCode = 1;
});
