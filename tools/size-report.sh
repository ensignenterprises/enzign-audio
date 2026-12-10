#!/usr/bin/env bash
# Lists handwritten source files over the size limit (AGENTS.md "Size and shape").
# Usage: tools/size-report.sh [limit]   (default 400). Always exits 0: it's a
# review trigger, not a hard rule.
set -euo pipefail
limit="${1:-400}"
cd "$(git rev-parse --show-toplevel)"
found=0
while IFS= read -r f; do
  case "$f" in
    *.gen.go|*.pb.go|*/generated/*|*.lock|go.sum|LICENSE|NOTICE) continue ;;
  esac
  [ -f "$f" ] || continue
  n=$(wc -l <"$f")
  if [ "$n" -gt "$limit" ]; then
    [ $found = 0 ] && echo "Files over $limit lines (split by responsibility):"
    printf '  %6d  %s\n' "$n" "$f"
    found=1
  fi
done < <(git ls-files --cached --others --exclude-standard -- \
  '*.go' '*.swift' '*.kt' '*.kts' '*.py' '*.ts' '*.tsx' '*.sh')
[ $found = 0 ] && echo "No source files over $limit lines."
exit 0
