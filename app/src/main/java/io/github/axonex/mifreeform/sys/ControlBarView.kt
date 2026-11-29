package io.github.axonex.mifreeform.sys

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Bottom bar of a floating window.
 *
 * The left handle (nine dots) is the only draggable part; the rest of the bar belongs to the
 * controls. The controls live in a horizontal scroll view so they stay reachable even when the
 * window is narrower than the buttons.
 */
class ControlBarView(context: Context, private val host: Host) : FrameLayout(context) {

    interface Host {
        fun onBarDrag(dx: Float, dy: Float)
        fun onRaise()
        fun onBack()
        fun onHome()
        fun onFullscreen()
        fun onIme()
        fun onClose()
        fun onOpenAppList()
    }

    private val density = resources.displayMetrics.density
    private val handleWidth = 28f * density
    private val buttonWidth = 36f * density
    private val buttonHeight = 32f * density

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFCFCFCF.toInt() }

    private val handle = object : View(context) {
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val h = height.toFloat()
            val step = 5f * density
            val r = 1.6f * density
            val cx = width / 2f
            val cy = h / 2f
            for (row in -1..1) {
                for (col in -1..1) {
                    canvas.drawCircle(cx + col * step, cy + row * step, r, dotPaint)
                }
            }
        }
    }

    private val titleView = TextView(context).apply {
        maxWidth = (150f * density).toInt()
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setTextColor(0xFFDADADA.toInt())
        textSize = 12.5f
        gravity = Gravity.CENTER_VERTICAL
        setPadding((8f * density).toInt(), 0, (8f * density).toInt(), 0)
    }

    private val keyboardButton: TextView

    private var downRawX = 0f
    private var downRawY = 0f
    private var lastRawX = 0f
    private var lastRawY = 0f
    private var dragging = false

    var title: String
        get() = titleView.text.toString()
        set(value) {
            titleView.text = value
        }

    init {
        setBackgroundColor(0xFF262626.toInt())

        val strip = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(titleView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        }

        val buttons = listOf(
            "back" to "\u2190",
            "home" to "\u2302",
            "fullscreen" to "\u26F6",
            "ime" to "\u2328",
            "close" to "\u2715"
        )
        var keyboard: TextView? = null
        for ((name, glyph) in buttons) {
            val button = makeButton(glyph)
            when (name) {
                "back" -> button.setOnClickListener { host.onBack() }
                "home" -> button.setOnClickListener { host.onHome() }
                "fullscreen" -> button.setOnClickListener { host.onFullscreen() }
                "ime" -> {
                    button.setOnClickListener { host.onIme() }
                    keyboard = button
                }
                "close" -> {
                    button.setOnClickListener { host.onClose() }
                    button.setOnLongClickListener {
                        host.onOpenAppList()
                        true
                    }
                }
            }
            strip.addView(button, LayoutParams(buttonWidth.toInt(), buttonHeight.toInt()))
        }
        keyboardButton = keyboard ?: throw IllegalStateException("no ime button")

        val scroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = false
            overScrollMode = OVER_SCROLL_NEVER
            addView(strip, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        }

        addView(handle, LayoutParams(handleWidth.toInt(), LayoutParams.MATCH_PARENT))
        addView(scroll)
    }

    private fun makeButton(glyph: String): TextView = TextView(context).apply {
        text = glyph
        textSize = 15f
        gravity = Gravity.CENTER
        setTextColor(0xFFECECEC.toInt())
        isClickable = true
        background = GradientDrawable().apply {
            setColor(0xFF3A3A3A.toInt())
            cornerRadius = 6f * density
        }
        setPadding(0, 0, 0, 0)
        isAllCaps = false
        setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    (background as? GradientDrawable)?.setColor(0xFF4C6E4E.toInt())
                    false
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    (background as? GradientDrawable)?.setColor(0xFF3A3A3A.toInt())
                    false
                }
                else -> false
            }
        }
    }

    /** Colors the IME button so the current display IME policy is visible at a glance. */
    fun setImeLocal(local: Boolean) {
        keyboardButton.setTextColor(if (local) 0xFF8BD18B.toInt() else 0xFFECECEC.toInt())
    }

    private fun installDrag() {
        handle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    lastRawX = event.rawX
                    lastRawY = event.rawY
                    dragging = true
                    isPressed = true
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (dragging) {
                        // Screen (raw) coordinates: the window itself moves, so view-local
                        // coordinates would change under us and make the drag oscillate.
                        val dx = event.rawX - lastRawX
                        val dy = event.rawY - lastRawY
                        if (dx != 0f || dy != 0f) {
                            host.onBarDrag(dx, dy)
                            lastRawX = event.rawX
                            lastRawY = event.rawY
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    isPressed = false
                    host.onRaise()
                    true
                }
                else -> false
            }
        }
    }

    init {
        installDrag()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        val handlePx = handleWidth.toInt()
        handle.measure(
            MeasureSpec.makeMeasureSpec(handlePx, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
        )
        val scrollChild = getChildAt(1)
        scrollChild.measure(
            MeasureSpec.makeMeasureSpec(width - handlePx, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
        )
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val handlePx = handleWidth.toInt()
        handle.layout(0, 0, handlePx, b - t)
        getChildAt(1).layout(handlePx, 0, r - l, b - t)
    }
}
