#!/usr/bin/env bash
# Packs the Linux app and the bundled libmpv into one AppImage.
#
#   build-appimage.sh MPV_DIR OUTPUT_DIR
#
# MPV_DIR is what build-mpv.sh wrote. The app comes from :composeApp:createDistributable.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
MPV=$(cd "$1" && pwd)
OUT=$(mkdir -p "$2" && cd "$2" && pwd)
VERSION=$(sed -n 's/^app\.version=//p' "$ROOT/gradle.properties")
APP=$ROOT/composeApp/build/compose/binaries/main/app/Chofo
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

[ -x "$APP/bin/Chofo" ] || { echo "Run ./gradlew :composeApp:createDistributable first." >&2; exit 1; }
[ -f "$MPV/lib/libmpv.so.2" ] || { echo "No libmpv in $MPV; run build-mpv.sh first." >&2; exit 1; }
grep -qx "java-options=-Djpackage.app-version=$VERSION" "$APP/lib/app/Chofo.cfg" || { echo "The app folder isn't version $VERSION; build it again." >&2; exit 1; }

DIR=$WORK/Chofo.AppDir
mkdir -p "$DIR/usr"
cp -a "$APP/." "$DIR/usr/"
# Where the player looks first (compose.application.resources.dir).
mkdir -p "$DIR/usr/lib/app/resources"
cp -a "$MPV/lib/." "$DIR/usr/lib/app/resources/"
cp -a "$MPV/fallback" "$DIR/usr/fallback"
install -m 755 "$ROOT/packaging/linux/AppRun" "$DIR/AppRun"
cp "$ROOT/packaging/linux/chofo.desktop" "$DIR/chofo.desktop"
cp "$ROOT/composeApp/icons/chofo.png" "$DIR/chofo.png"
ln -s chofo.png "$DIR/.DirIcon"

# The tool is itself an AppImage; unpacking it means FUSE isn't needed to build.
TOOL=${APPIMAGETOOL:-$WORK/appimagetool}
[ -f "$TOOL" ] || curl -fsSL -o "$TOOL" https://github.com/AppImage/appimagetool/releases/download/continuous/appimagetool-x86_64.AppImage
chmod +x "$TOOL"
(cd "$WORK" && "$TOOL" --appimage-extract >/dev/null)
FILE=$OUT/Chofo-linux-$VERSION-x86_64.AppImage
ARCH=x86_64 "$WORK/squashfs-root/AppRun" --no-appstream "$DIR" "$FILE"
ls -l "$FILE"
