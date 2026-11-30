package com.parzival.binocucom.builds

import android.content.Intent
import android.content.pm.PackageInstaller
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface InstallEvent {
    /** Android wants the user to confirm; [intent] opens its dialog. */
    class NeedsConfirmation(val intent: Intent) : InstallEvent
    data object Succeeded : InstallEvent
    data class Failed(val message: String) : InstallEvent
}

/** The latest install result, held until a visible screen has dealt with it. */
class InstallEvents {
    private val mutable = MutableStateFlow<InstallEvent?>(null)
    val latest: StateFlow<InstallEvent?> = mutable.asStateFlow()

    fun post(event: InstallEvent) {
        mutable.value = event
    }

    fun handled(event: InstallEvent) {
        mutable.compareAndSet(event, null)
    }
}

fun installFailureMessage(status: Int, detail: String?): String {
    val text = detail.orEmpty()
    return when {
        "UPDATE_INCOMPATIBLE" in text || "signatures do not match" in text ->
            "This build is signed with a different key than the installed app. Android won't update it. " +
                "Uninstalling the old app first works but deletes its data."
        "VERSION_DOWNGRADE" in text -> "A newer version of this app is already installed."
        status == PackageInstaller.STATUS_FAILURE_ABORTED -> "Install cancelled."
        status == PackageInstaller.STATUS_FAILURE_STORAGE -> "Not enough free space to install."
        status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "This build doesn't run on this phone."
        text.isNotBlank() -> "Install failed: $text"
        else -> "Install failed."
    }
}
