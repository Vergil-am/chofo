# Anime4up Scraper (`anime4up-scraper.js`)

A dependency-free JavaScript module that extracts video servers, direct media
links and download links from **animee4up.com** episode pages. Written for
**QuickJS** inside a Kotlin Multiplatform app: no DOM, no `fetch`, no `URL`, no
timers. Networking goes through a native bridge you inject.

Tested against:

```
https://animee4up.com/episode/انمي-black-clover-2nd-season-الحلقة-11-مترجمة/
```

Result: 15 watch servers, 20 download links, direct HLS for the site's own
mirrors, direct MP4 for mp4upload/mixdrop, and per-quality mirror lists for
megamax.

---

## What it does

1. Fetches the episode page and reads:
   - the episode id (`data-ep` / `const episodeId`)
   - every server row (`<li data-watch="{64 hex}">`) with its name and quality
   - every download row (`data-a4sl-download="{64 hex}"`)
2. Resolves each `data-watch` token through the site's own AJAX endpoint to a
   real `play_url`.
3. Optionally resolves each `play_url` to a playable stream:
   - **anime4up1 / anime4up2 / anime4up3** → HLS master playlist with
     360p/480p/720p/1080p variants
   - **Mp4upload** → direct `.mp4`
   - **megamax** → per-quality mirror list; mixdrop/mp4upload/vidara can be
     turned into direct media
   - everything else → returned as an embed URL
4. Resolves download tokens to the host's download URL via a `303 Location`.

---

## Requirements

- QuickJS with `async` / `await` support
- One global function installed before the module is evaluated:

```js
globalThis.__http(requestJson: string) -> responseJson: string | Promise<string>
```

### Bridge contract

Request:

```json
{
  "url": "https://animee4up.com/episode/…/",
  "method": "POST",
  "headers": {
    "user-agent": "Mozilla/5.0 …",
    "content-type": "application/x-www-form-urlencoded;charset=UTF-8",
    "referer": "https://animee4up.com/episode/…/"
  },
  "body": "ep=160928&kind=watch&id=1c12…fcdb",
  "redirect": "follow"
}
```

Response:

```json
{
  "status": 200,
  "body": "{\"play\":\"https:\\/\\/…\"}",
  "final_url": "https://animee4up.com/episode/…/?a4sl_media=1",
  "headers": {
    "content-type": ["application/json"],
    "location": ["https://megamax.me/d/…"]
  }
}
```

`redirect` is optional:

- `"follow"` (default) — the bridge follows redirects
- `"manual"` — only needed for downloads; the module reads `headers.location`

If your bridge ignores `redirect`, `final_url` still points at the download
target, so `resolveDownload` falls back to it.

---

## Wiring in Kotlin

```kotlin
val json = quickJs {
    asyncFunction<String, String>("__http") { bridge.request(it) }
    evaluate<Unit>(jsSource, filename = "anime4up-scraper.js")

    evaluate<String>(
        "JSON.stringify(await Anime4up.scrapeUrl(${Json.encodeToString(url)}))"
    )
}
```

`WitanimeHttpBridge.kt` contains a ready Ktor bridge (cookies, redirects,
`redirect:"manual"` support). The same bridge works for both scrapers.

---

## Quick start

```js
// 1. Page + server list + play_urls (15 POSTs)
const ep = await Anime4up.scrapeUrl(url);

// 2. Fast path: parse the page only, resolve a server on demand
const list = await Anime4up.scrapeUrl(url, { resolveServers: false });
const one  = await Anime4up.resolvePlay(list.servers[0].play_url);

// 3. Everything resolved in one pass
const full = await Anime4up.scrapeUrl(url, { resolveEmbeds: true });
for (const s of full.servers) {
  console.log(s.name, s.type, s.stream_url || s.best?.stream_url);
}
```

---

## API

### `Anime4up.scrapeUrl(url, options?)`

Full episode scrape.

Returns:

```js
{
  ok: true,
  page_url: "https://animee4up.com/episode/…/",
  page_status: 200,
  episode_id: "160928",
  title: "انمي Black Clover 2nd Season الحلقة 11 مترجمة",
  servers: [ /* see below */ ],
  downloads: [ /* see below */ ]
}
```

