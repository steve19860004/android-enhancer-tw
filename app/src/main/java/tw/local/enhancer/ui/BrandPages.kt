package tw.local.enhancer.ui

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.view.View
import tw.local.enhancer.App
import tw.local.enhancer.core.Apps
import tw.local.enhancer.core.Perms
import tw.local.enhancer.feature.brand.FlipRecorder
import tw.local.enhancer.feature.brand.GestureService
import tw.local.enhancer.feature.brand.Motion
import tw.local.enhancer.feature.brand.PerApp

/** 「廠牌特色」分頁：把別家手機的好功能做成大家都能用的版本 */
class BrandPages(private val act: MainActivity) {
    private val ui get() = act.ui

    fun gestures(root: LinearLayout) = with(ui) {
        card(root, "甩手機手勢（Motorola 特色）") {
            hint("手上拿著工具、戴手套也能用。握緊手機，像切菜一樣快速劈兩下，或手腕快速來回轉兩下。")
            toggle("劈兩下：開關手電筒", GestureService.K_CHOP) { GestureService.sync(act) }
            toggle("轉腕兩下：開相機", GestureService.K_TWIST) { GestureService.sync(act) }
            if (!Perms.a11y(act) && !Perms.overlay(act)) {
                status("從別的畫面開相機，需要懸浮窗權限", false) { Perms.openOverlay(act) }
            }
            text("靈敏度", bold = true)
            seek(GestureService.K_LEVEL, 0, 2, 1, { listOf("容易觸發", "適中", "要用力甩")[it] }) { GestureService.sync(act) }
            button("練習看看", primary = true) { practice() }
            toggle("螢幕關著也能用", GestureService.K_SCREEN_OFF, false,
                "會讓手機一直醒著等手勢，比較耗電。沒打開時，螢幕亮著才有效。") { GestureService.sync(act) }
            text("手電筒忘了關，自動關掉", bold = true)
            radios(GestureService.K_TORCH_MIN, "10", listOf("3" to "3 分鐘", "10" to "10 分鐘", "0" to "不自動關"))
            hint("手機放在口袋或包包裡（感應器被蓋住）不會動作。")
        }
    }

    private fun practice() {
        if (!GestureService.wanted()) { act.toast("請先打開上面任一個手勢"); return }
        GestureService.sync(act)
        val box = ui.vbox().apply { setPadding(ui.dp(24), ui.dp(12), ui.dp(24), 0) }
        with(ui) {
            box.hint("這裡只練習，不會真的開燈或開相機。力道到 100% 才算一下，要連續來回。")
            val power = box.text("還沒偵測到動作", 15f)
            val result = box.text("成功 0 次", 20f, bold = true, color = accent)
            var n = 0
            var last = 0L
            GestureService.practice = { hit, chop, twist ->
                val now = System.currentTimeMillis()
                if (hit != Motion.Hit.NONE) {
                    n++
                    result.text = (if (hit == Motion.Hit.CHOP) "✓ 劈砍" else "✓ 轉腕") + "！成功 $n 次"
                }
                if (now - last > 100) {
                    last = now
                    power.text = "劈砍力道 ${(chop * 100).toInt()}%\n轉腕力道 ${(twist * 100).toInt()}%"
                }
            }
        }
        AlertDialog.Builder(act).setTitle("練習手勢").setView(box).setPositiveButton("完成", null)
            .setOnDismissListener { GestureService.practice = null }.show()
    }

    fun flipRecord(root: LinearLayout) = with(ui) {
        card(root, "翻面錄音（Nothing 特色）") {
            hint("按下待命後，把手機螢幕朝下放在桌上就開始錄，拿起來就停止並存檔。開始時震一下，存好震兩下。")
            val on = FlipRecorder.standby
            text(when {
                FlipRecorder.recordingSince > 0 -> "● 錄音中"
                on -> "● 待命中，螢幕朝下放著就開始錄"
                else -> "○ 還沒待命"
            }, 14.5f, bold = true, color = if (on) okColor else textSub)
            button(if (on) "結束待命" else "開始待命", primary = !on) {
                when {
                    on -> FlipRecorder.stop(act)
                    !FlipRecorder.allowed(act) -> act.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MainActivity.REQ_MIC)
                    else -> FlipRecorder.start(act)
                }
            }
            hint("待命時沒有開麥克風，翻面後才開。也可以把「翻面錄音」加到下拉選單的快捷磁貼。重開機後要自己再按一次待命，這是 Android 的規定。")
            text("錄音前請先告訴對方。", 12.5f, color = badColor)
            val list = vbox()
            addView(list)
            App.bg {
                val items = FlipRecorder.recent(act)
                App.ui {
                    if (items.isNotEmpty()) with(list) {
                        text("最近的錄音", bold = true)
                        for (i in items) button("▶ ${i.name.removeSuffix(".m4a")}（${i.sec / 60} 分 ${i.sec % 60} 秒）") {
                            runCatching {
                                act.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(i.uri, "audio/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                            }.onFailure { act.toast("找不到播放器，請到檔案管理的錄音資料夾打開") }
                        }
                        hint("檔案放在：${FlipRecorder.folderText}")
                    }
                }
            }
        }
    }

    fun perApp(root: LinearLayout) = with(ui) {
        card(root, "每個 App 各自設定（三星特色）") {
            hint("例如看說明書的 App 不關螢幕、開地圖自動調到最亮。離開 App 就恢復，不會改到系統設定。")
            if (!Perms.a11y(act)) status("需要無障礙服務，才知道你開了哪個 App", false) { Perms.openA11y(act) }
            for (r in PerApp.rules()) {
                val what = listOfNotNull(if (r.keepOn) "不關螢幕" else null, if (r.bright > 0) "亮度 ${r.bright}%" else null).joinToString("、")
                button("${Apps.label(act, r.pkg)}：$what") { edit(r) }
            }
            button("＋ 加一個 App", primary = true) {
                AppPicker.show(act, "要設定哪個 App", emptySet(), multi = false) { p ->
                    val pkg = p.first()
                    edit(PerApp.rules().firstOrNull { it.pkg == pkg } ?: PerApp.Rule(pkg, true, -1))
                }
            }
            hint("更新率要看廠牌才能改，這版還沒有。")
        }
    }

    private fun edit(r: PerApp.Rule) {
        val box = ui.vbox().apply { setPadding(ui.dp(24), ui.dp(12), ui.dp(24), 0) }
        val keep = CheckBox(act).apply { text = "不關螢幕"; isChecked = r.keepOn; textSize = 15f }
        box.addView(keep)
        with(ui) { box.text("亮度", bold = true) }
        val g = RadioGroup(act)
        for ((v, label) in listOf(-1 to "不改", 100 to "最亮", 60 to "60%", 30 to "30%", 5 to "很暗（5%）")) {
            g.addView(RadioButton(act).apply { id = View.generateViewId(); text = label; tag = v; isChecked = v == r.bright })
        }
        box.addView(g)
        AlertDialog.Builder(act).setTitle(Apps.label(act, r.pkg)).setView(box)
            .setPositiveButton("儲存") { _, _ ->
                PerApp.put(PerApp.Rule(r.pkg, keep.isChecked, g.findViewById<RadioButton>(g.checkedRadioButtonId)?.tag as? Int ?: -1))
                act.render()
            }
            .setNeutralButton("移除") { _, _ -> PerApp.put(PerApp.Rule(r.pkg, false, -1)); act.render() }
            .setNegativeButton("取消", null).show()
    }
}
