// Runs a bundled plugin from repo/ in node, the way the app's engine calls it.
//   node test-node.mjs repo/anime4up.js <tmdbId> tv <season> <episode>
//   node test-node.mjs repo/anime4up.js <tmdbId> movie
// Needs TMDB_API_KEY in the environment. Run ./build-repo.sh first after edits.
import fs from "node:fs";
const [file, tmdbId, type, season, episode] = process.argv.slice(2);
if (!file || !tmdbId || !type) {
  console.error("usage: node test-node.mjs repo/<plugin>.js <tmdbId> tv|movie [season] [episode]");
  process.exit(1);
}
globalThis.TMDB_API_KEY = process.env.TMDB_API_KEY;
globalThis.SCRAPER_ID = file.split("/").pop();
const module = { exports: {} };
new Function("module", "exports", "require", fs.readFileSync(file, "utf8"))(module, module.exports, () => ({}));
const t = Date.now();
const r = await module.exports.getStreams(tmdbId, type, season ? +season : undefined, episode ? +episode : undefined);
console.log(`--- ${r.length} streams in ${Date.now() - t} ms`);
for (const s of r) console.log(String(s.quality).padEnd(6), s.name, "\n      ", s.url, "\n      ", JSON.stringify(s.headers));
process.exit(0);
