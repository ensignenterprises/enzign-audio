#!/usr/bin/env bash
# Run the workflow's gate script with synthetic GitHub job results.
set -euo pipefail
gate=$(sed -n '/^  gate:$/,$p' .github/workflows/ci.yml)
# Only the draft check can be skipped on cancellation. Its name must not
# satisfy branch protection on a ready PR with the same head commit.
grep -Fqx "    name: \${{ github.event.pull_request.draft && 'draft gate' || 'gate' }}" <<<"$gate"
grep -Fqx "    if: \${{ always() && (github.event.pull_request.draft != true || !cancelled()) }}" <<<"$gate"
script=$(sed -n '/^      - name: Check required jobs$/,$p' <<<"$gate" | sed -n '/^        run: |$/,$p' | tail -n +2)
export EVENT=pull_request FULL=true SERVER_CHANGED=true ANDROID_CHANGED=true
export DESKTOP_CHANGED=true DEPLOY_CHANGED=true IOS_CHANGED=true
success=$(jq -cn '["changes","server","android","desktop","deploy","ios","dependency-review"] | map({key:.,value:{result:"success"}}) | from_entries')
result=$(RESULTS="$success" bash -e -c "$script")
grep -Fxq 'All required jobs passed.' <<<"$result"

reject() {
  local results output
  results=$(jq -c "$1" <<<"$success")
  if output=$(RESULTS="$results" bash -e -c "$script"); then
    echo "gate failed to reject $1" >&2
    exit 1
  fi
  grep -Fq "::error::$2" <<<"$output" || { echo "$output" >&2; exit 1; }
}
reject '.changes.result="cancelled"' 'change detection did not succeed'
reject '.android.result="failure"' 'android was required'
reject '.ios.result="skipped"' 'ios was required'
reject 'del(.server)' 'server was required'

# The signing job builds the same iOS runtime from scratch as the app check.
ios_timeout() {
  awk -v job="$2:" '$1 == job { found = 1 } found && $1 == "timeout-minutes:" { print $2; exit }' "$1"
}
app_minutes=$(ios_timeout .github/workflows/ios.yml app)
release_minutes=$(ios_timeout .github/workflows/ios-release.yml testflight)
if [[ -z "$app_minutes" || -z "$release_minutes" ]] || (( release_minutes < app_minutes )); then
  echo "TestFlight needs at least the iOS app build timeout." >&2
  exit 1
fi
echo 'Gate decisions passed.'
