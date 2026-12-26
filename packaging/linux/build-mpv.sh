#!/usr/bin/env bash
# Builds libmpv for the AppImage, on Ubuntu 24.04 (so it runs on any distro with glibc 2.39 or
# newer), and collects it with the libraries it needs.
#
#   build-mpv.sh OUTPUT_DIR [WORK_DIR]       (as root, or with sudo available)
#
# Ubuntu's own libmpv is too old for the player (loadfile with options needs 0.38) and pulls in
# about 200 libraries; this one has what the player uses: software rendering, hardware decoding
# with copy-back, PulseAudio (PipeWire answers it too) and ALSA.
set -euo pipefail

FFMPEG=n8.1.4
LIBPLACEBO=v7.387.0
MPV=v0.42.0

OUT=$(mkdir -p "$1" && cd "$1" && pwd)
WORK=${2:-$(mktemp -d)}
mkdir -p "$WORK"
PREFIX=$WORK/prefix
JOBS=${JOBS:-$(nproc)}
SUDO=$([ "$(id -u)" = 0 ] || echo sudo)

$SUDO apt-get update -qq
$SUDO apt-get install -y -qq --no-install-recommends \
    build-essential git ca-certificates nasm meson ninja-build pkg-config patchelf python3-jinja2 file \
    libass-dev libgnutls28-dev libdav1d-dev libxml2-dev zlib1g-dev libbz2-dev liblzma-dev \
    libva-dev libdrm-dev libdisplay-info-dev libpulse-dev libasound2-dev liblcms2-dev libuchardet-dev libffmpeg-nvenc-dev >/dev/null

# Runs a build step quietly; shows the end of its output if it fails.
step() { "$@" >"$WORK/step.log" 2>&1 || { tail -40 "$WORK/step.log" >&2; echo "failed: $1 $2" >&2; exit 1; }; }

fetch() { # fetch URL TAG DIR
    [ -d "$WORK/$3" ] || git -c advice.detachedHead=false clone -q --depth 1 --branch "$2" --recurse-submodules --shallow-submodules "$1" "$WORK/$3"
}
fetch https://github.com/FFmpeg/FFmpeg "$FFMPEG" ffmpeg
fetch https://github.com/haasn/libplacebo "$LIBPLACEBO" libplacebo
fetch https://github.com/mpv-player/mpv "$MPV" mpv

export PKG_CONFIG_PATH=$PREFIX/lib/pkgconfig

# Playback only: no encoders, muxers or programs. gnutls rather than OpenSSL, so that nothing
# can clash with the OpenSSL inside libtorrent.
cd "$WORK/ffmpeg"
step ./configure --prefix="$PREFIX" --libdir="$PREFIX/lib" --enable-shared --disable-static \
    --enable-gpl --enable-version3 --disable-programs --disable-doc --disable-debug \
    --disable-encoders --enable-encoder=png,mjpeg --disable-muxers --disable-avdevice \
    --disable-autodetect --enable-gnutls --enable-libdav1d --enable-libxml2 --enable-zlib --enable-bzlib \
    --enable-lzma --enable-libdrm --enable-vaapi --enable-ffnvcodec --enable-cuvid --enable-nvdec
step make -j"$JOBS"
step make install

cd "$WORK/libplacebo"
step meson setup build --prefix="$PREFIX" --libdir=lib --buildtype=release --default-library=static \
    -Dvulkan=disabled -Dopengl=disabled -Dd3d11=disabled -Dshaderc=disabled -Dglslang=disabled \
    -Dlcms=enabled -Ddovi=enabled -Dlibdovi=disabled -Dunwind=disabled -Ddemos=false -Dtests=false
step ninja -C build -j"$JOBS" install

cd "$WORK/mpv"
step meson setup build --prefix="$PREFIX" --libdir=lib --buildtype=release --auto-features=disabled \
    -Dlibmpv=true -Dcplayer=false -Dbuild-date=false \
    -Dgl=disabled -Diconv=enabled -Dzlib=enabled -Dlcms2=enabled -Duchardet=enabled \
    -Dpulse=enabled -Dalsa=enabled -Ddrm=enabled -Dvaapi=enabled -Dvaapi-drm=enabled
step ninja -C build -j"$JOBS" install

# --- collect -----------------------------------------------------------------------------------
# Never bundled: the C library, and what the Java runtime and Skia take from the system anyway.
SYSTEM='^(ld-linux-x86-64|libc|libm|libdl|libpthread|librt|libresolv|libgcc_s|libstdc\+\+|libfontconfig|libfreetype|libX11|libX11-xcb|libxcb|libXau|libXdmcp|libXext|libGL)\.so'
# Tied to the system's drivers and sound setup, or shared with other system libraries that end up
# in the same process (the web player's): the system's copy is used when there is one (see
# AppRun), so each of these gets a folder of its own.
FALLBACK='^(libva|libva-drm|libdrm|libasound|libglib-2\.0|libpcre2-8|libffi|libdbus-1|libsystemd|libapparmor|libcap|libgcrypt|libgpg-error|libexpat|libharfbuzz|libgraphite2|libpng16|libz|libbz2|libbrotlidec|libbrotlicommon)\.so'

rm -rf "$OUT/lib" "$OUT/fallback"
mkdir -p "$OUT/lib" "$OUT/fallback"
cp -L "$PREFIX/lib/libmpv.so.2" "$OUT/lib/"
LD_LIBRARY_PATH=$PREFIX/lib ldd "$PREFIX/lib/libmpv.so.2" | awk '$2 == "=>" { print $1, $3 }' | while read -r name path; do
    [ "$path" != not ] || { echo "$name is missing" >&2; exit 1; }
    if [[ $name =~ $SYSTEM ]]; then continue
    elif [[ $name =~ $FALLBACK ]]; then mkdir -p "$OUT/fallback/$name"; cp -L "$path" "$OUT/fallback/$name/$name"
    else cp -L "$path" "$OUT/lib/$name"; fi
done
# Each library looks for the others beside itself, so no LD_LIBRARY_PATH is needed.
for lib in "$OUT"/lib/*; do strip --strip-unneeded "$lib"; patchelf --set-rpath '$ORIGIN' "$lib"; done
echo "Bundled:"; ls "$OUT/lib" "$OUT/fallback"; du -sh "$OUT/lib"
