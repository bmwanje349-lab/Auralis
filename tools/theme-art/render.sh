#!/bin/sh
# Renders the painted themes' backdrops and tiles into the app. Needs numpy, scipy and Pillow.
set -e
here=$(cd "$(dirname "$0")" && pwd)
out="$here/../../app/src/main/res/drawable-nodpi"
work=$(mktemp -d)
mkdir -p "$out"
cd "$work"
for f in aurora neon volcano crystal tiles flight voyage; do PYTHONPATH="$here" python3 "$here/$f.py"; done
PYTHONPATH="$here" python3 "$here/reel.py" "$out"
PYTHONPATH="$here" python3 "$here/slabs.py" "$out"
cp aurora.webp "$out/scene_aurora.webp"
cp neon.webp "$out/scene_neon.webp"
cp volcano.webp "$out/scene_lava.webp"
cp crystal.webp "$out/scene_crystal.webp"
cp tile_*.webp flight_*.webp voyage_*.webp "$out/"
rm -rf "$work"
