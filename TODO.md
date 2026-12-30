# To do

## Try in the real app

Only covered by automated tests and sample streams so far. On desktop and on a phone:

- [ ] Download a plain direct link and an HLS one, then play both offline.
- [ ] Pause a direct download, resume it, and delete one.
- [ ] Play a Kawaii Anime episode with Arabic as the subtitle language: its subtitles should come on by themselves.
- [ ] Check that links still play after their size was looked up. A site whose links open only once should be skipped.

## To build

- [ ] **Better Cloudflare check at startup** (`PluginLaunchCheck`, `PluginScraper.sampleRequest`)
  - Try anime plugins with *Frieren* S1E1 and its Kitsu id (46474), not *Fight Club*: Kawaii Anime, for one, stops
    before it contacts its site without a Kitsu id. Tell them by "anime" in the manifest's types, name or description.
  - Remember the pages each plugin asked for, and which one showed a check. On later launches, make one small request
    per site to that page. The home page isn't enough: Anime3rb's opens, but its search page has a check.
  - Run a plugin fully again after it was updated, and once a week.
- [ ] **Refresh expired links during a download**: ask the same add-on or plugin for the stream again and carry on,
  instead of asking the user to pick it again. The download's id already stays the same when its URL changes.
- [ ] **Subtitles from Stremio add-ons**: a stream's `subtitles` are ignored (`TorrentioApi`). Plugins' ones already work,
  through `TorrentOption.subtitles`.
