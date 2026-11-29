package io.github.axonex.mifreeform.hook

import android.content.Intent
import android.view.InputEvent
import android.view.KeyEvent
import io.github.libxposed.api.XposedModule
import io.github.axonex.mifreeform.sys.Sys
import io.github.axonex.mifreeform.sys.WindowController
import io.github.axonex.mifreeform.util.Const
import io.github.axonex.mifreeform.util.MLog
import io.github.axonex.mifreeform.util.Reflect

/**
 * system_server hooks:
 *  - ActivityManagerService.systemReady -> resolve services and start the window controller
 *  - *checkBroadcastFromSystem -> allow our own broadcast actions (the platform rejects
 *    non-whitelisted actions sent by the system uid)
 */
object HookSystem {

    private var installed = false

    fun install(module: XposedModule, classLoader: ClassLoader) {
        if (installed) return
        installed = true
        hookSystemReady(module, classLoader)
        hookBroadcastCheck(module, classLoader, "com.android.server.am.BroadcastController")
        hookBroadcastCheck(module, classLoader, "com.android.server.am.ActivityManagerService")
        hookInputInjection(module, classLoader)
        hookBackNavigation(module, classLoader)
    }

    /**
     * Predictive back (gesture navigation) never passes through input injection: SystemUI asks
     * ActivityTaskManagerService for a back navigation, and the window manager picks the focused
     * window of [BackAnimationAdapter.mOriginDisplayId]. Pointing that display at the floating
     * window makes the gesture back the window's app instead of the app on the default display.
     */
    private fun hookBackNavigation(module: XposedModule, classLoader: ClassLoader) {
        val cls = Reflect.cls("com.android.server.wm.BackNavigationController", classLoader)
        if (cls == null) {
            MLog.w("BackNavigationController not found")
            return
        }
        val method = cls.declaredMethods.firstOrNull {
            it.name == "startBackNavigation" && it.parameterCount == 2
        }
        if (method == null) {
            MLog.w("BackNavigationController.startBackNavigation not found")
            return
        }
        try {
            module.hook(method).intercept { chain ->
                val adapter = chain.getArg(1)
                val target = WindowController.backTarget()
                if (adapter != null && target != null) {
                    val origin = (Reflect.field(adapter, "mOriginDisplayId") as? Int) ?: -1
                    val displayId = target.windowDisplayId
                    if (origin != displayId) {
                        // This hook runs inside the window manager global lock; calling back into
                        // ActivityTaskManager here would deadlock, so only the parcelable is
                        // changed. The window's task was already focused when it was touched.
                        Reflect.setField(adapter, "mOriginDisplayId", displayId)
                        MLog.i("back gesture: origin display $origin -> $displayId")
                    }
                }
                chain.proceed()
            }
            MLog.i("hooked BackNavigationController.startBackNavigation")
        } catch (t: Throwable) {
            MLog.w("failed to hook startBackNavigation: $t")
        }
    }

    /**
     * The navigation bar injects the back gesture/button through InputManagerService with the
     * default display. While one of our windows was touched recently, reroute that back action
     * to the display of the window instead.
     */
    private fun hookInputInjection(module: XposedModule, classLoader: ClassLoader) {
        val ims = Reflect.cls("com.android.server.input.InputManagerService", classLoader)
        if (ims == null) {
            MLog.w("InputManagerService not found")
            return
        }
        val method = ims.declaredMethods.firstOrNull {
            it.name == "injectInputEvent" && it.parameterCount == 2 &&
                it.parameterTypes[0] == InputEvent::class.java
        }
        if (method == null) {
            MLog.w("InputManagerService.injectInputEvent(InputEvent,int) not found")
            return
        }
        try {
            module.hook(method).intercept { chain ->
                val event = chain.getArg(0) as? InputEvent
                // The second parameter is the injection mode, not a display id: the service
                // forwards the event to the display carried by the event itself.
                if (event is KeyEvent && event.keyCode == KeyEvent.KEYCODE_BACK) {
                    val target = WindowController.backTarget()
                    if (target != null) {
                        val displayId = target.windowDisplayId
                        val eventDisplayId = (Reflect.call(event, "getDisplayId") as? Int) ?: -1
                        if (eventDisplayId != displayId) {
                            // backTarget() already guarantees the window is focused; do not make
                            // another focus transition while the key is being injected.
                            Reflect.call(event, "setDisplayId", displayId)
                            var changed = ((Reflect.call(event, "getDisplayId") as? Int) ?: -1) == displayId
                            if (!changed) {
                                // setDisplayId is final on KeyEvent; fall back to the field.
                                changed = Reflect.setField(event, "mDisplayId", displayId)
                            }
                            MLog.i(
                                "back key: display $eventDisplayId -> $displayId (changed=$changed)"
                            )
                        }
                    }
                }
                chain.proceed()
            }
            MLog.i("hooked InputManagerService.injectInputEvent")
        } catch (t: Throwable) {
            MLog.w("failed to hook injectInputEvent: $t")
        }
    }

    private fun hookSystemReady(module: XposedModule, classLoader: ClassLoader) {
        val ams = Reflect.cls("com.android.server.am.ActivityManagerService", classLoader)
        if (ams == null) {
            MLog.w("ActivityManagerService not found")
            return
        }
        for (method in Reflect.methodsByName(ams, "systemReady")) {
            try {
                module.hook(method).intercept { chain ->
                    val result = chain.proceed()
                    try {
                        if (Sys.initFromAms(chain.thisObject)) WindowController.ensureStarted()
                    } catch (t: Throwable) {
                        MLog.e("post-systemReady initialisation failed", t)
                    }
                    result
                }
                MLog.i("hooked ActivityManagerService.systemReady" + method.parameterTypes.size)
            } catch (t: Throwable) {
                MLog.w("failed to hook systemReady: $t")
            }
        }
    }

    private fun hookBroadcastCheck(
        module: XposedModule,
        classLoader: ClassLoader,
        className: String
    ) {
        val cls = Reflect.cls(className, classLoader) ?: return
        for (method in Reflect.methodsByName(cls, "checkBroadcastFromSystem")) {
            try {
                module.hook(method).intercept { chain ->
                    val intent = chain.getArg(0) as? Intent
                    if (intent != null && Const.isModuleAction(intent.action)) {
                        // Skip the whitelist check for the module's own actions.
                        null
                    } else {
                        chain.proceed()
                    }
                }
                MLog.i("hooked " + cls.simpleName + ".checkBroadcastFromSystem")
            } catch (t: Throwable) {
                MLog.w("failed to hook checkBroadcastFromSystem: $t")
            }
        }
    }
}
