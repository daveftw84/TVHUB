#!/bin/bash
# Installs the debug app and its playback tests on the running emulator and runs them. Fails when a test does.
set -e
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb install -r -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb logcat -c
adb shell am instrument -w com.example.tvhub.test/androidx.test.runner.AndroidJUnitRunner | tee /tmp/result.txt
echo "=== steps"; adb logcat -d -s LivePlayback:I | cut -c1-400
echo "=== app errors"; adb logcat -d -s AndroidRuntime:E ExoPlayerImplInternal:E | tail -60
grep -q "^OK (" /tmp/result.txt
