package app.botphone.iphonebridge

import android.content.Context
import android.view.autofill.AutofillManager

object VaultSetup {
    /** True only while this app's autofill service is the one the person selected in Android settings. */
    fun selected(c: Context): Boolean = runCatching {
        c.getSystemService(AutofillManager::class.java)?.hasEnabledAutofillServices() == true
    }.getOrDefault(false)
}
