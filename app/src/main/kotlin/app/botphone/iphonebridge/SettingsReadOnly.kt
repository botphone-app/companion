package app.botphone.iphonebridge

import org.json.JSONObject

/**
 * Read-only Android Settings for bots (Companion 0.3.22). Settings is on the never-touch list; the owner can switch on "read-only for bots"
 * for this phone in the web app, and the control plane then adds `settings_ro` to each op it sends. Only then does Settings open to an op.
 * What a bot may do there is deliberately small and the same on every brand, with no per-brand widget names: look (screenshot, ui), scroll
 * (a long, quick, mostly vertical swipe that starts on nothing checkable, checked, editable, password or slider), press back or home, and open Settings.
 * Every tap, every typed character and every other key is refused, so a bot cannot toggle, pick, confirm or open a row by itself; the owner
 * does the navigating and the bot reads each screen. Per-brand tap support may come later.
 * Sensitive sub-screens (accounts and passwords, lock screen and security, biometrics, device admin, developer options, reset, wallets and
 * payments, accessibility, and this app's own pages) are refused for every op but back and home: by activity name where Android gives one,
 * else by the page title.
 */
object SettingsReadOnly {
    const val PKG = "com.android.settings"
    const val REFUSED = "settings_readonly"
    const val SENSITIVE = "settings_sensitive"

    fun isSettings(pkg: String) = pkg == PKG

    private val ACTIVITY_DENY = listOf(
        "password", "lockscreen", "chooselock", "confirmlock", "security", "biometric", "fingerprint", "faceenroll", "face_enroll", "deviceadmin",
        "development", "developer", "factoryreset", "masterclear", "resetnetwork", "resetapp", "wallet", "nfc", "payment", "accessibility",
        "account", "credential", "trustagent", "screenpinning",
    )

    private val TITLE_DENY = listOf(
        "password", "passcode", "screen lock", "lock screen", "security", "biometric", "fingerprint", "face unlock", "face recognition",
        "device admin", "developer options", "reset", "factory", "wallet", "nfc", "payment", "accessibility", "account", "credential",
        "密码", "锁屏", "安全", "生物识别", "指纹", "面部", "人脸", "设备管理", "开发者选项", "重置", "恢复出厂", "钱包", "支付", "无障碍", "账号", "帐号", "账户", "帐户", "凭据",
    )

    /** The top part of the screen where a page's title is. */
    private const val TITLE_BAND = 0.22

    /** What the owner's switch allows for [op], judged on the live screen; throws OpError(settings_readonly | settings_sensitive) otherwise. */
    fun gate(op: String, args: JSONObject, actions: PhoneActions, ownLabels: Set<String> = emptySet()) {
        when (op) {
            "status", "launch", "apps", "notifications" -> return
            "key" -> {
                val k = args.optString("key")
                if (k != "back" && k != "home") throw OpError(REFUSED, "in Settings a bot may only press back or home")
            }
            "screenshot", "ui", "swipe", "tap", "type" -> {
                val trees = actions.uiTrees()
                val height = actions.screenSize().second
                refuseSensitive(actions.screen().activity, trees, height, ownLabels)
                if (op == "tap" || op == "type") throw OpError(REFUSED, "Settings is read-only for bots: you can read and scroll it, but not tap or type in it (ask your person to do that)")
                if (op == "swipe") checkScroll(trees, args.optInt("x1", -1), args.optInt("y1", -1), args.optInt("x2", -1), args.optInt("y2", -1), args.optInt("ms", 300), height)?.let { throw OpError(REFUSED, it) }
            }
            else -> throw OpError(REFUSED, "that is not allowed in Settings while it is read-only for bots")
        }
    }

    fun refuseSensitive(activity: String, trees: List<UiNode>, screenHeight: Int, ownLabels: Set<String> = emptySet()) {
        sensitive(activity, trees, screenHeight, ownLabels)?.let { throw OpError(SENSITIVE, it) }
    }

