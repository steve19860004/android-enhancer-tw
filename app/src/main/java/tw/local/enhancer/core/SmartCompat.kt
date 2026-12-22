package tw.local.enhancer.core

// All calls run on the main thread. Never start a service just to restore its UI.
object SmartCompat {
    const val ENABLE = "compat_enabled"
    const val APPS = "compat_apps"
    const val AUTO = "compat_auto"
    const val EXCLUDE = "compat_exclude"
    const val LOG = "rt_compat_log"
    private val clients = mutableMapOf<Any, (Boolean) -> Unit>()
    var paused = false
        private set

    fun attach(owner: Any, update: (Boolean) -> Unit) { clients[owner] = update }
    fun detach(owner: Any) { clients.remove(owner) }

    fun refresh() {
        val service = EnhancerA11yService.instance
        if (service == null) evaluate("") else service.updateCompatibility()
    }

    fun evaluate(pkg: String, eligible: Boolean = false, keyboard: Boolean = false, pip: Boolean = false) {
        val reason = when {
            pkg.isEmpty() || !Prefs.bool(ENABLE, true) || pkg in Prefs.set(EXCLUDE) -> ""
            pkg in Prefs.set(APPS) -> "指定清單"
            !eligible || !Prefs.bool(AUTO, true) -> ""
            keyboard -> "螢幕鍵盤"
            pip -> "子母畫面"
            else -> ""
        }
        val next = reason.isNotEmpty()
        if (next == paused) return
        paused = next
        val errors = clients.values.toList().count { runCatching { it(next) }.isFailure }
        val result = if (next) "進入相容模式（$reason）" else "離開相容模式"
        val time = java.text.SimpleDateFormat("MM/dd HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date())
        val entry = "$time  $result（服務 ${clients.size}，異常 $errors）"
        Prefs.put(LOG, (listOf(entry) + Prefs.str(LOG).lines()).take(8).joinToString("\n").trim())
    }
}
