package io.github.axonex.mifreeform.util

import android.content.SharedPreferences
import io.github.libxposed.api.XposedModule

/**
 * Holds the module instance of the current process and exposes the framework's remote
 * preferences, which every process the module runs in shares.
 *
 * The floating window lives in system_server while the gesture back interception lives in
 * SystemUI. Both need a tiny piece of shared state (which display owns the back action), and
 * remote preferences are the mechanism the framework already provides for exactly this.
 */
object ModuleHolder {

    @Volatile
    var module: XposedModule? = null

    private fun prefs(): SharedPreferences? {
        val m = module ?: return null
        return try {
            m.getRemotePreferences(Const.REMOTE_PREFS)
        } catch (t: Throwable) {
            MLog.w("remote preferences are unavailable: $t")
            null
        }
    }

    /** Display that currently owns the system back action, 0 when the default display does. */
    fun getBackDisplay(): Int =
        try {
            prefs()?.getInt(Const.KEY_BACK_DISPLAY, 0) ?: 0
        } catch (t: Throwable) {
            MLog.w("failed to read the back display: $t")
            0
        }

    fun setBackDisplay(displayId: Int) {
        try {
            prefs()?.edit()?.putInt(Const.KEY_BACK_DISPLAY, displayId)?.apply()
        } catch (t: Throwable) {
            MLog.w("failed to publish the back display: $t")
        }
    }
}
