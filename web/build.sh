#!/bin/sh
# Bundles the web app into the Android assets folder
set -e
cd "$(dirname "$0")"
OUT=../app/src/main/assets/www
mkdir -p $OUT
npx esbuild src/app.js --bundle --minify --format=iife --target=chrome80 --outfile=$OUT/app.js
cp index.html style.css $OUT/
echo "built -> $OUT"
