package io.github.axonex.mifreeform.sys

import android.content.ComponentName
import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.display.VirtualDisplayConfig
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.WindowManager
import io.github.axonex.mifreeform.config.Config
import io.github.axonex.mifreeform.util.MLog
import io.github.axonex.mifreeform.util.Reflect
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * One floating window.
 *
 * The virtual display is always created at the real screen resolution, so apps lay themselves
 * out exactly as they would full-screen. The overlay only scales that picture down, which makes
 * resizing instant and keeps text at a sane size inside small windows.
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

    private val screenW: Int
    private val screenH: Int

    private lateinit var view: FreeFormView
    private lateinit var lp: WindowManager.LayoutParams
    private var virtualDisplay: VirtualDisplay? = null
    private var displayId = -1
    private var taskId = cmd.taskId
    private var userId = cmd.userId
    private var lastTitle = ""
    private var shown = false

    /** Fraction of the real screen the window covers; aspect ratio is locked to the screen. */
    private var scale = 0.5f
    private var initialScale = 0.5f
    private var contentW = 0
    private var contentH = 0
    private var posX = 0f
    private var posY = 0f

    private var savedScale = 0f
    private var savedX = 0f
    private var savedY = 0f

    private val densityDpi: Int
        get() = if (config.densityDpi > 0) config.densityDpi else context.resources.displayMetrics.densityDpi

    private val pollTask = object : Runnable {
        override fun run() {
            updateTaskInfo()
            if (shown) handler.postDelayed(this, 700L)
        }
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    private fun dpF(value: Int): Float = value * context.resources.displayMetrics.density

    val windowTaskId: Int get() = taskId
    val windowDisplayId: Int get() = displayId
    val isShownState: Boolean get() = shown

    init {
        val bounds = wm.maximumWindowMetrics.bounds
        screenW = if (bounds.width() > 0) bounds.width() else 1080
        screenH = if (bounds.height() > 0) bounds.height() else 2400
        scale = (config.windowScalePercent / 100f).coerceIn(minScale(), maxScale())
        initialScale = scale
        contentW = (screenW * scale).roundToInt()
        contentH = (screenH * scale).roundToInt()
    }

    /** Smallest allowed fraction: keeps the window at least 140dp wide and 180dp tall. */
    private fun minScale(): Float {
        val byWidth = dpF(140) / screenW
        val byHeight = dpF(180) / screenH
        return min(maxScaleForHeight(), max(byWidth, byHeight))
    }

    /** Largest fraction that still leaves room for the control bar inside the screen. */
    private fun maxScaleForHeight(): Float =
        (screenH - dp(40)).toFloat() / screenH

    private fun maxScale(): Float = min(1f, maxScaleForHeight())

    fun show() {
        view = FreeFormView(
            context,
            config.surfaceView,
            this,
            screenW,
            screenH,
            { surface -> onSurfaceReady(surface) },
            { event -> forwardTouch(event) },
            { w, h -> requestResize(w, h) }
        )
        view.setContentSize(contentW, contentH)
        view.bar.setImeLocal(config.showImeInWindow)

        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
            WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM

        posX = dpF(36 + cascade * 12)
        posY = dpF(120 + cascade * 12)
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
        MLog.i("window shown, task=$taskId scale=$scale")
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
                "mifreeform-" + android.os.SystemClock.uptimeMillis(),
                screenW,
                screenH,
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

        TaskApi.setDisplayWindowingMode(displayId, WINDOWING_MODE_FULLSCREEN)
        MLog.i("virtual display $displayId ${screenW}x$screenH @$densityDpi, window scale=$scale")
        val policy = TaskApi.getImePolicy(displayId)
        view.bar.setImeLocal(policy != TaskApi.IME_POLICY_FALLBACK)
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
        if (displayId <= 0 || contentW <= 0) return
        TaskApi.injectMotion(displayId, event, screenW.toFloat() / contentW)
    }

    private fun requestResize(width: Int, height: Int) {
        val px = max(dpF(140).toInt(), width)
        val newScale = (px.toFloat() / screenW).coerceIn(minScale(), maxScale())
        if (newScale == scale) return
        applyScale(newScale)
    }

    /** Instant resize: only the overlay size and the texture scaling change. */
    private fun applyScale(newScale: Float) {
        scale = newScale
        contentW = (screenW * scale).roundToInt()
        contentH = (screenH * scale).roundToInt()
        clampPosition()
        view.setContentSize(contentW, contentH)
        lp.width = contentW
        lp.height = contentH + dp(40)
        lp.x = posX.roundToInt()
        lp.y = posY.roundToInt()
        try {
            wm.updateViewLayout(view, lp)
        } catch (t: Throwable) {
            MLog.w("resize failed: $t")
        }
    }

    private fun clampPosition() {
        posX = posX.coerceIn(0f, max(0f, (screenW - contentW).toFloat()))
        posY = posY.coerceIn(0f, max(0f, (screenH - contentH - dp(40)).toFloat()))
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
        posX = (posX + dx).coerceIn(0f, max(0f, (screenW - contentW).toFloat()))
        posY = (posY + dy).coerceIn(0f, max(0f, (screenH - contentH - dp(40)).toFloat()))
        lp.x = posX.roundToInt()
        lp.y = posY.roundToInt()
        try {
            wm.updateViewLayout(view, lp)
        } catch (t: Throwable) {
            MLog.w("drag update failed: $t")
        }
    }

    override fun onRaise() {
        if (shown) WindowController.raise(this)
    }

    override fun onBack() {
        if (displayId > 0) TaskApi.injectKey(displayId, KeyEvent.KEYCODE_BACK)
    }

    override fun onHome() {
        if (displayId <= 0) return
        if (!TaskApi.startHomeOnDisplay(context, displayId, userId)) {
            TaskApi.injectKey(displayId, KeyEvent.KEYCODE_HOME)
        }
    }

    override fun onFullscreen() {
        if (!shown) return
        val full = maxScale()
        if (scale < full - 0.001f) {
            savedScale = scale
            savedX = posX
            savedY = posY
            applyScale(full)
            posX = 0f
            posY = 0f
            lp.x = 0
            lp.y = 0
            try {
                wm.updateViewLayout(view, lp)
            } catch (t: Throwable) {
                MLog.w("fullscreen update failed: $t")
            }
        } else {
            applyScale(if (savedScale > 0f) savedScale else initialScale)
            posX = savedX
            posY = savedY
            clampPosition()
            lp.x = posX.roundToInt()
            lp.y = posY.roundToInt()
            try {
                wm.updateViewLayout(view, lp)
            } catch (t: Throwable) {
                MLog.w("restore window failed: $t")
            }
        }
    }

    override fun onIme() {
        if (displayId <= 0) return
        val current = TaskApi.getImePolicy(displayId)
        val local = current == TaskApi.IME_POLICY_FALLBACK || current < 0
        val next = if (local) TaskApi.IME_POLICY_LOCAL else TaskApi.IME_POLICY_FALLBACK
        TaskApi.setImePolicy(displayId, next)
        view.bar.setImeLocal(local)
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
