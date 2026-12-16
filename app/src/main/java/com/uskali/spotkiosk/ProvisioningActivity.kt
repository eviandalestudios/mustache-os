package com.uskali.spotkiosk

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log

/**
 * QR-code setup (no PC). On a factory-reset device the parent taps the welcome screen 6 times
 * and scans the Mustache OS QR code; Android downloads the APK and makes us device owner.
 *
 * Android 10+ asks the DPC two questions during that flow, through these two actions:
 *  - GET_PROVISIONING_MODE: "fully managed device or work profile?" We always answer fully managed.
 *  - ADMIN_POLICY_COMPLIANCE: "set yourself up now." applyPolicy() defers itself until the
 *    wizard is done (see Kiosk.applyPolicy), so this just confirms.
 * Android 9 (the G7) skips both and calls AdminReceiver.onProfileProvisioningComplete instead.
 */
class ProvisioningActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when (intent?.action) {
            DevicePolicyManager.ACTION_GET_PROVISIONING_MODE -> {
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                    DevicePolicyManager.PROVISIONING_MODE_FULLY_MANAGED_DEVICE else 1
                Log.i(AdminReceiver.TAG, "Provisioning mode requested; answering fully managed")
                setResult(RESULT_OK, Intent().putExtra(DevicePolicyManager.EXTRA_PROVISIONING_MODE, mode))
            }
            DevicePolicyManager.ACTION_ADMIN_POLICY_COMPLIANCE -> {
                Log.i(AdminReceiver.TAG, "Admin policy compliance: applying kiosk policy")
                runCatching { Kiosk.applyPolicy(this) }
                    .onFailure { Log.w(AdminReceiver.TAG, "applyPolicy during setup: ${it.message}") }
                setResult(RESULT_OK)
            }
            else -> setResult(RESULT_CANCELED)
        }
        finish()
    }
}
