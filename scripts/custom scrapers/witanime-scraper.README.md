# WitAnime Scraper (`witanime-scraper.js`)

A small, dependency-free JavaScript module that extracts the video-server and
download links from a **witanime.site** episode page. It is written for
**QuickJS** inside a Kotlin Multiplatform app, so it has no DOM, no `fetch`, no
`URL`, and no timers. All networking goes through a native bridge you inject.

---

## What it does

Given a watch URL such as:

```
https://witanime.site/watch/black-clover-2nd-season/1
```

it returns:

- every playable server for that episode, grouped by quality
- a **gate URL** for each server that the app can open in a WebView / player
- every download server, likewise with a gate URL
- diagnostics (`csrf` present, HTTP status codes, retry count) so failures are
  easy to explain in the UI

The site does not expose raw `.m3u8` / `.mp4` URLs to anonymous clients for
most providers. What it exposes is a short-lived **token**, and the playable
URL is `https://witanime.site/watch/stream-gate/{token}`. This module returns
those gate URLs (and the helpers to resolve them further when the site allows
it) instead of pretending the tokens are media files.

---

## Requirements

- QuickJS with `async` / `await` support (quickjs-kt, quickjs-android, etc.)
- One global function installed **before** the module is evaluated:

```js
globalThis.__http(requestJson: string) -> responseJson: string | Promise<string>
```

### Bridge contract

Request (JSON string):

```json
{
  "url": "https://witanime.site/watch/slug/1",
  "method": "GET",
  "headers": { "user-agent": "...", "accept-language": "..." },
  "body": null
}
```

Response (JSON string):

```json
{
  "status": 200,
  "body": "<html>…</html>",
  "final_url": "https://witanime.site/watch/slug/1",
  "headers": {
    "set-cookie": ["session=…; Path=/; HttpOnly"],
    "content-type": ["text/html; charset=utf-8"]
  }
}
```

`headers` is a map of lowercase header name → array (or string) of values.
`final_url` is the URL after redirects.

---

## Wiring in Kotlin (quickjs-kt)

```kotlin
val result = quickJs {
    asyncFunction<String, String>("__http") { bridge.request(it) }
    evaluate<Unit>(jsSource, filename = "witanime-scraper.js")
    evaluate<String>(
        "JSON.stringify(await Witanime.scrapeUrl(${Json.encodeToString(watchUrl)}))"
    )
}
```

`WitanimeHttpBridge.kt` in this repository contains a working Ktor
implementation, including cookie handling and manual redirects.

---

## Quick start

```js
// Parse a URL
const ep = await Witanime.scrapeUrl("https://witanime.site/watch/black-clover-2nd-season/1");

// Or pass slug + episode explicitly
const ep2 = await Witanime.scrapeEpisode("black-clover-2nd-season", 1);

if (ep.ok) {
  for (const s of ep.servers) {
    console.log(s.quality, s.label, s.gate_url);
  }
}
```

