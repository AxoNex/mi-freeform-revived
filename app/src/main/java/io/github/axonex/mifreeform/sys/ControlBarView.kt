package io.github.axonex.mifreeform.sys

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/**
 * Bottom bar of a floating window: drag handle, window title, and the window controls.
 * Drawn programmatically so the whole window works without any theme/XML dependency.
 */
class ControlBarView(context: Context, private val host: Host) : View(context) {

    interface Host {
        fun onBarDrag(dx: Float, dy: Float)
        fun onRaise()
        fun onBack()
        fun onHome()
        fun onRotate()
        fun onFullscreen()
        fun onIme()
        fun onClose()
        fun onOpenAppList()
    }

    private val density = resources.displayMetrics.density
    private val barHeight = 40f * density
    private val buttonWidth = 34f * density
    private val handleWidth = 22f * density

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF262626.toInt() }
    private val buttonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3A3A3A.toInt() }
    private val pressedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF4C6E4E.toInt() }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFECECEC.toInt()
        textAlign = Paint.Align.CENTER
        textSize = 15f * density
        typeface = Typeface.DEFAULT
    }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFDADADA.toInt()
        textSize = 12.5f * density
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF8C8C8C.toInt() }

    private val buttonRects = ArrayList<RectF>(6)
    private val glyphs = arrayOf("\u2190", "\u2302", "\u27F3", "\u26F6", "\u2328", "\u2715")

    private var startX = 0f
    private var downIndex = -1
    private var pressedIndex = -1
    private var dragging = false
    private var longPressed = false
    private var downX = 0f
    private var downY = 0f
    private var downRawX = 0f
    private var downRawY = 0f
    private var lastRawX = 0f
    private var lastRawY = 0f
    private val handler = Handler(Looper.getMainLooper())
    private val longPressRunnable = Runnable {
        longPressed = true
        if (downIndex == 5) host.onOpenAppList()
    }

    var title: String = ""
        set(value) {
            field = value
            invalidate()
        }

    init {
        isClickable = true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), barHeight.toInt())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        startX = w - 6 * buttonWidth
        buttonRects.clear()
        for (i in 0 until 6) {
            val left = startX + i * buttonWidth
            buttonRects.add(
                RectF(
                    left + 1.5f * density,
                    4f * density,
                    left + buttonWidth - 1.5f * density,
                    h - 4f * density
                )
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), barPaint)

        val cx = handleWidth / 2f
        val cy = height / 2f
        for (i in -1..1) {
            for (j in -1..1) {
                canvas.drawCircle(cx + i * 4f * density, cy + j * 4f * density, 1.1f * density, dotPaint)
            }
        }

        if (title.isNotEmpty()) {
            canvas.save()
            canvas.clipRect(handleWidth + 2f * density, 0f, startX - 4f * density, height.toFloat())
            val baseline = cy - (titlePaint.ascent() + titlePaint.descent()) / 2f
            canvas.drawText(title, handleWidth + 8f * density, baseline, titlePaint)
            canvas.restore()
        }

        for (i in 0 until 6) {
            val rect = buttonRects.getOrNull(i) ?: continue
            canvas.drawRoundRect(
                rect,
                6f * density,
                6f * density,
                if (pressedIndex == i) pressedPaint else buttonPaint
            )
            val baseline = rect.centerY() - (glyphPaint.ascent() + glyphPaint.descent()) / 2f
            canvas.drawText(glyphs[i], rect.centerX(), baseline, glyphPaint)
        }
    }

    private fun indexAt(x: Float, y: Float): Int {
        for (i in buttonRects.indices) {
            if (buttonRects[i].contains(x, y)) return i
        }
        return -1
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                downRawX = event.rawX
                downRawY = event.rawY
                lastRawX = event.rawX
                lastRawY = event.rawY
                downIndex = indexAt(event.x, event.y)
                pressedIndex = downIndex
                dragging = downIndex < 0
                longPressed = false
                if (downIndex == 5) handler.postDelayed(longPressRunnable, 600L)
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (dragging) {
                    // Drag with screen (raw) coordinates: local coordinates shift as the window
                    // moves, which used to feed the movement back into itself and made the window
                    // jitter.
                    val dx = event.rawX - lastRawX
                    val dy = event.rawY - lastRawY
                    if (dx != 0f || dy != 0f) {
                        host.onBarDrag(dx, dy)
                        lastRawX = event.rawX
                        lastRawY = event.rawY
                    }
                } else if (abs(event.rawX - downRawX) > 12f * density ||
                    abs(event.rawY - downRawY) > 12f * density
                ) {
                    dragging = true
                    pressedIndex = -1
                    handler.removeCallbacks(longPressRunnable)
                    host.onBarDrag(event.rawX - downRawX, event.rawY - downRawY)
                    lastRawX = event.rawX
                    lastRawY = event.rawY
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPressRunnable)
                if (!dragging && pressedIndex >= 0 && indexAt(event.x, event.y) == pressedIndex && !longPressed) {
                    perform(pressedIndex)
                }
                pressedIndex = -1
                downIndex = -1
                dragging = false
                invalidate()
                host.onRaise()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPressRunnable)
                pressedIndex = -1
                downIndex = -1
                dragging = false
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun perform(index: Int) {
        when (index) {
            0 -> host.onBack()
            1 -> host.onHome()
            2 -> host.onRotate()
            3 -> host.onFullscreen()
            4 -> host.onIme()
            5 -> host.onClose()
        }
    }
}
