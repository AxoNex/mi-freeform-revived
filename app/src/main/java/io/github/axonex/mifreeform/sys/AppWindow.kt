package io.github.axonex.mifreeform.sys

import android.content.ComponentName
import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.display.VirtualDisplayConfig
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.WindowManager
import io.github.axonex.mifreeform.config.Config
import io.github.axonex.mifreeform.util.MLog
import io.github.axonex.mifreeform.util.Reflect
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * One floating window: an overlay view plus the virtual display its content lives on.
 */
class AppWindow(
    private val context: Context,
    private val config: Config,
    private val cmd: StartCmd,
    private val cascade: Int
) : ControlBarView.Host {

    private val wm: WindowManager = context.getSystemService(WindowManager::class.java)
    private val dm: DisplayManager = context.getSystemService(DisplayManager::class.java)
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var view: FreeFormView
    private lateinit var lp: WindowManager.LayoutParams
    private var virtualDisplay: VirtualDisplay? = null
    private var displayId = -1
    private var taskId = cmd.taskId
    private var userId = cmd.userId
    private var contentW = 0
    private var contentH = 0
    private var shown = false
    private var lastTitle = ""
    private var posX = 0f
    private var posY = 0f
    private var pendingFullscreen = false

    /** Virtual display density; 0 in the config means "use the real display density". */
    private val densityDpi: Int
        get() = if (config.densityDpi > 0) config.densityDpi else context.resources.displayMetrics.densityDpi

    private val pollTask = object : Runnable {
        override fun run() {
            updateTaskInfo()
            if (shown) handler.postDelayed(this, 700L)
        }
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    val windowTaskId: Int get() = taskId
    val windowDisplayId: Int get() = displayId
    val isShownState: Boolean get() = shown

    init {
        contentW = dp(max(140, config.defaultWindowWidth))
        contentH = dp(max(180, config.defaultWindowHeight))
    }

    fun show() {
        view = FreeFormView(
            context,
            config.surfaceView,
            this,
            { surface -> onSurfaceReady(surface) },
            { event -> forwardTouch(event) },
            { w, h -> requestResize(w, h) }
        )
        view.setContentSize(contentW, contentH)

        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
            WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM

        posX = dp(72 + cascade * 18).toFloat()
        posY = dp(160 + cascade * 18).toFloat()
        lp = WindowManager.LayoutParams(
            contentW,
            contentH + dp(40),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = posX.roundToInt()
            y = posY.roundToInt()
        }

        wm.addView(view, lp)
        shown = true
        MLog.i("window shown, task=$taskId display=$displayId")
    }

    private fun onSurfaceReady(surface: Surface) {
        if (!shown) return
        if (virtualDisplay == null) {
            createDisplay(surface)
        } else {
            try {
                virtualDisplay?.surface = surface
            } catch (t: Throwable) {
                MLog.w("failed to attach new surface: $t")
            }
        }
    }

    private fun createDisplay(surface: Surface) {
        try {
            val displayConfig = VirtualDisplayConfig.Builder(
                "mifreeform-" + SystemClock.uptimeMillis(),
                contentW,
                contentH,
                densityDpi
            ).setFlags(config.flags).build()

            val display = dm.createVirtualDisplay(
                displayConfig,
                handler,
                object : VirtualDisplay.Callback() {
                    override fun onPaused() {}
                    override fun onResumed() {}
                    override fun onStopped() {}
                }
            ) ?: throw IllegalStateException("createVirtualDisplay returned null")
            virtualDisplay = display
            display.surface = surface
            displayId = display.display.displayId
        } catch (t: Throwable) {
            MLog.e("failed to create virtual display", t)
            close(false)
            return
        }

        // Pin the display to fullscreen before any task lands on it: otherwise Android 17 can
        // put the app into a freeform (desktop-style) window with a caption bar.
        TaskApi.setDisplayWindowingMode(displayId, WINDOWING_MODE_FULLSCREEN)
        MLog.i("virtual display $displayId created ${contentW}x$contentH @$densityDpi")
        if (config.showImeInWindow) {
            TaskApi.setImePolicy(displayId, TaskApi.IME_POLICY_LOCAL)
        }
        startTask()
        handler.post(pollTask)
    }

    private fun startTask() {
        if (cmd.taskId > 0) {
            if (!moveTaskHere(cmd.taskId)) {
                MLog.w("moveRootTaskToDisplay(${cmd.taskId}, $displayId) failed, starting activity")
                cmd.component?.let { startComponent(it) }
            }
            return
        }
        val component = cmd.component ?: return
        val moveExisting = config.windowfy == 0 || config.windowfy == 2
        if (moveExisting) {
            val existing = TaskApi.findTaskForPackage(component.packageName, cmd.userId)
            if (existing > 0 && moveTaskHere(existing)) {
                taskId = existing
                return
            }
        }
        startComponent(component)
    }

    private fun moveTaskHere(id: Int): Boolean {
        val moved = TaskApi.moveTaskToDisplay(id, displayId)
        if (moved) {
            taskId = id
            TaskApi.focusTask(id)
            handler.postDelayed({ focusIfNeeded() }, 200L)
        }
        return moved
    }

    private fun focusIfNeeded() {
        if (displayId < 0 || taskId <= 0) return
        val info = TaskApi.topTask(displayId) ?: return
        if (TaskApi.taskId(info) != taskId) return
        if (!Reflect.boolField(info, "isFocused", true)) {
            TaskApi.focusTask(taskId)
        }
    }

    private fun startComponent(component: ComponentName) {
        TaskApi.startActivityOnDisplay(context, component, displayId, cmd.userId)
    }

    private fun updateTaskInfo() {
        if (displayId < 0) return
        val info = TaskApi.topTask(displayId) ?: return
        val id = TaskApi.taskId(info)
        if (id > 0 && id != taskId) taskId = id
        userId = TaskApi.userId(info)
        // Keep the app focused on its display so injected keys reach it instead of a shell.
        if (id > 0 && !Reflect.boolField(info, "isFocused", true)) {
            TaskApi.focusTask(id)
        }
        val component = TaskApi.topComponent(info) ?: return
        val title = TaskApi.packageLabel(context, component.packageName, userId)
        if (title != lastTitle) {
            lastTitle = title
            view.bar.title = title
        }
    }

    private fun forwardTouch(event: MotionEvent) {
        if (displayId > 0) TaskApi.injectMotion(displayId, event)
    }

    private fun requestResize(width: Int, height: Int) {
        val newW = max(dp(140), width)
        val newH = max(dp(180), height)
        if (newW == contentW && newH == contentH) return
        contentW = newW
        contentH = newH
        applyContentSize()
    }

    private fun applyContentSize() {
        view.setContentSize(contentW, contentH)
        lp.width = contentW
        lp.height = contentH + dp(40)
        try {
            wm.updateViewLayout(view, lp)
        } catch (t: Throwable) {
            MLog.w("updateViewLayout failed: $t")
        }
        try {
            virtualDisplay?.resize(contentW, contentH, densityDpi)
        } catch (t: Throwable) {
            MLog.w("virtual display resize failed: $t")
        }
    }

    fun rotate() {
        val tmp = contentW
        contentW = contentH
        contentH = tmp
        applyContentSize()
    }

    /** Re-adds the overlay view so it becomes the top-most window of this type. */
    fun bringToFront() {
        if (!shown || !::view.isInitialized || !::lp.isInitialized) return
        try {
            wm.removeView(view)
            wm.addView(view, lp)
        } catch (t: Throwable) {
            MLog.w("bringToFront failed: $t")
        }
    }

    fun close(moveTaskBack: Boolean) {
        if (!shown && displayId < 0) return
        shown = false
        handler.removeCallbacks(pollTask)
        if (moveTaskBack && taskId > 0 && displayId > 0) {
            TaskApi.moveTaskToDisplay(taskId, 0)
            TaskApi.focusTask(taskId)
        }
        try {
            wm.removeView(view)
        } catch (t: Throwable) {
            MLog.w("removeView failed: $t")
        }
        try {
            virtualDisplay?.release()
        } catch (t: Throwable) {
            MLog.w("virtual display release failed: $t")
        }
        virtualDisplay = null
        displayId = -1
        WindowController.onWindowClosed(this)
    }

    // ControlBarView.Host -------------------------------------------------

    override fun onBarDrag(dx: Float, dy: Float) {
        if (!shown) return
        posX += dx
        posY += dy
        lp.x = posX.roundToInt()
        lp.y = posY.roundToInt()
        try {
            wm.updateViewLayout(view, lp)
        } catch (t: Throwable) {
            MLog.w("drag update failed: $t")
        }
    }

    override fun onRaise() {
        WindowController.raise(this)
    }

    override fun onBack() {
        if (displayId > 0) TaskApi.injectKey(displayId, KeyEvent.KEYCODE_BACK)
    }

    override fun onHome() {
        if (displayId > 0) TaskApi.injectKey(displayId, KeyEvent.KEYCODE_HOME)
    }

    override fun onRotate() {
        rotate()
    }

    override fun onFullscreen() {
        if (displayId <= 0) return
        val id = taskId
        if (id <= 0) {
            // No tracked task: restart the activity on the default display instead of closing
            // the window blindly.
            val component = TaskApi.topTask(displayId)?.let { TaskApi.topComponent(it) }
            if (component != null && TaskApi.startActivityOnDisplay(context, component, 0, userId)) {
                close(false)
            }
            return
        }
        if (pendingFullscreen) return
        pendingFullscreen = true
        if (!TaskApi.moveTaskToDisplay(id, 0)) {
            pendingFullscreen = false
            MLog.w("fullscreen: could not move task $id to the default display")
            return
        }
        TaskApi.moveTaskToFront(id)
        TaskApi.focusTask(id)
        val deadline = SystemClock.uptimeMillis() + 1500L
        val check = object : Runnable {
            override fun run() {
                if (!shown) return
                if (!TaskApi.taskOnDisplay(id, displayId)) {
                    pendingFullscreen = false
                    close(false)
                    return
                }
                if (SystemClock.uptimeMillis() >= deadline) {
                    pendingFullscreen = false
                    MLog.w("fullscreen: task $id stayed on display $displayId")
                    return
                }
                handler.postDelayed(this, 100L)
            }
        }
        handler.postDelayed(check, 100L)
    }

    override fun onIme() {
        if (displayId <= 0) return
        val current = TaskApi.getImePolicy(displayId)
        val next = if (current == TaskApi.IME_POLICY_LOCAL) {
            TaskApi.IME_POLICY_FALLBACK
        } else {
            TaskApi.IME_POLICY_LOCAL
        }
        TaskApi.setImePolicy(displayId, next)
    }

    override fun onClose() {
        close(true)
    }

    override fun onOpenAppList() {
        WindowController.openAppList()
    }

    private companion object {
        const val WINDOWING_MODE_FULLSCREEN = 1
    }
}