    /** Why this page is closed to bots (accounts, security, ...), or null. */
    fun sensitive(activity: String, trees: List<UiNode>, screenHeight: Int, ownLabels: Set<String> = emptySet()): String? {
        val a = activity.lowercase()
        if (a.isNotEmpty() && ACTIVITY_DENY.any { a.contains(it) }) return "this Settings page ($activity) is closed to bots: it holds accounts, security or system controls"
        val h = if (screenHeight > 0) screenHeight else trees.maxOfOrNull { it.bottom } ?: 0
        val band = (h * TITLE_BAND).toInt()
        val titles = mutableListOf<String>()
        fun collect(n: UiNode) {
            if (n.pkg == PKG && n.top < band && (n.text.isNotEmpty() || n.desc.isNotEmpty())) { titles += n.text.lowercase(); titles += n.desc.lowercase() }
            n.children.forEach(::collect)
        }
        trees.forEach(::collect)
        val hit = titles.firstOrNull { t -> t.isNotEmpty() && (TITLE_DENY.any { t.contains(it) } || ownLabels.any { l -> l.isNotEmpty() && t.contains(l.lowercase()) }) }
        return hit?.let { "this Settings page is closed to bots (it is titled \"${it.take(40)}\": accounts, security or system controls)" }
    }

    /** A scroll must travel at least this far (px) ... */
    const val MIN_SCROLL_PX = 200
    /** ... or this share of the screen height, whichever is larger: a shorter move is a tap (it stays inside Android's touch slop). */
    private const val MIN_SCROLL_SHARE = 0.15
    /** A scroll takes at most this long (ms): a slow short drag is a long press, and a bot has no reason to scroll that slowly. */
    const val MAX_SCROLL_MS = 1000

    /** Null for a scroll: a long, quick, mostly vertical swipe that starts in Settings on nothing a drag could change; else the reason it is refused. */
    fun checkScroll(trees: List<UiNode>, x1: Int, y1: Int, x2: Int, y2: Int, ms: Int = 300, screenHeight: Int = 0): String? {
        if (x1 < 0 || y1 < 0 || x2 < 0 || y2 < 0) return "the swipe start or end is missing"
        if (Math.abs(y2 - y1) < 3 * Math.abs(x2 - x1) || y1 == y2) return "only a mostly vertical swipe (a scroll) is allowed in Settings"
        val h = if (screenHeight > 0) screenHeight else trees.maxOfOrNull { it.bottom } ?: 0
        val need = maxOf(MIN_SCROLL_PX, (h * MIN_SCROLL_SHARE).toInt())
        if (Math.abs(y2 - y1) < need) return "that swipe is too short to be a scroll (at least $need px is needed): a short one acts as a tap"
        if (ms > MAX_SCROLL_MS) return "that swipe is too slow to be a scroll (at most $MAX_SCROLL_MS ms): a slow one acts as a long press"
        val chain = chainAt(trees, x1, y1) ?: return "nothing is on the screen at the start of that swipe"
        if (chain.last().pkg != PKG) return "that point is not in Settings"
        chain.firstOrNull { it.password || it.checkable || it.checked || it.editable || it.progress }?.let { return "the swipe starts on a control (${describe(it)}): a drag could change a setting" }
        return null
    }

    private fun describe(n: UiNode) = n.cls.substringAfterLast('.').ifEmpty { "unknown widget" }

    private fun contains(n: UiNode, x: Int, y: Int) = x >= n.left && x < n.right && y >= n.top && y < n.bottom

    /** The nodes from a window's root down to the deepest one under (x, y); topmost window first, later siblings (drawn on top) first. */
    internal fun chainAt(trees: List<UiNode>, x: Int, y: Int): List<UiNode>? {
        fun down(n: UiNode): List<UiNode>? {
            if (!contains(n, x, y)) return null
            for (c in n.children.asReversed()) down(c)?.let { return listOf(n) + it }
            return listOf(n)
        }
        for (t in trees) down(t)?.let { return it }
        return null
    }
}
