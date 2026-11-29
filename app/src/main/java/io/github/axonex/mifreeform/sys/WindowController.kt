package io.github.axonex.mifreeform.sys

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.github.axonex.mifreeform.app.AppPickerActivity
import io.github.axonex.mifreeform.config.Config
import io.github.axonex.mifreeform.config.ConfigStore
import io.github.axonex.mifreeform.util.Const
import io.github.axonex.mifreeform.util.MLog

/**
 * Owns the freeform tasks that the module opened.
 *
 * Everything window-like (focus, input, IME, back) belongs to the system now; this class only
 * turns broadcast requests into freeform launches and keeps the overlay chrome attached to the
 * resulting tasks.
 */
object WindowController {
    private const val MAX_WINDOWS = 5
    private const val LAUNCH_TIMEOUT_MS = 5_000L
    private const val LAUNCH_POLL_MS = 150L

    private val handler = Handler(Looper.getMainLooper())
    private val windows = ArrayList<FreeformWindow>()

    @Volatile
    private var started = false

    private var receiver: BroadcastReceiver? = null

    fun start() {
        if (started) return
        started = true
        val context = Sys.context
        if (context == null) {
            MLog.w("window controller started without a system context")
            return
        }
        ConfigStore.load()
        // Re-publish the JSON as written and push the caption switch into the property that
        // SystemUI reads, since its process cannot read the file in /data/system.
        ConfigStore.save(ConfigStore.current)
        TaskApi.enableFreeform(context)
        val filter = IntentFilter()
        for (action in Const.RECEIVER_ACTIONS) filter.addAction(action)
        val incoming = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                val action = intent.action ?: return
                try {
                    handle(intent)
                } catch (t: Throwable) {
                    MLog.e("failed to handle $action", t)
                }
            }
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(incoming, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(incoming, filter)
            }
            receiver = incoming
            MLog.i("window controller started")
        } catch (t: Throwable) {
            MLog.e("failed to register the module receiver", t)
        }
    }

    private fun handle(intent: Intent) {
        when (intent.action) {
            Const.ACTION_OPEN_IN_FREEFORM, Const.ACTION_CREATE_WINDOW -> open(intent)
            Const.ACTION_CURRENT_TO_WINDOW -> currentToWindow()
            Const.ACTION_RESET_ALL -> resetAll()
            Const.ACTION_GET_STATE -> replyState()
            Const.ACTION_UPDATE_CONFIG -> updateConfig(intent)
            Const.ACTION_OPEN_APP_LIST -> openAppList()
        }
    }

    private fun open(intent: Intent) {
        val context = Sys.context ?: return
        if (windows.size >= MAX_WINDOWS) {
            MLog.w("window limit reached ($MAX_WINDOWS)")
            return
        }
        @Suppress("DEPRECATION")
        var component: ComponentName? = intent.getParcelableExtra(Const.EXTRA_COMPONENT)
        var taskId = intent.getIntExtra(Const.EXTRA_TASK_ID, 0)
        val userId = intent.getIntExtra(Const.EXTRA_USER_ID, 0)

        if (component == null && taskId > 0) {
            component = TaskApi.taskInfo(taskId)?.let { TaskApi.componentOf(it) }
        }
        val target = component
        if (target == null) {
            MLog.w("open ignored: no component (task=$taskId)")
            return
        }
        if (taskId > 0) {
            if (windows.any { it.taskId == taskId }) {
                MLog.i("task $taskId is already in a window")
                return
            }
            // ATMS exposes no call that turns a fullscreen task into a freeform one, so the
            // recents card is dropped and a fresh freeform instance is started instead.
            TaskApi.removeTask(taskId)
            MLog.i("removed recents task $taskId before opening ${target.packageName}")
            taskId = 0
        }

        val packageName = target.packageName
        val bounds = FreeformWindow.defaultBounds(context, ConfigStore.current, windows.size)
        if (!TaskApi.launchFreeform(context, target, userId, bounds)) {
            MLog.w("failed to launch $packageName in freeform")
            return
        }
        val startedAt = SystemClock.uptimeMillis()
        handler.postDelayed(
            object : Runnable {
                override fun run() {
                    if (SystemClock.uptimeMillis() - startedAt > LAUNCH_TIMEOUT_MS) {
                        MLog.w("timed out waiting for the $packageName freeform task")
                        return
                    }
                    val info = TaskApi.tasks().firstOrNull {
                        TaskApi.isFreeform(it) && TaskApi.componentOf(it)?.packageName == packageName
                    }
                    if (info == null) {
                        handler.postDelayed(this, LAUNCH_POLL_MS)
                        return
                    }
                    val id = TaskApi.taskIdOf(info)
                    if (windows.any { it.taskId == id }) return
                    val window = FreeformWindow(
                        context = context,
                        config = ConfigStore.current,
                        taskId = id,
                        component = target,
                        initialBounds = bounds,
                    ) { closed ->
                        windows.remove(closed)
                    }
                    windows.add(window)
                    window.show()
                    TaskApi.moveTaskToFront(id)
                    MLog.i("opened $packageName as task $id (${windows.size} windows)")
                }
            },
            LAUNCH_POLL_MS,
        )
    }

    private fun currentToWindow() {
        val info = TaskApi.focusedTask()
        if (info == null) {
            MLog.w("no focused task to move into a window")
            return
        }
        if (TaskApi.isFreeform(info)) {
            MLog.i("the focused task is already freeform")
            return
        }
        val component = TaskApi.componentOf(info)
        if (component == null) {
            MLog.w("the focused task has no component")
            return
        }
        val intent = Intent()
            .putExtra(Const.EXTRA_COMPONENT, component)
            .putExtra(Const.EXTRA_TASK_ID, TaskApi.taskIdOf(info))
            .putExtra(Const.EXTRA_USER_ID, TaskApi.userIdOf(info))
        open(intent)
    }

    private fun resetAll() {
        val snapshot = windows.toList()
        if (snapshot.isEmpty()) return
        MLog.i("closing ${snapshot.size} window(s)")
        for (window in snapshot) window.close()
    }

    private fun updateConfig(intent: Intent) {
        val json = intent.getStringExtra(Const.EXTRA_CONFIG) ?: return
        val config = Config.fromJson(json)
        ConfigStore.save(config)
        replyState()
        MLog.i(
            "config updated: scale=${config.windowScalePercent}% " +
                "aspect=${config.aspectPercent}% caption=${!config.hideSystemCaption}",
        )
    }

    private fun replyState() {
        val context = Sys.context ?: return
        val intent = Intent(Const.ACTION_STATE).setPackage(Const.MODULE_PKG)
        intent.putExtra(Const.EXTRA_ACTIVE, true)
        intent.putExtra(Const.EXTRA_VERSION, Const.moduleVersion)
        intent.putExtra(Const.EXTRA_BUILD_TIME, Const.buildTime)
        intent.putExtra(Const.EXTRA_OPEN_COUNT, windows.size)
        intent.putExtra(Const.EXTRA_CONFIG, ConfigStore.current.toJson())
        context.sendBroadcast(intent)
    }

    private fun openAppList() {
        val context = Sys.context ?: return
        try {
            context.startActivity(
                Intent(context, AppPickerActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (t: Throwable) {
            MLog.e("failed to open the app list", t)
        }
    }
}
