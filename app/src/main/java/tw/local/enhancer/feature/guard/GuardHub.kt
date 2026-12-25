package tw.local.enhancer.feature.guard

import android.content.Context
import tw.local.blackbox.Guard
import tw.local.enhancer.core.Apps
import tw.local.enhancer.core.Shell
import tw.local.enhancer.feature.linefix.LineFix
import tw.local.enhancer.feature.sys.SysTools

/**
 * 守護中心：用 Shizuku 一次把 Steve 自製 App 的授權、省電白名單、自動恢復全部設好。
 * 授權「寫入安全設定」給一次就好，之後重開機、Shizuku 沒開也照樣能自動恢復。
 */
object GuardHub {
    data class Item(val pkg: String, val name: String, val module: Boolean, val on: Boolean, val granted: Boolean, val stopped: Boolean) {
        val ok get() = if (module) on && granted && !stopped else !stopped
        fun text(): String = when {
            stopped -> "✗ $name：被強制停止了，請點開一次"
            module && !on -> "✗ $name：自動恢復沒開"
            module && !granted -> "△ $name：自動恢復開著，但還沒授權"
            module -> "✓ $name：自動恢復開著"
            pkgIsForeign(pkg) -> "・$name：由百寶箱幫忙顧無障礙"
            else -> "△ $name：版本太舊，更新後才有自動恢復"
        }
    }

    private fun pkgIsForeign(p: String) = p in Guard.FOREIGN

    fun list(ctx: Context): List<Item> = (Guard.FAMILY + Guard.FOREIGN).filter { Apps.installed(ctx, it) }.map { p ->
        Item(p, Apps.label(ctx, p), Guard.moduleIn(ctx, p), Guard.enabledIn(ctx, p), Guard.canWrite(ctx, p), Guard.isStopped(ctx, p))
    }

    /** 一次把有模組的 App 都從多工畫面隱藏或恢復顯示。需要 Shizuku。 */
    fun hideAll(ctx: Context, on: Boolean): String {
        val lines = list(ctx).map { i ->
            if (!i.module) return@map "・${i.name}：這個版本不支援"
            if (i.pkg == ctx.packageName) { Guard.setHidden(ctx, on); return@map "✓ ${i.name}" }
            val r = Shell.exec("content call --uri content://${i.pkg}.blackbox --method ${if (on) "hide_on" else "hide_off"}")
            if ("hidden=$on" in r.toString()) "✓ ${i.name}" else "✗ ${i.name}：沒成功，請先更新這支 App"
        }
        return lines.joinToString("\n") + if (on) "\n\n隱藏後多工畫面看不到這些 App，要從桌面圖示打開。這是避免被順手滑掉，手機的「一鍵清理」還是可能關掉它們。" else ""
    }

    /** 背景執行緒呼叫，需要 Shizuku。回傳白話結果。 */
    fun setup(ctx: Context): String {
        val log = StringBuilder()
        for (i in list(ctx)) {
            val q = Shell.q(i.pkg)
            val bad = mutableListOf<String>()
            Shell.exec("appops set $q ACCESS_RESTRICTED_SETTINGS allow")
            if (!SysTools.applyKeepalive(i.pkg)) bad += "省電白名單"
            if (LineFix.brand() == LineFix.Brand.XIAOMI) Shell.exec("cmd appops set $q 10008 allow")  // 小米的「自啟動」，不支援的版本會自己略過
            if (i.module) {
                val g = Shell.exec("pm grant $q android.permission.WRITE_SECURE_SETTINGS")
                if (!Guard.canWrite(ctx, i.pkg)) bad += "授權（" + g.toString().lines().first().take(80) + "）"
                if (i.pkg == ctx.packageName) Guard.set(ctx, true)
                else Shell.exec("content call --uri content://${i.pkg}.blackbox --method guard_on")
                if (!Guard.enabledIn(ctx, i.pkg)) bad += "打開自動恢復"
            }
            log.append(if (bad.isEmpty()) "✓ " else "✗ ").append(i.name)
            if (bad.isNotEmpty()) log.append("：沒成功 → ").append(bad.joinToString("、"))
            log.append('\n')
        }
        if (log.contains("授權（") && LineFix.brand() == LineFix.Brand.XIAOMI)
            log.append("\n小米要先到「開發者選項」打開「USB 偵錯（安全設定）」，需要登入小米帳號和插 SIM 卡，開好後再按一次。")
        log.append("\n最後一步要自己來：到手機設定把這些 App 的「自啟動」打開，並在多工畫面鎖住（或改用下面的「從多工畫面隱藏」，二選一）。")
        return log.toString().trim()
    }
}
