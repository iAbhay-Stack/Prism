#!/bin/bash
# Run from the repository root with Inkscape and ImageMagick.
set -eu
res=app/src/main/res
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
inkscape branding/GlassBloom.svg -w 1024 -o "$PWD/branding/GlassBloom-1024.png"
convert branding/GlassBloom-1024.png -resize 512 branding/GlassBloom-512.png
sed '/<rect width=/d;s/<g id="bloom">/<g id="bloom" transform="translate(140 140) scale(.7265625)">/' branding/GlassBloom.svg > "$tmp/layer.svg"
inkscape "$tmp/layer.svg" -w 1024 -o "$tmp/layer.png"
# Legacy launchers draw the supplied silhouette without an adaptive mask.
convert branding/GlassBloom-1024.png \
  \( -size 1024x1024 xc:none -fill white -draw 'roundrectangle 22,22 1001,1001 228,228' \) \
  -alpha set -compose DstIn -composite "$tmp/legacy.png"
for pair in mdpi:1 hdpi:1.5 xhdpi:2 xxhdpi:3 xxxhdpi:4; do
  dir=$res/mipmap-${pair%:*}
  mkdir -p "$dir"
  convert "$tmp/layer.png" -resize "$(awk "BEGIN{print 108 * ${pair#*:}}")" "$dir/bloom_layer.png"
  convert "$tmp/legacy.png" -resize "$(awk "BEGIN{print 48 * ${pair#*:}}")" "$dir/prism.png"
done
