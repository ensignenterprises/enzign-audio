#!/usr/bin/env bash
# Verifies a committed oapi-codegen output matches the contract, without
# touching the working tree (so it can run alongside lint and tests).
# Usage: tools/gen-check.sh <tracked-output> <generator-dir> <config> <spec>
set -euo pipefail
out=$1 dir=$2 config=$3 spec=$4
cd "$(git rev-parse --show-toplevel)"
if ! git ls-files --error-unmatch "$out" >/dev/null 2>&1; then
  echo "$out is not committed: run 'mise run gen' and commit it." >&2
  exit 1
fi
tmp=$(mktemp) tmpcfg=$(mktemp --suffix=.yaml)
trap 'rm -f "$tmp" "$tmpcfg"' EXIT
# oapi-codegen ignores -o when given a config, so point a copy of it at $tmp.
sed "s|^output:.*|output: $tmp|" "$dir/$config" >"$tmpcfg"
(cd "$dir" && go tool oapi-codegen -config "$tmpcfg" "$spec")
if ! diff -u "$out" "$tmp" >/dev/null; then
  echo "$out is stale: run 'mise run gen' and commit the result." >&2
  diff -u "$out" "$tmp" | head -40 >&2
  exit 1
fi
echo "Generated code is up to date."
