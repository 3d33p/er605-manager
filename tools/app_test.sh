#!/usr/bin/env bash
# Needs a running emulator and both debug APKs built.
mkdir -p results
python3 tools/mock_router.py 8443 > results/router.log 2>&1 &
sleep 4
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
# The home screen on this emulator image hangs and puts a dialog over the app.
adb shell pm disable-user --user 0 com.google.android.apps.nexuslauncher
adb logcat -c
adb shell am instrument -w app.er605manager.debug.test/androidx.test.runner.AndroidJUnitRunner | tee results/test.txt
adb logcat -d '*:E' > results/errors.txt
adb exec-out screencap -p > results/last.png
adb pull /sdcard/Android/data/app.er605manager.debug/files/shots results/ || true
grep -q '^OK' results/test.txt
