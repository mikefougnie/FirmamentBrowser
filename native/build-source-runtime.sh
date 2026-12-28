#!/usr/bin/env bash
# Build the Android ARM64 PHP + MariaDB runtime from pinned upstream source recipes.
# No Termux repository .deb packages are downloaded or consumed.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT="${1:-$ROOT/build/native}"
mkdir -p "$OUT"
OUT="$(cd "$OUT" && pwd)"
LOCK="$ROOT/native/termux-build.lock"
# shellcheck disable=SC1090
source "$LOCK"

TERMUX_DIR="$OUT/termux-packages"
PKG_OUT="$TERMUX_DIR/output"
STAGE="$OUT/stage"
PREFIX_REL="data/data/com.termux/files/usr"
PREFIX="$STAGE/$PREFIX_REL"

command -v git >/dev/null
command -v docker >/dev/null
command -v dpkg-deb >/dev/null
command -v patchelf >/dev/null
command -v readelf >/dev/null
command -v python3 >/dev/null
command -v unzip >/dev/null
command -v zip >/dev/null

rm -rf "$TERMUX_DIR" "$STAGE" "$OUT/jniLibs" "$OUT/assets"
mkdir -p "$OUT" "$STAGE" "$OUT/jniLibs/arm64-v8a" "$OUT/assets"

git clone --filter=blob:none https://github.com/termux/termux-packages.git "$TERMUX_DIR"
git -C "$TERMUX_DIR" checkout --detach "$TERMUX_PACKAGES_COMMIT"
test "$(git -C "$TERMUX_DIR" rev-parse HEAD)" = "$TERMUX_PACKAGES_COMMIT"

# Guard against silently changing PHP or MariaDB when the upstream branch moves.
grep -Fq "TERMUX_PKG_VERSION=\"$PHP_VERSION\"" "$TERMUX_DIR/packages/php/build.sh"
grep -Fq "TERMUX_PKG_VERSION=\"2:$MARIADB_VERSION\"" "$TERMUX_DIR/packages/mariadb/build.sh"
grep -Eq '^TERMUX_PKG_SHA256=[0-9a-f]{64}$' "$TERMUX_DIR/packages/php/build.sh"
grep -Eq '^TERMUX_PKG_SHA256=[0-9a-f]{64} resolves the complete runtime/build dependency closure.
# -F forces dependencies to be rebuilt from source rather than downloaded as .debs.
export TERMUX_BUILDER_IMAGE_NAME="$TERMUX_BUILDER_IMAGE"
export CONTAINER_NAME="firmament-termux-source-builder"
export TERMUX_DOCKER_USE_SUDO=true
export SOURCE_DATE_EPOCH="$(git -C "$TERMUX_DIR" show -s --format=%ct "$TERMUX_PACKAGES_COMMIT")"
export TERMUX_DOCKER_EXEC_EXTRA_ARGS="--env SOURCE_DATE_EPOCH=$SOURCE_DATE_EPOCH --env TZ=UTC --env LC_ALL=C"
"$TERMUX_DIR/scripts/run-docker.sh" ./build-package.sh -F -o output php mariadb

mapfile -t DEBS < <(find "$PKG_OUT" -type f -name '*.deb' -print | sort)
if (("${#DEBS[@]}" == 0)); then
  echo "No locally built .deb outputs found; refusing to package a runtime." >&2
  exit 1
fi

# Record the exact source revision, builder image digest, recipes, and every locally
# generated package. These .debs are build intermediates, never downloaded inputs.
python3 - "$OUT/source-build-manifest.json" "$TERMUX_PACKAGES_COMMIT" "$TERMUX_BUILDER_IMAGE" "$TERMUX_ARCH" "$PHP_VERSION" "$MARIADB_VERSION" "$PATCH_SHA256" "${DEBS[@]}" <<'PY'
import hashlib, json, pathlib, subprocess, sys
out, commit, image, arch, php, maria, patch_hash, *debs = sys.argv[1:]
packages = []
for item in debs:
    p = pathlib.Path(item)
    fields = subprocess.check_output(["dpkg-deb", "-f", str(p), "Package", "Version", "Architecture"], text=True).splitlines()
    packages.append({
        "file": p.name,
        "package": fields[0],
        "version": fields[1],
        "architecture": fields[2],
        "sha256": hashlib.sha256(p.read_bytes()).hexdigest(),
    })
