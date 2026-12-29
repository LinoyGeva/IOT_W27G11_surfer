package org.aerovision.hub

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Resume enabled controller services; never starts recording or requests permissions. */
class PhoneSetupBoot : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            PhoneSetupService.resumeIfEnabled(context)
            SessionButtonService.startIfEnabled(context)
        }
    }
}