Open `s.gate_url` in a WebView (or hand it to a player that understands the
site's gate flow). `s.source_api` is the endpoint the site's own player POSTs
to before opening the gate.

---

## API

### `Witanime.scrapeUrl(watchUrl, options?)`

Parses `/watch/{slug}/{episode}` and calls `scrapeEpisode`.

Returns a Promise of the result object. On a malformed URL it returns
`{ ok: false, error: "bad_url" }`.

### `Witanime.scrapeEpisode(slug, episode, options?)`

1. `GET /watch/{slug}/{episode}`
2. reads `<meta name="csrf-token" content="...">`
3. `POST /watch/{slug}/{episode}/sources` with `X-CSRF-Token`
4. flattens `players` and `downloads`

If the page or token is stale it retries the page/sources pair once
(`attempts: 2`).

### `Witanime.resolveServer(server, options?)`

Mirrors the site's own player handshake:

1. re-fetch the episode page for a fresh CSRF token
2. `POST {server.source_api}` (`/watch/stream-source/{token}` or
   `/watch/download-source/{token}`)

Returns:

```js
{
  status: 200,
  gate_url: "https://witanime.site/watch/stream-gate/…",
  sandbox: false,               // optional, from the source response
  referrer_policy: "no-referrer" // optional
}
```

Use this when a gate URL fails: some providers require the source POST to run
first (the site does it on click).

### `Witanime.resolveGate(gateUrl, options?)`

`GET`s the gate URL with the browser-ish headers and extracts any media links
it can find in the response:

```js
{
  status: 200,
  final_url: "https://…",
  links: ["https://…/master.m3u8", "https://…/video.mp4"]
}
```

Many gates are opaque (they render a player whose URL is built client-side),
so `links` may legitimately be empty. That is not an error.

### `Witanime.extractLinks(html)`

Standalone helper: returns unique `iframe[src]`, `video[src]`, `source[src]`,
`.m3u8` and `.mp4` URLs found in an HTML string. Handles escaped `\/`.

### `Witanime.extractCsrf(html)`

Returns the CSRF token from `<meta name="csrf-token">` or `data-csrf`.

---

## How it works

```
GET /watch/{slug}/{ep}
        │
        ├─ <meta name="csrf-token" content="…">
        │
        ▼
POST /watch/{slug}/{ep}/sources
     X-CSRF-Token: …
     Accept: application/json
        │
        ▼
{
  "players": {
    "1080p": [ { "token": "<64 hex>", "label": "…", "version": "sub", "lang": "jp" } ],
    "720p":  [ … ]
  },
  "downloads": {
    "1080p": [ { "token": "<64 hex>", … } ]
  }
}
        │
        ▼
gate URL = https://witanime.site/watch/stream-gate/{token}
download = https://witanime.site/watch/download-gate/{token}
```

The module only accepts tokens matching `^[a-f0-9]{64}$`, which filters out
junk entries in the manifest.

---

## Result shape

```json
{
  "ok": true,
  "page_url": "https://witanime.site/watch/black-clover-2nd-season/1",
  "page_status": 200,
  "sources_status": 200,
  "csrf": true,
  "attempts": 1,
  "servers": [
    {
      "kind": "player",
      "quality": "1080p",
      "version": "sub",
      "lang": "jp",
      "label": "Server 1",
      "token": "0123…cdef",
      "gate_url": "https://witanime.site/watch/stream-gate/0123…cdef",
      "source_api": "https://witanime.site/watch/stream-source/0123…cdef",
      "slug": "black-clover-2nd-season",
      "episode": "1"
    }
  ],
  "downloads": [
    {
      "kind": "download",
      "quality": "1080p",
      "version": "sub",
      "lang": "jp",
      "label": "Mega",
      "token": "89ab…0123",
      "gate_url": "https://witanime.site/watch/download-gate/89ab…0123",
      "source_api": "https://witanime.site/watch/download-source/89ab…0123",
      "slug": "black-clover-2nd-season",
      "episode": "1"
    }
  ]
}
```

### Error diagnostics

When `ok` is `false`, the result contains:

| Field | Meaning |
| --- | --- |
| `error` | Machine-readable code (table below) |
| `page_status` | HTTP status of the episode page |
| `sources_status` | HTTP status of `/sources` |
| `csrf` | Whether a CSRF token was found |
| `sources_body` | First 400 chars of the `/sources` response (non-200) |

Error codes: `bad_url`, `page_http_*`, `csrf_missing`, `sources_http_*`,
`sources_bad_json`, `no_servers`.

---

## Options

| Option | Default | Description |
| --- | --- | --- |
| `userAgent` | Android Chrome 126 UA | Sent on every request |
| `cookieHeader` | `""` | Raw `Cookie` header (e.g. from a logged-in WebView) |
| `manageCookies` | `false` | Keep a simple in-module cookie jar from `set-cookie` |
| `referer` | `https://witanime.site/` | Referer for gate requests |

Prefer your HTTP client's cookie jar (Ktor `HttpCookies`, OkHttp
`JavaNetCookieJar`). Use `manageCookies: true` only when the bridge has none.

---

## Sessions, cookies and the 404 problem

During testing, `/watch/{slug}/{ep}/sources` returned `404 {"message":"Not
Found."}` for this scraper from multiple networks and clients, even with a
valid CSRF token and session cookie. The site's own player treats a `404` there
as "session expired". Bad CSRF tokens correctly return `419`, so the request
shape is right; the `404` is the site's decision for that session.

Consequences:

- `scrapeEpisode` still returns a fully populated manifest when the site
  answers `200` (verified with a mocked manifest and with sessions where
  `/sources` succeeds).
- When it answers `404`, the result is
  `{ ok: false, error: "sources_http_404", csrf: true, … }` and
  `sources_body` shows the site's JSON.
- If you have a real logged-in WebView session, pass its cookies via
  `cookieHeader` (or seed the HTTP client's cookie jar) and call it again.

The scraper intentionally does **not** attempt login or account creation.

---

## Limitations

- Gate URLs are not media URLs. Providers may still gate them behind JS,
  referer checks, captcha or a logged-in session.
- No direct HLS/MP4 extraction is attempted for witanime: the site's player
  deliberately hides provider URLs behind the gate.
- The `404` behaviour above is server-side and cannot be fixed in JS.

---

## Files

| File | Purpose |
| --- | --- |
| `witanime-scraper.js` | The scraper |
| `WitanimeHttpBridge.kt` | Ktor + quickjs-kt bridge sample |
| `witanime-scraper.README.md` | This file |
