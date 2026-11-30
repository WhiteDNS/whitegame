#!/usr/bin/env bash
# Writes the pipeline's version into the build files of this checkout only (never committed):
# Android versionName/versionCode and the desktop version that the package scripts read.
set -euo pipefail
version=$1
code=$2
[[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+$ && $code =~ ^[0-9]+$ ]] || { echo "bad version '$version' / code '$code'" >&2; exit 2; }
sed -i -E "s/^(\s*versionName\s*=\s*)\"[^\"]*\"/\1\"$version\"/; s/^(\s*versionCode\s*=\s*)[0-9]+/\1$code/" app/build.gradle.kts
sed -i -E "s/^version = \"[^\"]*\"/version = \"$version\"/" desktop/build.gradle.kts
grep -q "versionName = \"$version\"" app/build.gradle.kts
grep -q "versionCode = $code" app/build.gradle.kts
grep -q "^version = \"$version\"" desktop/build.gradle.kts
echo "stamped $version ($code)"
