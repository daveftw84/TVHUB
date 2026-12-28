#!/bin/bash
# Installs the debug app and its playback tests on the running emulator and runs them. Fails when a test does.
P=com.example.tvhub; OUT=/tmp/playback; mkdir -p $OUT; bad=0
wrong() { echo "SHELL WRONG: $*"; bad=1; }
adb install -r -g app/build/outputs/apk/debug/app-debug.apk || exit 1
adb install -r -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk || exit 1
adb logcat -G 8M; adb logcat -c
adb shell am instrument -w $P.test/androidx.test.runner.AndroidJUnitRunner | tee $OUT/result.txt
grep -q "^OK (" $OUT/result.txt || bad=1
echo "=== steps"; adb logcat -d -s LivePlayback:I | cut -c1-400
for f in $(adb shell run-as $P ls files/shots 2>/dev/null | tr -d '\r' | grep png); do adb exec-out run-as $P cat files/shots/$f > $OUT/$f; done

# A recording while the device sleeps and while Android kills the app (needs root: the recorder isn't open to other apps).
echo "=== sleep and kill"
adb root; sleep 3; adb wait-for-device
if [ "$(adb shell id -u | tr -d '\r')" != 0 ]; then echo "SHELL skipped: this emulator doesn't allow it"; exit $bad; fi
held() { adb shell dumpsys power | sed -n '/^Wake Locks: size/,/^$/p' | grep "tvhub:recording"; }    # held now, not the log of past ones
python3 ../tools/fake_provider.py app/src/androidTest/assets > $OUT/provider.txt 2>&1 & PROVIDER=$!
adb shell am force-stop $P; adb shell am start -n $P/.MainActivity >/dev/null; sleep 12
END=$(( ($(date +%s) + 75) * 1000 ))
adb shell am start-foreground-service -n $P/.RecorderService -a $P.START --es url http://10.0.2.2:8099/live.ts --es name Sleepy --el end $END
sleep 8
R=/sdcard/Android/data/$P/files/recordings
size() { adb shell "cat $R/Sleepy* 2>/dev/null | wc -c" | tr -d '\r '; }
adb shell input keyevent KEYCODE_SLEEP; sleep 3
held && echo "SHELL ok: the device is kept awake" || wrong "no wake lock while recording"
adb shell dumpsys power | grep -m1 mWakefulness
A=$(size); sleep 12; B=$(size); [ "$B" -gt "$((A + 60000))" ] && echo "SHELL ok: records with the screen off ($A > $B bytes)" || wrong "stopped with the screen off ($A > $B bytes)"
PID=$(adb shell pidof $P | tr -d '\r'); echo "killing $PID"; adb shell kill -9 $PID; sleep 15
NEW=$(adb shell pidof $P | tr -d '\r'); C=$(size); sleep 8; D=$(size)
[ -n "$NEW" ] && [ "$D" -gt "$((C + 40000))" ] && echo "SHELL ok: went on after Android closed the app (pid $PID > $NEW, $C > $D bytes)" || wrong "did not go on after a kill (pid $NEW, $C > $D bytes)"
while [ $(($(date +%s) * 1000)) -lt $((END + 5000)) ]; do sleep 1; done
adb shell input keyevent KEYCODE_WAKEUP
adb shell ls -l $R; N=$(adb shell "ls $R | grep -c Sleepy" | tr -d '\r'); [ "$N" = 1 ] && echo "SHELL ok: one file" || wrong "$N files"
NOTE=$(adb shell cat /data/data/$P/shared_prefs/tvhub_recordings.xml); echo "$NOTE"; echo "$NOTE" | grep -q "missing: the connection" && echo "SHELL ok: says what is missing" || wrong "says nothing about the hole"
echo "$NOTE" | grep -q "10.0.2.2" && wrong "the job is still there"
held && wrong "still keeps the device awake afterwards" || echo "SHELL ok: the device may sleep again"
kill $PROVIDER
echo "=== app errors"; adb logcat -d -s AndroidRuntime:E ActivityManager:W ExoPlayerImplInternal:E | grep -i "tvhub\|FATAL\|Exception" | tail -40
exit $bad
