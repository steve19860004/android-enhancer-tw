#!/bin/bash
# 用公開版百寶箱實際操作「自動點擊」並截圖，給教學和回覆用。
mkdir -p emu-out; R=emu-out/result.txt; : > $R; E=tw.local.enhancer
sh_() { adb shell "$@" 2>/dev/null | tr -d '\r'; }
say() { echo "$1" | tee -a $R; }
shot() { adb exec-out screencap -p > emu-out/$1.png; }
dump() { adb shell uiautomator dump $1 /sdcard/u.xml >/dev/null 2>&1; sh_ cat /sdcard/u.xml > u.xml; }
at() { grep -oE "text=\"$1[^\"]*\"[^>]*bounds=\"[^\"]+\"" u.xml | head -1 | grep -oE 'bounds="[^"]+"' | grep -oE '[0-9]+' | tr '\n' ' '; }
tap() { local b=($(at "$1")); [ ${#b[@]} = 4 ] || { say "找不到 $1"; return 1; }; adb shell input tap $(((b[0]+b[2])/2)) $(((b[1]+b[3])/2)); }
a11y() { adb shell settings put secure enabled_accessibility_services $E/$E.core.EnhancerA11yService; adb shell settings put secure accessibility_enabled 1; }
adb root >/dev/null; sleep 3; adb wait-for-device
adb install -r -g app.apk | tail -1 | tee -a $R
say "版本 $(sh_ dumpsys package $E | grep -m1 versionName)"
adb shell appops set $E ACCESS_RESTRICTED_SETTINGS allow; adb shell appops set $E SYSTEM_ALERT_WINDOW allow
adb shell settings put system screen_off_timeout 600000; adb shell cmd uimode night no
adb shell "echo 'chrome --disable-fre --no-default-browser-check --no-first-run' > /data/local/tmp/chrome-command-line"; adb shell am set-debug-app --persistent com.android.chrome
(cd ci && python3 -m http.server 8080 >/dev/null 2>&1 &) ; adb reverse tcp:8080 tcp:8080
page() { adb shell am start -a android.intent.action.VIEW -d http://localhost:8080/practice.html com.android.chrome >/dev/null; sleep ${1:-6}; }
page 20; shot 0-page; dump; for t in "點一下" "長按" "往右滑" "變綠才點"; do say "$t $(at "$t")"; done
python3 - <<'PY'
import re,json,html
x=open('u.xml',encoding='utf-8').read()
Y={}
for t in ['點一下','長按','往右滑','變綠才點']:
    m=re.search('text="'+t+r'[^"]*"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',x); Y[t]=(int(m[2])+int(m[4]))//2 if m else 0
def st(**k):
    d=dict(type='tap',x=0,y=0,x2=0,y2=0,dur=60,delay=500,cond=False,cx=0,cy=0,color=0,tol=24,onFail='skip',waitMax=10000); d.update(k); return d
g=0xFF1FA055-(1<<32)
S=[st(x=300,y=Y['點一下']),st(type='long',x=300,y=Y['長按'],dur=800),st(type='swipe',x=200,y=Y['往右滑'],x2=560,y2=Y['往右滑'],dur=300),
   st(x=300,y=Y['變綠才點'],cond=True,cx=120,cy=Y['變綠才點'],color=g,onFail='wait')]
sc=[dict(id='demo',name='示範腳本',loops=5,maxMin=0,jitterPx=6,jitterMs=80,steps=S)]
q=lambda s:html.escape(s,quote=True)
open('cfg.xml','w',encoding='utf-8').write('<?xml version="1.0" encoding="utf-8" standalone="yes" ?>\n<map>\n<string name="ui_tab">priv</string>\n<string name="ac_injector">a11y</string>\n<string name="ac_scripts">'+q(json.dumps(sc,ensure_ascii=False))+'</string>\n</map>\n')
PY
adb shell am force-stop $E; adb push cfg.xml /data/local/tmp/cfg.xml >/dev/null
adb shell "mkdir -p /data/data/$E/shared_prefs; cp /data/local/tmp/cfg.xml /data/data/$E/shared_prefs/cfg.xml; chown -R \$(stat -c %u /data/data/$E) /data/data/$E/shared_prefs; restorecon -R /data/data/$E/shared_prefs"
a11y; adb shell am start -n $E/$E.ui.MainActivity >/dev/null; sleep 6
for i in $(seq 1 25); do dump; b=($(at "自動點擊／掛機腳本")); [ -n "${b[1]}" ] && [ ${b[1]} -lt 700 ] && break; adb shell input swipe 540 1500 540 1150 400; sleep 1; done; shot 1-settings
for i in 1 2 3 4; do dump; [ -n "$(at 開啟懸浮編輯器)" ] && break; adb shell input swipe 540 1500 540 1000 400; sleep 1; done
tap "開啟懸浮編輯器"; sleep 3; page 5; shot 2-editor
dump --windows; say "面板 $(at '▶ 執行') / 圓點4 $(at 4)"
b=($(at 4)); tap 4; sleep 3; shot 3-color; adb shell input keyevent 4; sleep 2
dump --windows; tap "☰"; sleep 3; shot 4-list; adb shell input keyevent 4; sleep 2
dump --windows; tap "▶ 執行"; sleep 9; shot 5-running; sleep 30; shot 6-done
dump --windows; say "完成後：$(grep -oE 'text="[^"]+"' u.xml | sort -u | tr '\n' ' ' | cut -c1-900)"
say "當掉：$(sh_ logcat -d -b crash | grep -c "Process: $E")"
