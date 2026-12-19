/*
 * WitAnime episode scraper — QuickJS-friendly (no DOM, no fetch, ES2020).
 *
 * Host contract (must be installed before calling):
 *   globalThis.__http(requestJson: string) -> responseJson: string | Promise<string>
 *
 *   requestJson  = {"url":"...","method":"GET|POST|...","headers":{...},"body":string|null}
 *   responseJson = {"status":200,"body":"...","final_url":"...","headers":{"set-cookie":[...]}}
 *
 * With quickjs-kt:
 *   asyncFunction<String, String>("__http") { bridge.request(it) }
 *
 * Cookies: prefer your HTTP client's cookie jar (Ktor HttpCookies / OkHttp
 * JavaNetCookieJar). If your client has no jar, pass { manageCookies: true }
 * or a raw { cookieHeader: "..." } captured from a logged-in WebView.
 */
(function (global) {
  "use strict";

  var BASE = "https://witanime.site";
  var DEFAULT_UA =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
    "(KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36";
  var TOKEN_RE = /^[a-f0-9]{64}$/;

  function has(obj, key) {
    return Object.prototype.hasOwnProperty.call(obj, key);
  }

  function merge() {
    var out = {};
    for (var i = 0; i < arguments.length; i++) {
      var src = arguments[i];
      if (!src) continue;
      for (var k in src) if (has(src, k)) out[k] = src[k];
    }
    return out;
  }

  function makeContext(options) {
    options = options || {};
    return {
      userAgent: options.userAgent || DEFAULT_UA,
      cookieHeader: options.cookieHeader || "",
      manageCookies: !!options.manageCookies,
      jar: {},
      referer: options.referer || BASE + "/"
    };
  }

  function jarHeader(ctx) {
    var parts = [];
    for (var k in ctx.jar) if (has(ctx.jar, k)) parts.push(k + "=" + ctx.jar[k]);
    return parts.join("; ");
  }

  function absorbCookies(ctx, res) {
    var headers = res.headers || {};
    var setCookie = headers["set-cookie"] || headers["Set-Cookie"];
    if (!setCookie) return;
    var list = Array.isArray(setCookie) ? setCookie : [setCookie];
    for (var i = 0; i < list.length; i++) {
      var raw = list[i];
      if (typeof raw !== "string") continue;
      var first = raw.split(";")[0];
      var eq = first.indexOf("=");
      if (eq <= 0) continue;
      var name = first.slice(0, eq).trim();
      var value = first.slice(eq + 1).trim();
      var expired = /max-age=0/i.test(raw) || /expires=thu, 01 jan 1970/i.test(raw);
      if (expired || value === "") delete ctx.jar[name];
      else ctx.jar[name] = value;
    }
  }

  async function request(url, opts, ctx) {
    opts = opts || {};
    if (typeof global.__http !== "function") {
      throw new Error("__http bridge is not installed");
    }
    var headers = merge(
      {
        "user-agent": ctx.userAgent,
        "accept-language": "ar,en-US;q=0.8,en;q=0.7"
      },
      opts.headers
    );
    if (ctx.cookieHeader) headers["cookie"] = ctx.cookieHeader;
    else {
      var c = jarHeader(ctx);
      if (c) headers["cookie"] = c;
    }
    var payload = JSON.stringify({
      url: url,
      method: opts.method || "GET",
      headers: headers,
      body: opts.body == null ? null : opts.body
    });
    var raw = await global.__http(payload);
    var res = typeof raw === "string" ? JSON.parse(raw) : raw;
    if (!res || typeof res !== "object") throw new Error("bad __http response");
    res.status = Number(res.status || 0);
    res.body = res.body == null ? "" : String(res.body);
    if (ctx.manageCookies) absorbCookies(ctx, res);
    return res;
  }

  function extractCsrf(html) {
    var h = String(html || "");
    var m =
      h.match(/<meta[^>]*name=["']csrf-token["'][^>]*content=["']([^"']+)["']/i) ||
      h.match(/<meta[^>]*content=["']([^"']+)["'][^>]*name=["']csrf-token["']/i) ||
      h.match(/data-csrf=["']([^"']+)["']/i);
    return m ? m[1] : "";
  }

  function makeServer(entry, quality, kind) {
    if (!entry || typeof entry !== "object") return null;
    var token = entry.token || entry.id || "";
    if (!TOKEN_RE.test(String(token))) return null;
    var out = {
      kind: kind,
      quality: entry.quality || quality || null,
      version: entry.version || "sub",
      lang: entry.lang || "jp",
      label: entry.label || entry.server || null,
      token: token,
      gate_url: BASE + "/watch/stream-gate/" + token
    };
    if (kind === "download") {
      out.source_api = BASE + "/watch/download-source/" + token;
      out.gate_url = BASE + "/watch/download-gate/" + token;
    } else {
      out.source_api = BASE + "/watch/stream-source/" + token;
    }
    if (entry.url) out.url = entry.url;
    return out;
  }

  function flatten(map, kind) {
    var out = [];
    if (!map) return out;
    if (Array.isArray(map)) {
      for (var i = 0; i < map.length; i++) {
        var s = makeServer(map[i], map[i] && map[i].quality, kind);
        if (s) out.push(s);
      }
      return out;
    }
    for (var quality in map) {
      if (!has(map, quality)) continue;
      var arr = map[quality];
      if (!Array.isArray(arr)) continue;
      for (var j = 0; j < arr.length; j++) {
        var item = makeServer(arr[j], quality, kind);
        if (item) out.push(item);
      }
    }
    return out;
  }

  async function loadManifest(slug, episode, ctx) {
    var pageUrl = BASE + "/watch/" + encodeURIComponent(slug) + "/" + String(episode);
    var attempt = 0;
    var page = null;
    var csrf = "";
    var sources = null;

    while (attempt < 2) {
      attempt++;
      page = await request(
        pageUrl,
        { headers: { accept: "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8" } },
        ctx
      );
      csrf = extractCsrf(page.body);
      if (!csrf) break;

      sources = await request(
        pageUrl + "/sources",
        {
          method: "POST",
          headers: {
            accept: "application/json",
            "x-csrf-token": csrf,
            referer: pageUrl,
            origin: BASE
          }
        },
        ctx
      );

      // 404/419 = stale session per the site's own player; refresh page once.
      if (sources.status === 200 || (sources.status !== 404 && sources.status !== 419)) break;
    }

    return {
      pageUrl: pageUrl,
      page: page,
      csrf: csrf,
      sources: sources,
      attempts: attempt
    };
  }

  async function scrapeEpisode(slug, episode, options) {
    var ctx = makeContext(options);
    var m = await loadManifest(slug, episode, ctx);
    var result = {
      ok: false,
      page_url: m.pageUrl,
      page_status: m.page ? m.page.status : 0,
      sources_status: m.sources ? m.sources.status : 0,
      csrf: !!m.csrf,
      attempts: m.attempts,
      servers: [],
      downloads: []
    };

    if (!m.page || m.page.status !== 200) {
      result.error = "page_http_" + result.page_status;
      return result;
    }
    if (!m.csrf) {
      result.error = "csrf_missing";
      return result;
    }
    if (!m.sources || m.sources.status !== 200) {
      result.error = "sources_http_" + result.sources_status;
      result.sources_body = (m.sources ? m.sources.body : "").slice(0, 400);
      return result;
    }

    var data;
    try {
      data = JSON.parse(m.sources.body);
    } catch (e) {
      result.error = "sources_bad_json";
      result.sources_body = m.sources.body.slice(0, 400);
      return result;
    }

    result.servers = flatten(data.players, "player");
    result.downloads = flatten(data.downloads, "download");
    for (var i = 0; i < result.servers.length; i++) {
      result.servers[i].slug = slug;
      result.servers[i].episode = String(episode);
    }
    for (var j = 0; j < result.downloads.length; j++) {
      result.downloads[j].slug = slug;
      result.downloads[j].episode = String(episode);
    }
    result.ok = result.servers.length > 0;
    if (!result.ok) result.error = "no_servers";
    return result;
  }

  function scrapeUrl(watchUrl, options) {
    var m = String(watchUrl || "").match(/\/watch\/([^\/?#]+)\/(\d+)/);
    if (!m) return Promise.resolve({ ok: false, error: "bad_url" });
    return scrapeEpisode(decodeURIComponent(m[1]), m[2], options);
  }

  // Mirrors the site: POST the *-source token (sets server-side state / handles
  // captcha), then return the *-gate URL that the player iframe/window opens.
  async function resolveServer(server, options) {
    var ctx = makeContext(options);
    var pageUrl = BASE + "/watch/" + server.slug + "/" + server.episode;
    var page = await request(pageUrl, { headers: { accept: "text/html" } }, ctx);
    var csrf = extractCsrf(page.body);
    var res = await request(server.source_api, {
      method: "POST",
      headers: {
        accept: "application/json",
        "x-csrf-token": csrf,
        referer: pageUrl,
        origin: BASE
      }
    }, ctx);
    var out = { status: res.status, gate_url: server.gate_url };
    if (res.status === 200) {
      try {
        var meta = JSON.parse(res.body);
        if (meta && meta.sandbox != null) out.sandbox = meta.sandbox;
        if (meta && meta.referrerPolicy) out.referrer_policy = meta.referrerPolicy;
      } catch (e) {}
    } else {
      out.body = res.body.slice(0, 300);
    }
    return out;
  }

  function absolutize(url) {
    if (url.indexOf("//") === 0) return "https:" + url;
    if (url.charAt(0) === "/") return BASE + url;
    return url;
  }

  function extractLinks(html) {
    var flat = String(html || "").replace(/\\\//g, "/");
    var found = [];
    var patterns = [
      /<iframe[^>]+src=["']([^"']+)["']/gi,
      /<(?:video|source)[^>]+src=["']([^"']+)["']/gi,
      /["']([^"']+\.(?:m3u8|mp4)(?:\?[^"']*)?)["']/gi
    ];
    for (var p = 0; p < patterns.length; p++) {
      var m;
      patterns[p].lastIndex = 0;
      while ((m = patterns[p].exec(flat))) {
        var u = absolutize(m[1]);
        if (found.indexOf(u) < 0) found.push(u);
      }
    }
    return found;
  }

  async function resolveGate(gateUrl, options) {
    var ctx = makeContext(options);
    var res = await request(gateUrl, {
      headers: {
        accept: "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        referer: ctx.referer
      }
    }, ctx);
    return {
      status: res.status,
      final_url: res.final_url || gateUrl,
      links: extractLinks(res.body)
    };
  }

  global.Witanime = {
    BASE: BASE,
    scrapeEpisode: scrapeEpisode,
    scrapeUrl: scrapeUrl,
    resolveServer: resolveServer,
    resolveGate: resolveGate,
    extractLinks: extractLinks,
    extractCsrf: extractCsrf
  };
})(typeof globalThis !== "undefined" ? globalThis : this);
