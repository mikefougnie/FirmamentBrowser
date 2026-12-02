#!/usr/bin/env bash
# EXPERIMENTAL (Phase 2): stage PHP + MariaDB for Android arm64 from Termux's packages.
#
# Android (target SDK 29+) won't execute binaries from an app's data folder, only from
# its native library folder. So every executable and shared library is renamed to
# lib<name>.so, its DT_NEEDED/SONAME entries are rewritten to match (patchelf), and the
# result goes into app/src/main/jniLibs/arm64-v8a/. Data files (php.ini defaults,
# MariaDB share/) go into a zip asset that the app unpacks on first run.
#
# Usage: native/fetch-termux-runtime.sh [out-dir]     (needs: curl, dpkg-deb or ar+tar, patchelf, python3)
set -euo pipefail
OUT="${1:-build/native}"
REPO="https://packages.termux.dev/apt/termux-main"
ARCH=aarch64
ROOTS=(php mariadb)
PREFIX="data/data/com.termux/files/usr"

mkdir -p "$OUT/debs" "$OUT/root" "$OUT/jniLibs/arm64-v8a" "$OUT/assets"
curl -fsSL "$REPO/dists/stable/main/binary-$ARCH/Packages" -o "$OUT/Packages"

# Resolve dependencies (ignores version constraints and alternatives beyond the first).
python3 - "$OUT/Packages" "${ROOTS[@]}" > "$OUT/files.txt" <<'PY'
import sys, re
idx, roots = sys.argv[1], sys.argv[2:]
pk, cur = {}, {}
for line in open(idx, encoding="utf-8"):
    line = line.rstrip("\n")
    if not line:
        if "Package" in cur: pk[cur["Package"]] = cur
        cur = {}; continue
    if ":" in line and not line.startswith(" "):
        k, v = line.split(":", 1); cur[k] = v.strip()
if "Package" in cur: pk[cur["Package"]] = cur
seen, todo = set(), list(roots)
skip = {"libandroid-support", "termux-tools", "dash", "bash", "coreutils"}
while todo:
    n = todo.pop()
    if n in seen or n in skip or n not in pk: continue
    seen.add(n)
    for d in re.split(r",\s*", pk[n].get("Depends", "")):
        d = d.split("|")[0].strip().split(" ")[0]
        if d: todo.append(d)
for n in sorted(seen): print(pk[n]["Filename"])
PY

while read -r f; do
  deb="$OUT/debs/$(basename "$f")"
  [ -f "$deb" ] || curl -fsSL "$REPO/$f" -o "$deb"
  dpkg-deb -x "$deb" "$OUT/root"
done < "$OUT/files.txt"

U="$OUT/root/$PREFIX"
JL="$OUT/jniLibs/arm64-v8a"
# Shared libraries: libfoo.so.1.2 -> libfoo.so.1.2 is not allowed in an APK, so flatten names.
declare -A MAP
for so in $(find "$U/lib" -maxdepth 2 -name '*.so*' -type f); do
  base=$(basename "$so"); flat="lib$(echo "${base#lib}" | sed 's/\.so.*$//; s/[^A-Za-z0-9_]/_/g').so"
  soname=$(patchelf --print-soname "$so" 2>/dev/null || echo "$base")
  MAP["$soname"]="$flat"; cp "$so" "$JL/$flat"
done
for exe in php mariadbd mariadb mariadb-dump mariadb-install-db; do
  [ -f "$U/bin/$exe" ] && cp "$U/bin/$exe" "$JL/lib${exe//-/_}_exe.so"
done
for f in "$JL"/*.so; do
  for old in "${!MAP[@]}"; do patchelf --replace-needed "$old" "${MAP[$old]}" "$f" 2>/dev/null || true; done
  patchelf --remove-rpath "$f" 2>/dev/null || true
done
for so in "$JL"/lib*.so; do
  case "$so" in *_exe.so) ;; *) patchelf --set-soname "$(basename "$so")" "$so" 2>/dev/null || true ;; esac
done
(cd "$U" && zip -qr "$OLDPWD/$OUT/assets/runtime-share.zip" share/mariadb etc 2>/dev/null || true)
echo "Staged $(ls "$JL" | wc -l) native files in $JL"
