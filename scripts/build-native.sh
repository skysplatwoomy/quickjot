#!/bin/sh
# Builds the native Linux client into native/build. Needs Blood, Clang 16 or newer and libc6-dev.
set -eu
cd "$(dirname "$0")/../native"
export BLOOD_CPU="${BLOOD_CPU:-generic}"
cc=${BLOOD_CC:-clang}
mkdir -p build
blood build -o build/quickjot-resident

# Blood has no option for a static program. Without the dynamic loader the launcher takes 0.3 ms, not 1.3.
# It uses none of the libraries in the manifest, and they have no static version.
cat > build/cc-static <<EOF
#!/bin/bash
args=()
for arg; do
    case \$arg in -lm) args+=("\$arg") ;; -l*) ;; *) args+=("\$arg") ;; esac
done
case " \$* " in *" -c "* | *" --version "* | *" -E "*) ;; *) args+=(-static) ;; esac
exec "$cc" "\${args[@]}"
EOF
chmod +x build/cc-static
BLOOD_CC=$PWD/build/cc-static blood build launch.main -o build/quickjot-launch
strip build/quickjot-resident build/quickjot-launch
