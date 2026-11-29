package io.github.axonex.mifreeform.hook

import io.github.axonex.mifreeform.config.ConfigStore
import io.github.axonex.mifreeform.util.MLog
import io.github.libxposed.api.XposedModule

/**
 * Hides the caption that the system shell draws for freeform tasks.
 *
 * The module draws its own top strip and bottom bar as separate overlay windows, so the
 * shell caption would be a third, redundant title bar. Both the normal freeform decorator and
 * the desktop-mode decorator are covered; if a class or method is missing in this build the
 * hook is skipped and the window keeps the stock caption.
 */
object HookSystemUi {
    private const val CAPTION_VIEW_MODEL = "com.android.wm.shell.windowdecor.CaptionWindowDecorViewModel"
    private const val DESKTOP_VIEW_MODEL = "com.android.wm.shell.windowdecor.DesktopModeWindowDecorViewModel"

    fun install(module: XposedModule, classLoader: ClassLoader) {
        hookDecorator(module, classLoader, CAPTION_VIEW_MODEL)
        hookDecorator(module, classLoader, DESKTOP_VIEW_MODEL)
    }

    private fun hookDecorator(module: XposedModule, classLoader: ClassLoader, className: String) {
        val cls = try {
            Class.forName(className, false, classLoader)
        } catch (t: Throwable) {
            MLog.i("no $className in this build, keeping the system caption")
            return
        }
        var installed = 0
        for (method in cls.declaredMethods) {
            val hide = when {
                method.name == "shouldShowWindowDecor" && method.parameterCount == 1 -> true
                method.name == "onTaskOpening" && method.parameterCount == 4 -> true
                else -> false
            }
            if (!hide) continue
            try {
                module.hook(method).intercept { chain ->
                    if (hideCaption()) {
                        false
                    } else {
                        chain.proceed()
                    }
                }
                installed++
                MLog.i("hooked ${cls.simpleName}.${method.name}")
            } catch (t: Throwable) {
                MLog.w("failed to hook ${cls.simpleName}.${method.name}: $t")
            }
        }
        MLog.i("system caption hooks on $className: $installed")
    }

    /**
     * SystemUI cannot read the module config file in /data/system, so system_server publishes
     * the switch as a system property. Missing property (or a process that cannot read it)
     * falls back to hiding the caption.
     */
    private fun hideCaption(): Boolean = try {
        val cls = Class.forName("android.os.SystemProperties")
        val value = cls
            .getMethod("getBoolean", String::class.java, Boolean::class.javaPrimitiveType)
            .invoke(null, ConfigStore.CAPTION_PROPERTY, true) as? Boolean
        value ?: true
    } catch (t: Throwable) {
        true
    }
}