json.dump({
    "schema": 1,
    "termuxPackagesCommit": commit,
    "builderImage": image,
    "architecture": arch,
    "phpVersion": php,
    "mariaDbVersion": maria,
    "recipePatches": [{"path": "native/patches/php-runtime-dependencies.patch", "sha256": patch_hash}],
    "packages": packages,
}, open(out, "w"), indent=2)
PY

for deb in "${DEBS[@]}"; do dpkg-deb -x "$deb" "$STAGE"; done
test -x "$PREFIX/bin/php"
test -x "$PREFIX/bin/mariadbd"
test -x "$PREFIX/bin/mariadb"

python3 "$ROOT/native/flatten-elf.py" "$PREFIX" "$OUT/jniLibs/arm64-v8a" "$OUT/assets"

# Fail closed on missing executables or unresolved shared libraries.
python3 - "$OUT/assets/runtime-manifest.json" <<'PY'
import json, sys
m = json.load(open(sys.argv[1]))
required = {"php", "mariadbd", "mariadb"}
missing = sorted(required - set(m.get("exes", {})))
if missing:
    raise SystemExit("Missing runtime executables: " + ", ".join(missing))
unresolved = m.get("unresolved", {})
if unresolved:
    raise SystemExit("Unresolved ELF dependencies: " + json.dumps(unresolved, indent=2))
PY

# Match DevServer.ensureRuntime()'s existing asset contract exactly.
test -f "$PREFIX/share/mariadb/mariadb_system_tables.sql"
test -f "$PREFIX/share/mariadb/mariadb_system_tables_data.sql"
test -f "$PREFIX/etc/tls/cert.pem"
# Normalize timestamps and archive entry ordering so the generated runtime asset
# does not inherit the wall-clock time or filesystem traversal order of the runner.
find "$PREFIX/share/mariadb" "$PREFIX/etc/tls" -exec touch -h -d "@$SOURCE_DATE_EPOCH" {} +
(cd "$PREFIX" && find share/mariadb etc/tls -type f -print | LC_ALL=C sort | zip -X -q "$OUT/assets/runtime-share.zip" -@)

