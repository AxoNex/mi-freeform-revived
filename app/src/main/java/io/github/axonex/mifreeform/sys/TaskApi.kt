package io.github.axonex.mifreeform.sys

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.view.KeyEvent
import android.view.MotionEvent
import io.github.axonex.mifreeform.util.MLog
import io.github.axonex.mifreeform.util.Reflect

/**
 * Thin wrappers over the hidden ActivityTaskManager / WindowManager / InputManager
 * interfaces. Every call degrades to a no-op (and logs) if the platform moved the symbol.
 */
object TaskApi {
    const val IME_POLICY_LOCAL = 0
    const val IME_POLICY_FALLBACK = 1
    const val IME_POLICY_HIDE = 2

    private fun invoke(service: Any?, name: String, vararg args: Any?): Boolean {
        if (service == null) return false
        return try {
            var c: Class<*>? = service.javaClass
            while (c != null) {
                for (m in c.declaredMethods) {
                    if (m.name != name || m.parameterCount != args.size) continue
                    m.isAccessible = true
                    m.invoke(service, *args)
                    return true
                }
                c = c.superclass
            }
            MLog.w("no hidden method $name/${args.size}")
            false
        } catch (t: Throwable) {
            MLog.w("hidden call $name failed: " + (t.cause ?: t))
            false
        }
    }

