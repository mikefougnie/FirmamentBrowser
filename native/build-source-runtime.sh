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

for tool in git docker dpkg-deb readelf python3 sha256sum; do
  command -v "$tool" >/dev/null || { echo "Missing build utility: $tool" >&2; exit 1; }
done

rm -rf "$TERMUX_DIR" "$STAGE" "$OUT/jniLibs" "$OUT/assets" "$PKG_OUT"
mkdir -p "$OUT" "$STAGE" "$OUT/jniLibs/arm64-v8a" "$OUT/assets"

git clone --filter=blob:none https://github.com/termux/termux-packages.git "$TERMUX_DIR"
git -C "$TERMUX_DIR" checkout --detach "$TERMUX_PACKAGES_COMMIT"
test "$(git -C "$TERMUX_DIR" rev-parse HEAD)" = "$TERMUX_PACKAGES_COMMIT"
# Run ELF rewriting and zip creation inside the pinned builder image, not on the runner.
cp "$ROOT/native/flatten-elf.py" "$TERMUX_DIR/firmament-flatten-elf.py"

# Guard against silently changing PHP or MariaDB when the upstream branch moves.
grep -Fq "TERMUX_PKG_VERSION=\"$PHP_VERSION\"" "$TERMUX_DIR/packages/php/build.sh"
grep -Fq "TERMUX_PKG_VERSION=\"2:$MARIADB_VERSION\"" "$TERMUX_DIR/packages/mariadb/build.sh"
grep -Eq '^TERMUX_PKG_SHA256=[0-9a-f]{64}$' "$TERMUX_DIR/packages/php/build.sh"
grep -Eq '^TERMUX_PKG_SHA256=[0-9a-f]{64}$' "$TERMUX_DIR/packages/mariadb/build.sh"

# The pinned PHP recipe enables external GD modules but omits their runtime package
# from TERMUX_PKG_DEPENDS. Add it explicitly so the GD extension stays loadable.
# Drop PHP's PostgreSQL, LDAP and libsodium modules from the pinned recipe. Their libraries
# can't be packaged yet, and nothing in Firmament depends on them. GD and MySQL stay.
sed -i \
  -e '/--with-ldap/d' -e '/--with-sodium=/d' -e '/--with-pgsql=/d' -e '/--with-pdo-pgsql=/d' \
  -e 's/for ext in gd ldap pgsql pdo_pgsql sodium; do/for ext in gd; do/' \
  -e 's/for f in ldap pdo_pgsql pgsql sodium; do/for f in ; do/' \
  "$TERMUX_DIR/packages/php/build.sh"
git -C "$TERMUX_DIR" apply "$ROOT/native/patches/php-runtime-dependencies.patch"
PATCH_SHA256="$(sha256sum "$ROOT/native/patches/php-runtime-dependencies.patch" | cut -d ' ' -f1)"

# Termux's own build system resolves and compiles the complete dependency closure.
# -F forces dependencies to be built from source instead of downloaded as .debs.
export TERMUX_BUILDER_IMAGE_NAME="$TERMUX_BUILDER_IMAGE"
export CONTAINER_NAME="firmament-termux-source-builder"
export TERMUX_DOCKER_USE_SUDO=true
export TERMUX_DOCKER_RUN_EXTRA_ARGS="--volume $OUT:$OUT"
export SOURCE_DATE_EPOCH="$(git -C "$TERMUX_DIR" show -s --format=%ct "$TERMUX_PACKAGES_COMMIT")"
export TERMUX_DOCKER_EXEC_EXTRA_ARGS="--env SOURCE_DATE_EPOCH=$SOURCE_DATE_EPOCH --env TZ=UTC --env LC_ALL=C"
# apr-1.7.6 is fetched by Termux from archive.apache.org, which resets connections from
# CI runners intermittently. Fetch it here with many retries, verify its SHA-256, then copy
# it into the builder container's download cache, where termux_download accepts it.
APR_SHA256=49030d92d2575da735791b496dc322f3ce5cff9494779ba8cc28c7f46c5deb32
APR_TAR="$OUT/apr-1.7.6.tar.bz2"
for try in $(seq 1 20); do
  if curl --fail --location --retry 3 --retry-all-errors --retry-delay 15 --connect-timeout 30 \
      -o "$APR_TAR" "https://archive.apache.org/dist/apr/apr-1.7.6.tar.bz2"; then
    break
  fi
  sleep 30
