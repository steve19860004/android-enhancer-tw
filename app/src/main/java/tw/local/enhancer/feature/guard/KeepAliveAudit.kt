package tw.local.enhancer.feature.guard

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import tw.local.blackbox.Guard
import tw.local.enhancer.core.Apps
import tw.local.enhancer.core.Perms
import tw.local.enhancer.core.Prefs
import tw.local.enhancer.core.Shell
import tw.local.enhancer.feature.linefix.LineFix
import tw.local.enhancer.feature.sys.SysTools
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * OriginOS 通知保活體檢器：
 * - 一站式紅／黃／綠燈掃描：固定先查「免Root百寶箱自己」與「Google Play 服務」，再查自選常用 App。
 * - 一鍵跳轉深層系統設定：強化 vivo / iQOO（OriginOS）隱藏頁，打不開自動退回應用程式詳情頁。
 * - 手動項目打勾清單：系統不開放 App 讀取的設定（如多工加鎖、睡眠待機最佳化）持久化紀錄。
 */
object KeepAliveAudit {
    const val K_APPS = "ka_audit_apps"
    private const val K_CHECK_PREFIX = "ka_chk_"
    private const val POST_NOTIF = "android.permission.POST_NOTIFICATIONS"

    /** 預設建議納入體檢的常用通訊／推播 App（會自動過濾成手機有裝的） */
    val DEFAULT_TARGETS = listOf(
        LineFix.LINE,
        "com.google.android.gm",
        "com.facebook.katana",
        "com.facebook.orca",
        "com.whatsapp",
        "org.telegram.messenger",
        "com.instagram.android",
    )

    enum class Light(val icon: String) {
        GREEN("🟢"),
        YELLOW("🟡"),
        RED("🔴")
    }

    data class Check(val light: Light, val label: String, val detail: String)

    data class AppReport(
        val pkg: String,
        val name: String,
        val isSelf: Boolean,
        val isGms: Boolean,
        val checks: List<Check>
    ) {
        val worst: Light
            get() = when {
                checks.any { it.light == Light.RED } -> Light.RED
                checks.any { it.light == Light.YELLOW } -> Light.YELLOW
                else -> Light.GREEN
            }
    }

    data class ManualItem(val id: String, val label: String, val tip: String, val action: String)

    val MANUAL_ITEMS = listOf(
        ManualItem(
            "lock_hub",
            "多工畫面鎖定「免Root百寶箱」",
            "上滑進多工 → 百寶箱卡片往下拉或長按點「鎖定」，避免一鍵清理直接砍掉",
            "manual"
        ),
        ManualItem(
            "lock_line",
            "多工畫面鎖定「LINE」",
            "避免一鍵清理把 LINE 移出記憶體",
            "manual"
        ),
        ManualItem(
            "hub_autostart",
            "百寶箱：允許「自啟動」＋「關聯啟動」",
            "OriginOS 必開；沒開的話重開機或被清掉後不會自己復活",
            "hub_auto"
        ),
        ManualItem(
            "hub_battery",
            "百寶箱：電池設為「允許後台高耗電」",
            "設定 → 電池 → 後台耗電管理 → 百寶箱設「允許後台高耗電」",
            "hub_bat"
        ),
        ManualItem(
            "gms_notif",
            "Google Play 服務：開啟通知權限",
            "安全性與隱私 → 更多安全性設定 → 裝置和應用程式通知，確認 Google Play 服務已允許",
            "gms_notif"
        ),
        ManualItem(
            "sleep_opt",
            "關閉「睡眠待機最佳化」／極端省電",
            "夜間漏通知或隔天百寶箱被殺時必查",
            "bat_all"
        )
    )

    fun checked(id: String): Boolean = Prefs.bool(K_CHECK_PREFIX + id, false)
    fun setChecked(id: String, on: Boolean) = Prefs.put(K_CHECK_PREFIX + id, on)
    fun checkedCount(): Int = MANUAL_ITEMS.count { checked(it.id) }

    fun customApps(ctx: Context): Set<String> {
        val saved = Prefs.set(K_APPS)
        return if (saved.isNotEmpty()) saved
        else DEFAULT_TARGETS.filter { Apps.installed(ctx, it) }.toSet()
    }

    fun saveCustomApps(pkgs: Set<String>) {
        Prefs.put(K_APPS, pkgs)
    }

