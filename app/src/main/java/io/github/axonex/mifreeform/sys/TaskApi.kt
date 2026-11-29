package io.github.axonex.mifreeform.sys

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Rect
import android.os.UserHandle
import io.github.axonex.mifreeform.util.MLog
import io.github.axonex.mifreeform.util.Reflect

/**
 * Everything this module needs from ActivityTaskManager, reached through the hidden service
 * proxy (no generated AIDL stub, so no transaction codes that can rot between releases).
 *
 * The window itself is a normal freeform task on the default display: the system owns focus,
 * input, IME, back and the task lifecycle, and this class only creates tasks and moves their
 * bounds around.
 */
object TaskApi {
    const val WINDOWING_MODE_FULLSCREEN = 1
    const val WINDOWING_MODE_FREEFORM = 5

    fun resizeTask(taskId: Int, bounds: Rect): Boolean =
        callAtm("resizeTask", taskId, bounds, 0) != null

    fun removeTask(taskId: Int): Boolean = callAtm("removeTask", taskId) == true

    fun moveTaskToFront(taskId: Int): Boolean =
        callAtm("moveTaskToFront", null, "android", taskId, 0, null) != null

    fun tasks(): List<Any> {
        val result = callAtm("getTasks", 200, false, false, 0) ?: return emptyList()
        @Suppress("UNCHECKED_CAST")
        return (result as? List<Any>) ?: emptyList()
    }

    fun taskInfo(taskId: Int): Any? = tasks().firstOrNull { taskIdOf(it) == taskId }

    fun taskIdOf(task: Any): Int = Reflect.intField(task, "taskId", -1)

    fun userIdOf(task: Any): Int = Reflect.intField(task, "userId", 0)

    fun componentOf(task: Any): ComponentName? = Reflect.field(task, "topActivity") as? ComponentName

    fun isFreeform(task: Any): Boolean = Reflect.call(task, "isFreeform") == true

    fun windowingModeOf(task: Any): Int = (Reflect.call(task, "getWindowingMode") as? Int) ?: 0

    fun isVisible(task: Any): Boolean = Reflect.boolField(task, "isVisibleRequested", true)

    fun isFocused(task: Any): Boolean = Reflect.boolField(task, "isFocused", false)

    fun boundsOf(task: Any): Rect = runCatching {
        val config = Reflect.call(task, "getConfiguration") as? Configuration ?: return Rect()
        val windowConfig = Reflect.call(config, "getWindowConfiguration") ?: return Rect()
        val bounds = (Reflect.call(windowConfig, "getBounds") as? Rect)
            ?: (Reflect.field(windowConfig, "bounds") as? Rect)
        if (bounds == null) Rect() else Rect(bounds)
    }.getOrElse { Rect() }

    private fun callAtm(name: String, vararg args: Any?): Any? = Reflect.call(Sys.iatm, name, *args)

    /** The task the user is currently looking at on the default display. */
    fun focusedTask(): Any? {
        val running = tasks()
        return running.firstOrNull { isFocused(it) && !isFreeform(it) }
            ?: running.firstOrNull { !isFreeform(it) && isVisible(it) }
            ?: running.firstOrNull { !isFreeform(it) }
    }

    /**
     * Launch [component] as a freeform task with the requested initial bounds. If the app
     * already has a task with the same affinity, the system reuses it and switches it to
     * freeform, which is exactly what we want for "open this task in a window".
     */
    fun launchFreeform(
        context: Context,
        component: ComponentName,
        userId: Int,
        bounds: Rect,
    ): Boolean {
        enableFreeform(context)
        val intent = Intent(Intent.ACTION_MAIN).apply {
            this.component = component
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val options = ActivityOptions.makeBasic()
        options.setLaunchBounds(bounds)
        Reflect.call(options, "setLaunchWindowingMode", WINDOWING_MODE_FREEFORM)
        val bundle = options.toBundle()
        val target = userContext(context, userId)
        return try {
            target.startActivity(intent, bundle)
            true
        } catch (t: Throwable) {
            MLog.w("freeform launch failed for $component: $t")
            try {
                context.startActivity(intent, bundle)
                true
            } catch (t2: Throwable) {
                MLog.e("freeform launch fallback failed", t2)
                false
            }
        }
    }

    /**
     * Freeform launches are gated both by a global setting and by a capability flag inside
     * ActivityTaskManagerService. Both are flipped here; if the platform ignores either one
     * the launch simply stays fullscreen and the caller falls back to a system caption.
     */
    fun enableFreeform(context: Context) {
        try {
            android.provider.Settings.Global.putInt(
                context.contentResolver,
                "enable_freeform_support",
                1,
            )
        } catch (t: Throwable) {
            MLog.w("enable_freeform_support failed: $t")
        }
        try {
            val ams = Sys.ams
            if (ams != null) Reflect.setField(ams, "mSupportsFreeformWindowManagement", true)
        } catch (t: Throwable) {
            MLog.w("freeform capability flag is unavailable: $t")
        }
    }

    fun userContext(context: Context, userId: Int): Context {
        if (userId <= 0) return context
        return try {
            val handleCls = Class.forName("android.os.UserHandle")
            val handle = try {
                handleCls.getMethod("of", Int::class.javaPrimitiveType).invoke(null, userId)
            } catch (_: Throwable) {
                handleCls.getConstructor(Int::class.javaPrimitiveType).newInstance(userId)
            } ?: return context
            Reflect.call(context, "createContextAsUser", handle, 0) as? Context ?: context
        } catch (t: Throwable) {
            MLog.w("createContextAsUser($userId) failed: $t")
            context
        }
    }
}
