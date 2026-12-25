#!/bin/bash
# 守護中心實測：強制停止、關無障礙、重開機，看會不會自己恢復。
mkdir -p emu-out; PASS=0; FAIL=0
E=tw.local.enhancer; L=tw.local.lineai; T=tw.local.timeline
AE=$E/$E.core.EnhancerA11yService; AL=$L/$L.core.LineA11y; AT=$T/$T.core.TimelineA11yService
sh_() { adb shell "$@" 2>/dev/null | tr -d '\r'; }
ok()  { PASS=$((PASS+1)); echo "✅ $1"; }
bad() { FAIL=$((FAIL+1)); echo "❌ $1"; }
want() { if [ "$2" = "$3" ]; then ok "$1"; else bad "$1（要 $3，結果 $2）"; fi; }
list() { sh_ settings get secure enabled_accessibility_services; }
has() { list | grep -q "$1/" && echo on || echo off; }
stopped() { sh_ dumpsys package $1 | grep -oE 'stopped=(true|false)' | head -1 | cut -d= -f2; }
alive() { [ -n "$(sh_ pidof $1)" ] && echo yes || echo no; }
tick() { adb shell "am broadcast -n $1/tw.local.blackbox.Guard\\\$Tick" >/dev/null 2>&1; }
log_() { sh_ cat /data/data/$1/files/blackbox.log; }
until_() { local n=$1; shift; for i in $(seq 1 $n); do [ "$($1 $2)" = "$3" ] && break; sleep 1; done; }   # 等最多 n 秒
root() { adb root >/dev/null 2>&1; sleep 3; adb wait-for-device; }
boot() { adb reboot; sleep 8; adb wait-for-device; until [ "$(sh_ getprop sys.boot_completed)" = 1 ]; do sleep 2; done; root; adb shell input keyevent 82; }

root; echo "Android $(sh_ getprop ro.build.version.release)"
for a in enhancer lineai timeline; do adb install -r -g $a.apk | tail -1; done
for p in $E $L $T; do adb shell appops set $p ACCESS_RESTRICTED_SETTINGS allow; adb shell pm grant $p android.permission.WRITE_SECURE_SETTINGS; adb shell monkey -p $p -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 4; done
adb shell settings put secure enabled_accessibility_services $AE:$AL:$AT; adb shell settings put secure accessibility_enabled 1; sleep 5
echo "== 0. 打開自動恢復"
for p in $E $L $T; do sh_ content call --uri content://$p.blackbox --method guard_on; done; sleep 2
echo "鬧鐘："; sh_ dumpsys alarm | grep -A3 'blackbox.Guard' | grep -E 'type=|flags|Guard' | head -8

echo "== 1. 只關無障礙（App 還活著）"
adb shell settings put secure enabled_accessibility_services $AE:$AT; sleep 1; want "無障礙確實被關" $(has $L) off
until_ 15 has $L on; want "LINE AI 自己把無障礙打開" $(has $L) on

echo "== 2. 強制停止 LINE AI"
adb shell am force-stop $L
echo "   停止後：stopped=$(stopped $L) 無障礙=$(has $L) 執行中=$(alive $L)"
want "強制停止後進入停止狀態" $(stopped $L) true
tick $E; until_ 25 stopped $L false; until_ 10 has $L on; sleep 3
want "百寶箱把它叫醒" $(stopped $L) false; want "無障礙回來了" $(has $L) on; want "程式有在跑" $(alive $L) yes

echo "== 2b. 沒有無障礙可救時，只靠互相叫醒"
adb shell settings put secure enabled_accessibility_services $AE:$AT; adb shell pm revoke $E android.permission.WRITE_SECURE_SETTINGS; adb shell pm revoke $T android.permission.WRITE_SECURE_SETTINGS
adb shell am force-stop $L; sleep 1; tick $T; until_ 25 stopped $L false
want "時間軸助手把 LINE AI 叫醒" $(stopped $L) false; until_ 20 has $L on; want "LINE AI 醒來後自己打開無障礙" $(has $L) on
adb shell pm grant $E android.permission.WRITE_SECURE_SETTINGS; adb shell pm grant $T android.permission.WRITE_SECURE_SETTINGS

