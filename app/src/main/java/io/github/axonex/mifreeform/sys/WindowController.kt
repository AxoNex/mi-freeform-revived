package io.github.axonex.mifreeform.sys

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import io.github.axonex.mifreeform.config.Config
import io.github.axonex.mifreeform.config.ConfigStore
import io.github.axonex.mifreeform.util.Const
import io.github.axonex.mifreeform.util.MLog

/**
 * system_server side entry point: receives requests from the module UI and from the
 * launcher's Recents task menu, and owns all floating windows.
 */
object WindowController {

    private const val MAX_WINDOWS = 8

    private val windows = ArrayList<AppWindow>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var started = false
    private var lastRequestTaskId = -1

    @Volatile
    private var lastTouched: AppWindow? = null

    @Volatile
    private var focused: AppWindow? = null

    /** Remembers which floating window the user interacted with last and makes it the focus. */
    fun noteTouch(window: AppWindow) {
        lastTouched = window
        if (focused !== window) {
            focused = window
            focus(window)
        }
    }

    /**
     * Gives [window] the input focus on its display and lets only that display host the IME.
     * Several displays claiming the IME at once is what made the keyboard crash when windows
     * were switched.
     */
    private fun focus(window: AppWindow) {
        window.requestFocus()
        if (!ConfigStore.current.showImeInWindow) return
        val displayId = window.windowDisplayId
        if (displayId > 0 && TaskApi.getImePolicy(displayId) != TaskApi.IME_POLICY_LOCAL) {
            TaskApi.setImePolicy(displayId, TaskApi.IME_POLICY_LOCAL)
        }
    }

    /**
     * Called by [AppWindow] when its task gains or loses the input focus. Only a focused window
     * owns the system back action, so that back still reaches the app on the main display as soon
     * as the user switches to it.
     */
    fun onWindowFocusChanged(window: AppWindow, focused: Boolean) {
        if (focused) {
            lastTouched = window
        } else if (lastTouched === window) {
            lastTouched = null
        }
    }

    /**
     * Window that should receive the system back action. The platform routes the gesture/button
     * back to the focused window of the default display, which is never one of our overlays, so
     * the system hook reroutes it here. The last touched window wins; otherwise the topmost
     * window is used so that back still works inside a freshly opened window.
     */
    fun backTarget(): AppWindow? {
        val touched = lastTouched
        if (touched == null) return null
        if (!touched.isShownState || !touched.windowFocused || touched.windowDisplayId <= 0) return null
        return touched
    }

    /** Copy of the window list; hooks read it from binder threads. */
    private fun snapshot(): List<AppWindow> = synchronized(windows) { ArrayList(windows) }

