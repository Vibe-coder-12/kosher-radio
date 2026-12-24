#!/bin/bash
# Used by the Screenshots workflow: installs the APK on the emulator, sets the Qin F21 Pro's screen,
# and takes pictures of the station list with i24NEWS, its data warning, and i24NEWS playing.
# Driven with the keypad keys (the app's ticker keeps uiautomator from ever seeing an idle screen).
set -x
mkdir -p shots
adb shell wm size 480x640
adb shell wm density 240
adb install -r app/build/outputs/apk/release/app-release.apk
adb shell monkey -p org.kosherradio -c android.intent.category.LAUNCHER 1
sleep 8
shot() { adb exec-out screencap -p > "shots/$1.png"; }
key() { adb shell input keyevent "$@"; sleep 0.4; }
shot 1-start
# From the first station (BBC News) down to i24NEWS: 5 BBC, then LBC, LBC London, LBC News, GB News, Times, Talk, i24NEWS
for i in $(seq 1 12); do key KEYCODE_8; done
sleep 1
shot 2-list-with-i24
key KEYCODE_5
sleep 2
shot 3-i24-warning
key KEYCODE_DPAD_RIGHT
shot 3b-focus
key KEYCODE_ENTER
sleep 20
shot 4-i24-playing