echo "== 6. 嚴格模式／一鍵隱身期間要暫停"
adb shell "pm enable $E/tw.local.blackbox.Guard\\\$Pause" >/dev/null; adb shell settings put secure enabled_accessibility_services $AE; tick $L; tick $T; sleep 10
want "暫停時不打開 LINE AI" $(has $L) off
adb shell "pm default-state $E/tw.local.blackbox.Guard\\\$Pause" >/dev/null; tick $L; tick $T; until_ 15 has $L on; until_ 15 has $T on
want "解除後恢復 LINE AI" $(has $L) on; want "解除後恢復時間軸" $(has $T) on

echo "== 3. 一般重開機"
adb shell am force-stop $L; adb shell settings put secure enabled_accessibility_services $AE:$AT
sleep 20; boot; until_ 90 stopped $L false; until_ 30 has $L on; sleep 5
want "開機後百寶箱／時間軸自動叫醒 LINE AI" $(stopped $L) false
for p in $E $L $T; do want "$p 無障礙開著" $(has $p) on; want "$p 授權重開機後還在" "$(sh_ dumpsys package $p | grep -c 'WRITE_SECURE_SETTINGS: granted=true')" 1; done

echo "== 4. 三支同時被強制停止（最糟情況）"
for p in $E $L $T; do adb shell am force-stop $p; done; sleep 3
echo "   停止狀態：$(stopped $E) $(stopped $L) $(stopped $T)  無障礙清單：$(list)"
adb shell monkey -p $E -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 4; tick $E
until_ 40 stopped $L false; until_ 40 stopped $T false; until_ 20 has $E on; sleep 4
want "手動點開百寶箱後，LINE AI 回來" $(stopped $L) false; want "時間軸助手回來" $(stopped $T) false
for p in $E $L $T; do want "$p 無障礙回來" $(has $p) on; done

echo "== 5. 使用者關掉自動恢復，就不可以硬叫醒"
sleep 3; sh_ content call --uri content://$L.blackbox --method guard_off >/dev/null; sleep 1; adb shell am force-stop $L; sleep 1; tick $E; tick $T; sleep 12
want "LINE AI 保持停止" $(stopped $L) true; want "無障礙保持關閉" $(has $L) off
adb shell monkey -p $L -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 4
adb shell settings put secure enabled_accessibility_services $AE:$AL:$AT; sleep 2; sh_ content call --uri content://$L.blackbox --method guard_on >/dev/null

echo "== 7. 沒授權時要跳通知"
adb shell pm revoke $T android.permission.WRITE_SECURE_SETTINGS; adb shell pm revoke $E android.permission.WRITE_SECURE_SETTINGS; adb shell pm revoke $L android.permission.WRITE_SECURE_SETTINGS; sleep 2
adb shell monkey -p $T -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 3
adb shell settings put secure enabled_accessibility_services $AE:$AL; sleep 7
want "時間軸助手有跳提醒" "$(sh_ dumpsys notification --noredact | grep -c '停止運作了' | awk '{print ($1>0)?"yes":"no"}')" yes

echo "== 8. 別的 App（一般權限）不能偷開關自動恢復"; sh_ su 10999 content call --uri content://$L.blackbox --method guard_off | head -2; want "LINE AI 自動恢復還開著" "$(sh_ dumpsys package $L | grep -A30 'enabledComponents' | grep -c 'Guard\$Tick' | awk '{print ($1>0)?"yes":"no"}')" yes

