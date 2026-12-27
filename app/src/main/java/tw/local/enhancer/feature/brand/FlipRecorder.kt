package tw.local.enhancer.feature.brand

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import tw.local.blackbox.BlackBox
import tw.local.enhancer.App
import tw.local.enhancer.R
import tw.local.enhancer.core.Prefs
import tw.local.enhancer.ui.MainActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 翻面錄音：待命時把手機螢幕朝下放著就開始錄，拿起來就停止並存檔。靈感來自 Nothing，程式是自己寫的。
 * 待命時不開麥克風；Android 14 以上不准從背景開麥克風，所以一定要使用者自己按下待命。
 */
class FlipRecorder : Service(), SensorEventListener {
    companion object {
        private const val ID = 77030
        private const val STOP = "stop"
        @Volatile var standby = false; private set
        @Volatile var recordingSince = 0L; private set
        /** 狀態變了就通知畫面重畫 */
        @Volatile var onChange: (() -> Unit)? = null

        fun allowed(ctx: Context) = ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

        /** 要在畫面看得到的時候呼叫 */
        fun start(ctx: Context) = runCatching { ctx.startForegroundService(Intent(ctx, FlipRecorder::class.java)) }.isSuccess
        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, FlipRecorder::class.java)) }

        private val folder = if (Build.VERSION.SDK_INT >= 31) "Recordings/百寶箱錄音" else "Music/百寶箱錄音"
        val folderText get() = folder.replace("/", " → ")

        data class Item(val uri: Uri, val name: String, val sec: Long)

        /** 最近的錄音（背景執行緒呼叫） */
        fun recent(ctx: Context, n: Int = 5): List<Item> {
            val out = mutableListOf<Item>()
            val base = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            runCatching {
                ctx.contentResolver.query(base, arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.DURATION),
                    MediaStore.Audio.Media.RELATIVE_PATH + "=?", arrayOf("$folder/"), MediaStore.Audio.Media.DATE_ADDED + " DESC")?.use { c ->
                    while (c.moveToNext() && out.size < n)
                        out += Item(ContentUris.withAppendedId(base, c.getLong(0)), c.getString(1), c.getLong(2) / 1000)
                }
            }
            return out
        }
    }

    private val flip = Flip()
    private var near: Boolean? = null
    private var rec: MediaRecorder? = null
    private var fd: ParcelFileDescriptor? = null
    private var uri: Uri? = null
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val ok = allowed(this) && runCatching {
            if (Build.VERSION.SDK_INT >= 30) startForeground(ID, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            else startForeground(ID, note())
        }.isSuccess
        if (!ok) { stopSelf(); return }
        standby = true
        val sm = getSystemService(SensorManager::class.java)
        sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        sm.getDefaultSensor(Sensor.TYPE_PROXIMITY)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
        onChange?.invoke()
    }

    // 被系統關掉後不要自己重來：背景不能開麥克風，會變成「看起來在待命其實沒錄」
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) stopSelf()
        return START_NOT_STICKY
    }

    private fun note(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, FlipRecorder::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val on = recordingSince > 0
        return Notification.Builder(this, App.CH_SERVICE)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle(if (on) "● 錄音中" else "翻面錄音待命中")
            .setContentText(if (on) "把手機拿起來就會停止並存檔" else "螢幕朝下放著就開始錄")
            .setContentIntent(open).setOngoing(true)
            .setShowWhen(on).setUsesChronometer(on).setWhen(if (on) System.currentTimeMillis() else 0)
            .addAction(Notification.Action.Builder(null, if (on) "停止並結束待命" else "結束待命", stop).build())
            .build()
    }

    private fun refresh() {
        getSystemService(android.app.NotificationManager::class.java).notify(ID, note())
        onChange?.invoke()
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    override fun onSensorChanged(e: SensorEvent) {
        if (e.sensor.type == Sensor.TYPE_PROXIMITY) { near = e.values[0] < minOf(e.sensor.maximumRange, 4f); return }
        when (flip.feed(e.timestamp / 1_000_000, e.values[0], e.values[1], e.values[2], near)) {
            Flip.Ev.DOWN -> begin()
            Flip.Ev.UP -> finishRec()
            else -> {}
        }
    }

    private fun begin() {
        if (rec != null) return
        // 錄音時螢幕會關掉，要讓處理器醒著，才知道什麼時候被拿起來
        wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "enhancer:rec").apply { setReferenceCounted(false); acquire(6 * 3600_000L) }
        val r = runCatching {
            val name = "錄音 " + SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.TAIWAN).format(Date()) + ".m4a"
            val u = contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, name)
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
                put(MediaStore.Audio.Media.RELATIVE_PATH, "$folder/")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            })!!
            uri = u
            fd = contentResolver.openFileDescriptor(u, "rw")
            @Suppress("DEPRECATION")
            val m = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else MediaRecorder()
            rec = m
            m.setAudioSource(MediaRecorder.AudioSource.MIC)
            m.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            m.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            m.setAudioSamplingRate(44100)
            m.setAudioEncodingBitRate(96000)
            m.setOutputFile(fd!!.fileDescriptor)
            m.prepare()
            m.start()
        }
        if (r.isSuccess) {
            recordingSince = SystemClock.elapsedRealtime()
            GestureService.buzz(this, 250)
            BlackBox.note(this, "翻面錄音：開始")
        } else {
            BlackBox.note(this, "翻面錄音：開不了麥克風 " + r.exceptionOrNull()?.javaClass?.simpleName)
            GestureService.buzz(this, 60, 80, 60, 80, 60)
            drop()
        }
        refresh()
    }

    private fun finishRec() {
        val m = rec ?: return
        // 錄不到 1 秒時 stop() 會丟例外，檔案不能用，直接刪掉
        val ok = runCatching { m.stop() }.isSuccess
        if (ok) {
            runCatching { m.release() }; rec = null
            runCatching { fd?.close() }; fd = null
            uri?.let { u -> runCatching { contentResolver.update(u, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null) } }
            uri = null
            GestureService.buzz(this, 80, 100, 80)
            BlackBox.note(this, "翻面錄音：已存檔")
        } else drop()
        recordingSince = 0
        runCatching { wake?.release() }
        if (standby) refresh()
    }

    private fun drop() {
        runCatching { rec?.release() }; rec = null
        runCatching { fd?.close() }; fd = null
        uri?.let { u -> runCatching { contentResolver.delete(u, null, null) } }; uri = null
        runCatching { wake?.release() }
    }

    override fun onDestroy() {
        standby = false
        runCatching { getSystemService(SensorManager::class.java).unregisterListener(this) }
        finishRec()
        onChange?.invoke()
        super.onDestroy()
    }
}