Each server starts as:

```js
{
  name: "anime4up1",
  quality: "متعدد الجودات",
  token: "391d…1697",
  page_url: "…",
  episode_id: "160928",
  play_url: "https://4x.si76d4j.shop/Anime4up-S1/mal/61967/11/sub/"
}
```

If the media POST fails, the item has `play_status` or `play_error` instead of
`play_url`.

With `resolveEmbeds: true`, each item additionally gets:

| Field | Meaning |
| --- | --- |
| `type` | `hls`, `mp4`, `iframe`, `embed` or `mirrors` |
| `final_url` | URL after redirects |
| `stream_url` | Direct media URL when known |
| `variants` | HLS quality list (`[{bandwidth,resolution,url}]`) |
| `direct_urls` | Every direct URL discovered |
| `qualities` | megamax only: quality/mirror tree |
| `best` | megamax only: best direct source |
| `token` | megamax only: streams token |
| `user_agent` | UA the media URL is signed for |
| `resolve_error` | Non-fatal resolution error |

### `Anime4up.resolvePlay(playUrl, options?)`

Resolves one server URL. Routing:

| Host / pattern | Result |
| --- | --- |
| `megamax.me` | `type: "mirrors"` + `qualities` (+ `best` if `resolveMirrors`) |
| VnxPlayer pages (`streamUrl = "…"`) | `type: "hls"`, `stream_url`, `variants` |
| Pages serving `#EXTM3U` directly | `type: "hls"`, `variants` |
| mp4upload / generic `.mp4` | `type: "mp4"`, `stream_url`, `direct_urls` |
| Player page with an iframe | `type: "iframe"`, `iframe_url` |
| Anything else | `type: "embed"`, `final_url` |

The VnxPlayer case is what anime4up1/2/3 use: the embed page embeds a signed
playlist as `let streamUrl = "https://cdn…/?token=…"`. The module fetches that
playlist and parses the `#EXT-X-STREAM-INF` variants.

### `Anime4up.resolveMegamax(url, options?)`

megamax is a **mirror aggregator**, not a video host. Its `/iframe/{hash}` page
is a Vue/Inertia app. The initial HTML has no streams; the player requests them
with a partial Inertia reload:

```
GET /iframe/{hashId}
X-Inertia: true
X-Inertia-Version: <version from the data-page JSON>
X-Inertia-Partial-Component: files/mirror/video
X-Inertia-Partial-Data: streams
```

→ `props.streams.data[]` with one entry per quality:

```json
[
  {
    "label": "1080p (source)",
    "resolution": "1920x1080",
    "size": 679154911,
    "hashId": "zi7eqAGJMlgwO",
    "mirrors": [
      { "driver": "mixdrop",  "link": "//mixdrop.ag/e/…" },
      { "driver": "voe",      "link": "//voe.sx/e/…" },
      { "driver": "mp4upload","link": "//mp4upload.com/embed-….html" }
    ]
  }
]
```

`resolveMegamax` normalizes that into:

```js
{
  type: "mirrors",
  status: 200,
  hash_id: "fyt5XKcmNwKaR",
  title: "[Animee4up.com] BC2S EP 11 FHD",
  token: "09a6…9ccd",
  user_agent: "Mozilla/5.0 (Linux; Android 14; …)",
  qualities: [
    {
      label: "1080p (source)",
      resolution: "1920x1080",
      size_mb: 647.7,
      hash_id: "zi7eqAGJMlgwO",
      mirrors: [
        {
          driver: "mixdrop",
          url: "https://mixdrop.ag/e/9wwl0epli3le33v",
          status: 200,
          type: "mp4",
          stream_url: "https://n1sxu2vld.mxcontent.net/v2/….mp4?s=…&e=…&_t=…"
        }
      ]
    }
  ],
  best: {
    label: "1080p (source)",
    resolution: "1920x1080",
    driver: "mixdrop",
    stream_url: "https://n1sxu2vld.mxcontent.net/v2/….mp4?s=…",
    user_agent: "Mozilla/5.0 (Linux; Android 14; …)"
  },
  direct_urls: ["https://n1sxu2vld.mxcontent.net/v2/….mp4?s=…"]
}
```