echo "== 9. 即時守護：不觸發定時檢查，看幾秒救回來"
for p in $E $L $T; do adb shell pm grant $p android.permission.WRITE_SECURE_SETTINGS; done; sleep 2
adb shell am start -n $E/$E.ui.MainActivity >/dev/null; adb shell settings put secure enabled_accessibility_services $AE:$AL:$AT; sleep 8; tick $E; tick $T; sleep 6
want "百寶箱常駐守護有在跑" "$(sh_ dumpsys activity services $E | grep -c 'isForeground=true' | awk '{print ($1>0)?"yes":"no"}')" yes
for x in $L $T; do
  sleep 12; adb shell input keyevent 3; adb shell am force-stop $x; t0=$(date +%s); want "$x 確實被停" $(stopped $x) true
  until_ 40 stopped $x false; until_ 20 has $x on; echo "   ⏱ $x 約 $(( $(date +%s)-t0 )) 秒救回來"
  want "$x 即時被叫醒" $(stopped $x) false; want "$x 無障礙回來" $(has $x) on
done
echo "-- 兩支同時被清掉"; sleep 12; adb shell "am force-stop $L; am force-stop $T"; t0=$(date +%s)
until_ 40 stopped $L false; until_ 40 stopped $T false; until_ 20 has $L on; until_ 20 has $T on; echo "   ⏱ 約 $(( $(date +%s)-t0 )) 秒"
want "LINE AI 回來" $(stopped $L)$(has $L) falseon; want "時間軸回來" $(stopped $T)$(has $T) falseon

echo "== 10. 從多工畫面隱藏"
ex() { local f; f=$(sh_ dumpsys activity activities | grep -oE "flg=0x[0-9a-f]+ cmp=$1/" | head -1 | grep -oE '0x[0-9a-f]+'); [ -n "$f" ] && [ $(( f & 0x800000 )) != 0 ] && echo yes || echo no; }
adb shell am start -n $E/$E.ui.MainActivity >/dev/null; sleep 4; want "本來有顯示" $(ex $E) no
sh_ content call --uri content://$E.blackbox --method hide_on; sleep 2; want "隱藏後多工畫面看不到" $(ex $E) yes
sh_ content call --uri content://$E.blackbox --method hide_off; sleep 2; want "恢復顯示" $(ex $E) no

echo "== 11. 系統一直關無障礙，要先停手"
sleep 125   # 讓前面的次數歸零
for i in 1 2 3 4 5; do until_ 12 has $L on; adb shell settings put secure enabled_accessibility_services $AE:$AT; sleep 1; done
sleep 12; want "停手，不再硬開" $(has $L) off; want "黑盒子有寫原因" "$(log_ $L | grep -c '先暫停 9 分鐘' | awk '{print ($1>0)?"yes":"no"}')" yes
adb shell settings put secure enabled_accessibility_services $AE:$AL:$AT; sleep 3

echo "== 畫面"
shot() { adb exec-out screencap -p > emu-out/$1.png; echo "── 畫面 $1"; adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; sh_ cat /sdcard/u.xml | grep -oE 'text="[^"]+"[^>]*bounds="[^"]+"' | sed -E 's/text="([^"]+)".*bounds="([^"]+)"/   \2 \1/' | cut -c1-170; }
adb shell cmd uimode night no; adb shell "am start -n $L/tw.local.blackbox.BlackBox\\\$Screen" >/dev/null; sleep 4; shot blackbox-lineai
adb shell input swipe 500 1800 500 500 300; sleep 2; shot blackbox-lineai-2
adb shell cmd uimode night yes; sleep 3; adb shell "am start -n $T/tw.local.blackbox.BlackBox\\\$Screen" >/dev/null; sleep 4; shot blackbox-timeline-dark
adb shell cmd uimode night no; adb shell am start -n $E/$E.ui.MainActivity >/dev/null; sleep 4; shot enhancer
for p in $E $L $T; do echo "──── $p 的黑盒子"; log_ $p | while IFS=$'\t' read -r t k m; do echo "$(date -d @$((t/1000)) '+%H:%M:%S') [$k] $m"; done; done | tee emu-out/logs.txt
sh_ logcat -d -b crash > emu-out/crash.txt; grep -E "FATAL|tw.local" emu-out/crash.txt | head
echo "結果：$PASS 過、$FAIL 沒過"; [ $FAIL = 0 ]
