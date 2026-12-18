package app.botphone.iphonebridge

import android.app.PendingIntent
import android.app.assist.AssistStructure
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.CancellationSignal
import android.service.autofill.AutofillService
import android.service.autofill.Dataset
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import android.service.autofill.FillResponse
import android.service.autofill.SaveCallback
import android.service.autofill.SaveRequest
import android.text.InputType
import android.view.View
import android.view.autofill.AutofillId
import android.widget.RemoteViews

/** The signing certificates of an installed app, as DER bytes (empty when Android will not say). */
object AppSigners {
    fun of(pm: PackageManager, pkg: String): List<ByteArray> = try {
        val info = if (Build.VERSION.SDK_INT >= 33) pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
        else @Suppress("DEPRECATION") pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
        val si = info.signingInfo
        when {
            si == null -> emptyList()
            si.hasMultipleSigners() -> si.apkContentsSigners.map { it.toByteArray() }
            else -> si.signingCertificateHistory.takeLast(1).map { it.toByteArray() }
        }
    } catch (_: Exception) { emptyList() }
}

/** The autofill ids of the screen the service last accepted, for the one fill that follows (in memory only). */
object VaultAutofillIds {
    @Volatile var pkg: String = ""
    @Volatile var username: AutofillId? = null
    @Volatile var password: AutofillId? = null
    fun clear() { pkg = ""; username = null; password = null }
}

/**
 * The Companion's Android autofill service. It is only ever armed for one fill by the control plane (VaultFillState); with
 * nothing armed it answers every request with nothing, so it never offers a login on its own. When armed it answers only for the
 * saved app, signed by the saved key, on a native login screen (FillPlanner), and offers a single suggestion that the
 * Companion's accessibility service taps. The username and password are handed over in VaultAuthActivity, after the suggestion
 * was chosen, and never earlier. It never saves anything (onSaveRequest does nothing).
 */
class VaultAutofillService : AutofillService() {
    override fun onFillRequest(request: FillRequest, cancellationSignal: CancellationSignal, callback: FillCallback) {
        val st = VaultFillState.shared
        try {
            val armed = st.peek()
            val structure = request.fillContexts.lastOrNull()?.structure
            val pkg = structure?.activityComponent?.packageName
            if (armed == null || structure == null || pkg == null || pkg != armed.first) { callback.onSuccess(null); return }
            if (!CertCheck.matches(armed.second, AppSigners.of(packageManager, pkg))) {
                st.refuse(VaultReasons.CERT_MISMATCH, true); callback.onSuccess(null); return
            }
            val w = StructureWalker.walk(structure)
            val plan = FillPlanner.plan(w.fields)
            if (!plan.ok) {
                st.refuse(plan.reason, plan.reason in FINAL); callback.onSuccess(null); return
            }
            VaultAutofillIds.pkg = pkg
            VaultAutofillIds.username = if (plan.username >= 0) w.ids[plan.username] else null
            VaultAutofillIds.password = w.ids[plan.password]
            val flags = PendingIntent.FLAG_CANCEL_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val auth = PendingIntent.getActivity(this, 0, Intent(this, VaultAuthActivity::class.java), flags).intentSender
            val chip = RemoteViews(packageName, R.layout.vault_autofill_item)
            val ds = Dataset.Builder(chip).setAuthentication(auth)
            VaultAutofillIds.username?.let { ds.setValue(it, null) }
            ds.setValue(VaultAutofillIds.password!!, null)
            callback.onSuccess(FillResponse.Builder().addDataset(ds.build()).build())
        } catch (e: Throwable) {
            CrashReport.error("autofill request", e)
            callback.onSuccess(null)
        }
    }

    override fun onSaveRequest(request: SaveRequest, callback: SaveCallback) { callback.onSuccess() }

    companion object {
        /** Refusals that cannot get better on this screen end the fill at once; the others wait for a better one. */
        val FINAL = setOf(VaultReasons.WEBVIEW, VaultReasons.MULTIPLE_PASSWORD_FIELDS, VaultReasons.REVEALED, VaultReasons.CERT_MISMATCH)
    }
}

class WalkedStructure(val fields: List<FieldNode>, val ids: List<AutofillId?>)

/** Reads an AssistStructure into FieldNodes (in screen order), with web content marked. */
object StructureWalker {
    private const val CLASS_MASK = InputType.TYPE_MASK_CLASS
    private const val VAR_MASK = InputType.TYPE_MASK_VARIATION

    fun walk(s: AssistStructure): WalkedStructure {
        val fields = ArrayList<FieldNode>(); val ids = ArrayList<AutofillId?>()
        for (i in 0 until s.windowNodeCount) node(s.getWindowNodeAt(i).rootViewNode, false, fields, ids, 0)
        return WalkedStructure(fields, ids)
    }

    private fun node(n: AssistStructure.ViewNode, webAbove: Boolean, fields: MutableList<FieldNode>, ids: MutableList<AutofillId?>, depth: Int) {
        if (depth > 60 || fields.size > 400) return
        val web = webAbove || n.className == "android.webkit.WebView" || n.webDomain != null || n.htmlInfo != null
        val cls = n.inputType and CLASS_MASK
        val variation = n.inputType and VAR_MASK
        val text = n.autofillType == View.AUTOFILL_TYPE_TEXT && n.autofillId != null && (cls == InputType.TYPE_CLASS_TEXT || cls == InputType.TYPE_CLASS_NUMBER)
        if (text) {
            val hinted = n.autofillHints?.any { it.equals("password", true) } == true
            val visiblePw = cls == InputType.TYPE_CLASS_TEXT && variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            val pw = (cls == InputType.TYPE_CLASS_TEXT && (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)) ||
                (cls == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) || (hinted && !visiblePw)
            fields += FieldNode(fields.size, true, pw, visiblePw, n.isFocused, web, n.visibility == View.VISIBLE)
            ids += n.autofillId
        }
        for (c in 0 until n.childCount) node(n.getChildAt(c), web, fields, ids, depth + 1)
    }
}
