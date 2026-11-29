package io.github.axonex.mifreeform.hook

import android.content.Intent
import io.github.axonex.mifreeform.sys.Sys
import io.github.axonex.mifreeform.sys.WindowController
import io.github.axonex.mifreeform.util.Const
import io.github.axonex.mifreeform.util.MLog
import io.github.axonex.mifreeform.util.Reflect
import io.github.libxposed.api.XposedModule

/**
 * system_server hooks:
 *  - ActivityManagerService.systemReady -> resolve services and start the window controller
 *  - *checkBroadcastFromSystem -> allow our own broadcast actions (the platform rejects
 *    non-whitelisted actions sent by the system uid)
 *
 * Focus, input, IME, back and the task lifecycle are all handled by the system for freeform
 * tasks, so there is no input injection or back rerouting here any more.
 */
object HookSystem {

    private var installed = false

    fun install(module: XposedModule, classLoader: ClassLoader) {
        if (installed) return
        installed = true
        hookSystemReady(module, classLoader)
        hookBroadcastCheck(module, classLoader, "com.android.server.am.BroadcastController")
        hookBroadcastCheck(module, classLoader, "com.android.server.am.ActivityManagerService")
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
                        if (Sys.initFromAms(chain.thisObject)) WindowController.start()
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
