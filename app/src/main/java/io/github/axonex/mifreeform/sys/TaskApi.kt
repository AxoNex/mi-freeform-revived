package io.github.axonex.mifreeform.sys

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.hardware.input.InputManager
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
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

    private const val WINDOWING_MODE_FULLSCREEN = 1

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

    /**
     * Moves the root task to the bottom of [displayId], so it stays alive (and in recents) without
     * covering whatever is currently on top of that display.
     */
    fun moveTaskToDisplayAtBottom(taskId: Int, displayId: Int): Boolean {
        if (taskId <= 0) return false
        if (invoke(Sys.iatm, "moveRootTaskToDisplayOnTopOrBottom", taskId, displayId, false)) {
            return true
        }
        return moveTaskToDisplay(taskId, displayId)
    }

    fun moveTaskToFront(taskId: Int): Boolean =
        taskId > 0 && invoke(Sys.iatm, "moveTaskToFront", null, "android", taskId, 0, null)

    /** Forces the display container into a single windowing mode (1 = fullscreen). */
    fun setDisplayWindowingMode(displayId: Int, mode: Int): Boolean =
        displayId > 0 && invoke(Sys.iwm, "setWindowingMode", displayId, mode)

    /**
     * Pins the user rotation of one display. The window keeps its virtual display at rotation 0
     * and expresses orientation through the display shape instead, which keeps the rendered
     * picture and the window bounds aligned.
     */
    fun setFixedRotation(displayId: Int, rotation: Int): Boolean =
        displayId > 0 && invoke(Sys.iwm, "setFixedToUserRotation", displayId, rotation)

    /** Makes the task the focused task of its display; keys and IME follow this task. */
    fun focusTask(taskId: Int): Boolean = taskId > 0 && invoke(Sys.iatm, "setFocusedTask", taskId)

    /** True while the task (as a root task) is still hosted by [displayId]. */
    fun taskOnDisplay(taskId: Int, displayId: Int): Boolean {
        if (taskId <= 0) return false
        for (info in rootTasks(displayId)) {
            if (this.taskId(info) == taskId) return true
        }
        return false
    }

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
        val activityOptions = ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
        // Ask for fullscreen explicitly: on Android 17 a task launched onto another display
        // may otherwise inherit a freeform / desktop windowing mode.
        Reflect.call(activityOptions, "setLaunchWindowingMode", WINDOWING_MODE_FULLSCREEN)
        val options = activityOptions.toBundle()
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

    private var injectionWarned = false

    /**
     * Injects one input event, trying the hidden IInputManager proxy first and the public
     * InputManager service second. Returns false when the platform rejected the event.
     */
    private fun dispatchInput(event: InputEvent): Boolean {
        val iim = Sys.iim
        if (iim != null) {
            try {
                var c: Class<*>? = iim.javaClass
                while (c != null) {
                    for (m in c.declaredMethods) {
                        if (m.name != "injectInputEvent" || m.parameterCount != 2) continue
                        if (!m.parameterTypes[0].isAssignableFrom(event.javaClass)) continue
                        m.isAccessible = true
                        if (m.invoke(iim, event, 0) == true) return true
                    }
                    c = c.superclass
                }
            } catch (t: Throwable) {
                MLog.w("IInputManager.injectInputEvent failed: " + (t.cause ?: t))
            }
        }
        // Public InputManager also exposes injectInputEvent(InputEvent, int) as a hidden method.
        val inputManager = Sys.context?.getSystemService(InputManager::class.java)
        if (inputManager != null) {
            try {
                val m = InputManager::class.java.getMethod(
                    "injectInputEvent",
                    InputEvent::class.java,
                    Int::class.javaPrimitiveType
                )
                m.isAccessible = true
                if (m.invoke(inputManager, event, 0) == true) return true
            } catch (t: Throwable) {
                MLog.w("InputManager.injectInputEvent failed: " + (t.cause ?: t))
            }
        }
        if (!injectionWarned) {
            injectionWarned = true
            MLog.w("input injection was rejected by the input dispatcher")
        }
        return false
    }

    fun injectKey(displayId: Int, keyCode: Int) {
        val now = SystemClock.uptimeMillis()
        for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            try {
                val event = KeyEvent(now, now, action, keyCode, 0)
                event.source = InputDevice.SOURCE_KEYBOARD
                Reflect.call(event, "setDisplayId", displayId)
                dispatchInput(event)
            } catch (t: Throwable) {
                MLog.w("injectKey failed: $t")
            }
        }
    }

    fun injectMotion(displayId: Int, event: MotionEvent, scale: Float) {
        try {
            val copy = MotionEvent.obtain(event)
            copy.source = event.source
            if (scale != 1f) {
                val matrix = android.graphics.Matrix()
                matrix.setScale(scale, scale)
                copy.transform(matrix)
            }
            Reflect.call(copy, "setDisplayId", displayId)
            dispatchInput(copy)
            copy.recycle()
        } catch (t: Throwable) {
            MLog.w("injectMotion failed: $t")
        }
    }

    /**
     * Launches the home screen on [displayId]. The window uses this for its home button because
     * a plain HOME key press is not guaranteed to reach the virtual display's focused task.
     */
    fun startHomeOnDisplay(context: Context, displayId: Int, userId: Int): Boolean {
        if (displayId < 0) return false
        return try {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val activityOptions = ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
            Reflect.call(activityOptions, "setLaunchWindowingMode", WINDOWING_MODE_FULLSCREEN)
            userContext(context, userId).startActivity(intent, activityOptions.toBundle())
            MLog.i("home launched on display $displayId")
            true
        } catch (t: Throwable) {
            MLog.w("startHomeOnDisplay failed: " + (t.cause ?: t))
            false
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
