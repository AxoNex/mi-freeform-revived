package io.github.axonex.mifreeform.hook

import android.app.PendingIntent
import android.app.RemoteAction
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Icon
import android.view.View
import io.github.libxposed.api.XposedModule
import io.github.axonex.mifreeform.R
import io.github.axonex.mifreeform.util.Const
import io.github.axonex.mifreeform.util.MLog
import io.github.axonex.mifreeform.util.Reflect

/**
 * Launcher3 / QuickStep hook. Android 17 builds the Recents task menu in
 * TaskOverlayFactory#getEnabledShortcuts; the module appends one RemoteActionShortcut
 * ("Open in floating window") to that list. Nothing else in the launcher is hooked.
 */
object HookLauncher {

    private var installed = false

    fun install(module: XposedModule, classLoader: ClassLoader) {
        if (installed) return
        val overlayFactory = Reflect.cls("com.android.quickstep.TaskOverlayFactory", classLoader)
        if (overlayFactory == null) {
            MLog.w("TaskOverlayFactory not found; launcher entry disabled")
            return
        }
        val method = Reflect.methodsByName(overlayFactory, "getEnabledShortcuts")
            .firstOrNull { it.parameterCount == 2 }
        if (method == null) {
            MLog.w("TaskOverlayFactory#getEnabledShortcuts not found")
            return
        }
        try {
            module.hook(method).intercept { chain ->
                val result = chain.proceed()
                try {
                    inject(chain.getArg(0), chain.getArg(1), result)
                } catch (t: Throwable) {
                    MLog.w("failed to add Recents shortcut: $t")
                }
                result
            }
            installed = true
            MLog.i("hooked TaskOverlayFactory.getEnabledShortcuts")
        } catch (t: Throwable) {
            MLog.e("failed to hook getEnabledShortcuts", t)
        }
    }

    private fun inject(taskView: Any?, taskContainer: Any?, result: Any?) {
        if (taskView == null || taskContainer == null) return
        val list = result as? MutableList<*> ?: return
        val context = Reflect.call(taskView, "getContext") as? Context ?: return
        val itemInfo = Reflect.call(taskView, "getItemInfo") ?: return
        val task = Reflect.call(taskContainer, "getTask") ?: return
        val key = Reflect.field(task, "key") ?: return

        val taskId = Reflect.intField(key, "id", -1)
        val userId = Reflect.intField(key, "userId", 0)
        val component = (Reflect.field(task, "topActivity") as? ComponentName)
            ?: (Reflect.call(task, "getTopComponent") as? ComponentName)
        if (taskId <= 0 && component == null) return

        val moduleContext = context.createPackageContext(Const.MODULE_PKG, Context.CONTEXT_IGNORE_SECURITY)
        val label = moduleContext.getString(R.string.open_in_freeform)
        val intent = Intent(Const.ACTION_OPEN_IN_FREEFORM)
            .putExtra(Const.EXTRA_TASK_ID, taskId)
            .putExtra(Const.EXTRA_USER_ID, userId)
        if (component != null) intent.putExtra(Const.EXTRA_COMPONENT, component)

        val pendingIntent = PendingIntent.getBroadcast(
            context,
            taskId.coerceAtLeast(0),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val remoteAction = RemoteAction(
            Icon.createWithBitmap(makeIcon(moduleContext)),
            label,
            label,
            pendingIntent
        )

        val itemInfoClass = Reflect.cls("com.android.launcher3.model.data.ItemInfo", context.classLoader)
            ?: return
        val shortcutClass = Reflect.cls("com.android.launcher3.popup.RemoteActionShortcut", context.classLoader)
            ?: return
        // SystemShortcut casts its context argument to launcher3's ActivityContext.
        val activityContext = activityContext(context) ?: run {
            MLog.w("no launcher ActivityContext; skipping Recents shortcut")
            return
        }
        val constructor = shortcutClass.getConstructor(
            RemoteAction::class.java,
            Context::class.java,
            itemInfoClass,
            View::class.java
        )
        val shortcut = constructor.newInstance(remoteAction, activityContext, itemInfo, taskView as? View)

        @Suppress("UNCHECKED_CAST")
        (list as MutableList<Any?>).add(shortcut)
    }

    /** Finds the launcher activity (an ActivityContext) behind a view context. */
    private fun activityContext(context: Context): Any? {
        val iface = Reflect.cls("com.android.launcher3.views.ActivityContext", context.classLoader)
            ?: return null
        var current: Context? = context
        while (current != null) {
            if (iface.isInstance(current)) return current
            current = (current as? android.content.ContextWrapper)?.baseContext
        }
        return null
    }

    private fun makeIcon(context: Context): Bitmap {
        val size = (context.resources.displayMetrics.density * 24).toInt().coerceAtLeast(48)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val drawable = context.getDrawable(R.drawable.ic_freeform)
        if (drawable != null) {
            drawable.setBounds(0, 0, size, size)
            drawable.draw(canvas)
        }
        return bitmap
    }
}
