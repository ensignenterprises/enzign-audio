#!/usr/bin/env bash
# Fast checks for only what changed since the branch left origin/main
# (AGENTS.md "Working loop"). Run it while you work; run `mise run check` once
# at the end. It skips -race, lint, release builds and device tests.
# Usage: tools/check-changed.sh [base-ref]   (default: merge-base with origin/main)
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
base="${1:-$(git merge-base HEAD origin/main 2>/dev/null || git merge-base HEAD main)}"
mapfile -t files < <({
  git diff --name-only "$base"
  git ls-files --others --exclude-standard
} | sort -u)
if [ "${#files[@]}" -eq 0 ]; then
  echo "No changes since $base."
  exit 0
fi

changed() { grep -Eq "$1" < <(printf '%s\n' "${files[@]}"); }
# Go package directories with changed .go files under $1, as ./relative paths.
go_pkgs() {
  printf '%s\n' "${files[@]}" | grep -E "^$1/.*\.go$" | while read -r f; do
    [ -d "$(dirname "$f")" ] && echo "./${f#"$1"/}"
  done | xargs -r -n1 dirname | sort -u
}
ran=0
step() { echo "==> $*"; ran=1; }

if changed '^api/'; then
  step "contract drift (server)"
  mise run server:gen-check
fi

mapfile -t gofiles < <(printf '%s\n' "${files[@]}" | grep -E '^(server|transport|tests/fixtures)/.*\.go$' || true)
existing=()
for f in "${gofiles[@]}"; do [ -f "$f" ] && existing+=("$f"); done
if [ "${#existing[@]}" -gt 0 ]; then
  step "gofmt"
  unformatted=$(gofmt -l "${existing[@]}")
  [ -z "$unformatted" ] || { echo "Run mise run fmt. Unformatted:"; echo "$unformatted"; exit 1; }
fi

for mod in server transport tests/fixtures; do
  mapfile -t pkgs < <(go_pkgs "$mod")
  if [ "${#pkgs[@]}" -gt 0 ]; then
    step "go test in $mod: ${pkgs[*]}"
    (cd "$mod" && go vet "${pkgs[@]}" && go test -count=1 "${pkgs[@]}")
  fi
done

if changed '^(apps/android|shared/kotlin|shared/assets|api)/' && [ -n "${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}" ]; then
  step "Android unit tests and ktlint"
  mise run fixtures # the unit tests read synthetic audio from out/fixtures
  (cd apps/android && ./gradlew --quiet ktlintCheck :app:testDebugUnitTest)
elif changed '^(apps/android|shared/kotlin|shared/assets)/'; then
  echo "Skipping Android: set ANDROID_HOME."
fi

if changed '^(apps/desktop|shared/kotlin|shared/assets)/'; then
  step "desktop unit tests"
  apps/android/gradlew --quiet -p apps/desktop test
fi

if changed '^apps/ios/'; then
  step "iOS Swift package tests"
  mise run ios:test
fi

[ "$ran" -eq 1 ] || echo "Nothing to test for: ${files[*]}"
echo "Quick checks passed. Run mise run check once before you push."
