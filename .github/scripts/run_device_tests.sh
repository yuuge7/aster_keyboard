#!/usr/bin/env bash
# Run the instrumented keyboard tests on a headless CI emulator.
# Headless mode keeps the desktop clipboard from replacing sensitive-clip metadata.
set -euo pipefail

: "${ANDROID_HOME:?ANDROID_HOME must point to the Android SDK}"
image="${1:?Pass the installed system image, such as system-images;android-36;google_apis;x86_64}"
adb="$ANDROID_HOME/platform-tools/adb"
# Older avdmanager builds cannot read the version 4 devices.xml shipped with
# current system images, so prefer the cmdline-tools;latest package.
avdmanager="$ANDROID_HOME/cmdline-tools/latest/bin/avdmanager"
[ -x "$avdmanager" ] || avdmanager="$(command -v avdmanager)"
avd_home="${ANDROID_AVD_HOME:-$HOME/.android/avd}"
log="${RUNNER_TEMP:-/tmp}/aster-emulator.log"
export ANDROID_SERIAL=emulator-5554
gradle_log="${RUNNER_TEMP:-/tmp}/aster-gradle.log"
cd "$(dirname "$0")/../../android"

# Shared CI runners are sometimes rate-limited by Maven Central (HTTP 429).
# Retry only download failures, with growing waits, before the emulator starts.
build_with_retries() {
  for attempt in 1 2 3 4; do
    if ./gradlew "$@" --no-daemon 2>&1 | tee "$gradle_log"; then return 0; fi
    if ! grep -qE 'status code (429|5[0-9][0-9])|Could not (GET|HEAD|resolve)|Connection reset|Read timed out|connect timed out' "$gradle_log"       || [ "$attempt" = 4 ]; then
      return 1
    fi
    echo "::warning::Dependency download failed (attempt $attempt). Retrying in $((attempt * 60)) seconds."
    sleep $((attempt * 60))
  done
}
build_with_retries :app:assembleDebug :app:assembleDebugAndroidTest

if ! [ -w /dev/kvm ]; then
  echo "::error::Hardware acceleration (/dev/kvm) is unavailable." >&2
  exit 1
fi

echo no | "$avdmanager" create avd --force --name aster-ci --package "$image" --device pixel_6
# avdmanager can report errors and still exit successfully.
if ! [ -f "$avd_home/aster-ci.ini" ]; then
  echo "::error::avdmanager did not create the aster-ci emulator." >&2
  exit 1
fi
"$ANDROID_HOME/emulator/emulator" -avd aster-ci -port 5554 -no-window -no-snapshot \
  -no-audio -no-boot-anim -gpu swiftshader_indirect -memory 4096 > "$log" 2>&1 &
emulator_pid=$!
trap '"$adb" emu kill > /dev/null 2>&1 || true; kill "$emulator_pid" 2> /dev/null || true' EXIT

booted=false
for _ in $(seq 1 120); do
  if ! kill -0 "$emulator_pid" 2> /dev/null; then break; fi
  if [ "$("$adb" shell getprop sys.boot_completed 2> /dev/null | tr -d '\r')" = 1 ]; then
    booted=true
    break
  fi
  sleep 5
done
if [ "$booted" != true ]; then
  echo "::error::The Android emulator did not start." >&2
  tail -n 40 "$log" >&2
  exit 1
fi

# A system "isn't responding" dialog would take focus from the keyboard.
"$adb" shell settings put global hide_error_dialogs 1
"$adb" shell input keyevent 82

# Everything is already built and downloaded; test failures are never retried.
./gradlew :app:connectedDebugAndroidTest --no-daemon
