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

/**
 * 常駐守護：一個低調的常駐通知，讓百寶箱盡量不被系統清掉。
 * 即時偵測要有一支 App 醒著才有用，由百寶箱負責值班。實際的偵測和恢復都在 Guard.java。
 */
class GuardService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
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
        }.onFailure { stopSelf() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    companion object {
        const val K_ON = "guard_resident"
        private const val ID = 77010

        fun wanted(ctx: Context) = Guard.enabled(ctx) && Prefs.bool(K_ON, true)

        /** 背景時系統可能不准啟動，沒關係，下次檢查或打開 App 會再試。 */
        fun sync(ctx: Context) {
            val i = Intent(ctx, GuardService::class.java)
            runCatching { if (wanted(ctx)) ctx.startForegroundService(i) else ctx.stopService(i) }
        }
    }
}
