/*
 * Shared glue that turns the URL-based scrapers into Nuvio plugins.
 *
 * - installs globalThis.__http on top of the engine's fetch polyfill
 * - looks the title up on Kitsu (the app sets the global KITSU_ID for anime)
 * - picks the site's slug for those titles + the entry's season
 *
 * Bundled in front of each scraper by build-repo.sh; not a plugin on its own.
 */
var Glue = (function (global) {
  "use strict";

  function log() {
    try { console.log.apply(console, ["[" + (global.SCRAPER_ID || "glue") + "]"].concat([].slice.call(arguments))); } catch (e) {}
  }

  // Set-Cookie values arrive joined with ", " by the polyfill; split them back
  // without breaking "Expires=Thu, 01 Jan …".
  function splitSetCookie(v) {
    if (!v) return [];
    return String(v).split(/,\s*(?=[^;,=\s]+=[^;]*)/);
  }

  global.__http = async function (reqJson) {
    var req = JSON.parse(reqJson);
    var init = { method: req.method || "GET", headers: req.headers || {} };
    if (req.body != null) init.body = req.body;
    if (req.redirect === "manual") init.redirect = "manual";
    var res;
    try {
      res = await fetch(req.url, init);
    } catch (e) {
      return JSON.stringify({ status: 0, body: "", final_url: req.url, headers: {}, error: String(e && e.message || e) });
    }
    var headers = {};
    res.headers.forEach(function (value, name) {
      name = name.toLowerCase();
      headers[name] = name === "set-cookie" ? splitSetCookie(value) : [value];
    });
    var body = await res.text();
    return JSON.stringify({ status: res.status, body: body, final_url: res.url || req.url, headers: headers });
  };

  async function getJson(url) {
    var res = await fetch(url, { headers: { accept: "application/vnd.api+json" } });
    if (!res.ok) throw new Error("HTTP " + res.status + " for " + url);
    return res.json();
  }

  /**
   * Titles to search the site with, best first, from the Kitsu entry [kitsuId]:
   * romaji (what these sites name their slugs after), canonical, English, then
   * abbreviations, and each again without its season suffix. A Kitsu entry is
   * one season, so [season] is the one its titles name (1 when none do).
   */
  async function kitsuInfo(kitsuId) {
    var a = (await getJson("https://kitsu.app/api/edge/anime/" + encodeURIComponent(kitsuId))).data.attributes;
    var t = a.titles || {};
    var titles = [];
    function add(x) {
      x = String(x || "").trim();
      if (x && /[a-z]/i.test(x) && titles.indexOf(x) < 0) titles.push(x);
    }
    [t.en_jp, a.canonicalTitle, t.en, t.en_us].concat(a.abbreviatedTitles || []).forEach(add);
    var season = 1;
    titles.slice().forEach(function (x) {
      var info = slugSeason(slugify(x));
      if (info.season > season) season = info.season;
      if (info.base !== slugify(x)) add(info.base.replace(/-/g, " "));
    });
    // Kitsu's own slug ("jujutsu-kaisen-tv") as a last resort.
    if (a.slug) add(a.slug.replace(/-(tv|ova|ona|movie)$/, "").replace(/-/g, " "));
    return { titles: titles, season: season, subtype: a.subtype, episodeCount: a.episodeCount };
  }

  function slugify(s) {
    return String(s || "")
      .toLowerCase()
      .replace(/[’'`]/g, "")
      .replace(/[^a-z0-9]+/g, "-")
      .replace(/^-+|-+$/g, "");
  }

  var SEASON_RE = /-(?:(\d+)(?:st|nd|rd|th)-season|season-(\d+)|s(\d+)|part-(\d+)|(\d+)(?:st|nd|rd|th)?-cour)(?=-|$)/;

  /** A slug's base (season suffix removed) and the season it names (1 when none). */
  function slugSeason(slug) {
    var m = slug.match(SEASON_RE);
    if (!m) return { base: slug, season: 1 };
    var n = Number(m[1] || m[2] || m[3] || m[4] || m[5]) || 1;
    return { base: slug.slice(0, m.index) + slug.slice(m.index + m[0].length), season: n };
  }

  /**
   * Best slug among [candidates] for [titles] and [season], or null.
   * An exact base match beats a prefix match; the right season beats the wrong one.
   */
  function pickSlug(candidates, titles, season) {
    var wanted = titles.map(slugify).filter(Boolean);
    var best = null, bestScore = 0;
    candidates.forEach(function (slug) {
      var info = slugSeason(slug);
      var score = 0;
      wanted.forEach(function (w, i) {
        var s = 0;
        if (info.base === w) s = 100;
        else if (slug === w) s = 95;
        // anime4up adds a short random token to some slugs ("black-clover-fgh").
        else if (/^-[a-z]{2,6}$/.test(info.base.slice(w.length)) && info.base.indexOf(w) === 0) s = 90;
        else if (info.base.indexOf(w + "-") === 0) s = 40;
        else if (w.indexOf(info.base + "-") === 0) s = 30;
        if (s) s -= i; // earlier titles are better
        if (s > score) score = s;
      });
      if (!score) return;
      if (season != null) score += info.season === season ? 20 : -15;
      if (score > bestScore) { bestScore = score; best = slug; }
    });
    return best;
  }

  return {
    log: log,
    kitsuInfo: kitsuInfo,
    slugify: slugify,
    slugSeason: slugSeason,
    pickSlug: pickSlug
  };
})(globalThis);
