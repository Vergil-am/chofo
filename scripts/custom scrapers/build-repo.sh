#!/usr/bin/env bash
# Bundles the custom scrapers into a Nuvio plugin repository the app can add,
# and (with "serve") serves it on http://localhost:$PORT for testing.
#
#   ./build-repo.sh            # writes repo/
#   ./build-repo.sh serve      # writes repo/ and serves it
#
# In the app: Settings → Plugins → add repository →
#   desktop / emulator-with-reverse: http://localhost:8787/manifest.json
#   Android device: run `adb reverse tcp:8787 tcp:8787` first, same URL.
set -euo pipefail
cd "$(dirname "$0")"
PORT="${PORT:-8787}"
OUT=repo
VERSION="0.1.$(date +%s)"   # changes every build so a repository refresh picks it up

rm -rf "$OUT"; mkdir -p "$OUT"
bundle() { # <out> <scraper> <wrapper>
  { echo "// Built by build-repo.sh — edit the sources, not this file."
    cat plugins/common.js; echo; cat "$2"; echo; cat "$3"; } > "$OUT/$1"
}
bundle anime4up.js anime4up-scraper.js plugins/anime4up.plugin.js
bundle witanime.js witanime-scraper.js plugins/witanime.plugin.js

cat > "$OUT/manifest.json" <<EOF
{
  "name": "Custom anime scrapers (local)",
  "version": "$VERSION",
  "description": "anime4up and witanime, for testing",
  "scrapers": [
    {
      "id": "anime4up",
      "name": "Anime4up",
      "version": "$VERSION",
      "description": "animee4up.com: HLS from its own servers, MP4 from mp4upload / mixdrop",
      "filename": "anime4up.js",
      "supportedTypes": ["movie", "tv"],
      "contentLanguage": ["ar"],
      "enabled": true
    },
    {
      "id": "witanime",
      "name": "WitAnime",
      "version": "$VERSION",
      "description": "witanime.site: often blocked for anonymous sessions (sources 404)",
      "filename": "witanime.js",
      "supportedTypes": ["movie", "tv"],
      "contentLanguage": ["ar"],
      "enabled": true
    }
  ]
}
EOF
echo "Built $OUT/ (version $VERSION)"

if [[ "${1:-}" == "serve" ]]; then
  echo "Serving on http://localhost:$PORT/manifest.json  (Ctrl-C to stop)"
  exec python3 -m http.server "$PORT" --bind 127.0.0.1 --directory "$OUT"
fi
