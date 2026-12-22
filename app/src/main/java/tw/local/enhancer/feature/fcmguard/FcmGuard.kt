package tw.local.enhancer.feature.fcmguard

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.database.ContentObserver
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import tw.local.enhancer.App
import tw.local.enhancer.core.Prefs
import tw.local.enhancer.core.Shell
import tw.local.enhancer.feature.linefix.LineFix
import tw.local.enhancer.feature.sys.SysTools
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 推播守護（免 root）：定時檢查 Google Play 服務，並請它送一次推播心跳。
 *  - 免 Shizuku：喚醒 Play 服務＋心跳廣播（非公開介面，效果依 Play 服務版本而定）
 *  - Shizuku：小米補回「不限制名單」、解除「已停止」狀態、重套電池白名單
 * 刻意不做 force-stop：部分陸版機重啟 Play 服務會弄壞 LINE 通知。
 */
object FcmGuard {
    const val K_ON = "fcm_guard_on"
    const val K_MIN = "fcm_guard_min"
    private const val K_LOG = "rt_fcm_log"
    private const val K_SHZ = "rt_fcm_shz"          // 這支手機用過 Shizuku，背景執行時才等它連線
    private const val GMS = LineFix.GMS
    private const val MILLET = "MILLET_NO_RESTRICT_APP"
    private const val REQ = 61

    private val ACTIONS = listOf(
        "com.google.android.intent.action.GCM_RECONNECT",
        "com.google.android.intent.action.MCS_HEARTBEAT",
        "com.google.android.intent.action.GTALK_HEARTBEAT"
    )

    fun enabled() = Prefs.bool(K_ON)
    fun log() = Prefs.str(K_LOG)

    // ---------------- 排程 ----------------

    private fun pi(ctx: Context, flags: Int): PendingIntent? =
        PendingIntent.getBroadcast(ctx, REQ, Intent(ctx, Tick::class.java), flags or PendingIntent.FLAG_IMMUTABLE)