Both `https://megamax.me/iframe/{hash}` and `https://megamax.me/e/{hash}` are
accepted; the `/e/` form is a download page, so the module always asks the
canonical `/iframe/{hash}` route for streams.

#### Mirror extraction

| Driver | How it is resolved |
| --- | --- |
| `mp4upload` | Fetch embed page, pick the `video.mp4` URL |
| `mixdrop` / `mxdrop` | Unpack the Dean Edwards `eval(function(p,a,c,k,e,d)…)` payload and read `MDCore.wurl` |
| `vidara` | `POST https://{host}/api/stream` with `{filecode,device:"web",codecs:[…]}` → `streaming_url` |
| `voe` | Left as an embed (rotating domains + obfuscated bootstrap) |
| `savefiles`, `byse`, `Fileserve` | Left as embeds (captcha / JS apps) |

The unpacker is a small inlined implementation of the classic `p,a,c,k,e,d`
algorithm — no eval, safe for QuickJS.

### `Anime4up.resolveMirror(url, options?)`

Lower-level helper used by `resolveMegamax`. Accepts a single third-party
mirror URL and returns the same `{type,status,stream_url,...}` shape.

### `Anime4up.resolveDownload(download, options?)`

POSTs `kind=download` with the download token and reads the redirect:

```js
{ status: 303, url: "https://megamax.me/d/fyt5XKcmNwKaR", host: "megamax.me" }
```

Requires `__http` to return the `location` header. Pass
`{ redirect: "manual" }` to your bridge if it can honor it; otherwise
`final_url` is used.

### Helpers

- `Anime4up.extractEpisodeId(html)`
- `Anime4up.parseServers(html)`
- `Anime4up.parseDownloads(html, pageUrl, episodeId)`
- `Anime4up.USER_AGENT` — the UA used for extraction (see below)

---

## How it works

### 1. Episode page → tokens

```html
<li data-watch="391d02d4…1697">
  <span class="watch-server-name">anime4up1</span>
  <span class="quality">متعدد الجودات</span>
</li>

<a data-a4sl-download="68c7a297…1878">تحميل</a>

<script>const episodeId = 160928;</script>
```

### 2. Token → play URL

```
POST {pageUrl}?a4sl_media=1
Accept: application/json
Content-Type: application/x-www-form-urlencoded

ep=160928&kind=watch&id=<64-hex token>
```

→ `200 {"play":"https://…"}`

The same endpoint with `kind=download` returns `303` + `Location`.

### 3. Play URL → media

```
https://4x.si76d4j.shop/Anime4up-S1/mal/61967/11/sub/
        │  (VnxPlayer embed page)
        ▼
let streamUrl = "https://cdn1.friwduh.shop/?token=…"
        │
        ▼
#EXTM3U
#EXT-X-STREAM-INF:BANDWIDTH=900000,RESOLUTION=640x360
…
```

The module fetches the playlist and returns the variant list. The master URL
has **no `.m3u8` suffix**, so the player must be told it is HLS.

---

## Options

| Option | Default | Applies to | Description |
| --- | --- | --- | --- |
| `resolveServers` | `true` | `scrapeUrl` | `false` skips the per-server media POSTs |
| `resolveEmbeds` | `false` | `scrapeUrl` | Resolve every `play_url` after scraping |
| `resolveMirrors` | `false` | megamax / `resolveEmbeds` | Extract direct URLs from mirror hosts |
| `resolveAllMirrors` | `false` | megamax | Try every driver, not just the preferred ones |
| `mirrorDrivers` | `["mp4upload","mixdrop","vidara"]` | megamax | Preference order |
| `mirrorAttempts` | `2` | megamax | Drivers tried per quality when not resolving all |
| `userAgent` | Android Chrome 126 UA | all | Sent on every request |
| `cookieHeader` | `""` | all | Raw `Cookie` header (not needed for anime4up) |
| `manageCookies` | `false` | all | In-module cookie jar fallback |
| `referer` | `https://animee4up.com/` | all | Referer for media/embed requests |

