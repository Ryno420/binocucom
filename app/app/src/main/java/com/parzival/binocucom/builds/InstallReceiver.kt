package com.parzival.binocucom.builds

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.core.content.IntentCompat
import com.parzival.binocucom.BinocucomApp

/** Receives PackageInstaller results (not exported: only our own PendingIntent reaches it). */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val events = (context.applicationContext as BinocucomApp).installEvents
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val event = when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                if (confirm != null) {
                    InstallEvent.NeedsConfirmation(confirm)
                } else {
                    InstallEvent.Failed("Android didn't provide a confirmation screen.")
                }
            }
            PackageInstaller.STATUS_SUCCESS -> InstallEvent.Succeeded
            else -> InstallEvent.Failed(
                installFailureMessage(status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)),
            )
        }
        events.post(event)
    }
}
