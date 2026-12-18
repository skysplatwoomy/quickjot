#!/bin/sh
set -eu
cd "$(dirname "$0")/../dist"
version=$(cat ../VERSION)
sha256sum "Quickjot-$version-Android.apk" "Quickjot-$version-Linux-Mint.run" \
    "Quickjot-$version-Windows-x64.exe" > SHA256SUMS
sha256sum -c SHA256SUMS
