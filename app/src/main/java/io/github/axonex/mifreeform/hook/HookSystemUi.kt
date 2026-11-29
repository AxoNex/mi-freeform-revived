package io.github.axonex.mifreeform.hook

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import io.github.libxposed.api.XposedModule
import io.github.axonex.mifreeform.util.Const
import io.github.axonex.mifreeform.util.MLog
import io.github.axonex.mifreeform.util.Reflect

/**
 * SystemUI hooks.
 *
 * Gesture back is handled by the window manager shell, which asks ActivityTaskManager to pick
 * a back target based on the display the gesture started on. A private virtual display never
 * makes it through that path (the shell cannot create its starting window and the SystemUI
 * process crashes with a null Display), so the gesture is intercepted before that request and
 * turned into a regular back key aimed at the floating window's display.
 *
 * The shell process learns which display owns back from a broadcast sent by system_server; the
 * broadcast is only sent when the owner changes, and SystemUI asks for a refresh when it starts
 * observing.
 */
object HookSystemUi {

    private var installed = false

    @Volatile
    private var backDisplay = 0

    @Volatile
    private var receiverReady = false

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
     * Registers the state receiver on first use. The shell may load long before the module can
     * reach an application context, so registration is deferred to the first gesture.
     */
    private fun currentBackDisplay(): Int {
        if (receiverReady) return backDisplay
        try {
            val context = applicationContext()
            if (context != null) {
                val filter = IntentFilter(Const.ACTION_BACK_STATE)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
                } else {
                    @Suppress("DEPRECATION")
                    context.registerReceiver(receiver, filter)
                }
                receiverReady = true
                MLog.i("observing back state broadcasts")
                // Ask system_server for the current owner; the first gesture may already own it.
                context.sendBroadcast(Intent(Const.ACTION_GET_BACK_STATE))
            }
        } catch (t: Throwable) {
            MLog.w("failed to observe back state: $t")
        }
        return backDisplay
    }

    private fun applicationContext(): Context? {
        val activityThread = Reflect.cls("android.app.ActivityThread") ?: return null
        val app = Reflect.callStatic(activityThread, "currentApplication") as? Context
        if (app != null) return app
        val thread = Reflect.callStatic(activityThread, "currentActivityThread") ?: return null
        return Reflect.call(thread, "getApplication") as? Context
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != Const.ACTION_BACK_STATE) return
            backDisplay = intent.getIntExtra(Const.EXTRA_DISPLAY, 0)
            // Let system_server know the SystemUI hook is alive; it logs this once.
            try {
                context?.sendBroadcast(
                    Intent(Const.ACTION_BACK_PING)
                        .setPackage(Const.MODULE_PKG)
                        .putExtra(Const.EXTRA_DISPLAY, backDisplay)
                )
            } catch (_: Throwable) {
            }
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
