#!/usr/bin/env bash
# Syntax-checks every script the app ships: .js files, and the inline <script> blocks of .html pages.
# The Android build doesn't parse these, so a broken script would only show up on the phone.
set -u
root="${1:-app/src/main/assets}"
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
fail=0; n=0
check() { n=$((n + 1)); if ! node --check "$1" 2>"$tmp/err"; then echo "SYNTAX ERROR in $2"; cat "$tmp/err"; fail=1; fi; }
while IFS= read -r f; do
  check "$f" "$f"
done < <(find "$root" -name '*.js' -not -path '*/node_modules/*' | sort)
while IFS= read -r f; do
  # Pull each inline (non-module, non-src) script block into its own file.
  python3 - "$f" "$tmp" "$n" <<'PY'
import re, sys, os, html.parser
src, out, base = sys.argv[1], sys.argv[2], int(sys.argv[3])
text = open(src, encoding='utf-8').read()
blocks = re.findall(r'<script((?:\s[^>]*)?)>([\s\S]*?)</script>', text)
k = 0
for attrs, body in blocks:
    if re.search(r'\bsrc\s*=', attrs) or re.search(r'type\s*=\s*["\']module', attrs): continue
    if not body.strip(): continue
    k += 1
    open(os.path.join(out, 'inline_%d_%d.js' % (base, k)), 'w', encoding='utf-8').write(body)
PY
  for js in "$tmp"/inline_*.js; do [ -e "$js" ] || continue; check "$js" "$f (inline script)"; mv "$js" "$tmp/done_$(basename "$js")"; done
done < <(find "$root" -name '*.html' | sort)
echo "checked $n scripts"
exit $fail
