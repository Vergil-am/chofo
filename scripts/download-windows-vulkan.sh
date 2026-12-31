#!/usr/bin/env bash
# Puts the Vulkan loader (vulkan-1.dll) next to the bundled libmpv for Windows.
# libmpv won't load without it, and Windows doesn't include it: it comes with graphics drivers,
# so PCs with old or basic ones don't have it.
set -euo pipefail

VERSION=1.4.363.0
SHA256=a25a927aa8b9f0371048f1861cf88ac3b9bc9b1fb332c42d897c8ab32695769a
NAME="VulkanRT-X64-$VERSION-Components"

DEST_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)/composeApp/app-resources/windows"
mkdir -p "$DEST_DIR"
if [ -f "$DEST_DIR/vulkan-1.dll" ]; then
    echo "vulkan-1.dll already present in $DEST_DIR"
    exit 0
fi

TMP_DIR=$(mktemp -d)
trap 'rm -rf "$TMP_DIR"' EXIT
curl -fsSL --retry 3 "https://sdk.lunarg.com/sdk/download/$VERSION/windows/$NAME.zip" -o "$TMP_DIR/vulkan.zip"
echo "$SHA256  $TMP_DIR/vulkan.zip" | sha256sum -c -
7z e "$TMP_DIR/vulkan.zip" -o"$TMP_DIR" "$NAME/x64/vulkan-1.dll" "$NAME/VulkanRT-License.txt" -y
cp "$TMP_DIR/VulkanRT-License.txt" "$TMP_DIR/vulkan-1.dll" "$DEST_DIR/"
