#!/usr/bin/env python3
"""Stage source-built Android/Termux-recipe executables and libraries into an APK's native library folder.

APKs may only ship files named lib*.so in lib/<abi>/, and Android only executes files
from there. So: copy each executable and shared library under a flat lib*.so name,
rewrite DT_NEEDED entries to the new names, drop RUNPATH (we set LD_LIBRARY_PATH),
and write runtime-manifest.json describing what's where.

usage: flatten-elf.py <source-built-prefix> <out-jniLibs-dir> <out-assets-dir>
"""
import json, os, re, subprocess, sys

usr, out, assets = sys.argv[1:4]
os.makedirs(out, exist_ok=True); os.makedirs(assets, exist_ok=True)

def is_elf(p):
    try:
        with open(p, "rb") as f: return f.read(4) == b"\x7fELF"
    except OSError: return False

def pe(*args):
    r = subprocess.run(["patchelf", *args], capture_output=True, text=True)
    return r.stdout.strip() if r.returncode == 0 else None

SYSTEM = {"libc.so", "libm.so", "libdl.so", "liblog.so", "libandroid.so", "libz.so"}  # provided by Android
used, soname_map, files = set(), {}, []

def flat(stem):
    base = "lib" + re.sub(r"[^A-Za-z0-9_]", "_", stem) + ".so"
    n, i = base, 2
    while n in used: n = base[:-3] + f"_{i}.so"; i += 1
    used.add(n); return n

# 1) shared libraries (real files only; symlinks just alias sonames)
libdir = os.path.join(usr, "lib")
for root, dirs, fs in os.walk(libdir):
    dirs.sort(); fs.sort()
    rel = os.path.relpath(root, libdir)
    if rel.count(os.sep) > 1: continue
    for name in fs:
        p = os.path.join(root, name)
        if os.path.islink(p) or ".so" not in name or not is_elf(p): continue
        soname = pe("--print-soname", p) or name
        stem = re.sub(r"\.so.*$", "", name[3:] if name.startswith("lib") else name)
        if rel == "php": stem = "phpext_" + stem                      # PHP shared extensions
        elif rel.startswith("mariadb") or rel.startswith("mysql"):
            continue  # server plugins load by original file name; the built-in ones are enough locally
        n = flat(stem)
        soname_map[soname] = n; soname_map[name] = n
        files.append((p, n, "lib", rel))

# 1b) symlinked names (libfoo.so -> libfoo.so.1.2) resolve to the same flat file
for root, dirs, fs in os.walk(libdir):
    dirs.sort(); fs.sort()
    for name in fs:
        p = os.path.join(root, name)
        if os.path.islink(p) and ".so" in name:
            target = os.path.realpath(p)
            for src, n, kind, rel in files:
                if os.path.realpath(src) == target: soname_map.setdefault(name, n)

# 2) executables
exes = {}
for e in ["php", "mariadbd", "mariadb", "mariadb-dump", "mariadb-admin"]:
    p = os.path.realpath(os.path.join(usr, "bin", e))
    if os.path.isfile(p) and is_elf(p):
        n = flat(e.replace("-", "_") + "_exe"); exes[e] = n
        files.append((p, n, "exe", "bin"))

# Termux paths baked into the binaries that settings can't override: point them at
# Android's own equivalents. Same byte length (NUL-padded), so the ELF layout is unchanged.
BINARY_PATHS = {
    b"/data/data/com.termux/files/usr/bin/sh\x00": b"/system/bin/sh",   # PHP exec(), shell_exec(), proc_open(), mail()
}
def patch_paths(data):
    for old, new in BINARY_PATHS.items():
        data = data.replace(old, new + b"\x00" * (len(old) - len(new)))
    return data

# Libraries that PHP was linked against can carry sonames (libldap_2.so, libsodium_2.so,
# libpgsql.so) that differ from the file names Termux installed. Match them by file name
# prefix instead, preferring top-level libraries over PHP extensions.
FALLBACK = {
    "libldap_2.so": ("libldap",),
    "libsodium_2.so": ("libsodium",),
    "libpgsql.so": ("libpq",),
    "libpdo_pgsql.so": ("pdo_pgsql",),
}
def fallback(need):
    tokens = FALLBACK.get(need)
    if not tokens: return None
    for src, n, kind, rel in sorted(files, key=lambda f: f[3] != "."):
        base = os.path.basename(src).lower()
        if any(base.startswith(t) or (t in base and kind == "lib" and rel == "php") for t in tokens):
            return n
    return None

# 3) copy + patch
unresolved = {}
for src, n, kind, rel in files:
    dst = os.path.join(out, n)
    with open(src, "rb") as a, open(dst, "wb") as b: b.write(patch_paths(a.read()))
    os.chmod(dst, 0o755)
    args = []
    for need in (pe("--print-needed", dst) or "").split():
        if need in soname_map: args += ["--replace-needed", need, soname_map[need]]
        elif (hit := fallback(need)): args += ["--replace-needed", need, hit]
        elif need not in SYSTEM: unresolved.setdefault(need, []).append(n)
    if args: pe(*args, dst)
    pe("--remove-rpath", dst)
    if kind == "lib": pe("--set-soname", n, dst)

manifest = {
    "exes": exes,
    "phpExtensions": sorted(n for _, n, k, rel in files if rel == "php"),
    "mariadbPlugins": sorted(n for _, n, k, rel in files if rel.startswith(("mariadb", "mysql"))),
    "unresolved": unresolved,
    "pluginNames": {n: src.rsplit("/", 1)[-1] for src, n, k, rel in files if rel.startswith(("mariadb", "mysql"))},
}
json.dump(manifest, open(os.path.join(assets, "runtime-manifest.json"), "w"), indent=1, sort_keys=True)
print(json.dumps({k: (v if k != "unresolved" else list(v)) for k, v in manifest.items()}, indent=1))
print("files:", len(files))
for d in ["share/mariadb", "etc"]:
    full = os.path.join(usr, d)
    if os.path.isdir(full): print(d, "->", sorted(os.listdir(full))[:60])
