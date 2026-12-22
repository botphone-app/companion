package app.botphone.iphonebridge

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The hands and eyes of "Use this phone": gestures, global actions, node tree, set-text and screenshots, only while the person has
 * switched this service on in Android settings. It never starts by itself and does nothing without ByopService feeding it ops.
 */
class CompanionAccessibilityService : AccessibilityService(), PhoneActions {

    override fun onCreate() { super.onCreate(); CrashReport.note("a11y service onCreate") }
    override fun onServiceConnected() {
        try { super.onServiceConnected() } catch (e: Throwable) { CrashReport.error("a11y super.onServiceConnected", e) }
        instance = this
        CrashReport.note("a11y service connected (flags=${serviceInfo?.flags}, caps=${serviceInfo?.capabilities}) " + CrashReport.snapshot(this))
        CrashReport.send("a11y connected")
    }
    override fun onUnbind(intent: Intent?): Boolean {
        CrashReport.note("a11y service onUnbind " + CrashReport.snapshot(this))
        if (instance === this) instance = null
        CrashReport.send("a11y unbound")
        return super.onUnbind(intent)
    }
    override fun onDestroy() { CrashReport.note("a11y service onDestroy " + CrashReport.snapshot(this)); super.onDestroy() }
    override fun onTaskRemoved(rootIntent: Intent?) { CrashReport.note("task removed (app swiped away)"); super.onTaskRemoved(rootIntent) }
    override fun onLowMemory() { CrashReport.note("onLowMemory"); super.onLowMemory() }
    override fun onInterrupt() {}

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        try { handle(e) } catch (t: Throwable) { CrashReport.error("onAccessibilityEvent", t) }
    }

    private fun handle(e: AccessibilityEvent) {
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val p = e.packageName?.toString().orEmpty()
            val kind = windowInfos(e.windowId).firstOrNull()?.first
            if (p.isNotEmpty() && FrontApp.tracks(kind)) {
                lastPackage = p
                val cls = e.className?.toString().orEmpty()
                if (ScreenName.plausible(cls)) activities[p] = cls
                CrashReport.foreground = p
            }
        }
    }

    override fun screen(): Screen {
        val km = getSystemService(KeyguardManager::class.java)
        val root = rootInActiveWindow
        val rootPkg = root?.packageName?.toString().orEmpty()
        val wins = if (rootPkg.isEmpty()) windowInfos() else emptyList()
        val f = FrontApp.resolve(rootPkg, wins, lastPackage)
        val pw = runCatching { root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.isPassword == true }.getOrDefault(false)
        return Screen(f.pkg, ScreenName.resolve(f.pkg, activities, windowTitle(f.pkg)), km?.isDeviceLocked == true, pw, f.source, km?.isKeyguardLocked == true)
    }

    /** The title of the app's active (else first) application window; some launchers name no activity in events. */
    private fun windowTitle(pkg: String): String = runCatching {
        val mine = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.root?.packageName?.toString() == pkg }
        (mine.firstOrNull { it.isActive } ?: mine.firstOrNull())?.title?.toString().orEmpty()
    }.getOrDefault("")

    private fun kindOf(type: Int) = when (type) {
        AccessibilityWindowInfo.TYPE_APPLICATION -> WinInfo.Kind.APP
        AccessibilityWindowInfo.TYPE_INPUT_METHOD -> WinInfo.Kind.IME
        AccessibilityWindowInfo.TYPE_SYSTEM -> WinInfo.Kind.SYSTEM
        AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> WinInfo.Kind.OVERLAY
        else -> WinInfo.Kind.OTHER
    }

    /** The window an event came from, as (kind, id); empty when it is not (or no longer) in the window list. */
    private fun windowInfos(id: Int): List<Pair<WinInfo.Kind, Int>> = runCatching {
        windows.filter { it.id == id }.map { kindOf(it.type) to it.id }
    }.getOrDefault(emptyList())

    private fun windowInfos(): List<WinInfo> = runCatching {
        windows.map { w -> WinInfo(kindOf(w.type), w.root?.packageName?.toString().orEmpty(), w.isActive, w.isFocused, w.layer) }
    }.getOrDefault(emptyList())

    override fun apps(): List<String> {
        val q = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packageManager.queryIntentActivities(q, 0).map { it.activityInfo.packageName }
            .filter { it != packageName }.distinct().sorted()
    }

    override fun screenSize(): Pair<Int, Int> = resources.displayMetrics.let { it.widthPixels to it.heightPixels }

    private fun gesture(path: Path, ms: Long) {
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms.coerceAtLeast(1))).build()
        val done = CountDownLatch(1)
        var ok = false
        val accepted = dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { ok = true; done.countDown() }
            override fun onCancelled(d: GestureDescription?) { done.countDown() }
        }, null)
        if (!accepted || !done.await(ms + 3000, TimeUnit.MILLISECONDS) || !ok) throw OpError("device_error", "the gesture did not complete")
    }

    override fun tap(x: Int, y: Int, count: Int) {
        repeat(count) {
            gesture(Path().apply { moveTo(x.toFloat(), y.toFloat()) }, 50)
            if (it + 1 < count) Thread.sleep(80)
        }
    }

    override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int) {
        gesture(Path().apply { moveTo(x1.toFloat(), y1.toFloat()); lineTo(x2.toFloat(), y2.toFloat()) }, ms.toLong())
    }

    override fun key(key: String) {
        val a = when (key) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            else -> GLOBAL_ACTION_RECENTS
        }
        if (!performGlobalAction(a)) throw OpError("device_error", "Android refused the $key action")
    }

    override fun type(text: String) {
        val node = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: throw OpError("device_error", "no text field is focused; tap one first")
        if (!node.isEditable) throw OpError("device_error", "the focused element is not a text field")
        val old = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, old + text) }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) throw OpError("device_error", "the field refused the text")
    }

    override fun launch(pkg: String): String {
        val i = packageManager.getLaunchIntentForPackage(pkg) ?: throw OpError("device_error", "$pkg is not installed or has no launcher")
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(i)
        val came = FrontApp.waitFor(pkg, 2000L, 250L, { screen().packageName }, { Thread.sleep(it) })
        if (!came) FrontApp.needsOwner(pkg, screen().packageName)?.let { throw OpError("needs_owner", it) }
        if (!came) throw OpError("launch_blocked", "$pkg did not come to the front within 2 seconds (${screen().packageName.ifEmpty { "nothing known" }} is in front). " +
            "On vivo/iQOO allow \"Display pop-up windows while running in the background\" for Bot Phone Companion; otherwise the app may still be starting: read the screen.")
        return i.component?.shortClassName ?: ""
    }

    override fun ownLabels(): Set<String> = setOf(packageName, applicationInfo.loadLabel(packageManager).toString(), "Bot Phone", "Companion")

    private fun captureBitmap(): Bitmap {
        if (Build.VERSION.SDK_INT < 30) throw OpError("unsupported", "screenshots need Android 11 or later in this version")
        val done = CountDownLatch(1)
        var bmp: Bitmap? = null
        var failure = 0
        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(r: ScreenshotResult) {
                bmp = Bitmap.wrapHardwareBuffer(r.hardwareBuffer, r.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                r.hardwareBuffer.close(); done.countDown()
            }
            override fun onFailure(code: Int) { failure = code; done.countDown() }
        })
        if (!done.await(8, TimeUnit.SECONDS)) throw OpError("device_error", "the screenshot timed out")
        return bmp ?: throw OpError("device_error", "Android refused the screenshot (code $failure; Android limits one a second)")
    }

    override fun screenshotPngBase64(): String {
        val b = captureBitmap()
        val out = ByteArrayOutputStream()
        b.compress(Bitmap.CompressFormat.PNG, 100, out)
        b.recycle()
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    override fun screenshotScaled(maxPx: Int, format: String, quality: Int): ScaledShot {
        val b = captureBitmap()
        val (iw, ih) = ShotSize.fit(b.width, b.height, maxPx)
        var small = b
        // halve while more than twice too big, then one filtered step: a straight 3x downscale aliases thin text
        while (small.width / 2 >= iw && small.height / 2 >= ih) {
            val half = Bitmap.createScaledBitmap(small, small.width / 2, small.height / 2, true)
            if (small !== b) small.recycle()
            small = half
        }
        if (small.width != iw || small.height != ih) {
            val fin = Bitmap.createScaledBitmap(small, iw, ih, true)
            if (small !== b) small.recycle()
            small = fin
        }
        val out = ByteArrayOutputStream()
        val webp = format == "webp"
        small.compress(if (webp) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.JPEG, quality, out)
        val shot = ScaledShot(Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP), if (webp) "image/webp" else "image/jpeg", b.width, b.height, iw, ih)
        if (small !== b) small.recycle()
        b.recycle()
        return shot
    }

    override fun uiTree(): UiNode? = uiTrees().firstOrNull()

    /**
     * Every window of the app in front, topmost first, not just rootInActiveWindow: a bottom sheet or dialog (Photos' account menu)
     * is a window of its own and the active root can be the empty window behind it. Falls back to the active root alone when Android
     * lists no readable window.
     */
    override fun uiTrees(): List<UiNode> {
        val ws = runCatching { windows.toList() }.getOrDefault(emptyList())
        val roots = ws.map { runCatching { it.root }.getOrNull() }
        val infos = ws.mapIndexed { i, w -> WinInfo(kindOf(w.type), roots[i]?.packageName?.toString().orEmpty(), w.isActive, w.isFocused, w.layer) }
        val active = rootInActiveWindow
        val front = FrontApp.resolve(active?.packageName?.toString().orEmpty(), infos, lastPackage).pkg
        val budget = intArrayOf(UiXml.MAX_NODES)
        val counts = IntArray(3)
        val order = WindowPick.order(infos, front)
        val trees = order.mapNotNull { i -> roots[i]?.let { toUi(it, 0, budget, counts) } }
        // One line per read, no screen text, logcat only (never sent): which windows Android listed, which were read, and how many
        // nodes each read kept or dropped as not visible. An empty read can then be told from a window that was not read.
        android.util.Log.i("BotPhoneDiag", "ui read sdk=${Build.VERSION.SDK_INT} front=$front picked=${order.size}/${ws.size} nodes=${counts[0]} hidden=${counts[1]} nullkids=${counts[2]} wins=" +
            infos.mapIndexed { i, w -> "${w.kind}:${w.pkg}:l${w.layer}:${if (roots[i] == null) "noroot" else "root"}${if (i in order) "*" else ""}" }.joinToString(","))
        if (trees.isNotEmpty()) return trees
        return listOfNotNull(active?.let { toUi(it, 0, budget, counts) })
    }

    private fun toUi(n: AccessibilityNodeInfo, depth: Int, budget: IntArray, counts: IntArray): UiNode? {
        if (budget[0] <= 0 || depth > 40) return null
        if (!n.isVisibleToUser) { counts[1]++; return null }
        budget[0]--; counts[0]++
        val r = android.graphics.Rect(); n.getBoundsInScreen(r)
        val kids = (0 until n.childCount).mapNotNull { i -> n.getChild(i)?.let { toUi(it, depth + 1, budget, counts) } ?: run { counts[2]++; null } }
        return UiNode(n.className?.toString().orEmpty(), n.viewIdResourceName.orEmpty(), n.text?.toString().orEmpty(),
            n.contentDescription?.toString().orEmpty(), n.packageName?.toString().orEmpty(), n.isClickable, n.isChecked,
            n.isSelected, n.isPassword, r.left, r.top, r.right, r.bottom, kids,
            checkable = n.isCheckable, editable = n.isEditable, progress = n.rangeInfo != null || n.actionList.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS))
    }

    override fun notifications(): List<JSONObject> = NotificationCatcher.recent()

    /**
     * Turns the screen on with a short ACQUIRE_CAUSES_WAKEUP wake lock (WAKE_LOCK is a normal permission). A background
     * activity with setTurnScreenOn is blocked on Android 10+ and on vivo/OriginOS phones, so the lock is the route that works across
     * OEMs. This never unlocks: it does not touch the keyguard, so a PIN or password screen stays up and the Safety lock rule
     * keeps blocking every other op. Only the separate, opt-in `unlock` op (enterPin) can get past a PIN.
     */
    override fun lockScreen(): Boolean = performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)

    override fun wake(): WakeResult {
        val pm = getSystemService(android.os.PowerManager::class.java)
        if (!pm.isInteractive) {
            @Suppress("DEPRECATION")
            val wl = pm.newWakeLock(android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP, "botphone:wake")
            try {
                wl.acquire(3000L)
                val end = System.currentTimeMillis() + 1500
                while (!pm.isInteractive && System.currentTimeMillis() < end) Thread.sleep(100)
            } finally {
                if (wl.isHeld) wl.release()
            }
        }
        val km = getSystemService(KeyguardManager::class.java)
        return WakeResult(pm.isInteractive, km?.isDeviceLocked == true)
    }

    @Volatile private var diag: KeypadDiag? = null

    override fun keypadDiag(): KeypadDiag? = diag

    override fun holdAwake(): AutoCloseable {
        val pm = getSystemService(android.os.PowerManager::class.java)
        @Suppress("DEPRECATION")
        val wl = pm.newWakeLock(android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP, "botphone:unlock")
        wl.acquire(UNLOCK_HOLD_MS)
        return AutoCloseable { DismissKeyguardActivity.release(); if (wl.isHeld) wl.release() }
    }

    /**
     * Types the PIN on the keyguard's PIN pad, and only when that pad is the live, settled one (Dec 17 2026: two wrong_pins on a vivo phone came
     * from typing while the bouncer was still animating in, with face unlock and a proximity-cover overlay on top). In order:
     * 0. right after the wake, a visible keep-screen-on window asks for the bouncer ([DismissKeyguardActivity] in hold mode); the wait loops then
     *    re-wake a screen that went off and ask again about every [KeepAlive.POKE_MS]; a keyguard that went away on its own (face unlock) ends the
     *    attempt as UNLOCKED_ELSEWHERE with nothing typed;
     * 1. a vivo proximity-cover overlay is waited out (then swiped away once);
     * 2. the pad is revealed (the system's dismiss request, then bottom-edge swipes at different x, notifications soak up some) and after
     *    every step the pad is polled until it is READY: all ten digit keys visible, the PIN entry view found, visible and focused, and the
     *    same positions on two looks [PadReadiness.STABLE_MS] apart. At the time cap it answers NO_KEYPAD, never typing;
     * 3. the digits are pressed (each key looked up again just before its press);
     * 4. before the last digit the entry view must hold as many characters as digits pressed; if not, it is cleared and the answer is NOT_READY
     *    (a key was dropped, nothing submitted). Once the last digit is pressed the try is spent, never refunded: Enter is pressed only when the entry
     *    still shows the full PIN (an auto-confirm pad has already checked it and, if wrong, cleared the entry);
     * 5. Counts only in [keypadDiag]; nothing is logged and no text is read back (only the entry's length).
     */
    override fun enterPin(pin: String): PinEntry = try { typePin(pin) } finally { DismissKeyguardActivity.release() }

    private fun typePin(pin: String): PinEntry {
        diag = null
        val start = System.currentTimeMillis()
        val deadline = start + PAD_CAP_MS
        var swipes = 0
        lastPoke = start; rewakes = 0; unlockedElsewhere = false
        // Straight after the wake, before any waiting: a visible keep-screen-on window that asks for the bouncer (face unlock does not need to finish first).
        var dismissTried = startKeepAwake()
        // An upward swipe from the lower screen straight after the wake, before the pad or the entry view is looked at (it also counts as activity for the lock screen).
        val firstSwipe = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true && runCatching { val (w, h) = screenSize(); swipe(w / 2, (h * 0.95).toInt(), w / 2, (h * 0.30).toInt(), 300) }.isSuccess
        val before = snapPad().keys
        waitOutProxCover(start + OVERLAY_WAIT_MS)
        var snap = readyPad(minOf(deadline, System.currentTimeMillis() + 1500))
        if (unlockedElsewhere) return PinEntry.UNLOCKED_ELSEWHERE
        if (snap == null) {
            dismissTried = revealWithKeyguardDismiss() || dismissTried
            snap = readyPad(minOf(deadline, System.currentTimeMillis() + 2500))
        }
        val xs = listOf(0.5, 0.15, 0.85)
        while (snap == null && !unlockedElsewhere && swipes < 3 && System.currentTimeMillis() < deadline) {
            val (w, h) = screenSize()
            swipe((w * xs[swipes]).toInt(), (h * 0.95).toInt(), (w * xs[swipes]).toInt(), (h * 0.30).toInt(), 300)
            swipes++
            snap = readyPad(minOf(deadline, System.currentTimeMillis() + 2500))
        }
        if (unlockedElsewhere) return PinEntry.UNLOCKED_ELSEWHERE
        val last = snap ?: snapPad()
        if (snap == null) {
            val stage = if (last.keys < 10) "no_pad" else if (!last.entryFound && last.signals.isEmpty()) "no_signal" else "not_ready"
            diag = KeypadDiag(before, last.keys, swipes, dismissTried, keyguardPackage(), stage, last.entryFound,
                signals = last.signals.toList(), nodes = if (last.entryFound) emptyList() else keyguardOutline(), firstSwipe = firstSwipe)
            return PinEntry.NO_KEYPAD
        }
        val blind = !snap.entryFound
        val signs = snap.signals.toList()
        for ((i, ch) in pin.withIndex()) {
            val k = keypad()[ch]
            if (k == null) { diag = KeypadDiag(before, last.keys, swipes, dismissTried, keyguardPackage(), "key_lost", true, firstSwipe = firstSwipe); clearEntry(); return PinEntry.NOT_READY }
            press(k); Thread.sleep(150)
            if (i < pin.length - 1) {
                val now = snapPad()
                if (blind) {
                    if (now.keys < 10) {
                        // The pad is gone: touch nothing (no delete, no Enter). Nothing was submitted (the last digit is still to come), so the try is refunded.
                        diag = KeypadDiag(before, now.keys, swipes, dismissTried, keyguardPackage(), "pad_lost", false, signals = signs, firstSwipe = firstSwipe)
                        return PinEntry.NOT_READY
                    }
                } else if (!PinTyping.onTrack(i + 1, if (now.entryFound) now.entryLength else null)) {
                    diag = KeypadDiag(before, now.keys, swipes, dismissTried, keyguardPackage(), "entry_mismatch", true, now.entryLength - (i + 1), firstSwipe = firstSwipe)
                    clearEntry()
                    return PinEntry.NOT_READY
                }
            }
        }
        Thread.sleep(250)
        val typed = snapPad()
        if (blind) return finishBlind(snap.signals, typed, before, swipes, dismissTried, firstSwipe)
        val enter = PinTyping.needsEnter(if (typed.entryFound) typed.entryLength else null, pin.length)
        diag = KeypadDiag(before, typed.keys, swipes, dismissTried, keyguardPackage(), if (enter) "submitted" else "auto_submit", typed.entryFound,
            if (typed.entryFound) typed.entryLength - pin.length else null, signals = signs, firstSwipe = firstSwipe)
        if (enter) enterKey()?.let { press(it) }
        return PinEntry.TYPED
    }

    @Volatile private var lastPoke = 0L
    @Volatile private var rewakes = 0
    @Volatile private var unlockedElsewhere = false

    /** Starts the keep-screen-on window that asks for the bouncer; true when it could be started. */
    private fun startKeepAwake(): Boolean {
        val km = getSystemService(KeyguardManager::class.java)
        if (km?.isKeyguardLocked != true) return false
        if (DismissKeyguardActivity.poke()) return true
        return try {
            startActivity(Intent(this, DismissKeyguardActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                .putExtra(DismissKeyguardActivity.EXTRA_HOLD, true))
            true
        } catch (e: Exception) { false }
    }

    /**
     * Keeps the lock screen up while the attempt waits: a screen that went off is woken again (a few times), and about every 5 s the
     * bouncer is asked for again and the wakelock is renewed. Also notices that the keyguard went away on its own (face unlock).
     */
    private fun tend() {
        val pm = getSystemService(android.os.PowerManager::class.java)
        val km = getSystemService(KeyguardManager::class.java)
        if (pm.isInteractive && km?.isKeyguardLocked == false && km.isDeviceLocked == false) { unlockedElsewhere = true; return }
        val now = System.currentTimeMillis()
        when (KeepAlive.next(now, lastPoke, pm.isInteractive)) {
            KeepStep.REWAKE -> if (rewakes++ < KeepAlive.MAX_REWAKES) { wake(); lastPoke = System.currentTimeMillis(); startKeepAwake() }
            KeepStep.POKE -> { lastPoke = now; startKeepAwake() }
            KeepStep.NONE -> {}
        }
    }

    /** The pad once it is READY (two equal usable looks), or null at [until] (or when the keyguard went away by itself). */
    private fun readyPad(until: Long): PadSnap? {
        while (true) {
            tend()
            if (unlockedElsewhere) return null
            val a = snapPad()
            if (a.usable) {
                Thread.sleep(PadReadiness.STABLE_MS)
                val b = snapPad()
                if (PadReadiness.stable(a, b)) return b
            }
            if (System.currentTimeMillis() >= until) return null
            Thread.sleep(150)
        }
    }

    private fun sketch(n: AccessibilityNodeInfo): NodeSketch {
        val r = android.graphics.Rect(); n.getBoundsInScreen(r)
        return NodeSketch(n.className?.toString().orEmpty(), n.viewIdResourceName.orEmpty(), n.text?.toString().orEmpty(),
            n.contentDescription?.toString().orEmpty(), r.flattenToString(), n.isClickable, n.isVisibleToUser, n.isPassword)
    }

    private fun clickableUp(n: AccessibilityNodeInfo): Boolean {
        var c: AccessibilityNodeInfo? = n
        var hops = 0
        while (c != null && hops++ < 4) { if (c.isClickable) return true; c = c.parent }
        return false
    }

    private fun isKeyguardWindow(pkg: String) = KeyguardPackages.matches(pkg)

    /** The roots of the lock screen's own windows only (never another app's). */
    private fun keyguardRoots(): List<AccessibilityNodeInfo> =
        runCatching { windows.mapNotNull { w -> w.root?.takeIf { isKeyguardWindow(it.packageName?.toString().orEmpty()) } } }.getOrDefault(emptyList())

    /**
     * One look at the pad: the digit keys, the PIN entry view (the password-flagged field), the other signs of the PIN bouncer (only from the
     * keyguard's own windows, see [BouncerSignals]) and the windows' focus. Counts, names and bounds only; the entry is read for its length.
     */
    private fun snapPad(): PadSnap {
        var keys = 0
        var kgKeys = 0
        var visible = true
        var entry = false; var entryVisible = false; var entryFocused = false; var entryLen = 0
        val signals = linkedSetOf<String>()
        val geo = StringBuilder()
        runCatching {
            for (w in windows) {
                val root = w.root ?: continue
                val kg = isKeyguardWindow(root.packageName?.toString().orEmpty())
                val focusedWindow = w.isActive || w.isFocused
                val seen = HashSet<Char>()
                fun walk(n: AccessibilityNodeInfo, depth: Int) {
                    if (depth > 30) return
                    digitOf(n)?.let { d ->
                        if (seen.add(d)) {
                            keys++
                            if (kg && n.isVisibleToUser && clickableUp(n)) kgKeys++
                            if (!n.isVisibleToUser) visible = false
                            if (d == '0' || d == '5') { val r = android.graphics.Rect(); n.getBoundsInScreen(r); geo.append(d).append(r.flattenToString()) }
                        }
                    } ?: run { if (kg) signals += BouncerSignals.of(sketch(n)) }
                    if (!entry && n.isPassword) {
                        entry = true; entryVisible = n.isVisibleToUser; entryFocused = n.isFocused || n.isAccessibilityFocused || focusedWindow
                        entryLen = n.text?.length ?: 0
                        val r = android.graphics.Rect(); n.getBoundsInScreen(r); geo.append('E').append(r.flattenToString())
                    }
                    for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1) }
                }
                walk(root, 0)
            }
        }
        return PadSnap(keys, visible && keys > 0, entry, entryVisible, entryFocused, entryLen, geo.toString(), kgKeys, signals)
    }

    /** The redacted outline of the keyguard's non-digit nodes for the no_keypad diagnostics ([NodeSummary]); never any typed input. */
    private fun keyguardOutline(): List<String> {
        val out = ArrayList<String>()
        runCatching {
            for (root in keyguardRoots()) {
                fun walk(n: AccessibilityNodeInfo, depth: Int) {
                    if (depth > 30 || out.size >= NodeSummary.MAX_NODES) return
                    if (digitOf(n) == null && n.isVisibleToUser) {
                        val sk = sketch(n)
                        if (sk.viewId.isNotEmpty() || sk.clickable || sk.password || sk.text.isNotEmpty() || sk.desc.isNotEmpty()) out += NodeSummary.line(sk)
                    }
                    for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1) }
                }
                walk(root, 0)
            }
        }
        return out
    }

    /** Vivo's "proximity sensor covered" notice sits on top of the lock screen for a moment after a wake: wait for it, then one swipe up. */
    private fun waitOutProxCover(until: Long) {
        var swiped = false
        while (proxCoverShown()) {
            if (System.currentTimeMillis() >= until) {
                if (swiped) return
                val (w, h) = screenSize()
                runCatching { swipe(w / 2, (h * 0.8).toInt(), w / 2, (h * 0.3).toInt(), 250) }
                swiped = true
            }
            Thread.sleep(200)
        }
    }

    private fun proxCoverShown(): Boolean = runCatching {
        windows.any { it.root?.packageName?.toString() in PROX_COVER_PACKAGES }
    }.getOrDefault(false)

    /** Deletes what was typed into the PIN entry (one delete press per character), never pressing Enter. */
    private fun clearEntry() {
        val len = snapPad().entryLength
        repeat(len.coerceIn(0, 16)) { deleteKey()?.let { press(it) }; Thread.sleep(80) }
    }

    private fun deleteKey(): AccessibilityNodeInfo? {
        var hit: AccessibilityNodeInfo? = null
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (hit != null || depth > 30) return
            val id = n.viewIdResourceName.orEmpty().substringAfterLast('/')
            val d = n.contentDescription?.toString().orEmpty().lowercase()
            if (id == "delete_button" || d == "delete" || d == "backspace" || d.contains("删除")) hit = n
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1) }
        }
        runCatching { keyguardRoots().forEach { walk(it, 0) } }
        return hit
    }

    /** Asks Android to bring up the bouncer (the PIN pad) from the invisible activity; true when it could be started. Waits up to 2 s for the keys. */
    private fun revealWithKeyguardDismiss(): Boolean {
        val km = getSystemService(KeyguardManager::class.java)
        if (km?.isKeyguardLocked != true) return false
        try {
            startActivity(Intent(this, DismissKeyguardActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        } catch (e: Exception) { return false }
        val end = System.currentTimeMillis() + 2000
        while (System.currentTimeMillis() < end) {
            Thread.sleep(200)
            if (keypad().size >= 10) break
        }
        return true
    }

    /** The package that owns the lock screen window (a package name, never its content). */
    private fun keyguardPackage(): String {
        val pkgs = runCatching { windows.mapNotNull { it.root?.packageName?.toString() }.distinct() }.getOrDefault(emptyList())
        return (pkgs.firstOrNull { Regex("systemui|keyguard|lock", RegexOption.IGNORE_CASE).containsMatchIn(it) } ?: pkgs.firstOrNull()).orEmpty()
    }

    private fun digitOf(n: AccessibilityNodeInfo): Char? {
        val t = (n.text?.toString() ?: n.contentDescription?.toString()).orEmpty().trim()
        if (t.length == 1 && t[0] in '0'..'9') return t[0]
        val id = n.viewIdResourceName.orEmpty().substringAfterLast('/')
        return Regex("^key([0-9])$").find(id)?.groupValues?.get(1)?.get(0)
    }

    /**
     * After the last digit on a pad with no entry view ([PinTyping.blindPadHolds]): the pad must still be there (ten keys, ten in the keyguard window,
     * at least the same signs, no SIM/PUK) for Enter to be pressed, and only with a visible Enter key. A keyguard that went away by itself means the PIN
     * was accepted (TYPED, the flow then sees it unlocked). Pad gone with the keyguard still up (an auto-confirm pad that rejected the PIN looks like this): nothing more is pressed and the answer is still TYPED, so the try counts.
     * A dropped key cannot be seen here, so Enter on a short entry costs one try.
     */
    private fun finishBlind(before: Set<String>, typed: PadSnap, keysBefore: Int, swipes: Int, dismissTried: Boolean, firstSwipe: Boolean): PinEntry {
        val holds = PinTyping.blindPadHolds(before, typed)
        val km = getSystemService(KeyguardManager::class.java)
        val gone = !holds && km?.isKeyguardLocked == false && km.isDeviceLocked == false
        if (!holds && !gone) {
            diag = KeypadDiag(keysBefore, typed.keys, swipes, dismissTried, keyguardPackage(), "pad_lost_end", false, signals = typed.signals.toList(), firstSwipe = firstSwipe)
            return PinEntry.TYPED
        }
        val enter = PinTyping.blindEnter(holds, holds && enterKey()?.isVisibleToUser == true)
        diag = KeypadDiag(keysBefore, typed.keys, swipes, dismissTried, keyguardPackage(), if (enter) "submitted_blind" else "auto_submit_blind", false,
            signals = typed.signals.toList(), firstSwipe = firstSwipe)
        if (enter) enterKey()?.let { press(it) }
        return PinEntry.TYPED
    }

    private fun keypad(): Map<Char, AccessibilityNodeInfo> {
        val found = HashMap<Char, AccessibilityNodeInfo>()
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > 30) return
            digitOf(n)?.let { found.putIfAbsent(it, n) }
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1) }
        }
        runCatching { windows.forEach { w -> w.root?.let { walk(it, 0) } } }
        return found
    }

    private fun enterKey(): AccessibilityNodeInfo? {
        var hit: AccessibilityNodeInfo? = null
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (hit != null || depth > 30) return
            val id = n.viewIdResourceName.orEmpty().substringAfterLast('/')
            val d = n.contentDescription?.toString().orEmpty().lowercase()
            if (id == "key_enter" || d == "enter" || d == "ok") hit = n
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1) }
        }
        runCatching { keyguardRoots().forEach { walk(it, 0) } }
        return hit
    }

    private fun press(n: AccessibilityNodeInfo) {
        var c: AccessibilityNodeInfo? = n
        while (c != null && !c.isClickable) c = c.parent
        if (c != null && c.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
        val r = android.graphics.Rect(); n.getBoundsInScreen(r)
        tap(r.centerX(), r.centerY(), 1)
    }

    /** The swipe screen carries no secret: ask Android to dismiss it from a tiny show-when-locked activity; a plain swipe up if that cannot start. */
    override fun dismissKeyguard() {
        val km = getSystemService(KeyguardManager::class.java)
        if (km?.isKeyguardLocked != true) return
        try {
            startActivity(Intent(this, DismissKeyguardActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
            val end = System.currentTimeMillis() + 2500
            while (km.isKeyguardLocked && System.currentTimeMillis() < end) Thread.sleep(100)
        } catch (e: Exception) { /* falls through to the swipe */ }
        if (km.isKeyguardLocked) {
            val (w, h) = screenSize()
            runCatching { swipe(w / 2, (h * 0.8).toInt(), w / 2, (h * 0.25).toInt(), 250) }
        }
    }

    override fun appCert(pkg: String): String {
        val signers = AppSigners.of(packageManager, pkg)
        if (signers.size != 1) throw OpError(VaultReasons.CERT_UNREADABLE, "the app's signing certificate could not be read (or it has several signers)")
        return CertCheck.sha256Hex(signers[0])
    }

    /**
     * Arms the login for this one fill, makes Android ask the autofill service again for the focused field (clear focus and set it
     * again, else a tap on the field), and taps the "Bot Phone login" suggestion that VaultAutofillService offers. The service does the
     * checks (package, signing key, native login screen); VaultAuthActivity hands the login over. Nothing here sees a value.
     */
    override fun vaultFill(req: VaultRequest): String {
        val st = VaultFillState.shared
        if (!VaultSetup.selected(this)) throw OpError(VaultReasons.AUTOFILL_OFF, "Bot Phone Companion is not the phone's autofill service")
        val own = req.pkg
        st.arm(VaultRequest(req.pkg, req.cert, req.username.copyOf(), req.password.copyOf()))
        try {
            val end = System.currentTimeMillis() + 9000
            var clicked = false
            var nudges = 0
            var nextNudge = 0L
            while (System.currentTimeMillis() < end && !st.isDone()) {
                val now = System.currentTimeMillis()
                if (!clicked && now >= nextNudge && nudges < 3) {
                    refocusField(byTap = nudges >= 1)
                    nudges++; nextNudge = now + 2500
                }
                if (!clicked) clicked = clickAutofillChip(own)
                Thread.sleep(150)
            }
            return st.await(500)
        } finally {
            st.cancel()
            VaultAutofillIds.clear()
        }
    }

    private fun refocusField(byTap: Boolean) {
        val f = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return
        if (byTap) {
            val r = android.graphics.Rect(); f.getBoundsInScreen(r)
            runCatching { tap(r.centerX(), r.centerY(), 1) }
        } else {
            f.performAction(AccessibilityNodeInfo.ACTION_CLEAR_FOCUS)
            Thread.sleep(150)
            f.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        }
    }

    /** Taps the Companion's own suggestion in a window that is not the app's: an app cannot get a tap by naming a button alike. */
    private fun clickAutofillChip(appPkg: String): Boolean {
        for (w in runCatching { windows.toList() }.getOrDefault(emptyList())) {
            val root = runCatching { w.root }.getOrNull() ?: continue
            if (root.packageName?.toString() == appPkg) continue
            for (n in root.findAccessibilityNodeInfosByText(VaultFillState.CHIP_TEXT).orEmpty()) {
                var c: AccessibilityNodeInfo? = n
                while (c != null && !c.isClickable) c = c.parent
                if (c != null && c.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            }
        }
        return false
    }

    companion object {
        /** A bright wakelock through one unlock (a bit over the pad cap, the typing and the settle polls). */
        const val UNLOCK_HOLD_MS = 30_000L
        /** The longest the PIN pad may take to be ready (reveal steps included); the control plane waits 25 s for the unlock op. */
        const val PAD_CAP_MS = 12_000L
        const val OVERLAY_WAIT_MS = 2_500L
        /** Vendor overlays that sit over the lock screen after a wake (vivo's proximity-cover notice, `ProxCoverNoticeTouch`). */
        val PROX_COVER_PACKAGES = setOf("com.vivo.daemonService")
        @Volatile var instance: CompanionAccessibilityService? = null
        // Kept across Android's unbind/rebind of the service: a fresh instance would otherwise know no app until the next event.
        @Volatile private var lastPackage = ""
        private val activities = java.util.concurrent.ConcurrentHashMap<String, String>()

        /** "on" (bound), "on, reconnecting" (Android lists it as enabled but it is between binds), or "off". */
        fun stateText(c: android.content.Context): String = when {
            instance != null -> "on"
            runCatching {
                val r = c.contentResolver
                android.provider.Settings.Secure.getInt(r, android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1 &&
                    android.provider.Settings.Secure.getString(r, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                        ?.contains(c.packageName + "/") == true
            }.getOrDefault(false) -> "on, reconnecting"
            else -> "off"
        }
    }
}

/** PhoneActions used by ByopService: forwards to the running accessibility service, or says it is off. */
object ServiceActions : PhoneActions {
    /** Android (and vivo) unbind and rebind the service every few seconds; wait out that gap instead of failing the op. */
    private fun svc(): CompanionAccessibilityService {
        val end = System.currentTimeMillis() + 4000
        while (CompanionAccessibilityService.instance == null && System.currentTimeMillis() < end) Thread.sleep(100)
        return CompanionAccessibilityService.instance ?: throw OpError("no_permission", "the Companion accessibility service is off: the owner has to turn it on in Android settings")
    }
    override fun screen() = svc().screen()
    override fun tap(x: Int, y: Int, count: Int) = svc().tap(x, y, count)
    override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int) = svc().swipe(x1, y1, x2, y2, ms)
    override fun key(key: String) = svc().key(key)
    override fun type(text: String) = svc().type(text)
    override fun launch(pkg: String) = svc().launch(pkg)
    override fun ownLabels() = svc().ownLabels()
    override fun screenshotPngBase64() = svc().screenshotPngBase64()
    override fun screenshotScaled(maxPx: Int, format: String, quality: Int) = svc().screenshotScaled(maxPx, format, quality)
    override fun uiTree() = svc().uiTree()
    override fun uiTrees() = svc().uiTrees()
    override fun notifications() = NotificationCatcher.recent()
    override fun screenSize() = svc().screenSize()
    override fun apps() = svc().apps()
    override fun wake() = svc().wake()
    override fun lockScreen() = svc().lockScreen()
    override fun vaultFill(req: VaultRequest) = svc().vaultFill(req)
    override fun appCert(pkg: String) = svc().appCert(pkg)
    override fun enterPin(pin: String) = svc().enterPin(pin)
    override fun dismissKeyguard() = svc().dismissKeyguard()
    override fun holdAwake() = svc().holdAwake()
    override fun keypadDiag() = svc().keypadDiag()
}

/** Android side of the on-phone app grant question (GrantPrompts): labels from this phone's launcher apps, the Activity opened from the accessibility service like a launch. */
object ServicePromptHost : PromptHost {
    override fun appLabel(pkg: String): String? {
        val svc = CompanionAccessibilityService.instance ?: return null
        val q = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return svc.packageManager.queryIntentActivities(q, 0).firstOrNull { it.activityInfo.packageName == pkg }
            ?.loadLabel(svc.packageManager)?.toString()?.trim()?.ifEmpty { null }
    }
    override fun screenOn(): Boolean = CompanionAccessibilityService.instance?.getSystemService(android.os.PowerManager::class.java)?.isInteractive == true
    override fun show(req: GrantPromptRequest) {
        val svc = CompanionAccessibilityService.instance ?: throw OpError("no_permission", "the Companion accessibility service is off")
        svc.startActivity(Intent(svc, GrantPromptActivity::class.java).putExtra(GrantPromptActivity.EXTRA_ID, req.id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
    }
}