done
echo "$APR_SHA256  $APR_TAR" | sha256sum -c -

# Create the container first (a no-op run), seed the cache inside it, then run the build.
(cd "$TERMUX_DIR" && ./scripts/run-docker.sh true)
sudo docker exec -u root "$CONTAINER_NAME" mkdir -p /home/builder/.termux-build/apr/cache
sudo docker cp "$APR_TAR" "$CONTAINER_NAME:/home/builder/.termux-build/apr/cache/apr-1.7.6.tar.bz2"
sudo docker exec -u root "$CONTAINER_NAME" chown -R builder:builder /home/builder/.termux-build
(cd "$TERMUX_DIR" && ./scripts/run-docker.sh ./build-package.sh -F -o output php mariadb)

mapfile -t DEBS < <(find "$PKG_OUT" -type f -name '*.deb' -print | sort)
if (("${#DEBS[@]}" == 0)); then
  echo "No locally built .deb outputs found; refusing to package a runtime." >&2
  exit 1
fi

# Record the exact source revision, builder image digest, recipe patch, and every
# locally generated package. These .debs are intermediates, never downloaded inputs.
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
}, open(out, "w"), indent=2, sort_keys=True)
PY

for deb in "${DEBS[@]}"; do dpkg-deb -x "$deb" "$STAGE"; done
test -x "$PREFIX/bin/php"
test -x "$PREFIX/bin/mariadbd"
test -x "$PREFIX/bin/mariadb"

(cd "$TERMUX_DIR" && ./scripts/run-docker.sh python3 /home/builder/termux-packages/firmament-flatten-elf.py "$PREFIX" "$OUT/jniLibs/arm64-v8a" "$OUT/assets")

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
expected_extensions = {"libphpext_gd.so"}
missing_extensions = sorted(expected_extensions - set(m.get("phpExtensions", [])))
if missing_extensions:
    raise SystemExit("Missing PHP shared extensions: " + ", ".join(missing_extensions))
PY

# Match DevServer.ensureRuntime()'s existing asset contract exactly.
test -f "$PREFIX/share/mariadb/mariadb_system_tables.sql"
test -f "$PREFIX/share/mariadb/mariadb_system_tables_data.sql"
test -f "$PREFIX/etc/tls/cert.pem"

# Normalize timestamps and archive entry ordering for the runtime data asset.
find "$PREFIX/share/mariadb" "$PREFIX/etc/tls" -exec touch -h -d "@$SOURCE_DATE_EPOCH" {} +
(cd "$TERMUX_DIR" && ./scripts/run-docker.sh bash -c 'cd "$1" && find share/mariadb etc/tls -type f -print | LC_ALL=C sort | zip -X -q "$2" -@' _ "$PREFIX" "$OUT/assets/runtime-share.zip")

# Ensure every packaged ELF is Android ARM64. On-device tests remain the final
# compatibility gate for execution, database migration, and PHP module loading.
shopt -s nullglob
ELFS=("$OUT"/jniLibs/arm64-v8a/*.so)
(("${#ELFS[@]}" > 0)) || { echo "No JNI ELF outputs were produced" >&2; exit 1; }
for f in "${ELFS[@]}"; do
  readelf -h "$f" | grep -q 'AArch64' || { echo "Non-AArch64 ELF: $f" >&2; exit 1; }
done

test -f "$OUT/assets/runtime-share.zip"
echo "Source-built runtime staged:"
printf '%s\n' "${ELFS[@]##*/}" | sort
sha256sum "$OUT/assets/runtime-share.zip" "$OUT/assets/runtime-manifest.json" "$OUT/source-build-manifest.json"
