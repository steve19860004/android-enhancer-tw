package tw.local.enhancer.feature.linefix

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import tw.local.enhancer.core.Apps
import tw.local.enhancer.core.Shell
import tw.local.enhancer.feature.sys.SysTools

/**
 * LINE 通知延遲修復（陸版手機）。
 * 原因：LINE 推播走 Google FCM（Google Play 服務），陸版省電會把 Google Play 服務和 LINE 一起凍結，
 * 推播長連線斷掉，就變成要打開 LINE 訊息才一次跳出來。
 * 這裡做：狀態檢查（免 Shizuku 能查的先查）、Shizuku 一鍵套用、各廠牌設定頁捷徑。
 */
object LineFix {
    const val LINE = "jp.naver.line.android"
    const val GMS = "com.google.android.gms"     // Google Play 服務（FCM 核心）
    const val GSF = "com.google.android.gsf"     // Google 服務框架
    val CORE = listOf(LINE, GMS, GSF)

    const val GUIDE_URL = "https://steve19860004.github.io/timeline-macrodroid-guide/toolbox.html#line-notify"
    private const val POST_NOTIF = "android.permission.POST_NOTIFICATIONS"

    enum class Brand(val label: String) { XIAOMI("小米／紅米"), VIVO("vivo／iQOO"), OPPO("OPPO／realme／一加"), OTHER("其他") }

    fun brand(): Brand {
        val m = (Build.MANUFACTURER + " " + Build.BRAND).lowercase()
        return when {
            listOf("xiaomi", "redmi", "poco").any { it in m } -> Brand.XIAOMI
            listOf("vivo", "iqoo").any { it in m } -> Brand.VIVO
            listOf("oppo", "realme", "oneplus").any { it in m } -> Brand.OPPO
            else -> Brand.OTHER
        }
    }

    enum class PkgState { MISSING, DISABLED, OK }

    fun pkgState(ctx: Context, pkg: String): PkgState {
        @Suppress("DEPRECATION")
        val ai = runCatching {
            ctx.packageManager.getApplicationInfo(pkg, PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES)
        }.getOrNull() ?: return PkgState.MISSING
        if ((ai.flags and ApplicationInfo.FLAG_INSTALLED) == 0) return PkgState.MISSING
        return if (ai.enabled) PkgState.OK else PkgState.DISABLED
    }

    fun lineInstalled(ctx: Context) = pkgState(ctx, LINE) != PkgState.MISSING

    /** LINE 通知權限（Android 13+ 才有這個權限，免 Shizuku 可查）；null = 無法判斷 */
    fun lineNotifAllowed(ctx: Context): Boolean? {
        if (Build.VERSION.SDK_INT < 33 || !lineInstalled(ctx)) return null
        return ctx.packageManager.checkPermission(POST_NOTIF, LINE) == PackageManager.PERMISSION_GRANTED
    }

    data class Status(val text: String, val problems: Int)

    /** 狀態檢查（要在背景執行緒呼叫，有 Shizuku 時會跑指令） */
    fun status(ctx: Context): Status {
        val sb = StringBuilder()
        var bad = 0
        fun line(ok: Boolean?, label: String, okText: String, badText: String) {
            when (ok) {
                true -> sb.append("✓ ").append(label).append("：").append(okText)
                false -> { bad++; sb.append("✗ ").append(label).append("：").append(badText) }
                null -> sb.append("・ ").append(label).append("：").append(badText)
            }
            sb.append('\n')
        }
        sb.append("機型：").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
            .append("（").append(brand().label).append("）\n")

        line(lineInstalled(ctx), "LINE", "已安裝", "沒安裝")
        for ((pkg, name) in listOf(GMS to "Google Play 服務", GSF to "Google 服務框架")) {
            when (pkgState(ctx, pkg)) {
                PkgState.OK -> line(true, name, "正常", "")
                PkgState.DISABLED -> line(false, name, "", "被停用（陸版「Google 基礎服務」沒開）→ 看①")
                PkgState.MISSING -> line(false, name, "", "沒安裝 → 先裝 Google 服務，LINE 才收得到推播")
            }
        }
        when (val n = lineNotifAllowed(ctx)) {
            null -> line(null, "LINE 通知權限", "", if (Build.VERSION.SDK_INT < 33) "Android 12 以下無法自動檢查，請按③確認" else "—")
            else -> line(n, "LINE 通知權限", "已允許", "被關掉 → 看③")
        }

        if (Shell.ready()) {
            val wl = SysTools.whitelist()
            line(LINE in wl, "LINE 電池白名單", "已加入", "沒加入 → 按②一鍵修")
            line(GMS in wl, "Google Play 服務 電池白名單", "已加入", "沒加入 → 按②一鍵修")
            if (lineInstalled(ctx)) line(!SysTools.bgRestricted(LINE), "LINE 背景執行", "允許", "被限制 → 按②一鍵修")
        } else {
            sb.append("・ 電池白名單／背景執行：要 Shizuku 才能檢查（沒有也沒關係，照④⑤手動設）\n")
        }
        sb.append("・ 自啟動、多工鎖定：系統不給讀，請照④⑥手動確認")
        return Status(sb.toString(), bad)
    }

