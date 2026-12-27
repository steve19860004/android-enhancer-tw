package tw.local.enhancer.feature.brand

import kotlin.math.abs
import kotlin.math.max

/**
 * 手勢判斷（純計算，不碰 Android，方便用模擬數據測試）。
 * 做法：劈砍和轉腕都是「快速來回」，所以數方向相反的波峰，短時間內連續 4 個才算。
 */
class Motion(level: Int = 1) {
    enum class Hit { NONE, CHOP, TWIST }

    /** 0＝容易觸發、1＝適中、2＝要用力 */
    var level = level.coerceIn(0, 2)
    private val chopTh get() = floatArrayOf(14f, 20f, 28f)[level]   // m/s²（已扣掉重力）
    private val twistTh get() = floatArrayOf(4.5f, 6.5f, 9f)[level] // rad/s

    /** 最近一次動作的力道，給練習畫面顯示（1.0＝剛好達到門檻） */
    var chopPower = 0f; private set
    var twistPower = 0f; private set

    private class Swings(val minGap: Long, val maxGap: Long) {
        var n = 0; var sign = 0; var at = 0L; var axis = -1
        fun reset() { n = 0; sign = 0; axis = -1 }
        /** 收到一個超過門檻的值；方向換邊才算新的一下 */
        fun hit(t: Long, v: Float, ax: Int): Int {
            val s = if (v > 0) 1 else -1
            if (n > 0 && (t - at > maxGap || ax != axis)) reset()
            if (n == 0) { n = 1; sign = s; at = t; axis = ax; return n }
            if (s == sign) { at = t; return n }
            if (t - at < minGap) return n
            n++; sign = s; at = t
            return n
        }
    }

    private val chop = Swings(30, 450)
    private val twist = Swings(40, 500)
    private var quietUntil = 0L
    private var twistingUntil = 0L

    /** 線性加速度（不含重力） */
    fun accel(t: Long, x: Float, y: Float, z: Float): Hit {
        // 走路、跑步主要是沿手機長邊（y）晃動，所以只看左右（x）和前後（z）
        val ax = if (abs(x) >= abs(z)) 0 else 2
        val v = if (ax == 0) x else z
        chopPower = max(chopPower * 0.97f, abs(v) / chopTh)
        if (t < quietUntil || t < twistingUntil) return Hit.NONE
        if (abs(v) < chopTh || abs(v) < abs(y)) return Hit.NONE
        return if (chop.hit(t, v, ax) >= NEED) fire(t, Hit.CHOP) else Hit.NONE
    }

    /** 陀螺儀 */
    fun gyro(t: Long, x: Float, y: Float, z: Float): Hit {
        twistPower = max(twistPower * 0.97f, abs(y) / twistTh)
        if (t < quietUntil) return Hit.NONE
        if (abs(y) < twistTh || abs(y) < 1.5f * max(abs(x), abs(z))) return Hit.NONE
        val n = twist.hit(t, y, 1)
        if (n >= 2) twistingUntil = t + 400   // 正在轉腕，別誤判成劈砍
        return if (n >= NEED) fire(t, Hit.TWIST) else Hit.NONE
    }

    private fun fire(t: Long, h: Hit): Hit {
        chop.reset(); twist.reset(); quietUntil = t + 1500
        return h
    }

    companion object { private const val NEED = 4 }
}

/** 翻面判斷：螢幕朝下平放 0.8 秒算放下，拿起來 0.5 秒算結束。 */
class Flip {
    enum class Ev { NONE, DOWN, UP }
    var down = false; private set
    private var since = 0L

    /** z：含重力的加速度；near：距離感測器有沒有被蓋住（沒有這個感測器就傳 null） */
    fun feed(t: Long, x: Float, y: Float, z: Float, near: Boolean?): Ev {
        val want = if (!down) z < -8.8f && abs(x) < 2.5f && abs(y) < 2.5f && near != false else z > -5f
        if (!want) { since = 0L; return Ev.NONE }
        if (since == 0L) since = t
        if (t - since < (if (down) 500 else 800)) return Ev.NONE
        since = 0L; down = !down
        return if (down) Ev.DOWN else Ev.UP
    }
}