When `resolveEmbeds` is on, megamax is automatically resolved with
`resolveMirrors: true`. Pass `{ resolveMirrors: false }` to keep it as a
quality/mirror list only.

---

## Result: downloads

```js
{
  host: "megamax.me",
  quality: "FHD",
  label: "تحميل megamax.me FHD 1080p مترجم",
  lang: "sub",              // "dub" if the row says مدبلج
  token: "68c7…1878",
  page_url: "…",
  episode_id: "160928"
}
```

`resolveDownload(download)` turns a row into the host URL.

---

## Playback notes (important)

### User-Agent is part of the signature

mixdrop / mxcontent signs its direct MP4 URL to the **User-Agent used when the
URL was extracted**. A different UA gets `403 Forbidden`:

```text
extracted with Android UA → play with Android UA → 206 video/mp4
extracted with Android UA → play with desktop UA → 403
```

The scraper exports the UA in three places:

```js
Anime4up.USER_AGENT
res.best.user_agent
server.user_agent
```

Use it in the media player:

```kotlin
val ds = DefaultHttpDataSource.Factory()
    .setUserAgent(Anime4up.USER_AGENT)

val mediaSource = HlsMediaSource.Factory(ds)   // for anime4up1/2/3
    .createMediaSource(MediaItem.fromUri(streamUrl))
```

### HLS has no file extension

The `anime4up1/2/3` master URL looks like:

```
https://cdn1.friwduh.shop/?token=…
```

ExoPlayer will treat that as progressive video unless you build an
`HlsMediaSource` explicitly.

### Tokens are short-lived

Do not cache `stream_url` values. Resolve when the user presses play.

---

## Error codes

`scrapeUrl`:

| Code | Meaning |
| --- | --- |
| `page_http_*` | Episode page did not return 200 |
| `episode_id_missing` | Page layout changed / wrong URL |
| `no_servers` | Page parsed but no `data-watch` rows |

`resolveMegamax`:

| Code | Meaning |
| --- | --- |
| `megamax_hash_missing` | No `/iframe/{hash}` or `/e/{hash}` in the URL |
| `page_http_*` | megamax page failed |
| `streams_missing` | Inertia page had no `streams` prop and the partial reload failed |
| `streams_json_invalid` | Partial response was not JSON |
| `streams_http_*` | Partial reload returned non-200 (usually a stale `X-Inertia-Version`) |
| `streams_error` | megamax says the file is mirroring / unavailable |

Non-fatal per-item errors appear in `play_status`, `play_error`,
`resolve_error`, or `mirror.error`, so one dead provider never fails the whole
episode.

---

## Tested behaviour

For the Black Clover episode above:

| Server | Result |
| --- | --- |
| `anime4up1` | HLS master + 4 variants (360p → 1080p) |
| `anime4up2` | HLS master + 3 variants |
| `anime4up3` | HLS master + 4 variants |
| `Mp4upload` | Direct `.mp4` |
| `megamax` / `megamax 2` | 3 qualities × 6 mirrors; mixdrop + mp4upload resolved to direct MP4 |
| `mega`, `uqload`, `vk`, `vik1ngfile` | Embed URL |

Direct MP4 range request: `206 video/mp4` with a valid `Content-Range`.

---

## Limitations

- `voe` rotates domains and obfuscates its bootstrap — left as embed.
- `savefiles` / `byse` / `Fileserve` require captcha or client-side JS.
- `vidara` returned `429 Too many requests` from a datacenter IP during
  testing. The resolver is implemented; it just falls through when rate
  limited.
- `vk` served a captcha to this IP, so its direct media was not extracted.
- megamax.me itself is occasionally unreachable behind Cloudflare; the module
  reports `page_http_*` rather than throwing.
- The site can change its markup or signing scheme at any time.

---

## Files

| File | Purpose |
| --- | --- |
| `anime4up-scraper.js` | The scraper |
| `WitanimeHttpBridge.kt` | Ktor + quickjs-kt bridge sample |
| `anime4up-scraper.README.md` | This file |