    private fun invokeFor(service: Any?, name: String, vararg args: Any?): Any? {
        if (service == null) return null
        return try {
            var c: Class<*>? = service.javaClass
            while (c != null) {
                for (m in c.declaredMethods) {
                    if (m.name != name || m.parameterCount != args.size) continue
                    m.isAccessible = true
                    return m.invoke(service, *args)
                }
                c = c.superclass
            }
            null
        } catch (t: Throwable) {
            MLog.w("hidden query $name failed: " + (t.cause ?: t))
            null
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun rootTasks(displayId: Int): List<Any> =
        (invokeFor(Sys.iatm, "getAllRootTaskInfosOnDisplay", displayId) as? List<Any>)
            ?: emptyList()

    fun taskId(info: Any): Int = Reflect.intField(info, "taskId", -1)
    fun userId(info: Any): Int = Reflect.intField(info, "userId", 0)
    fun displayIdOf(info: Any): Int = Reflect.intField(info, "displayId", 0)
    fun topComponent(info: Any): ComponentName? = Reflect.field(info, "topActivity") as? ComponentName

    fun isVisible(info: Any): Boolean {
        val v = Reflect.field(info, "visible") ?: Reflect.field(info, "isVisible")
        return (v as? Boolean) ?: true
    }

    /** Returns the top-most root task currently shown on [displayId]. */
    fun topTask(displayId: Int): Any? {
        val tasks = rootTasks(displayId)
        if (tasks.isEmpty()) return null
        val visible = tasks.filter { isVisible(it) }
        val candidates = visible.ifEmpty { tasks }
        return candidates.maxByOrNull { score(it) }
    }

    /** Higher score = closer to the top of the screen. */
    private fun score(info: Any): Long {
        var value = (Reflect.field(info, "lastActiveTime") as? Long) ?: 0L
        if (Reflect.boolField(info, "isFocused", false)) value += 1_000_000_000_000L
        else if (Reflect.boolField(info, "isVisible", false)) value += 1L
        return value
    }

    fun moveTaskToDisplay(taskId: Int, displayId: Int): Boolean =
        taskId > 0 && invoke(Sys.iatm, "moveRootTaskToDisplay", taskId, displayId)

    fun moveTaskToFront(taskId: Int): Boolean =
        taskId > 0 && invoke(Sys.iatm, "moveTaskToFront", null, "android", taskId, 0, null)

    /** Finds a root task whose top activity belongs to [packageName]. */
    fun findTaskForPackage(packageName: String, userId: Int): Int {
        for (displayId in 0..4) {
            for (info in rootTasks(displayId)) {
                if (userId(info) != userId) continue
                val cn = topComponent(info) ?: continue
                if (cn.packageName == packageName) return taskId(info)
            }
        }
        return -1
    }

    /**
     * Context#createContextAsUser and UserHandle#of are hidden APIs, so both are reached
     * through reflection; a failure simply falls back to the caller's context.
     */
    private fun userContext(context: Context, userId: Int): Context {
        val handle = try {
            val cls = Class.forName("android.os.UserHandle")
            try {
                cls.getMethod("of", Int::class.javaPrimitiveType).invoke(null, userId)
            } catch (t: Throwable) {
                cls.getConstructor(Int::class.javaPrimitiveType).newInstance(userId)
            }
        } catch (t: Throwable) {
            MLog.w("UserHandle($userId) unavailable: $t")
            return context
        }
        return (Reflect.call(context, "createContextAsUser", handle, 0) as? Context) ?: context
    }

    fun startActivityOnDisplay(
        context: Context,
        component: ComponentName,
        displayId: Int,
        userId: Int
    ): Boolean {
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle()
        val intent = Intent().setComponent(component).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK
        )
        // Public path first: a user-scoped system context can launch activities directly and
        // ActivityOptions carries the target display.
        try {
            userContext(context, userId).startActivity(intent, options)
            return true
        } catch (t: Throwable) {
            MLog.w("startActivity (context) failed: " + (t.cause ?: t))
        }
        // Fallback: ActivityTaskManager.startActivityAsUser with the Android 17 argument list.
        val iatm = Sys.iatm
        if (iatm != null) {
            try {
                for (m in iatm.javaClass.declaredMethods) {
                    if (m.name != "startActivityAsUser" || m.parameterCount != 12) continue
                    m.isAccessible = true
                    m.invoke(
                        iatm, null, "android", null, intent, null, null, null, 0, 0, null, options,
                        userId
                    )
                    return true
                }
            } catch (t: Throwable) {
                MLog.w("startActivity (atm) failed: " + (t.cause ?: t))
            }
        }
        return false
    }

    fun setImePolicy(displayId: Int, policy: Int): Boolean =
        invoke(Sys.iwm, "setDisplayImePolicy", displayId, policy)

    fun getImePolicy(displayId: Int): Int =
        (invokeFor(Sys.iwm, "getDisplayImePolicy", displayId) as? Int) ?: -1

    fun injectKey(displayId: Int, keyCode: Int) {
        val iim = Sys.iim ?: return
        val now = android.os.SystemClock.uptimeMillis()
        for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            try {
                val event = KeyEvent(now, now, action, keyCode, 0)
                Reflect.call(event, "setDisplayId", displayId)
                invoke(iim, "injectInputEvent", event, 0)
            } catch (t: Throwable) {
                MLog.w("injectKey failed: $t")
            }
        }
    }

    fun injectMotion(displayId: Int, event: MotionEvent) {
        val iim = Sys.iim ?: return
        try {
            val copy = MotionEvent.obtain(event)
            Reflect.call(copy, "setDisplayId", displayId)
            invoke(iim, "injectInputEvent", copy, 0)
            copy.recycle()
        } catch (t: Throwable) {
            MLog.w("injectMotion failed: $t")
        }
    }

    fun packageLabel(context: Context, packageName: String, userId: Int): String =
        try {
            val pm = userContext(context, userId).packageManager
            val ai = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(ai).toString()
        } catch (t: Throwable) {
            packageName
        }

    fun packageIcon(context: Context, packageName: String, userId: Int): Drawable? =
        try {
            val pm = userContext(context, userId).packageManager
            pm.getApplicationIcon(pm.getApplicationInfo(packageName, 0))
        } catch (t: Throwable) {
            null
        }

    fun isInstalled(context: Context, component: ComponentName): Boolean = try {
        context.packageManager.getActivityInfo(component, PackageManager.ComponentInfoFlags.of(0))
        true
    } catch (t: Throwable) {
        false
    }
}