    /** 完整體檢（請在背景執行緒呼叫） */
    fun run(ctx: Context): List<AppReport> {
        val shz = Shell.ready()
        val wl = if (shz) SysTools.whitelist() else emptySet()
        val selfPkg = ctx.packageName
        val targets = buildList {
            add(selfPkg)
            add(LineFix.GMS)
            customApps(ctx).filter { it != selfPkg && it != LineFix.GMS && Apps.installed(ctx, it) }
                .sortedBy { Apps.label(ctx, it) }
                .forEach { add(it) }
        }
        return targets.map { pkg -> inspectApp(ctx, pkg, selfPkg, shz, wl) }
    }

    private fun inspectApp(
        ctx: Context,
        pkg: String,
        selfPkg: String,
        shz: Boolean,
        wl: Set<String>
    ): AppReport {
        val isSelf = pkg == selfPkg
        val isGms = pkg == LineFix.GMS
        val name = if (isSelf) "免Root百寶箱（自己）"
        else if (isGms) "Google Play 服務（FCM 核心）"
        else Apps.label(ctx, pkg)

        val checks = mutableListOf<Check>()
        val st = LineFix.pkgState(ctx, pkg)
        when (st) {
            LineFix.PkgState.MISSING -> {
                checks += Check(Light.RED, "安裝狀態", "未安裝")
                return AppReport(pkg, name, isSelf, isGms, checks)
            }
            LineFix.PkgState.DISABLED -> {
                checks += Check(Light.RED, "安裝狀態", "已被停用（請重新啟用）")
            }
            LineFix.PkgState.OK -> {
                if (Guard.isStopped(ctx, pkg)) {
                    checks += Check(Light.RED, "執行狀態", "被系統強制停止（FLAG_STOPPED），需點開一次")
                } else {
                    checks += Check(Light.GREEN, "執行狀態", "正常（未被強制停止）")
                }
            }
        }

        // 通知權限
        if (isSelf) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            val enabled = nm?.areNotificationsEnabled() ?: true
            checks += if (enabled) Check(Light.GREEN, "通知權限", "已允許")
            else Check(Light.RED, "通知權限", "已關閉（常駐通知會被隱藏，更容易被砍）")
        } else if (Build.VERSION.SDK_INT >= 33) {
            val granted = ctx.packageManager.checkPermission(POST_NOTIF, pkg) == PackageManager.PERMISSION_GRANTED
            checks += if (granted) Check(Light.GREEN, "通知權限", "已允許")
            else Check(Light.RED, "通知權限", "未允許（Android 13+）")
        } else {
            checks += Check(Light.YELLOW, "通知權限", "Android 12 以下無法自動判讀，請點通知設定確認")
        }

        // 電池白名單
        if (isSelf) {
            val pm = ctx.getSystemService(PowerManager::class.java)
            val ignoring = pm?.isIgnoringBatteryOptimizations(pkg) == true
            checks += if (ignoring) Check(Light.GREEN, "電池最佳化白名單", "已加入（不受電池最佳化限制）")
            else Check(Light.RED, "電池最佳化白名單", "未加入（建議立刻加入）")
        } else if (shz) {
            checks += if (pkg in wl) Check(Light.GREEN, "電池最佳化白名單", "已加入")
            else Check(Light.RED, "電池最佳化白名單", "未加入（可用 Shizuku 一鍵補上）")
        } else {
            checks += Check(Light.YELLOW, "電池最佳化白名單", "未連 Shizuku，請點耗電設定手動確認")
        }

        // 背景限制（需 Shizuku）
        if (shz) {
            val restricted = SysTools.bgRestricted(pkg)
            checks += if (!restricted) Check(Light.GREEN, "系統背景限制", "允許背景執行")
            else Check(Light.RED, "系統背景限制", "已被限制背景執行")
        } else if (!isSelf) {
            checks += Check(Light.YELLOW, "系統背景限制", "未連 Shizuku，無法自動讀取")
        }

