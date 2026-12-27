package tw.local.enhancer.feature.brand

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import tw.local.enhancer.core.EnhancerA11yService
import tw.local.enhancer.core.Prefs

/**
 * 每個 App 各自設定：指定的 App 在前景時，不關螢幕、改亮度。靈感來自三星 Good Lock。
 * 做法是放一個 1 像素的透明小窗帶著設定，離開就拿掉，所以完全不改系統設定，就算百寶箱被關掉也會自動恢復原狀。
 */
object PerApp {
    /** 內容格式：套件名|不關螢幕(0/1)|亮度(-1＝不改，或 1～100) */
    const val K_LIST = "br_perapp"
    data class Rule(val pkg: String, val keepOn: Boolean, val bright: Int)

    private var view: View? = null
    private var shown: Rule? = null

    fun rules(): List<Rule> = Prefs.set(K_LIST).mapNotNull { s ->
        val p = s.split('|')
        if (p.size != 3) null else Rule(p[0], p[1] == "1", p[2].toIntOrNull() ?: -1)
    }.sortedBy { it.pkg }

    fun put(r: Rule) {
        val rest = rules().filter { it.pkg != r.pkg }
        val all = if (!r.keepOn && r.bright < 0) rest else rest + r
        Prefs.put(K_LIST, all.map { "${it.pkg}|${if (it.keepOn) 1 else 0}|${it.bright}" }.toSet())
        EnhancerA11yService.instance?.let { onForeground(it, it.foregroundPkg) }
    }

    fun onForeground(svc: AccessibilityService, pkg: String) {
        val r = rules().firstOrNull { it.pkg == pkg }
        if (r == shown) return
        clear(svc)
        if (r == null) return
        val lp = WindowManager.LayoutParams(
            1, 1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                (if (r.keepOn) WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON else 0),
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = "百寶箱：個別 App 設定"
            if (r.bright > 0) screenBrightness = r.bright / 100f
        }
        val v = View(svc)
        runCatching { svc.getSystemService(WindowManager::class.java).addView(v, lp); view = v; shown = r }
    }

    fun clear(svc: AccessibilityService) {
        view?.let { v -> runCatching { svc.getSystemService(WindowManager::class.java).removeViewImmediate(v) } }
        view = null; shown = null
    }
}
