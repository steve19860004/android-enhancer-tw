package tw.local.enhancer.feature.brand

import android.app.KeyguardManager
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.MediaStore
import tw.local.blackbox.BlackBox
import tw.local.enhancer.App
import tw.local.enhancer.R
import tw.local.enhancer.core.EnhancerA11yService
import tw.local.enhancer.core.Prefs
import tw.local.enhancer.ui.MainActivity

/** 甩手機手勢：劈砍兩下開關手電筒、轉腕兩下開相機。靈感來自 Motorola，程式是自己寫的。 */
class GestureService : Service(), SensorEventListener {
    companion object {
        const val K_CHOP = "br_chop"
        const val K_TWIST = "br_twist"
        const val K_LEVEL = "br_level"
        const val K_SCREEN_OFF = "br_screen_off"
        const val K_TORCH_MIN = "br_torch_min"
        private const val ID = 77020

        @Volatile var running = false; private set
        /** 練習模式：有設定時只回報，不真的開燈或開相機 */
        @Volatile var practice: ((Motion.Hit, Float, Float) -> Unit)? = null

        fun wanted() = Prefs.bool(K_CHOP) || Prefs.bool(K_TWIST)

        fun sync(ctx: Context) {
            val i = Intent(ctx, GestureService::class.java)
            runCatching { if (wanted()) ctx.startForegroundService(i) else ctx.stopService(i) }
        }

        fun buzz(ctx: Context, vararg ms: Long) = runCatching {
            @Suppress("DEPRECATION") val v = ctx.getSystemService(Vibrator::class.java)
            v.vibrate(if (ms.size == 1) VibrationEffect.createOneShot(ms[0], VibrationEffect.DEFAULT_AMPLITUDE)
            else VibrationEffect.createWaveform(longArrayOf(0) + ms, -1))
        }
    }

    private lateinit var sm: SensorManager
    private lateinit var motion: Motion
    private var wake: PowerManager.WakeLock? = null
    private var covered = false
    private var torchOn = false
    private var torchId: String? = null
    private val torchOff = Runnable { if (torchOn) setTorch(false) }

    private val torchCb = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(id: String, on: Boolean) {
            if (id != torchId) return
            torchOn = on
            if (!on) App.main.removeCallbacks(torchOff)
        }
    }

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = listen(i.action == Intent.ACTION_SCREEN_ON)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(this, App.CH_SERVICE)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle("甩手機手勢已開啟")
            .setContentText("劈兩下開關手電筒，轉腕兩下開相機")
            .setContentIntent(open).setOngoing(true).build()
        val ok = runCatching {
            if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(ID, n)
        }.isSuccess
        sm = getSystemService(SensorManager::class.java)
        motion = Motion(Prefs.int(K_LEVEL, 1))
        if (!ok) { stopSelf(); return }
        running = true
        registerReceiver(screen, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF) })
        runCatching {
            val cm = getSystemService(CameraManager::class.java)
            torchId = cm.cameraIdList.firstOrNull {
                val c = cm.getCameraCharacteristics(it)
                c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                    c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            }
            cm.registerTorchCallback(torchCb, App.main)
        }
        listen(getSystemService(PowerManager::class.java).isInteractive)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        motion.level = Prefs.int(K_LEVEL, 1)
        if (running) listen(getSystemService(PowerManager::class.java).isInteractive)
        return START_STICKY
    }

    /** 螢幕關掉時預設停止偵測，省電；使用者打開選項才繼續（要讓處理器醒著） */
    private fun listen(screenOn: Boolean) {
        sm.unregisterListener(this)
        covered = false
        val on = screenOn || Prefs.bool(K_SCREEN_OFF)
        val needWake = !screenOn && on
        if (needWake && wake?.isHeld != true) {
            wake = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "enhancer:gesture").apply { setReferenceCounted(false); acquire() }
        } else if (!needWake) runCatching { wake?.release() }
        if (!on) return
        if (Prefs.bool(K_CHOP)) add(Sensor.TYPE_LINEAR_ACCELERATION, SensorManager.SENSOR_DELAY_GAME)
        if (Prefs.bool(K_TWIST)) add(Sensor.TYPE_GYROSCOPE, SensorManager.SENSOR_DELAY_GAME)
        add(Sensor.TYPE_PROXIMITY, SensorManager.SENSOR_DELAY_NORMAL)
    }

    private fun add(type: Int, rate: Int) { sm.getDefaultSensor(type)?.let { sm.registerListener(this, it, rate) } }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    override fun onSensorChanged(e: SensorEvent) {
        val t = e.timestamp / 1_000_000
        val hit = when (e.sensor.type) {
            Sensor.TYPE_PROXIMITY -> { covered = e.values[0] < minOf(e.sensor.maximumRange, 4f); return }
            Sensor.TYPE_LINEAR_ACCELERATION -> motion.accel(t, e.values[0], e.values[1], e.values[2])
            Sensor.TYPE_GYROSCOPE -> motion.gyro(t, e.values[0], e.values[1], e.values[2])
            else -> return
        }
        val p = practice
        if (p != null) { p(hit, motion.chopPower, motion.twistPower); if (hit != Motion.Hit.NONE) buzz(this, 60); return }
        if (hit == Motion.Hit.NONE || covered) return   // 在口袋或包包裡不動作
        when (hit) {
            Motion.Hit.CHOP -> setTorch(!torchOn)
            else -> openCamera()
        }
    }

    private fun setTorch(on: Boolean) {
        val id = torchId ?: return
        runCatching { getSystemService(CameraManager::class.java).setTorchMode(id, on) }
            .onSuccess {
                buzz(this, 60)
                BlackBox.note(this, if (on) "手勢：開手電筒" else "手勢：關手電筒")
                App.main.removeCallbacks(torchOff)
                val min = Prefs.str(K_TORCH_MIN, "10").toIntOrNull() ?: 10
                if (on && min > 0) App.main.postDelayed(torchOff, min * 60_000L)
            }
            .onFailure { BlackBox.note(this, "手勢：手電筒打不開（可能相機正在使用）") }
    }

    private fun openCamera() {
        buzz(this, 60)
        val pm = getSystemService(PowerManager::class.java)
        if (!pm.isInteractive) {
            @Suppress("DEPRECATION")
            pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "enhancer:cam").acquire(3000)
        }
        val locked = getSystemService(KeyguardManager::class.java).isKeyguardLocked
        val i = Intent(if (locked) MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE else MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // 從背景開畫面：有無障礙服務就用它，比較不會被系統擋
        val from: Context = EnhancerA11yService.instance ?: this
        runCatching { from.startActivity(i) }
            .onSuccess { BlackBox.note(this, "手勢：開相機") }
            .onFailure { BlackBox.note(this, "手勢：相機打不開") }
    }

    override fun onDestroy() {
        running = false
        runCatching { sm.unregisterListener(this) }
        runCatching { unregisterReceiver(screen) }
        runCatching { getSystemService(CameraManager::class.java).unregisterTorchCallback(torchCb) }
        App.main.removeCallbacks(torchOff)
        runCatching { wake?.release() }
        super.onDestroy()
    }
}
