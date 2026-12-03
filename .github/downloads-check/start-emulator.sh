#!/usr/bin/env bash
# Starts an Android 15 emulator for the downloads check (Google APIs, x86_64: a
# debuggable Android, as a phone being tested is), and waits till it's booted.
set -euo pipefail

sdk="${ANDROID_HOME:?}"
image="system-images;android-35;google_apis;x86_64"
tools="$sdk/cmdline-tools/latest/bin"
export PATH="$sdk/platform-tools:$sdk/emulator:$PATH"
# (Where avdmanager makes it and the emulator looks for it, whatever the runner's set.)
export ANDROID_AVD_HOME="${RUNNER_TEMP:-/tmp}/avd"
mkdir -p "$ANDROID_AVD_HOME"

yes | "$tools/sdkmanager" --licenses > /dev/null || true
"$tools/sdkmanager" --install emulator platform-tools "$image" > /dev/null
echo no | "$tools/avdmanager" create avd --force -n check -k "$image" -d pixel_6
# (A hardware keyboard: no on-screen one over the buttons.)
echo "hw.keyboard=yes" >> "$ANDROID_AVD_HOME/check.avd/config.ini"

nohup emulator -avd check -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect \
  -camera-back none -camera-front none > "${RUNNER_TEMP:-/tmp}/emulator.log" 2>&1 &

adb wait-for-device
for _ in $(seq 1 100); do
  [ "$(adb shell getprop sys.boot_completed 2> /dev/null | tr -d '\r')" = 1 ] && break
  sleep 3
done
[ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ] || { tail -n 50 "${RUNNER_TEMP:-/tmp}/emulator.log"; exit 1; }
for scale in window_animation_scale transition_animation_scale animator_duration_scale; do
  adb shell settings put global "$scale" 0
done
echo "Android $(adb shell getprop ro.build.version.release | tr -d '\r'), $(adb shell getprop ro.build.fingerprint | tr -d '\r')"
