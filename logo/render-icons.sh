#!/bin/sh
# Regenerate the PNG exports from the SVG sources with macOS tools.
# Usage: ./render-icons.sh
set -eu
cd "$(dirname "$0")"

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

render() {
    qlmanage -t -s 1024 -o "$tmp" "$1" >/dev/null 2>&1
    printf '%s/%s.png\n' "$tmp" "$(basename "$1")"
}

full=$(render kamerad-logo.svg)
cp "$full" kamerad-logo-1024.png
sips -Z 512 kamerad-logo-1024.png --out kamerad-logo-512.png >/dev/null
sips -Z 256 kamerad-logo-1024.png --out kamerad-logo-256.png >/dev/null
cp kamerad-logo-1024.png kamerad-logo-dark-1024.png

for spec in "mdpi 48" "hdpi 72" "xhdpi 96" "xxhdpi 144" "xxxhdpi 192"; do
    set -- $spec
    density=$1
    size=$2
    out="../app/src/main/res/mipmap-$density"
    sips -z "$size" "$size" kamerad-logo-1024.png --out "$out/ic_launcher.png" >/dev/null
    cp "$out/ic_launcher.png" "$out/ic_launcher_round.png"
done

echo "Icons regenerated."
