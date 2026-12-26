#!/bin/sh
# Self-extracting per-user installer for Mint. The payload contains only app files.
set -eu
cd "$(dirname "$0")/.."
scripts/build-native.sh
version=$(cat VERSION)
mkdir -p dist
stage=$(mktemp -d)
trap 'rm -rf "$stage"' EXIT
output="dist/Quickjot-$version-Linux-Mint.run"
tar --sort=name --mtime='@0' --numeric-owner --owner=0 --group=0 \
    -cf - assets/icon.svg desktop/quickjot/*.py desktop/quickjot/art/*.svg \
    linux/install.py linux/launch linux/menu-tap \
    native/build/quickjot-launch native/build/quickjot-resident | gzip -n > "$stage/files.tar.gz"
digest=$(sha256sum "$stage/files.tar.gz" | cut -d' ' -f1)
{
    printf '#!/bin/sh\n# Quickjot %s for Linux Mint\n' "$version"
    printf 'digest=%s\n' "$digest"
    cat <<'RUN'
set -eu
umask 077
stage=$(mktemp -d)
trap 'rm -rf "$stage"' EXIT
offset=$(awk '$0 == "__QUICKJOT_PAYLOAD__" { print NR+1; exit }' "$0")
tail -n +"$offset" "$0" > "$stage/app.tar.gz"
printf '%s  %s\n' "$digest" "$stage/app.tar.gz" | sha256sum -c --status - || {
    echo "Incomplete installer. Download Quickjot again." >&2
    exit 1
}
tar -xzf "$stage/app.tar.gz" -C "$stage"
/usr/bin/python3 "$stage/linux/install.py" "$@"
exit 0
__QUICKJOT_PAYLOAD__
RUN
    cat "$stage/files.tar.gz"
} > "$output"
chmod 755 "$output"
printf 'Built %s\n' "$output"
