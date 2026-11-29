package io.github.axonex.mifreeform.hook

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.KeyEvent
import io.github.libxposed.api.XposedModule
import io.github.axonex.mifreeform.util.Const
import io.github.axonex.mifreeform.util.MLog
import io.github.axonex.mifreeform.util.Reflect
import java.io.File

/**
 * SystemUI hooks.
 *
 * Gesture back is handled by the window manager shell, which asks ActivityTaskManager to pick
 * a back target based on the display the gesture started on. A private virtual display never
 * makes it through that path (the shell cannot create its starting window and the SystemUI
 * process crashes with a null Display), so the gesture is intercepted before that request and
 * turned into a regular back key aimed at the floating window's display.
 *
 * The shell process learns which display owns back from a Settings.Global entry (with a file
 * under /data/system as a fallback); the framework's remote preferences are read-only inside
 * hooked processes, so they cannot carry a value written by system_server.
 */
object HookSystemUi {

    private var installed = false

    private var lastLoggedDisplay = -1

    fun install(module: XposedModule, classLoader: ClassLoader) {
        if (installed) return
        installed = true
        hookBackGesture(module, classLoader)
    }

    /** Shell classes live in the SystemUI apk, but the loader that sees them varies by build. */
    private fun loadShellClass(classLoader: ClassLoader): Class<*>? {
        val name = "com.android.wm.shell.back.BackAnimationController"
        val candidates = listOfNotNull(
            classLoader,
            Thread.currentThread().contextClassLoader,
            ClassLoader.getSystemClassLoader()
        )
        for (loader in candidates) {
            try {
                return Class.forName(name, false, loader)
            } catch (_: Throwable) {
            }
        }
        return try {
            Class.forName(name)
        } catch (t: Throwable) {
            MLog.w("class loader could not see $name: $t")
            null
        }
    }

    private fun hookBackGesture(module: XposedModule, classLoader: ClassLoader) {
        MLog.i("installing SystemUI hooks in " + classLoader.javaClass.name)
        val cls = loadShellClass(classLoader)
        if (cls == null) {
            MLog.w("BackAnimationController not found")
            return
        }
        val method = cls.declaredMethods.firstOrNull {
            it.name == "startBackNavigation" && it.parameterCount == 1 &&
                it.parameterTypes[0].name == "android.window.BackTouchTracker"
        } ?: cls.declaredMethods.firstOrNull {
            it.name == "startBackNavigation" && it.parameterCount == 1
        }
        if (method == null) {
            MLog.w("BackAnimationController.startBackNavigation(BackTouchTracker) not found")
            return
        }
        MLog.i("startBackNavigation signature: " + method.parameterTypes.joinToString(",") { it.name })
        try {
            module.hook(method).intercept { chain ->
                // Only consume the gesture when a floating window currently owns the back
                // action; everything else keeps using the platform path.
                val displayId = currentBackDisplay()
                MLog.i("back gesture: hook fired, target display $displayId")
                if (displayId > 0 && injectBack(displayId)) {
                    MLog.i("back gesture: injected BACK into display $displayId")
                    null
                } else {
                    chain.proceed()
                }
            }
            MLog.i("hooked BackAnimationController.startBackNavigation")
        } catch (t: Throwable) {
            MLog.w("failed to hook BackAnimationController: $t")
        }
    }

    /**
     * Reads the display that currently owns the back action. system_server mirrors the value
     * into Settings.Global and a file under /data/system, both of which are readable here.
     */
    private fun currentBackDisplay(): Int {
        val display = settingsBackDisplay() ?: fileBackDisplay()
        if (display != lastLoggedDisplay) {
            lastLoggedDisplay = display
            MLog.i("back state: display $display")
        }
        return display
    }

    private fun settingsBackDisplay(): Int? {
        return try {
            val threadClass = Reflect.cls("android.app.ActivityThread") ?: return null
            val thread = Reflect.callStatic(threadClass, "currentActivityThread") ?: return null
            val context = Reflect.call(thread, "getSystemContext") as? Context ?: return null
            Settings.Global.getInt(context.contentResolver, Const.BACK_STATE_SETTING, 0)
        } catch (t: Throwable) {
            MLog.w("failed to read the back state setting: $t")
            null
        }
    }

    private fun fileBackDisplay(): Int {
        return try {
            File(Const.BACK_STATE_FILE).readText().trim().toIntOrNull() ?: 0
        } catch (t: Throwable) {
            MLog.w("failed to read the back state file: $t")
            0
        }
    }

    /**
     * The navigation bar injects keys through InputManagerGlobal as well, so SystemUI already
     * has the permission to do the same for our display.
     */
    private fun injectBack(displayId: Int): Boolean {
        val globalClass = Reflect.cls("android.hardware.input.InputManagerGlobal") ?: return false
        val global = Reflect.callStatic(globalClass, "getInstance") ?: return false
        val now = SystemClock.uptimeMillis()
        var delivered = true
        for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            val event = KeyEvent(now, now, action, KeyEvent.KEYCODE_BACK, 0)
            event.source = InputDevice.SOURCE_KEYBOARD
            Reflect.call(event, "setDisplayId", displayId)
            // setDisplayId is final on KeyEvent; writing the field is a safety net for ROMs
            // that changed the method.
            if ((Reflect.call(event, "getDisplayId") as? Int) != displayId) {
                Reflect.setField(event, "mDisplayId", displayId)
            }
            val result = Reflect.call(global, "injectInputEvent", event, 0) as? Boolean
            if (result != true) delivered = false
        }
        return delivered
    }
}