    fun ensureStarted() {
        if (started) return
        val context = Sys.context ?: return
        started = true
        ConfigStore.load()
        val filter = IntentFilter()
        for (action in Const.RECEIVER_ACTIONS) filter.addAction(action)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                context.registerReceiver(receiver, filter, null, mainHandler)
            }
            MLog.i("window controller ready")
        } catch (t: Throwable) {
            MLog.e("failed to register window controller receiver", t)
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val i = intent ?: return
            try {
                when (i.action) {
                    Const.ACTION_OPEN_IN_FREEFORM -> openFromIntent(i)
                    Const.ACTION_CREATE_WINDOW -> openFromIntent(i)
                    Const.ACTION_CURRENT_TO_WINDOW -> currentToWindow()
                    Const.ACTION_RESET_ALL -> resetAll()
                    Const.ACTION_GET_STATE -> replyState()
                    Const.ACTION_UPDATE_CONFIG -> updateConfig(i)
                    Const.ACTION_OPEN_APP_LIST -> openAppList()
                }
            } catch (t: Throwable) {
                MLog.e("failed handling " + i.action, t)
            }
        }
    }

    private fun componentOf(intent: Intent): ComponentName? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Const.EXTRA_COMPONENT, ComponentName::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Const.EXTRA_COMPONENT) as? ComponentName
        }
    }

    private fun openFromIntent(intent: Intent) {
        val component = componentOf(intent)
        val taskId = intent.getIntExtra(Const.EXTRA_TASK_ID, -1)
        val userId = intent.getIntExtra(Const.EXTRA_USER_ID, 0)
        if (component == null && taskId <= 0) {
            MLog.w("open request without component or task id")
            return
        }
        if (taskId > 0 && taskId == lastRequestTaskId && snapshot().any { it.windowTaskId == taskId }) {
            return
        }
        if (snapshot().size >= MAX_WINDOWS) {
            MLog.w("too many windows ($MAX_WINDOWS)")
            return
        }
        lastRequestTaskId = taskId
        val newIndex = snapshot().size
        val window = AppWindow(Sys.context!!, ConfigStore.current, StartCmd(component, userId, taskId), newIndex)
        synchronized(windows) { windows.add(window) }
        try {
            window.show()
            noteTouch(window)
        } catch (t: Throwable) {
            synchronized(windows) { windows.remove(window) }
            MLog.e("failed to show window", t)
        }
        if (intent.action == Const.ACTION_OPEN_IN_FREEFORM && ConfigStore.current.recentsBackHome) {
            TaskApi.injectKey(0, KeyEvent.KEYCODE_HOME)
        }
    }

    private fun currentToWindow() {
        if (snapshot().size >= MAX_WINDOWS) return
        val top = TaskApi.topTask(0) ?: run {
            MLog.w("no task on the default display")
            return
        }
        val taskId = TaskApi.taskId(top)
        val userId = TaskApi.userId(top)
        val component = TaskApi.topComponent(top)
        if (taskId <= 0 && component == null) return
        val newIndex = snapshot().size
        val window = AppWindow(Sys.context!!, ConfigStore.current, StartCmd(component, userId, taskId), newIndex)
        synchronized(windows) { windows.add(window) }
        try {
            window.show()
            noteTouch(window)
        } catch (t: Throwable) {
            synchronized(windows) { windows.remove(window) }
            MLog.e("failed to show current window", t)
        }
    }

    private fun resetAll() {
        for (window in snapshot()) {
            try {
                window.close(true)
            } catch (t: Throwable) {
                MLog.w("close failed: $t")
            }
        }
        synchronized(windows) { windows.clear() }
        lastRequestTaskId = -1
    }

    private fun updateConfig(intent: Intent) {
        val raw = intent.getStringExtra(Const.EXTRA_CONFIG) ?: return
        val config = Config.fromJson(raw)
        ConfigStore.save(config)
        replyState()
    }

    private fun replyState() {
        val context = Sys.context ?: return
        val reply = Intent(Const.ACTION_STATE).apply {
            setPackage(Const.MODULE_PKG)
            putExtra(Const.EXTRA_ACTIVE, true)
            putExtra(Const.EXTRA_VERSION, Const.moduleVersion)
            putExtra(Const.EXTRA_BUILD_TIME, Const.buildTime)
            putExtra(Const.EXTRA_OPEN_COUNT, snapshot().size)
            putExtra(Const.EXTRA_CONFIG, ConfigStore.current.toJson())
        }
        try {
            context.sendBroadcast(reply)
        } catch (t: Throwable) {
            MLog.w("state reply failed: $t")
        }
    }

    fun openAppList() {
        val context = Sys.context ?: return
        val component = ComponentName(Const.MODULE_PKG, Const.MODULE_PKG + ".app.AppPickerActivity")
        TaskApi.startActivityOnDisplay(context, component, 0, 0)
    }

    fun onWindowClosed(window: AppWindow) {
        if (lastTouched === window) lastTouched = null
        if (focused === window) focused = null
        mainHandler.post { synchronized(windows) { windows.remove(window) } }
    }

    /**
     * Moves [window] to the top of the overlay stack. The window manager stacks windows of the
     * same type in the order they were added, so raising means re-adding the view.
     */
    fun raise(window: AppWindow) {
        if (!window.isShownState || !snapshot().contains(window)) return
        var top: AppWindow? = null
        synchronized(windows) {
            top = windows.lastOrNull()
            if (top !== window) {
                windows.remove(window)
                windows.add(window)
            }
        }
        if (top !== window) window.bringToFront()
        focused = window
        focus(window)
    }
}
