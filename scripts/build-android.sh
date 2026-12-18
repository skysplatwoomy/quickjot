#!/bin/sh
# Build and verify a release signed with an existing key outside the checkout.
set -eu
cd "$(dirname "$0")/.."
root=$PWD
version=$(cat VERSION)
: "${ANDROID_HOME:?Set ANDROID_HOME to an Android SDK with build-tools 35.0.0}"
tools="$ANDROID_HOME/build-tools/35.0.0"
signing=${QUICKJOT_SIGNING_DIR:-${XDG_DATA_HOME:-$HOME/.local/share}/quickjot-android/signing}
if [ ! -r "$signing/quickjot.p12" ] || [ ! -r "$signing/password" ]; then
    echo "Missing keystore or password file. See docs/development.md." >&2
    exit 1
fi
(cd android && ./gradlew "$@" :app:testDebugUnitTest :app:lintDebug :app:assembleRelease)
mkdir -p dist
stage=$(mktemp -d)
trap 'rm -rf "$stage"' EXIT
apk="Quickjot-$version-Android.apk"
input="$root/android/app/build/outputs/apk/release/app-release-unsigned.apk"
"$tools/zipalign" -f -P 16 4 "$input" "$stage/aligned.apk"
"$tools/apksigner" sign --ks "$signing/quickjot.p12" --ks-key-alias quickjot \
    --ks-pass "file:$signing/password" \
    --v4-signing-enabled false --out "$stage/$apk" "$stage/aligned.apk"
"$tools/apksigner" verify --verbose --print-certs "$stage/$apk"
"$tools/zipalign" -c -P 16 4 "$stage/$apk"
"$tools/aapt" dump badging "$stage/$apk" | grep -F "package: name='dev.quickjot'" | grep -F "versionName='$version'"
mv "$stage/$apk" dist/
printf 'Built %s\n' "dist/$apk"
