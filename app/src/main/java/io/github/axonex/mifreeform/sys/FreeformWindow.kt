package io.github.axonex.mifreeform.sys

import android.content.ComponentName
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import io.github.axonex.mifreeform.config.Config
import io.github.axonex.mifreeform.util.MLog
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * One floating app, represented by a normal freeform task plus two tiny overlay windows that
 * draw the module's own chrome (top drag strip, bottom gesture bar) around it.
 *
 * All window state lives in the system: focus, input, IME, back and the task lifecycle are
 * handled by WindowManager/ATMS. This class only keeps the task bounds and the overlay
 * windows in sync.
 */
class FreeformWindow(
    private val context: Context,
    private val config: Config,
    val taskId: Int,
    val component: ComponentName?,
    initialBounds: Rect,
    private val onClosed: (FreeformWindow) -> Unit,
) : ChromeHost {

    private val wm = context.getSystemService(WindowManager::class.java)
    private val screen: Rect = Rect(wm.maximumWindowMetrics.bounds)
    private val density = context.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())

    private val topBarHeight = (18 * density).roundToInt()
    private val bottomBarHeight = (28 * density).roundToInt()

    private var bounds = Rect(initialBounds)
    private var landscape = false
    private var ratio = ratio(screen, config.aspectPercent, false)
    private var savedBounds: Rect? = null
    private var disposed = false
    private var menuOpen = false
    private var resizeLeft = false
    private var resizeStart = Rect()
    private var capsuleStart = Rect()
    private var lastFocusAttempt = 0L
    private val shownAt = SystemClock.uptimeMillis()

    private var topBar: View? = null
    private var bottomBar: View? = null
    private var menuView: View? = null

    val isShown: Boolean get() = !disposed && topBar != null

    val windowBounds: Rect get() = Rect(bounds)

    fun show() {
        if (disposed) return
        bounds = clamp(bounds)
        TaskApi.resizeTask(taskId, bounds)

        val top = ChromeTopBar(context, topBarHeight, this)
        val bottom = ChromeBottomBar(context, bottomBarHeight, this)
        topBar = top
        bottomBar = bottom
        addOverlay(top, barParams(bounds.left, bounds.top - topBarHeight, bounds.width(), topBarHeight))
        addOverlay(bottom, barParams(bounds.left, bounds.bottom, bounds.width(), bottomBarHeight))
        handler.postDelayed(pollRunnable, POLL_MS)
        MLog.i("freeform window shown: task=$taskId bounds=$bounds landscape=$landscape")
    }

    private fun addOverlay(view: View, params: WindowManager.LayoutParams) {
        try {
            wm.addView(view, params)
        } catch (t: Throwable) {
            MLog.e("failed to add overlay for task $taskId", t)
        }
    }

    private fun barParams(x: Int, y: Int, w: Int, h: Int, watchOutside: Boolean = false): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
            WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
        if (watchOutside) flags = flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        return WindowManager.LayoutParams(
            w.coerceAtLeast(1),
            h.coerceAtLeast(1),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            this.x = x
            this.y = y
        }
    }

    private fun layoutChrome() {
        val top = topBar ?: return
        val bottom = bottomBar ?: return
        try {
            wm.updateViewLayout(
                top,
                barParams(bounds.left, bounds.top - topBarHeight, bounds.width(), topBarHeight),
            )
            wm.updateViewLayout(
                bottom,
                barParams(bounds.left, bounds.bottom, bounds.width(), bottomBarHeight),
            )
            if (menuOpen) hideMenu()
        } catch (t: Throwable) {
            MLog.w("failed to update chrome for task $taskId: $t")
        }
    }

    /** Apply [target] as the new task bounds (through ATMS) and move the chrome with it. */
    private fun applyBounds(target: Rect) {
        if (disposed) return
        val clamped = clamp(Rect(target))
        if (clamped == bounds) {
            layoutChrome()
            return
        }
        bounds = clamped
        if (!TaskApi.resizeTask(taskId, clamped)) {
            MLog.w("resizeTask($taskId, $clamped) failed")
        }
        layoutChrome()
    }

    private fun clamp(r: Rect): Rect {
        val minWidth = (200 * density).roundToInt()
        var w = r.width().coerceAtLeast(minWidth).coerceAtMost(screen.width())
        var h = (w * ratio).roundToInt()
        val maxHeight = (screen.height() - topBarHeight - bottomBarHeight).coerceAtLeast(minWidth)
        if (h > maxHeight) {
            h = maxHeight
            w = (h / ratio).roundToInt().coerceAtMost(screen.width())
        }
        val left = r.left.coerceIn(0, (screen.width() - w).coerceAtLeast(0))
        val top = r.top.coerceIn(topBarHeight, (screen.height() - h - bottomBarHeight).coerceAtLeast(topBarHeight))
        return Rect(left, top, left + w, top + h)
    }

    private fun ensureFocused() {
        val now = SystemClock.uptimeMillis()
        if (now - lastFocusAttempt < 400) return
        val info = TaskApi.taskInfo(taskId) ?: return
        if (TaskApi.isFocused(info)) return
        lastFocusAttempt = now
        TaskApi.moveTaskToFront(taskId)
    }

    fun requestFocus() {
        if (disposed) return
        TaskApi.moveTaskToFront(taskId)
    }

    // ---------------------------------------------------------------- chrome gestures

    override fun onWindowDrag(dx: Float, dy: Float) {
        val moved = Rect(bounds)
        moved.offset(dx.roundToInt(), dy.roundToInt())
        applyBounds(moved)
        ensureFocused()
    }

    override fun onDotsTapped() {
        if (menuOpen) hideMenu() else showMenu()
    }

    override fun onResizeBegin(leftEdge: Boolean) {
        resizeLeft = leftEdge
        resizeStart = Rect(bounds)
    }

    override fun onResizeDelta(dx: Float) {
        val delta = dx.roundToInt()
        val width = (resizeStart.width() + if (resizeLeft) -delta else delta).coerceAtLeast(1)
        val height = (width * ratio).roundToInt()
        val left = if (resizeLeft) resizeStart.right - width else resizeStart.left
        applyBounds(Rect(left, resizeStart.top, left + width, resizeStart.top + height))
    }

    override fun onResizeEnd() = Unit

    override fun onCapsuleBegin() {
        capsuleStart = Rect(bounds)
    }

    override fun onCapsuleDrag(dy: Float) {
        val width = (capsuleStart.width() + (dy * 0.9f)).roundToInt().coerceAtLeast(1)
        val height = (width * ratio).roundToInt()
        applyBounds(Rect(capsuleStart.left, capsuleStart.top, capsuleStart.left + width, capsuleStart.top + height))
    }

    override fun onCapsuleRelease(direction: Int) {
        when (direction) {
            1 -> close()
            -1 -> toggleMaximize()
            else -> animateWidthTo(capsuleStart.width())
        }
    }

    override fun onRotateRequested() {
        hideMenu()
        rotate()
    }

    override fun onMenuDismissed() {
        hideMenu()
    }

    // ---------------------------------------------------------------- window actions

    fun rotate() {
        landscape = !landscape
        ratio = ratio(screen, config.aspectPercent, landscape)
        val height = (bounds.width() * ratio).roundToInt()
        applyBounds(Rect(bounds.left, bounds.top, bounds.right, bounds.top + height))
        MLog.i("task $taskId rotated: landscape=$landscape bounds=$bounds")
    }

    fun toggleMaximize() {
        val saved = savedBounds
        if (saved == null) {
            savedBounds = Rect(bounds)
            applyBounds(Rect(0, topBarHeight, screen.width(), screen.height() - bottomBarHeight))
            MLog.i("task $taskId maximized")
        } else {
            savedBounds = null
            applyBounds(saved)
            MLog.i("task $taskId restored to $saved")
        }
    }

    fun close() {
        if (disposed) return
        MLog.i("closing freeform window: task=$taskId")
        TaskApi.removeTask(taskId)
        dispose()
    }

    private fun animateWidthTo(targetWidth: Int) {
        val from = bounds.width()
        if (from == targetWidth) return
        val start = SystemClock.uptimeMillis()
        val step = object : Runnable {
            override fun run() {
                if (disposed) return
                val progress = ((SystemClock.uptimeMillis() - start) / 180f).coerceIn(0f, 1f)
                val width = (from + (targetWidth - from) * progress).roundToInt()
                val height = (width * ratio).roundToInt()
                applyBounds(Rect(capsuleStart.left, capsuleStart.top, capsuleStart.left + width, capsuleStart.top + height))
                if (progress < 1f) handler.postDelayed(this, 16L)
            }
        }
        handler.post(step)
    }

    private fun showMenu() {
        if (menuOpen || disposed) return
        val view = ChromeMenuView(context, this)
        menuView = view
        addOverlay(
            view,
            barParams(bounds.left, bounds.top, bounds.width(), bounds.height(), watchOutside = true),
        )
        menuOpen = true
    }

    private fun hideMenu() {
        if (!menuOpen) return
        menuView?.let { view ->
            runCatching { wm.removeView(view) }
        }
        menuView = null
        menuOpen = false
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        handler.removeCallbacksAndMessages(null)
        hideMenu()
        topBar?.let { runCatching { wm.removeView(it) } }
        bottomBar?.let { runCatching { wm.removeView(it) } }
        topBar = null
        bottomBar = null
        onClosed(this)
        MLog.i("freeform window disposed: task=$taskId")
    }

    val pollRunnable = object : Runnable {
        override fun run() {
            if (disposed) return
            handler.postDelayed(this, POLL_MS)
            val info = TaskApi.taskInfo(taskId)
            val alive = SystemClock.uptimeMillis() - shownAt
            if (info == null) {
                if (alive > 1500) {
                    MLog.i("task $taskId is gone, removing chrome")
                    dispose()
                }
                return
            }
            if (!TaskApi.isFreeform(info) && alive > 1500) {
                MLog.i("task $taskId is no longer freeform, removing chrome")
                dispose()
                return
            }
            val actual = TaskApi.boundsOf(info)
            if (!actual.isEmpty && (actual.width() != bounds.width() || actual.height() != bounds.height() ||
                    actual.left != bounds.left || actual.top != bounds.top)
            ) {
                bounds = actual
                layoutChrome()
            }
        }
    }

    companion object {
        private const val POLL_MS = 1000L

        fun ratio(screen: Rect, aspectPercent: Int, landscape: Boolean): Float {
            val long = max(screen.width(), screen.height()).toFloat()
            val short = min(screen.width(), screen.height()).toFloat()
            val longPart = long * aspectPercent / 100f
            return if (landscape) short / longPart else longPart / short
        }

        fun defaultBounds(context: Context, config: Config, index: Int): Rect {
            val wm = context.getSystemService(WindowManager::class.java)
            val screen = Rect(wm.maximumWindowMetrics.bounds)
            val density = context.resources.displayMetrics.density
            val topHeight = (18 * density).roundToInt()
            val bottomHeight = (28 * density).roundToInt()
            val ratio = ratio(screen, config.aspectPercent, false)
            var width = (screen.width() * config.windowScalePercent / 100f).roundToInt()
                .coerceIn((200 * density).roundToInt(), screen.width())
            var height = (width * ratio).roundToInt()
            val maxHeight = (screen.height() - topHeight - bottomHeight).coerceAtLeast(1)
            if (height > maxHeight) {
                height = maxHeight
                width = (height / ratio).roundToInt()
            }
            val left = ((24 + index * 14) * density).roundToInt()
                .coerceAtMost((screen.width() - width).coerceAtLeast(0))
            val top = (topHeight + ((40 + index * 14) * density).roundToInt())
                .coerceAtMost((screen.height() - height - bottomHeight).coerceAtLeast(topHeight))
            return Rect(left, top, left + width, top + height)
        }
    }
}
