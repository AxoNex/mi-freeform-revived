package io.github.axonex.mifreeform.sys

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View

/** Callbacks the chrome views send back to [FreeformWindow]. */
interface ChromeHost {
    fun onWindowDrag(dx: Float, dy: Float)

    fun onDotsTapped()

    fun onResizeBegin(leftEdge: Boolean)

    fun onResizeDelta(dx: Float)

    fun onResizeEnd()

    fun onCapsuleBegin()

    fun onCapsuleDrag(dy: Float)

    /** 1 = released above the threshold (close), -1 = below (maximize), 0 = plain release. */
    fun onCapsuleRelease(direction: Int)

    fun onRotateRequested()

    fun onMenuDismissed()
}

/** Thin draggable strip above the task, with the three dots that open the small menu. */
class ChromeTopBar(
    context: Context,
    private val heightPx: Int,
    private val host: ChromeHost,
) : View(context) {
    private val density = resources.displayMetrics.density
    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33000000 }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6FFFFFF.toInt() }
    private val dotRadius = 1.6f * density
    private val dotGap = 6f * density
    private val touchSlop = 6f * density

    private var downRawX = 0f
    private var downRawY = 0f
    private var lastRawX = 0f
    private var lastRawY = 0f
    private var dragging = false
    private var tapped = false

    init {
        isClickable = true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val r = 6f * density
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, backgroundPaint)
        val cx = width / 2f
        val cy = height / 2f
        canvas.drawCircle(cx - dotGap, cy, dotRadius, dotPaint)
        canvas.drawCircle(cx, cy, dotRadius, dotPaint)
        canvas.drawCircle(cx + dotGap, cy, dotRadius, dotPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                lastRawX = event.rawX
                lastRawY = event.rawY
                dragging = false
                tapped = hitDots(event.x)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!dragging) {
                    val totalDx = event.rawX - downRawX
                    val totalDy = event.rawY - downRawY
                    if (totalDx * totalDx + totalDy * totalDy > touchSlop * touchSlop) {
                        dragging = true
                        tapped = false
                    }
                }
                if (dragging) {
                    host.onWindowDrag(event.rawX - lastRawX, event.rawY - lastRawY)
                }
                lastRawX = event.rawX
                lastRawY = event.rawY
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (tapped && !dragging) host.onDotsTapped()
                return true
            }

            MotionEvent.ACTION_CANCEL -> return true
        }
        return true
    }

    private fun hitDots(x: Float): Boolean {
        val cx = width / 2f
        return kotlin.math.abs(x - cx) < 22f * density
    }
}

/**
 * Bottom strip: the left and right ends resize the window, the middle capsule is dragged up
 * to close the window and down to maximize it (with a haptic tick when the threshold is
 * crossed, both ways).
 */
class ChromeBottomBar(
    context: Context,
    private val heightPx: Int,
    private val host: ChromeHost,
) : View(context) {
    private val density = resources.displayMetrics.density
    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33000000 }
    private val capsulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6FFFFFF.toInt() }

    private val edgeZone = 28f * density
    private val threshold = 64f * density
    private var capsuleHalfWidth = 0f

    private var mode = MODE_NONE
    private var lastRawX = 0f
    private var downRawY = 0f
    private var armedUp = false
    private var armedDown = false

    init {
        isClickable = true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        capsuleHalfWidth = (w * 0.16f).coerceIn(18f * density, 60f * density)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val r = 6f * density
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, backgroundPaint)
        val cx = width / 2f
        val capsuleHeight = (width * 0.009f).coerceAtLeast(2f * density)
        val rect = RectF(
            cx - capsuleHalfWidth,
            (height - capsuleHeight) / 2f,
            cx + capsuleHalfWidth,
            (height + capsuleHeight) / 2f,
        )
        canvas.drawRoundRect(rect, capsuleHeight / 2f, capsuleHeight / 2f, capsulePaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastRawX = event.rawX
                downRawY = event.rawY
                armedUp = false
                armedDown = false
                mode = when {
                    event.x < edgeZone -> {
                        host.onResizeBegin(true)
                        MODE_RESIZE
                    }

                    event.x > width - edgeZone -> {
                        host.onResizeBegin(false)
                        MODE_RESIZE
                    }

                    isOnCapsule(event.x) -> {
                        host.onCapsuleBegin()
                        MODE_CAPSULE
                    }

                    else -> MODE_NONE
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                when (mode) {
                    MODE_RESIZE -> {
                        host.onResizeDelta(event.rawX - lastRawX)
                        lastRawX = event.rawX
                    }

                    MODE_CAPSULE -> {
                        val dy = event.rawY - downRawY
                        host.onCapsuleDrag(dy)
                        val overUp = dy < -threshold
                        val overDown = dy > threshold
                        if (overUp && !armedUp) {
                            armedUp = true
                            armedDown = false
                            performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                        } else if (overDown && !armedDown) {
                            armedDown = true
                            armedUp = false
                            performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                        } else if (!overUp && !overDown && (armedUp || armedDown)) {
                            armedUp = false
                            armedDown = false
                            performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                        }
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                when (mode) {
                    MODE_RESIZE -> host.onResizeEnd()
                    MODE_CAPSULE -> {
                        if (event.actionMasked == MotionEvent.ACTION_UP) {
                            host.onCapsuleRelease(when {
                                armedUp -> 1
                                armedDown -> -1
                                else -> 0
                            })
                        } else {
                            host.onCapsuleRelease(0)
                        }
                    }
                }
                mode = MODE_NONE
                return true
            }
        }
        return true
    }

    private fun isOnCapsule(x: Float): Boolean {
        val cx = width / 2f
        return kotlin.math.abs(x - cx) <= capsuleHalfWidth + 8f * density
    }

    private companion object {
        const val MODE_NONE = 0
        const val MODE_RESIZE = 1
        const val MODE_CAPSULE = 2
    }
}

/**
 * The small popup opened by the three dots: a scrim over the whole task plus one rotate
 * button. Touching the scrim closes the menu, touching outside the task closes it too.
 */
class ChromeMenuView(
    context: Context,
    private val host: ChromeHost,
) : View(context) {
    private val density = resources.displayMetrics.density
    private val scrimPaint = Paint().apply { color = 0x55000000 }
    private val panelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6181A1D.toInt() }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val path = Path()

    private val panelWidth = 64f * density
    private val panelHeight = 44f * density
    private val panelTop = 10f * density

    init {
        isClickable = true
    }

    private fun panelRect(): RectF {
        val left = (width - panelWidth) / 2f
        return RectF(left, panelTop, left + panelWidth, panelTop + panelHeight)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)
        val rect = panelRect()
        canvas.drawRoundRect(rect, 12f * density, 12f * density, panelPaint)
        val cx = rect.centerX()
        val cy = rect.centerY()
        val radius = 9f * density
        val arc = RectF(cx - radius, cy - radius, cx + radius, cy + radius)
        canvas.drawArc(arc, 40f, 280f, false, iconPaint)
        path.reset()
        path.moveTo(cx + radius * 0.95f, cy - radius * 0.35f)
        path.lineTo(cx + radius * 1.35f, cy)
        path.lineTo(cx + radius * 0.55f, cy + radius * 0.05f)
        path.close()
        canvas.drawPath(path, arrowPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            host.onMenuDismissed()
            return true
        }
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            if (panelRect().contains(event.x, event.y)) {
                host.onRotateRequested()
            } else {
                host.onMenuDismissed()
            }
            return true
        }
        return true
    }
}
