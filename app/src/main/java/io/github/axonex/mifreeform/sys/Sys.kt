package io.github.axonex.mifreeform.sys

import android.content.Context
import android.os.Handler
import android.os.Looper
import io.github.axonex.mifreeform.util.MLog
import io.github.axonex.mifreeform.util.Reflect

/**
 * Holder for the system_server services this module talks to. Everything is resolved once,
 * after ActivityManagerService is ready, through ServiceManager + the interface name, so
 * no generated AIDL stub (and no version-specific transaction code) is involved.
 */
object Sys {
    @Volatile
    var context: Context? = null
        private set

    @Volatile
    var ams: Any? = null
        private set

    @Volatile
    var iatm: Any? = null
        private set

    @Volatile
    var iwm: Any? = null
        private set

    @Volatile
    var ipm: Any? = null
        private set

    @Volatile
    var iim: Any? = null
        private set

    @Volatile
    var statusBar: Any? = null
        private set

    val initialized: Boolean get() = context != null

    fun initFromAms(amsInstance: Any): Boolean {
        if (context != null) return true
        val ctx = Reflect.field(amsInstance, "mContext") as? Context
        if (ctx == null) {
            MLog.w("ActivityManagerService.mContext is unavailable")
            return false
        }
        ams = amsInstance
        context = ctx
        iatm = Reflect.asInterface(Reflect.service("activity_task"), "android.app.IActivityTaskManager")
        iwm = Reflect.asInterface(Reflect.service("window"), "android.view.IWindowManager")
        ipm = Reflect.asInterface(Reflect.service("package"), "android.content.pm.IPackageManager")
        iim = Reflect.asInterface(Reflect.service("input"), "android.hardware.input.IInputManager")
        statusBar = Reflect.asInterface(
            Reflect.service("statusbar"),
            "com.android.internal.statusbar.IStatusBarService"
        )
        MLog.i("system services resolved (atm=${iatm != null}, wm=${iwm != null}, im=${iim != null})")
        return true
    }

    fun mainHandler(): Handler = Handler(Looper.getMainLooper())
}