# Ensure every packaged ELF is Android ARM64 and the Java runtime sees the exact
# expected paths. The on-device test suite remains the final compatibility gate.
for f in "$OUT"/jniLibs/arm64-v8a/*.so; do
  readelf -h "$f" | grep -q 'AArch64' || { echo "Non-AArch64 ELF: $f" >&2; exit 1; }
done
test -f "$OUT/assets/runtime-share.zip"
echo "Source-built runtime staged:"
find "$OUT/jniLibs/arm64-v8a" -maxdepth 1 -type f -printf '%f\n' | sort
sha256sum "$OUT/assets/runtime-share.zip" "$OUT/assets/runtime-manifest.json" "$OUT/source-build-manifest.json"
 "$TERMUX_DIR/packages/mariadb/build.sh"

# The pinned upstream PHP recipe enables external GD and LDAP modules but omits
# their runtime packages from TERMUX_PKG_DEPENDS. Add those source-built libraries
# explicitly so the extensions remain present and loadable in the app.
git -C "$TERMUX_DIR" apply "$ROOT/native/patches/php-runtime-dependencies.patch"
PATCH_SHA256="$(sha256sum "$ROOT/native/patches/php-runtime-dependencies.patch" | cut -d ' ' -f1)"

# Termux's own build system resolves the complete runtime/build dependency closure.
# -F forces dependencies to be rebuilt from source rather than downloaded as .debs.
export TERMUX_BUILDER_IMAGE_NAME="$TERMUX_BUILDER_IMAGE"
export CONTAINER_NAME="firmament-termux-source-builder"
export TERMUX_DOCKER_USE_SUDO=true
export SOURCE_DATE_EPOCH="$(git -C "$TERMUX_DIR" show -s --format=%ct "$TERMUX_PACKAGES_COMMIT")"
export TERMUX_DOCKER_EXEC_EXTRA_ARGS="--env SOURCE_DATE_EPOCH=$SOURCE_DATE_EPOCH --env TZ=UTC --env LC_ALL=C"
"$TERMUX_DIR/scripts/run-docker.sh" ./build-package.sh -F -o output php mariadb

mapfile -t DEBS < <(find "$PKG_OUT" -type f -name '*.deb' -print | sort)
if (("${#DEBS[@]}" == 0)); then
  echo "No locally built .deb outputs found; refusing to package a runtime." >&2
  exit 1
fi

# Record the exact source revision, builder image digest, recipes, and every locally
# generated package. These .debs are build intermediates, never downloaded inputs.
python3 - "$OUT/source-build-manifest.json" "$TERMUX_PACKAGES_COMMIT" "$TERMUX_BUILDER_IMAGE" "$TERMUX_ARCH" "$PHP_VERSION" "$MARIADB_VERSION" "${DEBS[@]}" <<'PY'
import hashlib, json, pathlib, subprocess, sys
out, commit, image, arch, php, maria, *debs = sys.argv[1:]
packages = []
for item in debs:
    p = pathlib.Path(item)
    fields = subprocess.check_output(["dpkg-deb", "-f", str(p), "Package", "Version", "Architecture"], text=True).splitlines()
    packages.append({
        "file": p.name,
        "package": fields[0],
        "version": fields[1],
        "architecture": fields[2],
        "sha256": hashlib.sha256(p.read_bytes()).hexdigest(),
    })
json.dump({
    "schema": 1,
    "termuxPackagesCommit": commit,
    "builderImage": image,
    "architecture": arch,
    "phpVersion": php,
    "mariaDbVersion": maria,
    "packages": packages,
}, open(out, "w"), indent=2)
PY

for deb in "${DEBS[@]}"; do dpkg-deb -x "$deb" "$STAGE"; done
test -x "$PREFIX/bin/php"
test -x "$PREFIX/bin/mariadbd"
test -x "$PREFIX/bin/mariadb"

python3 "$ROOT/native/flatten-elf.py" "$PREFIX" "$OUT/jniLibs/arm64-v8a" "$OUT/assets"

# Fail closed on missing executables or unresolved shared libraries.
python3 - "$OUT/assets/runtime-manifest.json" <<'PY'
import json, sys
m = json.load(open(sys.argv[1]))
required = {"php", "mariadbd", "mariadb"}
missing = sorted(required - set(m.get("exes", {})))
if missing:
    raise SystemExit("Missing runtime executables: " + ", ".join(missing))
unresolved = m.get("unresolved", {})
if unresolved:
    raise SystemExit("Unresolved ELF dependencies: " + json.dumps(unresolved, indent=2))
PY

# Match DevServer.ensureRuntime()'s existing asset contract exactly.
test -f "$PREFIX/share/mariadb/mariadb_system_tables.sql"
test -f "$PREFIX/share/mariadb/mariadb_system_tables_data.sql"
test -f "$PREFIX/etc/tls/cert.pem"
# Normalize timestamps and archive entry ordering so the generated runtime asset
# does not inherit the wall-clock time or filesystem traversal order of the runner.
find "$PREFIX/share/mariadb" "$PREFIX/etc/tls" -exec touch -h -d "@$SOURCE_DATE_EPOCH" {} +
(cd "$PREFIX" && find share/mariadb etc/tls -type f -print | LC_ALL=C sort | zip -X -q "$OUT/assets/runtime-share.zip" -@)

# Ensure every packaged ELF is Android ARM64 and the Java runtime sees the exact
# expected paths. The on-device test suite remains the final compatibility gate.
for f in "$OUT"/jniLibs/arm64-v8a/*.so; do
  readelf -h "$f" | grep -q 'AArch64' || { echo "Non-AArch64 ELF: $f" >&2; exit 1; }
done
test -f "$OUT/assets/runtime-share.zip"
echo "Source-built runtime staged:"
find "$OUT/jniLibs/arm64-v8a" -maxdepth 1 -type f -printf '%f\n' | sort
sha256sum "$OUT/assets/runtime-share.zip" "$OUT/assets/runtime-manifest.json" "$OUT/source-build-manifest.json"
