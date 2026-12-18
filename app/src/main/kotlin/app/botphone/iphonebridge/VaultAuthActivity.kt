package app.botphone.iphonebridge

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.service.autofill.Dataset
import android.view.autofill.AutofillManager
import android.view.autofill.AutofillValue
import android.widget.RemoteViews

/**
 * The step after the "Bot Phone login" suggestion was chosen: no screen of its own. It checks once more that the app in front is
 * still the armed one with the saved key, takes the armed login (once) and returns it to Android as the dataset to fill.
 * Anything wrong returns "cancelled", so nothing is filled.
 */
class VaultAuthActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val st = VaultFillState.shared
        var ok = false
        try {
            val armed = st.peek()
            val front = CompanionAccessibilityService.instance?.screen()?.packageName.orEmpty()
            val userId = VaultAutofillIds.username; val passId = VaultAutofillIds.password
            if (armed != null && passId != null && VaultAutofillIds.pkg == armed.first && front == armed.first &&
                CertCheck.matches(armed.second, AppSigners.of(packageManager, armed.first))) {
                val login = st.take()
                if (login != null) {
                    val ds = Dataset.Builder(RemoteViews(packageName, R.layout.vault_autofill_item))
                    userId?.let { ds.setValue(it, AutofillValue.forText(login.first)) }
                    ds.setValue(passId, AutofillValue.forText(login.second))
                    setResult(RESULT_OK, Intent().putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, ds.build()))
                    ok = true
                }
            }
        } catch (e: Throwable) {
            CrashReport.error("vault auth", e)
        }
        if (ok) st.done() else { st.refuse(VaultReasons.FIELD_NOT_FILLED, true); setResult(RESULT_CANCELED) }
        VaultAutofillIds.clear()
        finish()
    }
}