    fun schedule(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val p = pi(ctx, PendingIntent.FLAG_UPDATE_CURRENT) ?: return
        if (!enabled()) { am.cancel(p); p.cancel(); return }
        val min = Prefs.str(K_MIN, "30").toLongOrNull() ?: 30L
        am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + min * 60_000, p)
    }

    /** App 啟動時：排程不見了（例如被強制停止過）就補回來，並監看小米名單 */
    fun onAppStart(ctx: Context) {
        if (enabled() && pi(ctx, PendingIntent.FLAG_NO_CREATE) == null) schedule(ctx)
        if (LineFix.brand() == LineFix.Brand.XIAOMI) runCatching {
            ctx.contentResolver.registerContentObserver(Settings.System.getUriFor(MILLET), false, observer)
        }
    }

    @Volatile private var lastRepair = 0L
    private val observer = object : ContentObserver(App.main) {
        override fun onChange(selfChange: Boolean) {
            // 最多每 60 秒補一次，避免跟系統互相改來改去
            if (!enabled() || SystemClock.elapsedRealtime() - lastRepair < 60_000) return
            lastRepair = SystemClock.elapsedRealtime()
            App.ui(1500) {
                App.bg { if (Shell.ready() && fixMillet() == Fix.FIXED) { kick(App.app); note("小米名單被改掉，已補回 Play 服務") } }
            }
        }
    }

    class Tick : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val pending = goAsync()
            Thread {
                try {
                    if (enabled()) {
                        // App 剛被鬧鐘叫醒時 Shizuku 要一點時間才連上
                        var waited = 0
                        while (Prefs.bool(K_SHZ) && !Shell.ready() && waited < 6000) { Thread.sleep(500); waited += 500 }
                        guard(ctx.applicationContext, "定時")
                    }
                } catch (e: Throwable) {
                    note("定時：執行失敗 ${e.javaClass.simpleName}")
                } finally {
                    schedule(ctx)
                    pending.finish()
                }
            }.start()
        }
    }

    // ---------------- 主流程（背景執行緒） ----------------

    @Synchronized
    fun guard(ctx: Context, from: String): String {
        if (LineFix.pkgState(ctx, GMS) != LineFix.PkgState.OK) return "Play 服務沒安裝或被停用".also { note("$from：$it") }
        val done = mutableListOf<String>()
        val shz = Shell.ready()
        val wasStopped = stopped(ctx)
        if (shz) {
            Prefs.put(K_SHZ, true)
            if (wasStopped) Shell.exec("cmd package unstop --user current $GMS")
            when (fixMillet()) {
                Fix.FIXED -> done += "已補回小米不限制名單"
                Fix.FAILED -> done += "小米名單寫入失敗"
                else -> {}
            }
            if (GMS !in SysTools.whitelist()) {
                SysTools.setWhitelist(GMS, true)
                done += if (GMS in SysTools.whitelist()) "已補回電池白名單" else "電池白名單寫入失敗"
            }
        }
        kick(ctx)
        if (wasStopped) done += if (stopped(ctx)) "Play 服務被系統停止，這次沒救回來" else "Play 服務被系統停止，已救回"
        done += "已送出心跳"
        if (!shz) done += "免 Shizuku"
        return done.joinToString("、").also { note("$from：$it") }
    }

    private fun stopped(ctx: Context) = runCatching {
        ctx.packageManager.getApplicationInfo(GMS, 0).flags and ApplicationInfo.FLAG_STOPPED != 0
    }.getOrDefault(false)

    /** 先碰一下 Play 服務公開的 provider 讓系統把它解凍，再請它重連／送心跳 */
    private fun kick(ctx: Context) {
        runCatching {
            ctx.contentResolver.acquireUnstableContentProviderClient("com.google.android.gms.chimera")?.use {
                it.query(Uri.parse("content://com.google.android.gms.chimera"), null, null, null, null)?.close()
            }
        }
        Thread.sleep(2000)
        for (a in ACTIONS) runCatching {
            ctx.sendBroadcast(Intent(a).setPackage(GMS).addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES))
        }
    }

    // ---------------- 小米「不限制名單」 ----------------

    enum class Fix { NA, OK, FIXED, FAILED }

    /** null = 不是小米、沒有這個名單或讀不到（這時絕不寫入，以免清掉原本的內容） */
    private fun millet(): List<String>? {
        if (LineFix.brand() != LineFix.Brand.XIAOMI) return null
        val r = Shell.exec("settings get system $MILLET")
        if (!r.ok || r.err.isNotBlank() || r.out == "null") return null
        return r.out.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun fixMillet(): Fix {
        val cur = millet() ?: return Fix.NA
        if (GMS in cur) return Fix.OK
        Shell.exec("settings put system $MILLET ${Shell.q((cur + GMS).joinToString(","))}")
        return if (millet()?.contains(GMS) == true) Fix.FIXED else Fix.FAILED
    }

    // ---------------- 狀態 ----------------

    /** 推播連線（埠 5228～5230 = 十六進位 146C～146E，01 = 已建立）；null = 讀不到 */
    private fun connected(): Boolean? {
        val r = Shell.exec("cat /proc/net/tcp /proc/net/tcp6")
        if (!r.out.contains("local_address")) return null
        return Regex(":146[CDE] 01 ", RegexOption.IGNORE_CASE).containsMatchIn(r.out)
    }

    fun status(ctx: Context): String = buildString {
        append(if (stopped(ctx)) "✗ Play 服務：被系統停止" else "✓ Play 服務：沒有被停止")
        if (!Shell.ready()) {
            append("\n・ Shizuku 沒連上：只做心跳，不能補名單、也看不到連線")
            return@buildString
        }
        append(if (GMS in SysTools.whitelist()) "\n✓ 電池白名單：已加入" else "\n✗ 電池白名單：沒加入")
        if (LineFix.brand() == LineFix.Brand.XIAOMI) append(when (millet()?.contains(GMS)) {
            true -> "\n✓ 小米不限制名單：有 Play 服務"
            false -> "\n✗ 小米不限制名單：沒有 Play 服務"
            null -> "\n・ 小米不限制名單：這個系統版本讀不到"
        })
        append(when (connected()) {
            true -> "\n✓ 推播連線：已連上"
            false -> "\n・ 推播連線：沒看到（用 VPN 或走其他埠也會這樣，請用推播診斷確認）"
            null -> "\n・ 推播連線：這支手機讀不到，請用推播診斷確認"
        })
    }

    @Synchronized
    private fun note(s: String) {
        val line = SimpleDateFormat("MM/dd HH:mm", Locale.TAIWAN).format(Date()) + " " + s
        Prefs.put(K_LOG, (listOf(line) + log().lines().filter { it.isNotBlank() }).take(8).joinToString("\n"))
    }

    // ---------------- 設定頁 ----------------

    fun autostartIntents(ctx: Context) = LineFix.autostartIntents().dropLast(1) + LineFix.appDetails(ctx.packageName)

    fun diagIntents() = listOf(
        Intent().setClassName(GMS, "com.google.android.gms.gcm.GcmDiagnostics"),
        LineFix.fcmTestIntent()
    )
}
