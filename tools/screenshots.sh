#!/bin/bash
# Used by the Screenshots workflow: installs the APK on the emulator, sets the Qin F21 Pro's screen,
# and takes pictures of the station list with i24NEWS, its data warning, and i24NEWS playing.
set -x
mkdir -p shots
adb shell wm size 480x640
adb shell wm density 240
adb install -r app/build/outputs/apk/release/app-release.apk
adb shell monkey -p org.kosherradio -c android.intent.category.LAUNCHER 1
sleep 8
shot() { adb exec-out screencap -p > "shots/$1.png"; }
shot 1-start
find_text() {   # prints the centre of the first element whose text contains $1
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null
  adb shell cat /sdcard/ui.xml > ui.xml
  python3 - "$1" <<'PY'
import re, sys
xml = open("ui.xml", encoding="utf-8", errors="replace").read()
for m in re.finditer(r'<node [^>]*>', xml):
    n = m.group(0)
    t = re.search(r' text="([^"]*)"', n)
    b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
    if t and b and sys.argv[1] in t.group(1):
        x1, y1, x2, y2 = map(int, b.groups())
        print((x1 + x2) // 2, (y1 + y2) // 2)
        break
PY
}
pos=""
for i in $(seq 1 12); do
  pos=$(find_text "i24NEWS")
  [ -n "$pos" ] && break
  adb shell input swipe 240 560 240 360 400
  sleep 1
done
# bring it a little up the list so the rows around it show too
adb shell input swipe 240 560 240 500 300
sleep 1
pos=$(find_text "i24NEWS")
shot 2-list-with-i24
adb shell input tap $pos
sleep 2
shot 3-i24-warning
pos=$(find_text "Play")
[ -n "$pos" ] && adb shell input tap $pos
sleep 20
shot 4-i24-playing
cp ui.xml shots/last-screen.xml
