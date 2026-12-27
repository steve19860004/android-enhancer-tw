#!/bin/bash
# 「廠牌特色」分頁實測。結果寫進 emu-out/result.txt
mkdir -p emu-out; R=emu-out/result.txt; : > $R; E=tw.local.enhancer; P=0; F=0
sh_() { adb shell "$@" 2>/dev/null | tr -d '\r'; }
say() { echo "$1" | tee -a $R; }
want() { if [ "$2" = "$3" ]; then P=$((P+1)); say "OK   $1"; else F=$((F+1)); say "FAIL $1（要 $3，結果 $2）"; fi; }
notes() { sh_ cat /data/data/$E/files/blackbox.log | grep -c "$1"; }
shot() { adb exec-out screencap -p > emu-out/$1.png; }
pref() { # 直接寫設定檔，等於在畫面上打開開關
  adb shell am force-stop $E; sleep 1
  printf '<?xml version="1.0" encoding="utf-8" standalone="yes" ?>\n<map>\n%s\n</map>\n' "$1" > cfg.xml
  adb push cfg.xml /data/local/tmp/cfg.xml >/dev/null; adb shell "mkdir -p /data/data/$E/shared_prefs; cp /data/local/tmp/cfg.xml /data/data/$E/shared_prefs/cfg.xml; chown -R \$(stat -c %u /data/data/$E) /data/data/$E/shared_prefs; restorecon -R /data/data/$E/shared_prefs"
}
open_() { adb shell am start -n $E/$E.ui.MainActivity >/dev/null; sleep ${1:-5}; }
adb root >/dev/null; sleep 3; adb wait-for-device
say "Android $(sh_ getprop ro.build.version.release)"
adb install -r -g enhancer.apk | tail -1
adb shell appops set $E ACCESS_RESTRICTED_SETTINGS allow; adb shell appops set $E SYSTEM_ALERT_WINDOW allow
adb shell settings put secure enabled_accessibility_services $E/$E.core.EnhancerA11yService; adb shell settings put secure accessibility_enabled 1
adb shell settings put system screen_off_timeout 600000
say "感測器：$(sh_ dumpsys sensorservice | grep -ioE 'linear.?acceleration|gyroscope|proximity' | sort -u | tr '\n' ' ')"

pref '<string name="ui_tab">brand</string><boolean name="br_chop" value="true" /><boolean name="br_twist" value="true" /><set name="br_perapp"><string>com.android.settings|1|100</string></set>'
adb shell settings put secure enabled_accessibility_services $E/$E.core.EnhancerA11yService; open_ 6; shot brand1   # 強制停止會順便關掉無障礙，要重開
want "手勢服務有在跑" "$(sh_ dumpsys activity services $E | grep -c GestureService | awk '{print ($1>0)?"yes":"no"}')" yes
python3 ci/sensor.py walk; sleep 1; want "走路不會誤觸" $(notes 手勢：) 0
python3 ci/sensor.py chop; sleep 2; want "劈兩下開手電筒" $(notes 開手電筒) 1
sleep 2; python3 ci/sensor.py chop; sleep 2; want "再劈兩下關手電筒" $(notes 關手電筒) 1
sleep 2; adb shell input keyevent 3; sleep 2; python3 ci/sensor.py twist; sleep 5; want "在桌面轉腕開相機" $(notes 手勢：開相機) 1
say "   目前畫面：$(sh_ dumpsys activity activities | grep -m1 topResumedActivity)"
adb shell input keyevent 3; sleep 2; adb shell input keyevent 223; sleep 3; python3 ci/sensor.py chop; sleep 2; want "關螢幕時預設不偵測" $(notes 開手電筒) 1
adb shell input keyevent 224; adb shell wm dismiss-keyguard; sleep 2

say "== 每個 App 各自設定"
adb shell input keyevent 3; sleep 2
wl() { sh_ dumpsys power | grep -c 'SCREEN_BRIGHT_WAKE_LOCK.*WindowManager'; }
br() { (sh_ dumpsys display; sh_ dumpsys window) | grep -iE 'reason=|mBrightnessReason|windowManagerBrightnessOverride|mCurrentScreenBrightness=|screenBrightnessOverride' | sort -u | head -5 | cut -c1-110 | tr -s ' ' | tr '\n' ';'; }
want "桌面時沒有鎖住螢幕" "$(wl)" 0; say "   亮度覆寫（桌面）：$(br)"
adb shell am start -a android.settings.SETTINGS >/dev/null; sleep 4
want "開「設定」時不關螢幕" "$(wl)" 1; say "   亮度覆寫（設定）：$(br)"
adb shell input keyevent 3; sleep 3; want "離開後恢復" "$(wl)" 0; say "   亮度覆寫（離開）：$(br)"

say "== 翻面錄音"
python3 ci/sensor.py up; open_ 3
tap() { adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; b=$(sh_ cat /sdcard/u.xml | grep -oE "text=\"$1\"[^>]*bounds=\"[^\"]+\"" | head -1 | grep -oE '[0-9]+' | tail -4 | tr '\n' ' '); [ -z "$b" ] && return 1; set -- $b; adb shell input tap $((($1+$3)/2)) $((($2+$4)/2)); }
for i in 1 2 3 4; do tap "開始待命" && break; adb shell input swipe 500 1700 500 900 300; sleep 1; done; sleep 3; shot brand2
adb shell input keyevent 3; sleep 2
want "麥克風待命中沒打開" "$(sh_ dumpsys audio | grep -c "pack:$E.*src:MIC")" 0
python3 ci/sensor.py down; sleep 7; want "翻面開始錄" $(notes 翻面錄音：開始) 1
python3 ci/sensor.py up; sleep 4; want "拿起來存檔" $(notes 翻面錄音：已存檔) 1
f=$(sh_ 'ls /sdcard/Recordings/百寶箱錄音/ 2>/dev/null' | tail -1); say "   檔案：$f $(sh_ "stat -c %s \"/sdcard/Recordings/百寶箱錄音/$f\"") bytes"
adb pull "/sdcard/Recordings/百寶箱錄音/$f" emu-out/rec.m4a >/dev/null 2>&1; say "   長度：$(ffprobe -v error -show_entries format=duration -of csv=p=0 emu-out/rec.m4a 2>&1)"
open_ 4; shot brand3; adb shell input swipe 500 1900 500 500 300; sleep 1; shot brand4
tap "練習看看" ; sleep 1; shot practice; adb shell input keyevent 4
adb shell cmd uimode night yes; sleep 3; shot dark; adb shell cmd uimode night no
sh_ logcat -d -b crash | grep -E 'FATAL|tw\.local' | head -5 | tee -a $R
want "沒有當掉" "$(sh_ logcat -d -b crash | grep -c "Process: $E")" 0
say "黑盒子："; sh_ cat /data/data/$E/files/blackbox.log | cut -f3 | tail -20 | tee -a $R
say "結果：$P 過、$F 沒過"; [ $F = 0 ]