        // 百寶箱自己專屬體檢
        if (isSelf) {
            val guardOn = Guard.enabled(ctx)
            val canWrite = Guard.canWrite(ctx)
            val dutyWanted = GuardService.wanted(ctx)
            val dutyAlive = GuardService.running
            checks += when {
                guardOn && canWrite -> Check(Light.GREEN, "自動恢復＆授權", "已開啟且有 WRITE_SECURE_SETTINGS")
                guardOn && !canWrite -> Check(Light.YELLOW, "自動恢復＆授權", "已開啟，但缺 WRITE_SECURE_SETTINGS（請到守護中心授權）")
                else -> Check(Light.RED, "自動恢復＆授權", "未開啟（建議到守護中心打開）")
            }
            checks += when {
                dutyAlive -> Check(Light.GREEN, "常駐守護服務", "值班中（本行程存活）")
                dutyWanted -> Check(Light.YELLOW, "常駐守護服務", "已啟用但目前尚未掛上，重開 App 後會再啟動")
                else -> Check(Light.RED, "常駐守護服務", "關閉中（建議開啟以降低被殺機率）")
            }
            val hiPrio = Perms.a11y(ctx) || Perms.listener(ctx)
            checks += if (hiPrio) {
                val ways = buildList {
                    if (Perms.a11y(ctx)) add("無障礙")
                    if (Perms.listener(ctx)) add("通知讀取")
                }.joinToString("＋")
                Check(Light.GREEN, "高優先權通道", "已綁定（$ways），OriginOS 較不易清掉")
            } else {
                Check(Light.YELLOW, "高優先權通道", "未開無障礙或通知讀取（只有普通前景服務，較容易被系統清）")
            }
        }

        return AppReport(pkg, name, isSelf, isGms, checks)
    }

    /** 產生可一鍵複製貼給 AI／論壇的診斷報告 */
    fun reportText(ctx: Context, reports: List<AppReport>): String = buildString {
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.TAIWAN).format(Date())
        append("【OriginOS 通知保活體檢報告】$ts\n")
        append("機型：${Build.MANUFACTURER} ${Build.MODEL}（${LineFix.brand().label}／Android ${Build.VERSION.RELEASE}）\n")
        append("Shizuku：${if (Shell.ready()) "已連線" else "未連線"}\n")
        append("百寶箱存活：${GuardService.survivalSummary()}\n")
        append("手動清單：${checkedCount()}/${MANUAL_ITEMS.size} 已打勾\n\n")
        for (r in reports) {
            append("${r.worst.icon} ${r.name}（${r.pkg}）\n")
            for (c in r.checks) {
                append("  ${c.light.icon} ${c.label}：${c.detail}\n")
            }
        }
        append("\n手動確認項目：\n")
        for (m in MANUAL_ITEMS) {
            append("  ${if (checked(m.id)) "☑" else "☐"} ${m.label}\n")
        }
    }.trim()

    // ────────────────── OriginOS 深層設定頁捷徑 ──────────────────

    private fun comp(pkg: String, cls: String) = Intent().setComponent(ComponentName(pkg, cls))

    fun appDetails(pkg: String) =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))

    fun notifIntents(pkg: String): List<Intent> = listOf(
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg),
        appDetails(pkg)
    )

    fun autostartIntents(pkg: String): List<Intent> = when (LineFix.brand()) {
        LineFix.Brand.VIVO -> listOf(
            comp("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
            comp("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
            comp("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
            comp("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.PurviewTabActivity"),
            appDetails(pkg)
        )
        else -> LineFix.autostartIntents().dropLast(1) + appDetails(pkg)
    }

    fun batteryIntents(ctx: Context, pkg: String): List<Intent> = when (LineFix.brand()) {
        LineFix.Brand.VIVO -> listOf(
            comp("com.vivo.abe", "com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity"),
            comp("com.iqoo.powersaving", "com.iqoo.powersaving.PowerSavingManagerActivity"),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            appDetails(pkg)
        )
        else -> LineFix.batteryIntents(ctx, pkg) + Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    }

    fun batteryOverviewIntents(): List<Intent> = when (LineFix.brand()) {
        LineFix.Brand.VIVO -> listOf(
            comp("com.vivo.abe", "com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity"),
            comp("com.iqoo.powersaving", "com.iqoo.powersaving.PowerSavingManagerActivity"),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)
        )
        else -> listOf(
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)
        )
    }

    fun requestIgnoreBatteryOpt(ctx: Context) {
        val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { ctx.startActivity(i); true }.getOrDefault(false)) return
        LineFix.openFirst(ctx, batteryIntents(ctx, ctx.packageName))
    }

    fun gmsNotifIntents(): List<Intent> = listOf(
        Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"),
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, LineFix.GMS),
        appDetails(LineFix.GMS)
    )
}
