package tw.local.enhancer.feature.guard

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import tw.local.blackbox.Guard
import tw.local.enhancer.App
import tw.local.enhancer.R
import tw.local.enhancer.core.Prefs
import tw.local.enhancer.ui.MainActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 常駐守護：一個低調的常駐通知，讓百寶箱盡量不被系統清掉。
 * 即時偵測要有一支 App 醒著才有用，由百寶箱負責值班。實際的偵測和恢復都在 Guard.java。
 */
class GuardService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        recordStart("服務啟動")
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(this, App.CH_SERVICE)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle("守護中心值班中")
            .setContentText("你的 App 被系統關掉時會馬上叫醒")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        runCatching {
            if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(ID, n)
        }.onFailure {
            running = false
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        running = true
        if (intent == null) recordStart("系統殺掉後重啟")
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }

    companion object {
        const val K_ON = "guard_resident"
        private const val K_STARTS = "guard_srv_starts"
        private const val K_LAST_AT = "guard_srv_last_at"
        private const val K_LAST_REASON = "guard_srv_last_reason"
        private const val K_REKILLS = "guard_srv_rekills"
        private const val ID = 77010

        @Volatile var running: Boolean = false
            private set

        fun wanted(ctx: Context) = Guard.enabled(ctx) && Prefs.bool(K_ON, true)

        /** 背景時系統可能不准啟動，沒關係，下次檢查或打開 App 會再試。 */
        fun sync(ctx: Context) {
            val i = Intent(ctx, GuardService::class.java)
            runCatching { if (wanted(ctx)) ctx.startForegroundService(i) else ctx.stopService(i) }
        }

        private fun recordStart(reason: String) {
            val now = System.currentTimeMillis()
            val n = Prefs.int(K_STARTS, 0) + 1
            Prefs.put(K_STARTS, n)
            Prefs.put(K_LAST_AT, now)
            Prefs.put(K_LAST_REASON, reason)
            if (reason.contains("重啟")) {
                Prefs.put(K_REKILLS, Prefs.int(K_REKILLS, 0) + 1)
            }
        }

        fun resetStats() {
            Prefs.put(K_STARTS, 0)
            Prefs.put(K_REKILLS, 0)
            Prefs.put(K_LAST_AT, 0L)
            Prefs.put(K_LAST_REASON, "")
        }

        fun survivalSummary(): String {
            val at = Prefs.long(K_LAST_AT, 0L)
            val starts = Prefs.int(K_STARTS, 0)
            val rekills = Prefs.int(K_REKILLS, 0)
            if (at <= 0L) return "尚未啟動過常駐守護"
            val t = SimpleDateFormat("MM/dd HH:mm", Locale.TAIWAN).format(Date(at))
            val reason = Prefs.str(K_LAST_REASON, "—")
            val state = if (running) "值班中" else "未執行"
            return "$state｜上次 $t（$reason）｜啟動 $starts 次、被系統重啟 $rekills 次"
        }
    }
}
