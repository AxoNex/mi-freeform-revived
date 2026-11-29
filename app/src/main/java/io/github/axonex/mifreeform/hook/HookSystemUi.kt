package io.github.axonex.mifreeform.hook

import android.content.ContentResolver
import android.content.Context
import android.database.ContentObserver
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.view.InputDevice
import android.view.KeyEvent
import io.github.libxposed.api.XposedModule
import io.github.axonex.mifreeform.util.Const
import io.github.axonex.mifreeform.util.MLog
import io.github.axonex.mifreeform.util.Reflect
import java.util.concurrent.Executors

/**
 * SystemUI hooks.
 *
 * Gesture back is handled by the window manager shell, which asks ActivityTaskManager to pick
 * a back target based on the display the gesture started on. A private virtual display never
 * makes it through that path (the shell cannot create its starting window and the SystemUI
 * process crashes with a null Display), so the gesture is intercepted before that request and
 * turned into a regular back key aimed at the floating window's display.
 *
 * The shell process learns which display owns back from a Settings.Global entry written by
 * system_server; the framework's remote preferences are read-only inside hooked processes and
 * the SystemUI process cannot read files under /data/system.
 */
object HookSystemUi {

    private var installed = false

    /** Display that currently owns back, mirrored from Settings.Global by a content observer. */
    @Volatile
    private var backDisplay = 0

    private var observing = false
    private var resolver: ContentResolver? = null
    private var appContext: Context? = null

    /**
     * Injecting a key into another display can block for seconds while the dispatcher is busy,
     * and the hook runs on the SystemUI input thread: the injection has to happen off it.
     */
    private val injection = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "MiFreeFormBack")
    }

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
                // action and its display still exists; everything else keeps the platform path.
                val displayId = currentBackDisplay()
                if (displayId > 0 && displayUsable(displayId)) {
                    queueBack(displayId)
                    null
                } else {
                    if (displayId > 0) MLog.w("back gesture: display $displayId is gone")
                    chain.proceed()
                }
            }
            MLog.i("hooked BackAnimationController.startBackNavigation")
        } catch (t: Throwable) {
            MLog.w("failed to hook BackAnimationController: $t")
        }
    }

    /** Reads the display that owns the back action, refreshing the observer on first use. */
    private fun currentBackDisplay(): Int {
        ensureObserving()
        return backDisplay
    }

    private fun ensureObserving() {
        if (observing) return
        val context = context() ?: return
        val contentResolver = context.contentResolver ?: return
        resolver = contentResolver
        val handler = Handler(Looper.getMainLooper())
        val observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) {
                refresh()
            }
        }
        try {
            contentResolver.registerContentObserver(
                Settings.Global.getUriFor(Const.BACK_STATE_SETTING),
                false,
                observer
            )
            observing = true
        } catch (t: Throwable) {
            MLog.w("failed to observe the back state: $t")
        }
        refresh()
    }

    private fun refresh() {
        update(readGlobal() ?: 0)
    }

    private fun update(value: Int) {
        val changed = value != backDisplay
        backDisplay = value
        if (changed) MLog.i("back state: display $value")
    }

    private fun readGlobal(): Int? {
        val contentResolver = resolver ?: return null
        return try {
            Settings.Global.getInt(contentResolver, Const.BACK_STATE_SETTING, 0)
        } catch (t: Throwable) {
            MLog.w("failed to read the back state setting: $t")
            null
        }
    }

    /**
     * SystemUI runs under its own uid, so the resolver has to come from its own package
     * context: the "android" package context is rejected with
     * "Package android does not belong to <systemui uid>" when reading settings.
     */
    private fun context(): Context? {
        appContext?.let { return it }
        val threadClass = Reflect.cls("android.app.ActivityThread")
        val thread = threadClass?.let { Reflect.callStatic(it, "currentActivityThread") }
        val candidates = listOfNotNull(
            thread?.let {
                val application = Reflect.call(it, "getApplication")
                (application as? Context) ?: (application as? android.app.Application)?.applicationContext
            },
            thread?.let { Reflect.call(it, "getSystemUiContext") as? Context },
            threadClass?.let { Reflect.callStatic(it, "currentApplication") as? Context }
        )
        for (candidate in candidates) {
            if (candidate.contentResolver == null) continue
            appContext = candidate
            return candidate
        }
        MLog.w("no context available to read the back state")
        return null
    }

    private fun displayUsable(displayId: Int): Boolean {
        val context = context() ?: return false
        val manager = context.getSystemService(DisplayManager::class.java) ?: return false
        val display = try {
            manager.getDisplay(displayId)
        } catch (t: Throwable) {
            null
        } ?: return false
        return display.state != Display.STATE_OFF
    }

    private fun queueBack(displayId: Int) {
        try {
            injection.execute {
                if (injectBack(displayId)) {
                    MLog.i("back gesture: injected BACK into display $displayId")
                } else {
                    MLog.w("back gesture: BACK injection into display $displayId failed")
                }
            }
        } catch (t: Throwable) {
            MLog.w("back gesture: could not queue the injection: $t")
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