    /** Shizuku 一鍵：啟用 Google 服務 → LINE＋Google 服務加保活（白名單／背景／通知／standby），重開機自動重套 */
    fun fixAll(ctx: Context): String {
        val log = StringBuilder()
        fun mark(ok: Boolean, s: String) { log.append(if (ok) "✓ " else "✗ ").append(s).append('\n') }

        for ((pkg, name) in listOf(GMS to "Google Play 服務", GSF to "Google 服務框架")) {
            if (pkgState(ctx, pkg) == PkgState.DISABLED) {
                Shell.exec("pm enable ${Shell.q(pkg)}")
                mark(pkgState(ctx, pkg) == PkgState.OK, "重新啟用 $name")
            }
        }
        val targets = CORE.filter { pkgState(ctx, it) != PkgState.MISSING }
        for (p in targets) {
            SysTools.enableKeepalive(p, true)
            Shell.exec("cmd appops set ${Shell.q(p)} WAKE_LOCK allow")
        }
        val wl = SysTools.whitelist()
        for (p in targets) mark(p in wl, "${Apps.label(ctx, p)}：電池白名單＋允許背景＋開通知權限")
        if (!lineInstalled(ctx)) mark(false, "沒找到 LINE（請先安裝）")
        log.append("\n重開機後會自動重套（Shizuku 要開著）。\n")
        log.append("還要手動做：④ 自啟動、⑥ 多工畫面鎖定 LINE。\n做完可按⑦測試推播。")
        return log.toString()
    }

    // ---------------- 開設定頁 ----------------

    private fun comp(pkg: String, cls: String) = Intent().setComponent(ComponentName(pkg, cls))

    fun appDetails(pkg: String) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))

    fun notifSettings(pkg: String) = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg)

    /** 各廠牌「自啟動管理」頁（找不到就退回 LINE 的應用程式資訊） */
    fun autostartIntents(): List<Intent> = when (brand()) {
        Brand.XIAOMI -> listOf(
            comp("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")
        )
        Brand.VIVO -> listOf(
            comp("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
            comp("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
            comp("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity")
        )
        Brand.OPPO -> listOf(
            comp("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            comp("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
            comp("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity")
        )
        Brand.OTHER -> emptyList<Intent>()
    } + appDetails(LINE)

    /** 各廠牌「耗電／省電策略」頁（找不到就退回該 App 的應用程式資訊） */
    fun batteryIntents(ctx: Context, pkg: String): List<Intent> = when (brand()) {
        Brand.XIAOMI -> listOf(
            comp("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity")
                .putExtra("package_name", pkg).putExtra("package_label", Apps.label(ctx, pkg))
        )
        else -> emptyList<Intent>()
    } + appDetails(pkg)

    /** 撥號畫面帶入 FCM 診斷碼 */
    fun fcmTestIntent() = Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode("*#*#426#*#*")))

    /** 依序嘗試開啟，回傳成功開啟的是第幾個（-1 = 全失敗） */
    fun openFirst(ctx: Context, intents: List<Intent>): Int {
        intents.forEachIndexed { i, intent ->
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { ctx.startActivity(intent); true }.getOrDefault(false)) return i
        }
        return -1
    }

    fun shareText(): String =
        "【陸版手機 LINE 通知延遲 修法（免 Root）】\n" +
            "原因：LINE 通知走 Google 推播（FCM），陸版省電會把 Google Play 服務和 LINE 一起凍結，要打開 LINE 訊息才一次跳出來。\n\n" +
            "1. 開啟「Google 基礎服務」（設定裡搜尋 Google）\n" +
            "2. LINE 和 Google Play 服務：自啟動允許、耗電設無限制、通知全開\n" +
            "3. 多工畫面把 LINE 往下拉鎖定\n" +
            "4. 撥號輸入 *#*#426#*#* 看 FCM 是不是 Connected\n\n" +
            "懶得一個個找設定：用「免Root百寶箱」→ 通訊 → LINE 通知延遲修復，一頁帶你做完（有 Shizuku 可一鍵）\n" +
            GUIDE_URL
}
