# Kankan

[简体中文](README.md)

<img src="https://github.com/aookapp/kankan/raw/v2.0.0/android/res/mipmap-xxxhdpi/ic_launcher.png" width="64" height="64" align="left" alt="Kankan TV yellow icon">

**[Download Kankan TV 2.0.0 for Android](https://github.com/aookapp/kankan/releases/download/v2.0.0/KankanCommunity-2.0.0.apk)**  ·  [Release notes and checksums](https://github.com/aookapp/kankan/releases/tag/v2.0.0)  ·  [Player source](https://github.com/aookapp/kankan/tree/release/community)

One package supports phones and TVs running Android 6.0 or later. The Community edition has no bundled channels. Add a stream or M3U subscription in My Channels. Use OK to browse, Up and Down to change channels, and the large controls option for better visibility.

Kankan builds two M3U playlists and a shared XMLTV guide from a channel template. Run it locally or schedule updates with GitHub Actions. It processes URLs and programme metadata and does not host audio or video.

## Choose a playlist

| File | Purpose | Limits |
| --- | --- | --- |
| `cn.m3u` | General playlist for mainland China | Up to five distinct URLs per channel. Individual streams are not checked for playback. |
| `hn.m3u` | HN mobile network playlist | Includes entries from the manually maintained `ss.m3u`. Optional remote checks reflect the network where the job runs. |
| `epg.xml` | Shared programme guide | Defaults to today and tomorrow in Beijing time. Some channels may lack guide data. |

Import a local playlist in an M3U player or subscribe to a raw URL. For your own GitHub deployment, replace the owner, repository and branch below.

```text
https://raw.githubusercontent.com/OWNER/REPO/main/cn.m3u
https://raw.githubusercontent.com/OWNER/REPO/main/hn.m3u
https://raw.githubusercontent.com/OWNER/REPO/main/epg.xml
```

The `x-tvg-url` attribute in the first line of each playlist points to the guide. If the player ignores it, enter the third URL manually. If only some channels fail, check source availability and access rights on the playback network.

## Run locally

Use Node.js 22 or 24 with npm. From the repository root, install dependencies, run the tests and check the existing files.

```sh
npm ci
npm test
npm run validate
```

Before updating, review the source and guide settings below. The update contacts upstream services and regenerates and validates the output files. Save any local edits you want to keep first.

```sh
npm run update
```

From the repository root, run `npm run validate -- <directory>` with your output path to check another directory. Validation checks the generated files. It cannot guarantee playback for every URL.

To try the pipeline without replacing repository files, change to an empty output directory and run the commands below in order. Replace `/path/to/kankan` with the absolute path to the repository where you installed dependencies.

```sh
node /path/to/kankan/scripts/index-hn.js
node /path/to/kankan/scripts/index-cn.js
node /path/to/kankan/scripts/epg-merge.js
node /path/to/kankan/scripts/validate.js .
```

Updates stage all three files in a temporary directory and validate them before replacing existing outputs.

### Optional remote checks for HN

Run `node scripts/remote-check.js` to verify authorization with an empty list. Leave both settings empty to disable checks. Partial configuration, failed requests or invalid responses stop the update.

By default, the script sends no candidate URLs to a checking service. Set both `TENCENT_API_URL` and `KANKAN_PROBE_TOKEN` to enable checks. Use process environment variables locally or repository secrets of the same names in GitHub Actions. The configured service receives the candidate URLs selected for checking and the token. Only use a trusted HTTPS service and confirm you may share these links, especially URLs with authentication parameters.

## From template to guide

1. List channels in playback order in [scripts/template.txt](scripts/template.txt). Start a group with `#` and a comment with `//`. Try a short list first to check matching.

   ```text
   #央视
   CCTV1
   CCTV5
   CCTV5+
   // Regional channels
   #卫视
   湖南卫视
   ```

2. Review `TASKS` in the [general](scripts/index-cn.js) and [HN](scripts/index-hn.js) scripts. List authorized sources in priority order. Add manual HN entries to `ss.m3u` at the repository root. Their names must still match the template.
3. Map alternate playlist names to the template in [alias.js](scripts/alias.js). Exclude URLs by substring in [blocklist.js](scripts/blocklist.js). Check for overly broad filters if a channel disappears.
4. [epg-merge.js](scripts/epg-merge.js) reads plain or gzipped XMLTV. The first source with programmes for a given channel and date wins. Later sources supply missing days, not individual time slots within an existing day. The script converts programme text to Simplified Chinese with `opencc-js` and removes patterns in `AD_KEYWORDS`. Set `INCLUDE_YESTERDAY` to `true` to include yesterday.
5. When publishing your own guide, set `CUSTOM_EPG` in both playlist scripts to your hosted `epg.xml` URL. Check the first line of each regenerated playlist.

## Scheduled maintenance

The [update workflow](.github/workflows/update.yml) is scheduled for 23:00 UTC daily (07:00 the next day in Beijing). Run it manually from **Actions → Update IPTV → Run workflow**. Your deployment needs Actions enabled and permission for the update job to write to the target branch. Check the job log to distinguish source failures, validation failures and Git errors.

## Code and data rights

Source code, third-party URLs, logos, guide data and audiovisual content may have different rights holders. Public access alone does not grant redistribution rights. Use and publish only authorized data, respecting provider terms and regional restrictions. Keep private subscription credentials out of public repositories, logs and generated files.

## Household playback results

The [Android app](android/README.md) runs locally by default. To prioritize streams recently played on the selected home network in the HN playlist, deploy the optional [single-household service](server/README.md). Set `KANKAN_HOME_URL` and `KANKAN_HOME_READ_TOKEN` in Actions secrets. Keep the separate write token on the phone and service only. If the service is unavailable, the generator falls back to its original selection rules. The national playlist does not use this data.
