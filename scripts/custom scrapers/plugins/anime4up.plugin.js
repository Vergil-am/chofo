/*
 * Nuvio plugin entry for anime4up-scraper.js (bundled before this file).
 * Kitsu id (global KITSU_ID) → animee4up.com anime page → episode page → playable servers.
 */
(function (global) {
  "use strict";

  var HOST = "https://animee4up.com";
  var UA = Anime4up.USER_AGENT;

  async function get(url, referer) {
    var res = await fetch(url, { headers: { "user-agent": UA, "accept-language": "ar,en;q=0.9", referer: referer || HOST + "/" } });
    return { status: res.status, body: await res.text(), url: res.url || url };
  }

  function animeSlugs(html) {
    var out = [];
    var re = /href=["']https?:\/\/(?:www\.)?animee4up\.com\/anime\/([^\/"'?#]+)\/?["']/gi, m;
    while ((m = re.exec(html))) {
      var slug = decodeURIComponent(m[1]).toLowerCase();
      if (out.indexOf(slug) < 0) out.push(slug);
    }
    return out;
  }

  /** {number → episode URL} from an anime page. */
  function episodeLinks(html) {
    var map = {}, first = null;
    var re = /href=["'](https?:\/\/(?:www\.)?animee4up\.com\/episode\/[^"']+)["']/gi, m;
    while ((m = re.exec(html))) {
      var url = m[1];
      var decoded = url;
      try { decoded = decodeURIComponent(url); } catch (e) {}
      if (!first) first = url;
      var n = decoded.match(/الحلقة-(\d+)/);
      if (n && !map[n[1]]) map[n[1]] = url;
    }
    return { byNumber: map, first: first };
  }

  async function findAnime(info, season, isMovie) {
    for (var i = 0; i < info.titles.length; i++) {
      var q = info.titles[i];
      var res = await get(HOST + "/?search_param=animes&s=" + encodeURIComponent(q));
      if (res.status !== 200) { Glue.log("search", q, "→ HTTP", res.status); continue; }
      var slugs = animeSlugs(res.body);
      var slug = Glue.pickSlug(slugs, info.titles, isMovie ? null : season);
      Glue.log("search", JSON.stringify(q), "→", slugs.length, "results, picked", slug);
      if (slug) return slug;
    }
    return null;
  }

  async function episodeUrl(kitsuId, mediaType, episode) {
    var info = await Glue.kitsuInfo(kitsuId);
    var isMovie = mediaType === "movie" || info.subtype === "movie";
    Glue.log("kitsu", kitsuId, "season", info.season, "titles:", info.titles.join(" | "));
    var slug = await findAnime(info, info.season, isMovie);
    if (!slug) return null;
    var page = await get(HOST + "/anime/" + encodeURIComponent(slug) + "/");
    if (page.status !== 200) { Glue.log("anime page HTTP", page.status); return null; }
    var eps = episodeLinks(page.body);
    if (isMovie) return eps.first;

    // A Kitsu entry is one season, numbered from 1, like the site's pages.
    var tries = [episode || 1];
    var maxPages = Number((page.body.match(/data-max-pages=["'](\d+)/) || [])[1]) || 1;
    for (var i = 0; i < tries.length; i++) {
      var found = await findEpisode(slug, eps, maxPages, tries[i]);
      if (found) {
        Glue.log("episode", tries[i], "of", slug);
        return found;
      }
    }
    Glue.log("no episode", tries.join("/"), "on", slug);
    return null;
  }

  /**
   * Long shows are paginated newest first (~40 a page, with gaps), and page 1 also
   * pins episode 1. Guess the page from page 1's numbers, then walk toward [n].
   */
  async function findEpisode(slug, firstPage, maxPages, n) {
    if (firstPage.byNumber[n]) return firstPage.byNumber[n];
    var nums = numbersOf(firstPage);
    if (maxPages < 2 || !nums.length || n > nums[0]) return null;
    var per = nums.length;
    var p = Math.min(maxPages, Math.max(2, 1 + Math.floor((nums[0] - n) / per)));
    var seen = {};
    for (var step = 0; step < 6 && !seen[p]; step++) {
      seen[p] = true;
      var res = await get(HOST + "/anime/" + encodeURIComponent(slug) + "/page/" + p + "/");
      if (res.status !== 200) return null;
      var eps = episodeLinks(res.body);
      if (eps.byNumber[n]) return eps.byNumber[n];
      var pn = numbersOf(eps);
      if (!pn.length) return null;
      if (n > pn[0]) p = Math.max(2, p - Math.max(1, Math.floor((n - pn[0]) / per)));
      else if (n < pn[pn.length - 1]) p = Math.min(maxPages, p + Math.max(1, Math.floor((pn[pn.length - 1] - n) / per)));
      else return null; // inside this page's range but missing
    }
    return null;
  }

  /** Episode numbers on a page, newest first, without the pinned episode 1. */
  function numbersOf(eps) {
    return Object.keys(eps.byNumber).map(Number).filter(function (x) { return x !== 1; })
      .sort(function (a, b) { return b - a; });
  }

  async function playUrl(server, pageUrl, episodeId) {
    var u = pageUrl + (pageUrl.indexOf("?") >= 0 ? "&" : "?") + "a4sl_media=1";
    var res = await fetch(u, {
      method: "POST",
      headers: {
        "user-agent": UA,
        accept: "application/json",
        "content-type": "application/x-www-form-urlencoded;charset=UTF-8",
        referer: pageUrl,
        origin: HOST
      },
      body: "ep=" + encodeURIComponent(episodeId) + "&kind=watch&id=" + encodeURIComponent(server.token)
    });
    if (res.status !== 200) throw new Error("media HTTP " + res.status);
    return (await res.json()).play || "";
  }

  function heightOf(resolution) {
    var m = String(resolution || "").match(/x(\d+)/);
    return m ? m[1] + "p" : null;
  }

  function streamsFor(server, resolved, title) {
    var out = [];
    function push(url, quality, extra, referer) {
      if (!url || !/^https?:/i.test(url)) return;
      out.push({
        name: "Anime4up " + server.name + (extra ? " · " + extra : ""),
        title: title,
        url: url,
        quality: quality || "Auto",
        provider: server.name,
        headers: { "User-Agent": UA, Referer: referer || resolved.final_url || HOST + "/" }
      });
    }
    if (resolved.type === "mirrors") {
      (resolved.qualities || []).forEach(function (q) {
        q.mirrors.forEach(function (m) {
          if (m.stream_url) push(m.stream_url, heightOf(q.resolution) || q.label, m.driver, m.url);
        });
      });
      return out;
    }
    if (resolved.type === "hls" || resolved.type === "mp4") {
      var top = (resolved.variants || []).map(function (v) { return heightOf(v.resolution); }).filter(Boolean).pop();
      push(resolved.stream_url, top || (/[a-z0-9]/i.test(server.quality) ? server.quality : null), resolved.type === "hls" ? "HLS" : null);
    }
    return out;
  }

  // The engine stops a plugin after 30 s; servers still resolving by then are dropped.
  var BUDGET_MS = 24000;

  function within(ms, promise, fallback) {
    return Promise.race([promise, new Promise(function (resolve) { setTimeout(function () { resolve(fallback); }, Math.max(0, ms)); })]);
  }

  async function getStreams(id, mediaType, season, episode) {
    var started = Date.now();
    if (!global.KITSU_ID) { Glue.log("not anime from Kitsu (no KITSU_ID): skipped"); return []; }
    var url = await episodeUrl(global.KITSU_ID, mediaType, episode);
    if (!url) return [];
    var page = await Anime4up.scrapeUrl(url, { resolveServers: false });
    if (!page.ok) { Glue.log("scrape failed:", page.error); return []; }
    Glue.log(page.servers.length, "servers on", page.title);

    var lists = await Promise.all(page.servers.map(function (server) {
      return within(BUDGET_MS - (Date.now() - started), resolveServer(server, page), []).then(function (r) {
        if (r.length === 0 && Date.now() - started >= BUDGET_MS) Glue.log(server.name, "dropped: out of time");
        return r;
      });
    }));
    return [].concat.apply([], lists);
  }

  async function resolveServer(server, page) {
    try {
      var play = await playUrl(server, page.page_url, page.episode_id);
      if (!play) return [];
      var resolved = await Anime4up.resolvePlay(play, {
        referer: page.page_url,
        resolveMirrors: true
      });
      var found = streamsFor(server, resolved, page.title);
      Glue.log(server.name, "→", resolved.type, found.length ? found.length + " stream(s)" : "(not playable" + (resolved.error ? ": " + resolved.error : "") + ")");
      return found;
    } catch (e) {
      Glue.log(server.name, "failed:", e && e.message || e);
      return [];
    }
  }

  module.exports = { getStreams: getStreams };
})(globalThis);
