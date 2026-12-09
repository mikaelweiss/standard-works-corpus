package dev.openchatui.ui.foundation

import android.content.Context
import android.content.pm.PackageManager

/**
 * Asks the person for Android runtime permissions at the moment a feature needs them, such as the
 * microphone for dictation or location for the Location connector. Hosts implement this with an
 * activity result launcher; opt-in modules only call it.
 */
public fun interface RuntimePermissionRequester {
    /** Shows the system prompt if needed. Returns `true` when every permission in [permissions] is granted afterward. */
    public suspend fun request(permissions: List<String>): Boolean
}

public object RuntimePermissions {
    public fun granted(context: Context, permissions: List<String>): Boolean =
        permissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** Grants when [permissions] are already granted, and asks [requester] otherwise. */
    public suspend fun ensure(context: Context, permissions: List<String>, requester: RuntimePermissionRequester?): Boolean {
        if (granted(context, permissions)) return true
        return requester?.request(permissions) == true && granted(context, permissions)
    }
}
