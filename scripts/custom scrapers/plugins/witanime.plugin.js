/*
 * Nuvio plugin entry for witanime-scraper.js (bundled before this file).
 * Kitsu id (global KITSU_ID) → witanime.site slug → /watch/{slug}/{ep} → gate pages → media links.
 *
 * The site usually answers /sources with 404 for anonymous sessions (see the
 * scraper's README); the plugin then logs sources_http_404 and returns nothing.
 */
(function (global) {
  "use strict";

  var BASE = Witanime.BASE;
  var UA = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36";

  function slugs(html, kind) {
    var out = [];
    var re = new RegExp("href=[\"']https?://(?:www\\.)?witanime\\.site/" + kind + "/([^/\"'?#]+)[\"']", "gi"), m;
    while ((m = re.exec(html))) {
      var slug = decodeURIComponent(m[1]).toLowerCase();
      if (out.indexOf(slug) < 0) out.push(slug);
    }
    return out;
  }

  async function findSlug(info, season, isMovie) {
    for (var i = 0; i < info.titles.length; i++) {
      var q = info.titles[i];
      var res = await fetch(BASE + "/search?q=" + encodeURIComponent(q), { headers: { "user-agent": UA } });
      if (res.status !== 200) { Glue.log("search", q, "→ HTTP", res.status); continue; }
      var found = slugs(await res.text(), isMovie ? "movie" : "anime");
      var slug = Glue.pickSlug(found, info.titles, isMovie ? null : season);
      Glue.log("search", JSON.stringify(q), "→", found.length, "results, picked", slug);
      if (slug) return slug;
    }
    return null;
  }

  async function getStreams(id, mediaType, season, episode) {
    if (!global.KITSU_ID) { Glue.log("not anime from Kitsu (no KITSU_ID): skipped"); return []; }
    var info = await Glue.kitsuInfo(global.KITSU_ID);
    var isMovie = mediaType === "movie" || info.subtype === "movie";
    Glue.log("kitsu", global.KITSU_ID, "season", info.season, "titles:", info.titles.join(" | "));
    var slug = await findSlug(info, info.season, isMovie);
    if (!slug) return [];

    var opts = { manageCookies: true };
    var result;
    if (isMovie) {
      result = await Witanime.scrapeEpisode("movie", slug, opts);
    } else {
      // A Kitsu entry is one season, numbered from 1, like the site's pages.
      result = await Witanime.scrapeEpisode(slug, episode || 1, opts);
    }
    if (!result.ok) {
      Glue.log("scrape failed:", result.error, result.sources_body || "");
      return [];
    }
    Glue.log(result.servers.length, "servers");

    var lists = await Promise.all(result.servers.map(async function (server) {
      try {
        var gate = await Witanime.resolveGate(server.gate_url, opts);
        var media = gate.links.filter(function (u) { return /\.(m3u8|mp4)(\?|$)/i.test(u); });
        Glue.log(server.label, server.quality, "→ gate", gate.status, media.length + " media link(s)");
        return media.map(function (u) {
          return {
            name: "WitAnime " + (server.label || "server") + (server.version === "dub" ? " (dub)" : ""),
            title: slug + (isMovie ? "" : " · " + server.episode),
            url: u,
            quality: server.quality || "Auto",
            provider: server.label,
            headers: { "User-Agent": UA, Referer: gate.final_url || server.gate_url }
          };
        });
      } catch (e) {
        Glue.log(server.label, "failed:", e && e.message || e);
        return [];
      }
    }));
    return [].concat.apply([], lists);
  }

  module.exports = { getStreams: getStreams };
})(globalThis);
