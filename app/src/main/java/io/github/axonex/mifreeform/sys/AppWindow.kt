package io.github.axonex.mifreeform.sys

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
import kotlin.math.max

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

    private val pollTask = object : Runnable {
        override fun run() {
            updateTaskInfo()
            if (shown) handler.postDelayed(this, 700L)
        }
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    val windowTaskId: Int get() = taskId
    val windowDisplayId: Int get() = displayId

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

        lp = WindowManager.LayoutParams(
            contentW,
            contentH + dp(40),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(72 + cascade * 18)
            y = dp(160 + cascade * 18)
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
                config.densityDpi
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

        MLog.i("virtual display $displayId created ${contentW}x$contentH @${config.densityDpi}")
        if (config.showImeInWindow) {
            TaskApi.setImePolicy(displayId, TaskApi.IME_POLICY_LOCAL)
        }
        startTask()
        handler.post(pollTask)
    }

    private fun startTask() {
        if (cmd.taskId > 0) {
            if (!TaskApi.moveTaskToDisplay(cmd.taskId, displayId)) {
                MLog.w("moveRootTaskToDisplay(${cmd.taskId}, $displayId) failed, starting activity")
                cmd.component?.let { startComponent(it) }
            }
            return
        }
        val component = cmd.component ?: return
        val moveExisting = config.windowfy == 0 || config.windowfy == 2
        if (moveExisting) {
            val existing = TaskApi.findTaskForPackage(component.packageName, cmd.userId)
            if (existing > 0 && TaskApi.moveTaskToDisplay(existing, displayId)) {
                taskId = existing
                return
            }
        }
        startComponent(component)
    }

    private fun startComponent(component: android.content.ComponentName) {
        TaskApi.startActivityOnDisplay(context, component, displayId, cmd.userId)
    }

    private fun updateTaskInfo() {
        if (displayId < 0) return
        val info = TaskApi.topTask(displayId) ?: return
        val id = TaskApi.taskId(info)
        if (id > 0) taskId = id
        userId = TaskApi.userId(info)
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
            virtualDisplay?.resize(contentW, contentH, config.densityDpi)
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

    fun close(moveTaskBack: Boolean) {
        if (!shown && displayId < 0) return
        shown = false
        handler.removeCallbacks(pollTask)
        if (moveTaskBack && taskId > 0 && displayId > 0) {
            TaskApi.moveTaskToDisplay(taskId, 0)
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
        lp.x += dx.toInt()
        lp.y += dy.toInt()
        try {
            wm.updateViewLayout(view, lp)
        } catch (t: Throwable) {
            MLog.w("drag update failed: $t")
        }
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
        if (taskId > 0 && displayId > 0) {
            TaskApi.moveTaskToDisplay(taskId, 0)
            TaskApi.moveTaskToFront(taskId)
        }
        close(false)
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
}
