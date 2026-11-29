package io.github.axonex.mifreeform.sys

import android.animation.ValueAnimator
import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.display.VirtualDisplayConfig
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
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
 * The virtual display is sized so that its longer edge is 80% of the real screen's longer edge
 * while the shorter edge keeps the real value. The overlay scales that picture to whatever size
 * the user picked, so resizing is instant and never waits for the app to relayout.
 */
class AppWindow(
    private val context: Context,
    private val config: Config,
    private val cmd: StartCmd,
    private val cascade: Int
) : FreeFormView.Host {

    private val wm: WindowManager = context.getSystemService(WindowManager::class.java)
    private val dm: DisplayManager = context.getSystemService(DisplayManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density

    private val screenW: Int
    private val screenH: Int

    private lateinit var view: FreeFormView
    private lateinit var lp: WindowManager.LayoutParams
    private var virtualDisplay: VirtualDisplay? = null
    private var displayId = -1
    private var taskId = cmd.taskId
    private var userId = cmd.userId
    private var topComponent: ComponentName? = cmd.component
    private var trackedPackage: String? = cmd.component?.packageName
    private var shown = false

    /** Whether the hosted task currently owns the input focus on its display. */
    @Volatile
    var windowFocused = false
        private set
    private var missedPolls = 0
    private var graceUntil = 0L
    private var imeLocalized = false
    private var lastOrientationChange = 0L
    private var orientating = false
    private var animator: ValueAnimator? = null

    private var landscape = false
    private var displayW = 0
    private var displayH = 0

    private var scale = 0.5f
    private var initialScale = 0.5f
    private var contentW = 0
    private var contentH = 0
    private var posX = 0f
    private var posY = 0f

    private var resizeStartW = 0
    private var resizeStartX = 0f
    private var resizingLeft = false

    private var capsuleStartW = 0

    private val dpPx: (Int) -> Int = { (it * density).toInt() }
    private val topBarHeight = dpPx(18)
    private val bottomBarHeight = dpPx(28)
    private val barsHeight = topBarHeight + bottomBarHeight

    /** Height / width of the virtual display, used for every window size calculation. */
    private val displayRatio: Float
        get() = displayH.toFloat() / displayW.toFloat()

    private val densityDpi: Int
        get() = if (config.densityDpi > 0) config.densityDpi else context.resources.displayMetrics.densityDpi

    private val pollTask = object : Runnable {
        override fun run() {
            if (!shown) return
            refreshFromSystem()
            if (shown) handler.postDelayed(this, 2_000L)
        }
    }

    /**
     * Re-reads the task state. Called by the platform task callbacks (through [TaskMonitor])
     * and, as a safety net, by the slow poll above.
     */
    fun refreshFromSystem() {
        if (!shown) return
        try {
            updateTaskInfo()
            checkRotation()
        } catch (t: Throwable) {
            MLog.w("task refresh failed: $t")
        }
    }

    val windowTaskId: Int get() = taskId
    val windowDisplayId: Int get() = displayId

    /** Gives the hosted task the input focus on its own display. */
    fun requestFocus() {
        if (!shown || taskId <= 0 || displayId <= 0) return
        if (windowFocused) return
        val ok = TaskApi.focusTask(taskId)
        if (ok) {
            MLog.i("focused task $taskId on display $displayId")
            // Moving the task is the moment it gains the input focus; this is the earliest
            // point at which the IME can be handed to the display without being moved twice.
            localizeIme()
        } else {
            MLog.w("setFocusedTask($taskId) was rejected")
        }
    }

    /**
     * Moves the IME onto this window's display once, after the task actually lives there and the
     * display configuration has settled. Doing it during display creation makes the keyboard
     * restart on a display it cannot attach to yet, which is what crashed IMEs before.
     */
    private fun localizeIme() {
        if (!config.showImeInWindow || imeLocalized || !shown) return
        val target = displayId
        if (target <= 0) return
        imeLocalized = true
        handler.postDelayed({
            if (shown && displayId == target) {
                val display = dm.getDisplay(target)
                MLog.i("ime: display $target state=${display?.state} rotation=${display?.rotation}")
                TaskApi.setImePolicy(target, TaskApi.IME_POLICY_LOCAL)
                MLog.i("ime policy LOCAL on display $target")
            }
        }, 1000L)
    }
    val isShownState: Boolean get() = shown

    init {
        val bounds = wm.maximumWindowMetrics.bounds
        screenW = if (bounds.width() > 0) bounds.width() else 1080
        screenH = if (bounds.height() > 0) bounds.height() else 2400
        if (taskId > 0) {
            topComponent = lookupTaskComponent(taskId) ?: topComponent
        }
        landscape = isLandscapeLocked(orientationOf(topComponent))
        computeDisplaySize()
        scale = (config.windowScalePercent / 100f).coerceIn(minScale(), maxScale())
        initialScale = scale
        contentW = (screenW * scale).roundToInt()
        contentH = (contentW * displayRatio).roundToInt()
    }

    // ------------------------------------------------------------------ geometry

    private fun computeDisplaySize() {
        val long = max(screenW, screenH)
        val short = min(screenW, screenH)
        val long80 = (long * 0.8f).roundToInt()
        if (landscape) {
            displayW = long80
            displayH = short
        } else {
            displayW = short
            displayH = long80
        }
    }

    private fun minContentW(): Int =
        max(dpPx(150), (dpPx(160) / displayRatio).toInt())

    private fun maxContentW(): Int {
        val byWidth = (screenW - posX).toInt()
        val byHeight = ((screenH - posY - barsHeight) / displayRatio).toInt()
        return min(byWidth, byHeight).coerceAtLeast(minContentW())
    }

    private fun minScale(): Float = minContentW().toFloat() / screenW

    private fun maxScale(): Float = maxContentW().toFloat() / screenW

    // ------------------------------------------------------------------ lifecycle

    fun show() {
        view = FreeFormView(
            context,
            config.surfaceView,
            this,
            displayW,
            displayH,
            { surface -> onSurfaceReady(surface) },
            { event -> forwardTouch(event) }
        )
        view.setContentSize(contentW, contentH)

        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
            WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH

        posX = dpPx(36 + cascade * 12).toFloat()
        posY = dpPx(96 + cascade * 12).toFloat()
        lp = WindowManager.LayoutParams(
            contentW,
            contentH + barsHeight,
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
        graceUntil = SystemClock.uptimeMillis() + 2000L
        MLog.i("window shown, task=$taskId landscape=$landscape display=${displayW}x$displayH")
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
                displayW,
                displayH,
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

        lockRotation()
        TaskApi.setDisplayWindowingMode(displayId, WINDOWING_MODE_FULLSCREEN)
        MLog.i("virtual display $displayId ${displayW}x$displayH @$densityDpi")
        // The IME may only be moved onto the display once the app task lives there; moving it
        // earlier makes the keyboard process restart on a display it cannot attach to yet.
        // updateTaskInfo() switches the policy to LOCAL on the first task it sees.
        TaskApi.setImePolicy(displayId, TaskApi.IME_POLICY_FALLBACK)
        startTask()
        handler.post(pollTask)
    }

    private fun lockRotation() {
        if (displayId > 0) TaskApi.setFixedRotation(displayId, Surface.ROTATION_0)
    }

    private fun startTask() {
        if (taskId > 0) {
            val id = taskId
            // A task opened from Recents may still be the resumed task under the Recents
            // overlay. Relocating it in the middle of that transition leaves the shell with a
            // stale leash on the main display (the app appears outside the window and Recents
            // can end up with a blank card), so let the app come to the front first.
            if (TaskApi.taskOnDisplay(id, 0)) {
                MLog.i("task $id is still on the main display, bringing it forward first")
                TaskApi.focusTask(id)
                handler.postDelayed({
                    if (!shown) return@postDelayed
                    if (!moveTaskHere(id)) {
                        MLog.w("moveRootTaskToDisplay($id, $displayId) failed, starting activity")
                        cmd.component?.let { startComponent(it) }
                    }
                }, 350L)
                return
            }
            if (!moveTaskHere(id)) {
                MLog.w("moveRootTaskToDisplay($id, $displayId) failed, starting activity")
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
            graceUntil = SystemClock.uptimeMillis() + 1500L
            handler.postDelayed({ focusIfNeeded() }, 200L)
            // Verify asynchronously: a move can be accepted and still not relocate the task.
            handler.postDelayed({
                if (shown && taskId == id && !TaskApi.taskOnDisplay(id, displayId)) {
                    MLog.w("task $id is not on display $displayId 800ms after the move")
                }
            }, 800L)
        } else {
            MLog.w("moveRootTaskToDisplay($id, $displayId) was rejected")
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
        TaskApi.startActivityOnDisplay(context, component, displayId, userId)
    }

    private fun updateTaskInfo() {
        if (displayId < 0) return
        val tasks = TaskApi.rootTasks(displayId)
        val info = TaskApi.topTask(displayId)
        val now = SystemClock.uptimeMillis()
        if (info == null) {
            if (taskId > 0 && now > graceUntil) {
                missedPolls++
                MLog.w("display $displayId reported no root tasks ($missedPolls/3)")
                if (missedPolls >= 3) {
                    MLog.i("display $displayId has no tasks, closing window")
                    close(false)
                }
            }
            return
        }
        val id = TaskApi.taskId(info)
        val topComp = TaskApi.topComponent(info)
        val topPkg = topComp?.packageName
        val ownTaskPresent = id == taskId || taskId <= 0 || tasks.any { TaskApi.taskId(it) == taskId }
        val sameApp = trackedPackage != null && topPkg != null && topPkg == trackedPackage
        if (taskId > 0 && id != taskId && !ownTaskPresent && !sameApp) {
            missedPolls++
            MLog.w("window task $taskId is missing (top=$id, package=$topPkg), check $missedPolls/3")
            if (missedPolls >= 3 && now > graceUntil) {
                MLog.i("task $taskId finished (top=$id, package=$topPkg), closing window")
                close(false)
                return
            }
            return
        }
        if (missedPolls > 0) missedPolls = 0
        if (id > 0 && id != taskId) {
            MLog.i("window task changed: $taskId -> $id" + (topPkg?.let { " ($it)" } ?: ""))
            taskId = id
        }
        if (topPkg != null) trackedPackage = topPkg
        userId = TaskApi.userId(info)
        if (topComp != null) topComponent = topComp
        // Never steal the focus back from another display: a window only receives back actions
        // while the user is interacting with it, so the focus state is observed, not forced.
        val focused = id > 0 && Reflect.boolField(info, "isFocused", false)
        if (focused != windowFocused) {
            windowFocused = focused
            WindowController.onWindowFocusChanged(this, focused)
        }
        // The task may already own the input focus without passing through requestFocus().
        if (focused && !imeLocalized && displayId > 0 &&
            TaskApi.getImePolicy(displayId) != TaskApi.IME_POLICY_LOCAL
        ) {
            localizeIme()
        }
    }

    /**
     * The app may ask WindowManager for a new orientation; we snap the virtual display back to
     * rotation 0 and resize it to the matching shape, so the picture and the window stay aligned.
     */
    private fun checkRotation() {
        if (displayId <= 0 || orientating) return
        val display = dm.getDisplay(displayId) ?: return
        val rotation = display.rotation
        if (rotation != Surface.ROTATION_90 && rotation != Surface.ROTATION_270) return
        val now = SystemClock.uptimeMillis()
        if (now - lastOrientationChange < 900L) return
        lastOrientationChange = now
        lockRotation()
        applyOrientation(true)
    }

    private fun applyOrientation(targetLandscape: Boolean) {
        if (orientating) return
        if (targetLandscape == landscape) {
            lockRotation()
            return
        }
        orientating = true
        // The display is resized, which sends a configuration change to everything running on
        // it. Detach the IME first: a keyboard that receives a configuration change while its
        // window is being replaced throws while updating the navigation bar colour.
        val imeLocal = config.showImeInWindow && displayId > 0 &&
            TaskApi.getImePolicy(displayId) == TaskApi.IME_POLICY_LOCAL
        if (imeLocal) TaskApi.setImePolicy(displayId, TaskApi.IME_POLICY_HIDE)
        try {
            landscape = targetLandscape
            computeDisplaySize()
            lockRotation()
            if (::view.isInitialized) {
                view.setDisplaySize(displayW, displayH)
                virtualDisplay?.resize(displayW, displayH, densityDpi)
                scale = scale.coerceIn(minScale(), maxScale())
                applyContentSize()
            }
            MLog.i("orientation applied, landscape=$landscape display=${displayW}x$displayH")
        } catch (t: Throwable) {
            MLog.w("orientation change failed: $t")
        } finally {
            orientating = false
            if (imeLocal) {
                handler.postDelayed({
                    if (shown && displayId > 0) {
                        TaskApi.setImePolicy(displayId, TaskApi.IME_POLICY_LOCAL)
                    }
                }, 300L)
            }
        }
    }

    // ------------------------------------------------------------------ sizing

    private fun applyContentSize() {
        contentW = (screenW * scale).roundToInt()
        contentH = (contentW * displayRatio).roundToInt()
        clampPosition()
        view.setContentSize(contentW, contentH)
        lp.width = contentW
        lp.height = contentH + barsHeight
        lp.x = posX.roundToInt()
        lp.y = posY.roundToInt()
        try {
            wm.updateViewLayout(view, lp)
        } catch (t: Throwable) {
            MLog.w("resize failed: $t")
        }
    }

    private fun applyWidth(newWidth: Int) {
        val width = newWidth.coerceIn(minContentW(), maxContentW())
        scale = width.toFloat() / screenW
        contentW = width
        contentH = (contentW * displayRatio).roundToInt()
        clampPosition()
        view.setContentSize(contentW, contentH)
        lp.width = contentW
        lp.height = contentH + barsHeight
        lp.x = posX.roundToInt()
        lp.y = posY.roundToInt()
        try {
            wm.updateViewLayout(view, lp)
        } catch (t: Throwable) {
            MLog.w("resize update failed: $t")
        }
    }

    private fun clampPosition() {
        posX = posX.coerceIn(0f, max(0f, (screenW - contentW).toFloat()))
        posY = posY.coerceIn(0f, max(0f, (screenH - contentH - barsHeight).toFloat()))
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
        MLog.i("closing window: display=$displayId task=$taskId moveTaskBack=$moveTaskBack")
        shown = false
        windowFocused = false
        handler.removeCallbacks(pollTask)
        animator?.cancel()
        animator = null
        if (taskId > 0 && displayId > 0) {
            // Always hand the task back before the display disappears: releasing a virtual
            // display under a live task is what made the task and its recents card vanish.
            val id = taskId
            // Maximize already moved the task to the main display; moving it again would only
            // make the platform throw "to its current taskDisplayArea".
            if (!TaskApi.taskOnDisplay(id, displayId)) {
                MLog.i("task $id already left display $displayId, not moving it again")
            } else if (moveTaskBack) {
                TaskApi.moveTaskToDisplay(id, 0)
                TaskApi.focusTask(id)
                MLog.i("moved task $id back to the main display and focused it")
            } else {
                // Closing must not pop the app over whatever is on the main display: put the root
                // task on the bottom of that display instead, so it stays alive with its recents
                // card without taking focus or covering the foreground app.
                TaskApi.moveTaskToDisplayAtBottom(id, 0)
                MLog.i("sent task $id to the bottom of the main display (kept in recents)")
            }
        }
        try {
            wm.removeView(view)
        } catch (t: Throwable) {
            MLog.w("removeView failed: $t")
        }
        // Hand the IME back before the display disappears: tearing a display down under a live
        // IME session makes the keyboard process crash while it handles the configuration change.
        if (displayId > 0) TaskApi.setImePolicy(displayId, TaskApi.IME_POLICY_HIDE)
        val released = virtualDisplay
        virtualDisplay = null
        if (released != null) {
            handler.postDelayed({
                try {
                    released.release()
                } catch (t: Throwable) {
                    MLog.w("virtual display release failed: $t")
                }
            }, 500L)
        }
        displayId = -1
        WindowController.onWindowClosed(this)
    }

    /** Moves the app to the main display as a regular fullscreen app and closes the window. */
    private fun maximize() {
        if (!shown) return
        MLog.i("maximize: moving task $taskId to the main display")
        if (taskId > 0) {
            TaskApi.moveTaskToDisplay(taskId, 0)
            TaskApi.focusTask(taskId)
        } else {
            cmd.component?.let { TaskApi.startActivityOnDisplay(context, it, 0, userId) }
        }
        close(false)
    }

    private fun animateWidthTo(target: Int) {
        animator?.cancel()
        val from = contentW
        val to = target.coerceIn(minContentW(), maxContentW())
        if (from == to) return
        val animation = ValueAnimator.ofFloat(0f, 1f)
        animation.duration = 200L
        animation.addUpdateListener {
            val fraction = (it.animatedValue as Float)
            applyWidth((from + (to - from) * fraction).roundToInt())
        }
        animation.start()
        animator = animation
    }

    // ------------------------------------------------------------------ touch plumbing

    private fun forwardTouch(event: android.view.MotionEvent) {
        if (displayId <= 0 || contentW <= 0) return
        TaskApi.injectMotion(displayId, event, displayW.toFloat() / contentW)
    }

    // ------------------------------------------------------------------ orientation helpers

    private fun orientationOf(component: ComponentName?): Int {
        if (component == null) return ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        return try {
            @Suppress("DEPRECATION")
            context.packageManager.getActivityInfo(component, 0).screenOrientation
        } catch (t: Throwable) {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    private fun isLandscapeLocked(orientation: Int): Boolean =
        orientation == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE ||
            orientation == ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE ||
            orientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE ||
            orientation == ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE

    private fun isPortraitLocked(orientation: Int): Boolean =
        orientation == ActivityInfo.SCREEN_ORIENTATION_PORTRAIT ||
            orientation == ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT ||
            orientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT ||
            orientation == ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT

    private fun canRotate(): Boolean {
        val component = topComponent ?: return true
        return !isPortraitLocked(orientationOf(component))
    }

    private fun lookupTaskComponent(id: Int): ComponentName? {
        for (display in 0..4) {
            for (info in TaskApi.rootTasks(display)) {
                if (TaskApi.taskId(info) == id) return TaskApi.topComponent(info)
            }
        }
        return null
    }

    // ------------------------------------------------------------------ FreeFormView.Host

    override fun onWindowTouch() {
        if (shown) WindowController.noteTouch(this)
    }

    override fun onWindowDrag(dx: Float, dy: Float) {
        if (!shown) return
        posX = (posX + dx).coerceIn(0f, max(0f, (screenW - contentW).toFloat()))
        posY = (posY + dy).coerceIn(0f, max(0f, (screenH - contentH - barsHeight).toFloat()))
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

    override fun onDotsTapped() {
        if (shown) view.setMenuOpen(true)
    }

    override fun onRotateRequested() {
        if (!shown) return
        if (!canRotate()) {
            MLog.i("rotate ignored: the top activity does not support landscape")
            return
        }
        applyOrientation(!landscape)
    }

    override fun onResizeBegin(leftEdge: Boolean) {
        animator?.cancel()
        animator = null
        resizingLeft = leftEdge
        resizeStartW = contentW
        resizeStartX = posX
    }

    override fun onResizeDelta(dx: Float) {
        if (!shown) return
        var newWidth = if (resizingLeft) resizeStartW - dx.toInt() else resizeStartW + dx.toInt()
        if (resizingLeft) {
            var newX = resizeStartX + (resizeStartW - newWidth)
            if (newX < 0f) {
                newWidth = (resizeStartW + resizeStartX).toInt()
                newX = 0f
            }
            posX = newX
        }
        applyWidth(newWidth)
    }

    override fun onResizeEnd() {
        MLog.i("resize finished at ${contentW}x$contentH")
    }

    override fun onCapsuleBegin() {
        animator?.cancel()
        animator = null
        capsuleStartW = contentW
    }

    override fun onCapsuleDelta(dy: Float) {
        if (!shown) return
        val delta = (dy * 0.8f).roundToInt()
        applyWidth(capsuleStartW + delta)
    }

    override fun onCapsuleRelease(direction: Int) {
        if (!shown) return
        when (direction) {
            1 -> maximize()
            -1 -> close(false)
            else -> animateWidthTo(capsuleStartW)
        }
    }

    private companion object {
        const val WINDOWING_MODE_FULLSCREEN = 1
    }
}
