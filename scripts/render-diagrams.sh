#!/usr/bin/env bash
#
# Renders every diagram, or just checks that it parses.
#
# A diagram that no longer renders is a diagram nobody has looked at, and one that renders
# but no longer matches the code is worse. This catches the first automatically; the second
# is on whoever changes the system.
#
#   scripts/render-diagrams.sh            write SVGs to docs/diagrams/out/
#   scripts/render-diagrams.sh --check    parse only, write nothing (what CI runs)
set -euo pipefail
cd "$(dirname "$0")/.."

check_only=false
[ "${1:-}" = "--check" ] && check_only=true

out="docs/diagrams/out"
$check_only || mkdir -p "$out"
failed=0

for source in docs/diagrams/*.mmd; do
  name="$(basename "$source" .mmd)"
  target="$($check_only && echo "$(mktemp -d)/$name.svg" || echo "$out/$name.svg")"
  printf '%-32s ' "$name"
  if npx -y @mermaid-js/mermaid-cli@12.2.0 -i "$source" -o "$target" >/tmp/mermaid-$name.log 2>&1; then
    echo "ok"
  else
    echo "FAILED"
    grep -m3 -E 'Error|Expecting' "/tmp/mermaid-$name.log" || true
    failed=$((failed + 1))
  fi
done

[ "$failed" -eq 0 ] || { echo "$failed diagram(s) do not render"; exit 1; }
$check_only || echo "→ $out"
