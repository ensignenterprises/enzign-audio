#!/usr/bin/env bash
# Takes the App Store pictures on an iPhone 6.9-inch and an iPad 13-inch
# simulator, and the player alone on a smaller iPhone to see what fits, after
# store-screenshots.yml has built the app. macOS only.
# Never prints a pairing link: they are credentials and CI logs are public.
set -euo pipefail
cd "$(dirname "$0")/../.."
mkdir -p "$1"
out="$(cd "$1" && pwd)"
failed=0

flat() { # App Store Connect refuses transparency.
  ffmpeg -nostdin -loglevel error -y -i "$1" -pix_fmt rgb24 "$1.flat.png"
  mv "$1.flat.png" "$1"
}

# folder|simulator|width x height|test|library
sets=(
  "iphone-6.9|iPhone 17 Pro Max|1320x2868|testStorePictures|${LIBRARY:-sample}"
  "ipad-13|iPad Pro 13-inch (M5)|2064x2752|testStorePictures|${LIBRARY:-sample}"
  'check-iphone-6.3|iPhone 17|1206x2622|testPlayer|sample'
)
for index in "${!sets[@]}"; do
  IFS='|' read -r folder device size test library <<< "${sets[$index]}"
  mkdir -p "$out/$folder"
  udid="$(xcrun simctl create "store-$folder" "$device")"
  xcrun simctl bootstatus "$udid" -b >/dev/null
  xcrun simctl status_bar "$udid" override --time 9:41 --dataNetwork wifi --wifiMode active --wifiBars 3 \
    --cellularMode active --cellularBars 4 --operatorName '' --batteryState discharging --batteryLevel 100
  if [ "$library" = demo ]; then
    link="$(sed -n "$((index + 1))p" <<< "$DEMO_LINKS" | tr -d '\r')"
    album="$TEST_RUNNER_SHOW_ALBUM" song="$TEST_RUNNER_SHOW_SONG"
  else
    # Made only now: a home link lasts five minutes, and a first boot takes about as long.
    link="$(python3 tools/store-screenshots/library.py link --state "$RUNNER_TEMP/shots")"
    album="${SAMPLE_ALBUM:-$TEST_RUNNER_SHOW_ALBUM}" song="${SAMPLE_SONG:-$TEST_RUNNER_SHOW_SONG}"
  fi
  [ -n "$link" ] || { echo "::error::There is no pairing link for $device."; exit 1; }
  echo "::add-mask::$link"
  log="$RUNNER_TEMP/$folder.log"
  if TEST_RUNNER_PAIRING_LINK="$link" TEST_RUNNER_PICTURE_FOLDER="$out/$folder" \
    TEST_RUNNER_SHOW_ALBUM="$album" TEST_RUNNER_SHOW_SONG="$song" xcodebuild test-without-building \
    -project apps/ios/EnzignArchive.xcodeproj -scheme StoreScreenshots -destination "platform=iOS Simulator,id=$udid" \
    -only-testing:"EnzignArchiveScreenshots/StoreScreenshots/$test" -retry-tests-on-failure -test-iterations 2 \
    -derivedDataPath out/ios/derived-shots -clonedSourcePackagesDirPath out/ios/packages > "$log" 2>&1; then
    rm -f "$out/$folder/stopped-here.png"
  else
    failed=1
  fi
  rm -f "$out/$folder/.paired"
  # The log names the link when the app opens it.
  grep -E "error:|Test Case .*(passed|failed)|TEST" "$log" | sed -E 's#enzign-audio:[^[:space:]]*#<link>#g' || true
  xcrun simctl delete "$udid"
  for picture in "$out/$folder"/*.png; do
    [ -e "$picture" ] || { echo "::error::$device took no pictures."; failed=1; break; }
    flat "$picture"
    actual="$(ffprobe -v error -show_entries stream=width,height -of csv=p=0:s=x "$picture")"
    [ "$actual" = "$size" ] || { echo "::error::$folder/$(basename "$picture") is $actual instead of $size."; failed=1; }
  done
done
exit "$failed"
