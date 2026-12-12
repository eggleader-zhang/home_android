#!/usr/bin/env bash
set -euo pipefail
api=$1
mkdir -p /results
log="/results/api-$api"
bash start-emulator.sh "$api" >"$log.emulator" 2>&1 &
emu=$!
trap 'kill "$emu" 2>/dev/null || true; tail -10 "$log.emulator"' EXIT
export ANDROID_SERIAL=emulator-5554
for i in {1..180}; do
    kill -0 "$emu" || exit 1
    [[ "$(timeout 5 adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == "1" ]] && break
    sleep 2
done
[[ "$(adb shell getprop ro.build.version.sdk |tr -d '\r')" == "${api%.*}" ]]
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
for scale in animator_duration_scale transition_animation_scale window_animation_scale; do adb shell settings put global "$scale" 0; done
if [[ -e signed.apk ]]; then
    if [[ -e previous.apk ]]; then
        adb install -r previous.apk
        adb shell am start -W com.eggleader.home/.MainActivity | tee "$log.previous"
        grep -q "Status: ok" "$log.previous"
        sleep 2
    fi
    adb install -r signed.apk
    adb shell am start -S -W com.eggleader.home/.MainActivity | tee "$log.launch"
    grep -q "Status: ok" "$log.launch"
    sleep 3
    adb shell pidof com.eggleader.home
    adb shell dumpsys package com.eggleader.home | grep 'versionCode='
    adb exec-out screencap -p > "$log.png"
else
    adb install -r -t debug.apk
    adb install -r -t tests.apk
    adb shell am start -S -W com.eggleader.home.debug/com.eggleader.home.MainActivity | tee "$log.launch"
    grep -q "Status: ok" "$log.launch"
    sleep 2
    adb shell am force-stop com.eggleader.home.debug
    timeout 630 adb shell am instrument -w com.eggleader.home.debug.test/com.eggleader.home.HomeRunner |tee "$log.tests"
    grep -Eq '^OK \([1-9][0-9]* tests?\)' "$log.tests"
fi
