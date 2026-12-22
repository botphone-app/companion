package app.botphone.iphonebridge

import android.Manifest
import android.app.Activity
import android.app.AppOpsManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * "Use this phone". One tap on "Sign in / Link this phone" opens botphone.app (browser sign-in, no code to type); the app then walks
 * straight into each missing setup step and comes back by itself. The checklist is only a summary and repair view. Browser sign-in
 * with the 3-digit match code is the only way to link; the typed pairing code is gone (Dec 21 2026).
 */
class UseThisPhoneActivity : Activity() {
    private lateinit var st: ByopSettings
    private lateinit var content: LinearLayout
    private val ui = Handler(Looper.getMainLooper())
    private val tick = object : Runnable { override fun run() { advance(); ui.postDelayed(this, 1000) } }
    private var launchedFor: SetupStep? = null
    private var showChecklist = false
    private val claim = ClaimGate()
    private var notifAsked = false
    private var lastPoll = 0L
    private var linkMessage = ""
    private var updateMsg = ""
    private var updateUrl: String? = null
    private var updateBusy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        st = ByopSettings(this)
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 48, 32, 32) }
        setContentView(ScrollView(this).apply { addView(content) })
        handleLink(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); handleLink(intent) }

    /** The return link only says which request to collect; the credential still needs this app's secret verifier. */
    private fun handleLink(i: Intent?) {
        val d = i?.data ?: return
        val id = LinkSignIn.requestFromLink(d.scheme, d.host, d.getQueryParameter("request")) ?: return
        if (id == st.pendingRequest) { lastPoll = 0; poll() }
        else if (id == Settings(this).pendingRequest) {  // the "Drive my iPhone" sign-in shares this return link
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP).setData(d))
            finish()
        }
    }

    override fun onResume() {
        super.onResume(); CrashReport.send("app opened")
        // the accessibility switch was turned off while the link was running: walk the person back to the one page that fixes it
        if (st.paired && ByopService.Runtime.running && CompanionAccessibilityService.stateText(this) == "off" && !st.guided) { st.guided = true; launchedFor = null }
        ui.post(tick)
    }
    override fun onPause() { ui.removeCallbacks(tick); super.onPause() }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        advance()
    }

    // ---- live readings ---------------------------------------------------------------------------------------------------------
    private fun snapshot(): SetupSnapshot {
        val a11y = CompanionAccessibilityService.stateText(this) != "off"
        return SetupSnapshot(
            linked = st.paired,
            notifications = getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled(),
            accessibility = a11y,
            batteryUnrestricted = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName),
            running = ByopService.Runtime.running,
            restricted = !a11y && restrictedSettings(),
            a11yTried = st.a11yTried,
            vivoFamily = DebugBrand.vivoFamily(this, SetupChecklist.vivoFamily(Build.MANUFACTURER, Build.BRAND)),
        )
    }

    private fun restrictedSettings(): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        val op: Boolean? = runCatching {
            val m = getSystemService(AppOpsManager::class.java).unsafeCheckOpNoThrow("android:access_restricted_settings", applicationInfo.uid, packageName)
            m == AppOpsManager.MODE_IGNORED
        }.getOrNull()
        val installer = runCatching {
            if (Build.VERSION.SDK_INT >= 30) packageManager.getInstallSourceInfo(packageName).getInstallingPackageName() else @Suppress("DEPRECATION") packageManager.getInstallerPackageName(packageName)
        }.getOrNull()
        return SetupChecklist.restricted(Build.VERSION.SDK_INT, op, SetupChecklist.installedFromStore(installer))
    }

    // ---- the walk ----------------------------------------------------------------------------------------------------------------
    private fun advance() {
        pollIfPending()
        val s = snapshot()
        val line = "app status: link=${ByopService.Runtime.state} next=${SetupChecklist.next(s)} a11y=${s.accessibility} restricted=${s.restricted}"
        if (line != lastLogged) { lastLogged = line; CrashReport.note(line) }
        if (s.linked && SetupChecklist.ready(s)) st.guided = false
        val step = SetupChecklist.next(s)
        if (s.linked && st.guided && step != null && step != launchedFor && !claim.busy) {
            launchedFor = step
            launch(step, s)
        }
        render(s)
    }

    private var lastLogged = ""

    private fun launch(step: SetupStep, s: SetupSnapshot) {
        when (step) {
            SetupStep.NOTIFICATIONS ->
                if (Build.VERSION.SDK_INT >= 33 && !notifAsked) { notifAsked = true; requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7) }
                else openNotificationSettings()
            SetupStep.ACCESSIBILITY -> openAccessibility(s)
            SetupStep.BATTERY -> requestBattery()
            SetupStep.START -> startForegroundService(Intent(this, ByopService::class.java))
            SetupStep.LINK -> {}
        }
    }

    private fun tryStart(i: Intent): Boolean = try { startActivity(i); true } catch (e: ActivityNotFoundException) { false } catch (e: SecurityException) { false }

    private fun openNotificationSettings() {
        tryStart(Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(AndroidSettings.EXTRA_APP_PACKAGE, packageName)) || openAppInfo()
    }

    private fun openAppInfo(): Boolean = tryStart(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))

    /** Straight to this service's own page; on Android before 12 or when the page does not exist, the accessibility list. */
    private fun openAccessibility(s: SetupSnapshot) {
        if (SetupChecklist.a11yOpensAppInfo(s)) { openAppInfo(); return }
        st.a11yTried = true
        val svc = SetupIntents.serviceComponent(packageName)
        val details = Intent(SetupIntents.A11Y_DETAILS).putExtra(Intent.EXTRA_COMPONENT_NAME, ComponentName(packageName, "$packageName.CompanionAccessibilityService").flattenToString())
        val args = Bundle().apply { putString(":settings:fragment_args_key", svc) }
        details.putExtra(":settings:fragment_args_key", svc).putExtra(":settings:show_fragment_args", args)
        if (!tryStart(details)) tryStart(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun requestBattery() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) return
        val ask = Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
        if (!tryStart(ask) && !tryStart(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))) openAppInfo()
    }

    private fun openVivoPopups() {
        for ((pkg, cls) in SetupIntents.vivoPopups(Build.MANUFACTURER, Build.BRAND)) {
            if (tryStart(Intent().setComponent(ComponentName(pkg, cls)).putExtra("packagename", packageName))) return
        }
        openAppInfo()
    }

    private fun openOemBackground() {
        for ((pkg, cls) in SetupIntents.oemBackground(Build.MANUFACTURER, Build.BRAND)) {
            if (tryStart(Intent().setComponent(ComponentName(pkg, cls)))) return
        }
        openAppInfo()
    }

    // ---- sign in ----------------------------------------------------------------------------------------------------------------
    private fun beginSignIn() {
        linkMessage = ""
        val verifier = LinkSignIn.newVerifier()
        val server = st.server
        Thread {
            try {
                val (id, match) = Pairing.startLink(server, LinkSignIn.challenge(verifier), Build.MODEL)
                st.pendingVerifier = verifier; st.pendingRequest = id; st.pendingMatch = match; st.pendingSince = System.currentTimeMillis()
                ui.post { openApprovePage(); advance() }
            } catch (e: Exception) { ui.post { linkMessage = e.message ?: "Could not start sign-in."; advance() } }
        }.start()
    }

    private fun openApprovePage() {
        val id = st.pendingRequest ?: return
        if (!tryStart(Intent(Intent.ACTION_VIEW, Uri.parse(LinkSignIn.approveUrl(st.server, id))))) {
            linkMessage = "No browser found. Open " + LinkSignIn.approveUrl(st.server, id) + " on any device where you are signed in."
        }
    }

    private fun pollIfPending() {
        val id = st.pendingRequest ?: return
        if (System.currentTimeMillis() - st.pendingSince > LinkSignIn.TTL_MS) { st.clearPending(); linkMessage = LinkSignIn.message(LinkSignIn.Claim.Expired); return }
        if (claim.busy || System.currentTimeMillis() - lastPoll < 2000) return
        poll(id)
    }

    private fun poll(id0: String? = null) {
        val id = id0 ?: st.pendingRequest ?: return
        val verifier = st.pendingVerifier ?: return
        if (!claim.tryStart()) return
        lastPoll = System.currentTimeMillis()
        val server = st.server
        Thread {
            val r = try { Pairing.claimLink(server, id, verifier) } catch (e: Exception) { LinkSignIn.Claim.Pending }
            ui.post {
                claim.finish()
                when (r) {
                    is LinkSignIn.Claim.Linked -> {
                        st.credential = r.credentials.credential; st.phoneName = r.credentials.phoneName
                        st.clearPending(); st.guided = true; launchedFor = null; showChecklist = false; linkMessage = ""
                    }
                    is LinkSignIn.Claim.Pending -> {}
                    else -> { st.clearPending(); linkMessage = LinkSignIn.message(r) }
                }
                advance()
            }
        }.start()
    }

    // ---- drawing ----------------------------------------------------------------------------------------------------------------
    private fun text(t: String, size: Float = 15f, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setPadding(0, 12, 0, 12); if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }
    private fun button(t: String, f: () -> Unit) = Button(this).apply { text = t; isAllCaps = false; setOnClickListener { f() } }
    private fun link(t: String, f: () -> Unit) = TextView(this).apply {
        text = t; textSize = 14f; setPadding(0, 24, 0, 24); setTextColor(0xFF1A5FB4.toInt()); setOnClickListener { f() }
    }

    private fun render(s: SetupSnapshot) {
        content.removeAllViews()
        when {
            !s.linked && st.pendingRequest != null -> renderWaiting()
            !s.linked -> renderSignIn()
            SetupChecklist.ready(s) && !showChecklist -> renderReady()
            st.guided && !showChecklist -> renderStep(s)
            else -> renderChecklist(s)
        }
        DebugBrand.controls(this, content) { advance() }
        if (!s.linked && st.pendingRequest != null || st.guided && !showChecklist && !SetupChecklist.ready(s)) return
        addVersionBlock()
    }

    /** The version and "Check for updates": on the sign-in, ready and checklist screens (not mid-step, where it would crowd the guide). */
    private fun addVersionBlock() {
        content.addView(text(UpdateCheck.versionLine(), 13f))
        content.addView(button(if (updateBusy) "Checking\u2026" else "Check for updates") { checkForUpdates() }.apply { isEnabled = !updateBusy })
        if (updateMsg.isNotEmpty()) content.addView(text(updateMsg, 13f))
        updateUrl?.let { url -> content.addView(button("Download the update") { if (!tryStart(Intent(Intent.ACTION_VIEW, Uri.parse(url)))) { updateMsg = "No browser found. Open $url on this phone."; advance() } }) }
    }

    private fun checkForUpdates() {
        if (updateBusy) return
        updateBusy = true; updateMsg = ""; updateUrl = null
        val server = st.server
        Thread {
            val r = UpdateCheck.check(server)
            ui.post {
                updateBusy = false; updateMsg = UpdateCheck.message(r)
                updateUrl = (r as? UpdateCheck.Result.Newer)?.url
                updateUrl?.let { u -> if (!tryStart(Intent(Intent.ACTION_VIEW, Uri.parse(u)))) updateMsg += " No browser found. Open $u on this phone." }
                advance()
            }
        }.start()
    }

    private fun renderSignIn() {
        content.addView(text("Use this phone", 22f, true))
        content.addView(text("Let the bots you allow in Bot Phone see this screen and tap, swipe and type. They never get your passwords: banking, " +
            "password-manager and settings apps are off limits, and a locked screen stops everything. You can Stop connection at any time from the notification."))
        if (linkMessage.isNotEmpty()) content.addView(text(linkMessage).apply { setTextColor(0xFFB00020.toInt()) })
        content.addView(button("Sign in / Link this phone") { beginSignIn() })
        content.addView(text("This opens botphone.app. Sign in there if you are not signed in, check the phone's name and tap Approve. " +
            "You come straight back here.", 13f))
    }

    private fun renderWaiting() {
        content.addView(text("Waiting for your approval", 22f, true))
        content.addView(text("Approve this phone on botphone.app, then you come back here by yourself. Nothing is linked until you tap Approve."))
        if (st.pendingMatch.isNotEmpty()) {
            content.addView(text("Tap this code on botphone.app:"))
            content.addView(text(st.pendingMatch, 44f, true))
        }
        if (linkMessage.isNotEmpty()) content.addView(text(linkMessage))
        content.addView(button("Open botphone.app again") { openApprovePage() })
        content.addView(link("Cancel") { st.clearPending(); linkMessage = ""; advance() })
    }

    /** The guided walk: one step at a time, the same one-tap button that was just opened for you, nothing else to navigate. */
    private fun renderStep(s: SetupSnapshot) {
        val step = SetupChecklist.next(s) ?: return
        val n = step.ordinal
        content.addView(text("Step $n of 4: ${step.title}", 20f, true))
        content.addView(text(stepWords(step, s)))
        content.addView(button(stepButton(step, s)) { launchedFor = step; launch(step, s); advance() })
        if (step == SetupStep.BATTERY && s.vivoFamily) {
            content.addView(button("Open vivo auto-start and background settings") { openOemBackground() })
            content.addView(button("Open vivo background pop-up settings") { openVivoPopups() })
        }
        content.addView(link("Show the whole checklist") { showChecklist = true; advance() })
    }

    private fun stepWords(step: SetupStep, s: SetupSnapshot) = when (step) {
        SetupStep.NOTIFICATIONS -> "The notification is how you see that a bot is using this phone and how you Stop connection. Allow it in the prompt Android shows."
        SetupStep.ACCESSIBILITY -> SetupChecklist.a11yNote(s) + "\n\nAndroid does not let any app switch this on for you; the button opens the right page."
        SetupStep.BATTERY -> "So Android does not put the link to sleep while a bot works. Allow it in the prompt. " +
            if (s.vivoFamily) "On vivo/iQOO also allow auto-start and background activity below (best effort: the screen differs between versions). " + SetupChecklist.VIVO_POPUP_NOTE else ""
        SetupStep.START -> "Starting the link now."
        SetupStep.LINK -> ""
    }

    private fun stepButton(step: SetupStep, s: SetupSnapshot) = when (step) {
        SetupStep.NOTIFICATIONS -> if (notifAsked) "Open notification settings" else "Allow notifications"
        SetupStep.ACCESSIBILITY -> SetupChecklist.a11yButton(s)
        SetupStep.BATTERY -> "Allow background activity"
        SetupStep.START -> "Start connection"
        SetupStep.LINK -> ""
    }

    private fun renderReady() {
        content.addView(text("Ready", 24f, true))
        val rt = ByopService.Runtime
        content.addView(text("${st.phoneName ?: "This phone"} is linked and running.\nLink: ${rt.state}\n" +
            "Bots can use it only if you shared it with them by name in Bot Phone. Stop the connection any time from the notification."))
        content.addView(button("Stop connection") { startService(Intent(this, ByopService::class.java).setAction(ByopService.ACTION_STOP)) })
        content.addView(text("Saved logins (optional): to let a bot sign in to an app with a login you saved on botphone.app, choose Bot Phone Companion as the phone's autofill service.", 13f))
        content.addView(link("Choose the autofill service") { chooseAutofill() })
        content.addView(link("Setup checklist") { showChecklist = true; advance() })
        content.addView(link("Unlock after a remote wake (optional)") { startActivity(Intent(this, UnlockSettingsActivity::class.java)) })
        content.addView(View(this).apply { minimumHeight = (UnlinkConfirm.GAP_DP * resources.displayMetrics.density).toInt() })
        content.addView(link("Unlink this phone") { confirmUnlink() }.apply { setTextColor(0xFFB3261E.toInt()) })
    }

    private fun chooseAutofill() {
        try { startActivity(Intent(AndroidSettings.ACTION_REQUEST_SET_AUTOFILL_SERVICE, Uri.parse("package:$packageName"))) }
        catch (_: Exception) { Toast.makeText(this, "Open Settings, search for Autofill service and choose Bot Phone Companion.", Toast.LENGTH_LONG).show() }
    }

    /** Summary and repair: every item read live; "Fix" jumps to the one page that repairs the first missing item. */
    private fun renderChecklist(s: SetupSnapshot) {
        content.addView(text("Setup checklist", 22f, true))
        content.addView(text(SetupChecklist.summary(s)))
        for (step in SetupStep.values()) {
            val ok = SetupChecklist.done(s, step)
            content.addView(text((if (ok) "\u2705  " else "\u2b1c  ") + step.title, 16f))
            if (!ok && step == SetupChecklist.next(s) && step != SetupStep.LINK) {
                content.addView(text(stepWords(step, s), 13f))
                content.addView(button("Fix: " + stepButton(step, s)) { st.guided = true; launchedFor = step; showChecklist = false; launch(step, s); advance() })
                if (step == SetupStep.BATTERY && s.vivoFamily) {
                    content.addView(button("Open vivo auto-start and background settings") { openOemBackground() })
                    content.addView(button("Open vivo background pop-up settings") { openVivoPopups() })
                }
            }
        }
        if (s.linked) {
            content.addView(text("Link: ${ByopService.Runtime.state}\nPhone: ${st.phoneName ?: "-"}", 13f))
            content.addView(link(if (SetupChecklist.ready(s)) "Back" else "Walk me through it") { showChecklist = false; st.guided = !SetupChecklist.ready(s); launchedFor = null; advance() })
            content.addView(link("Unlink this phone") { unlink() })
        }
    }

    private fun confirmUnlink() {
        android.app.AlertDialog.Builder(this).setTitle(UnlinkConfirm.TITLE).setMessage(UnlinkConfirm.MESSAGE)
            .setNegativeButton(UnlinkConfirm.NO, null).setPositiveButton(UnlinkConfirm.YES) { _, _ -> unlink() }.show()
    }

    private fun unlink() {
        val cred = st.credential; val srv = st.server
        startService(Intent(this, ByopService::class.java).setAction(ByopService.ACTION_STOP))
        Thread { if (cred != null) Pairing.unlink(srv, cred); st.clear(); ui.post { showChecklist = false; advance() } }.start()
    }
}
