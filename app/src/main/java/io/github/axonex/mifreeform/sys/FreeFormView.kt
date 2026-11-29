package io.github.axonex.mifreeform.sys

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.hypot

/**
 * Content view of one floating window.
 *
 * Layout (top to bottom):
 *  - a narrow drag strip with a centered "..." that opens the popup menu,
 *  - the scaled app picture,
 *  - a narrow gesture bar: resize grips on both ends and a scaled capsule in the middle.
 *
 * The virtual display renders at its own resolution; this view only scales that picture, so
 * resizing never waits for the app to relayout.
 */
private const val GLYPH_BACK = 0
private const val GLYPH_ROTATE = 1

class FreeFormView(
    context: Context,
    useSurfaceView: Boolean,
    private val host: Host,
    private var displayW: Int,
    private var displayH: Int,
    private val onSurfaceReady: (Surface) -> Unit,
    private val onForwardTouch: (MotionEvent) -> Unit
) : FrameLayout(context) {

    interface Host {
        fun onWindowTouch()
        fun onWindowDrag(dx: Float, dy: Float)
        fun onRaise()
        fun onDotsTapped()
        fun onBackRequested()
        fun onRotateRequested()
        fun onResizeBegin(leftEdge: Boolean)
        fun onResizeDelta(dx: Float)
        fun onResizeEnd()
        fun onCapsuleBegin()
        fun onCapsuleDelta(dy: Float)
        fun onCapsuleRelease(direction: Int)
    }

    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    private val topBarHeight = (18f * density).toInt()
    private val bottomBarHeight = (28f * density).toInt()

    private val preview: View
    private var textureView: TextureView? = null
    private var surfaceView: SurfaceView? = null

    private var contentW = 0
    private var contentH = 0

    private var menuOpen = false
    private var controlsLocked = false
    private var menuLayer: View? = null

    private val topBar = TopBar(context)
    private val bottomBar = BottomBar(context)

    private var resizing = false
    private var resizingLeft = false
    private var resizeDownX = 0f
    private var capsuleDownY = 0f
    private var capsuleDirection = 0
    private var capsuleDy = 0f

    init {
        setBackgroundColor(0xFF101010.toInt())
        preview = if (useSurfaceView) createSurfaceView() else createTextureView()
        preview.setOnTouchListener { _, event ->
            if (menuOpen || controlsLocked) {
                true
            } else {
                onForwardTouch(event)
                if (event.actionMasked == MotionEvent.ACTION_UP) host.onRaise()
                true
            }
        }
        addView(preview, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(topBar, LayoutParams(LayoutParams.MATCH_PARENT, topBarHeight))
        addView(bottomBar, LayoutParams(LayoutParams.MATCH_PARENT, bottomBarHeight))
    }

    // ------------------------------------------------------------------ public API

    fun setContentSize(width: Int, height: Int) {
        contentW = max(1, width)
        contentH = max(1, height)
        requestLayout()
    }

    fun setDisplaySize(width: Int, height: Int) {
        displayW = max(1, width)
        displayH = max(1, height)
        textureView?.surfaceTexture?.setDefaultBufferSize(displayW, displayH)
        surfaceView?.holder?.setFixedSize(displayW, displayH)
    }

    fun setMenuOpen(open: Boolean) {
        if (open == menuOpen) return
        menuOpen = open
        if (open) {
            val layer = FrameLayout(context)
            val scrim = View(context).apply {
                setBackgroundColor(Color.TRANSPARENT)
                isClickable = true
                setOnTouchListener { _, event ->
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) hideMenu()
                    true
                }
            }
            layer.addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            val row = android.widget.LinearLayout(context).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
            }
            val back = MenuButton(context, GLYPH_BACK).apply {
                contentDescription = context.getString(io.github.axonex.mifreeform.R.string.back)
                setOnTouchListener { _, event ->
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                        hideMenu()
                        host.onBackRequested()
                    }
                    true
                }
            }
            val rotate = MenuButton(context, GLYPH_ROTATE).apply {
                setOnTouchListener { _, event ->
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                        hideMenu()
                        host.onRotateRequested()
                    }
                    true
                }
            }
            val buttonWidth = (56f * density).toInt()
            val buttonHeight = (38f * density).toInt()
            val gap = (2f * density).toInt()
            row.addView(back, android.widget.LinearLayout.LayoutParams(buttonWidth, buttonHeight).apply { rightMargin = gap })
            row.addView(rotate, android.widget.LinearLayout.LayoutParams(buttonWidth, buttonHeight))
            layer.addView(
                row,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    gravity = android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL
                    topMargin = topBarHeight + (4f * density).toInt()
                }
            )
            addView(layer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            menuLayer = layer
            requestLayout()
        } else {
            menuLayer?.let { removeView(it) }
            menuLayer = null
            requestLayout()
        }
    }

    private fun hideMenu() {
        if (!menuOpen) return
        menuOpen = false
        val layer = menuLayer ?: return
        menuLayer = null
        post { removeView(layer) }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (menuOpen && ev.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            hideMenu()
            return true
        }
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) host.onWindowTouch()
        return super.dispatchTouchEvent(ev)
    }

    // ------------------------------------------------------------------ surfaces

    private fun createTextureView(): View {
        val tv = TextureView(context)
        tv.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                st.setDefaultBufferSize(displayW, displayH)
                onSurfaceReady(Surface(st))
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                st.setDefaultBufferSize(displayW, displayH)
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean = true

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
        textureView = tv
        return tv
    }

    private fun createSurfaceView(): View {
        val sv = SurfaceView(context)
        sv.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                holder.setFixedSize(displayW, displayH)
                onSurfaceReady(holder.surface)
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
            override fun surfaceDestroyed(holder: SurfaceHolder) {}
        })
        surfaceView = sv
        return sv
    }

    // ------------------------------------------------------------------ layout

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        val previewHeight = (height - topBarHeight - bottomBarHeight).coerceAtLeast(0)

        topBar.measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(topBarHeight, MeasureSpec.EXACTLY)
        )
        preview.measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(previewHeight, MeasureSpec.EXACTLY)
        )
        bottomBar.measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(bottomBarHeight, MeasureSpec.EXACTLY)
        )
        // The menu overlay is a plain FrameLayout child, but this view lays its children out by
        // hand, so it has to be measured and positioned here as well.
        menuLayer?.measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
        )
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val width = r - l
        val height = b - t
        val previewHeight = (height - topBarHeight - bottomBarHeight).coerceAtLeast(0)
        topBar.layout(0, 0, width, topBarHeight)
        preview.layout(0, topBarHeight, width, topBarHeight + previewHeight)
        bottomBar.layout(0, topBarHeight + previewHeight, width, height)
        menuLayer?.layout(0, 0, width, height)
    }

    // ------------------------------------------------------------------ top bar

    private inner class TopBar(context: Context) : View(context) {
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
        }
        private var downRawX = 0f
        private var downRawY = 0f
        private var lastRawX = 0f
        private var lastRawY = 0f
        private var dragging = false

        init {
            setOnTouchListener { _, event -> handle(event) }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val radius = 1.9f * density
            val gap = 5.2f * density
            canvas.drawCircle(cx - gap, cy, radius, dotPaint)
            canvas.drawCircle(cx, cy, radius, dotPaint)
            canvas.drawCircle(cx + gap, cy, radius, dotPaint)
        }

        private fun handle(event: MotionEvent): Boolean {
            if (controlsLocked) return true
            if (menuOpen) return true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    lastRawX = event.rawX
                    lastRawY = event.rawY
                    dragging = false
                    return true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - lastRawX
                    val dy = event.rawY - lastRawY
                    if (!dragging && hypot(event.rawX - downRawX, event.rawY - downRawY) > slop) {
                        dragging = true
                        host.onRaise()
                    }
                    if (dragging) {
                        host.onWindowDrag(dx, dy)
                        lastRawX = event.rawX
                        lastRawY = event.rawY
                    }
                    return true
                }

                MotionEvent.ACTION_UP -> {
                    if (!dragging) {
                        if (isOnDots(event.x, event.y)) host.onDotsTapped() else host.onRaise()
                    }
                    dragging = false
                    return true
                }

                MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    return true
                }
            }
            return false
        }

        private fun isOnDots(x: Float, y: Float): Boolean {
            val half = 24f * density
            return abs(x - width / 2f) <= half && y >= 0 && y <= height
        }
    }

    // ------------------------------------------------------------------ bottom bar

    private inner class BottomBar(context: Context) : View(context) {
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF161616.toInt() }
        private val gripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x99FFFFFF.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * density
        }
        private val capsulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xF2FFFFFF.toInt() }
        private val capsuleRect = RectF()
        private val arrowPath = Path()

        private val gripWidth = 26f * density

        init {
            setOnTouchListener { _, event -> handle(event) }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), barPaint)
            drawGrip(canvas, left = true)
            drawGrip(canvas, left = false)
            drawCapsule(canvas)
        }

        private fun drawGrip(canvas: Canvas, left: Boolean) {
            val cx = if (left) gripWidth / 2f else width - gripWidth / 2f
            val cy = height / 2f
            val wing = 3.6f * density
            val opening = if (left) -1f else 1f
            for (i in 0..1) {
                val offset = (i - 0.5f) * 7.5f * density
                arrowPath.reset()
                arrowPath.moveTo(cx + opening * wing, cy - (4.2f * density) + offset)
                arrowPath.lineTo(cx - opening * wing, cy + offset)
                arrowPath.lineTo(cx + opening * wing, cy + (4.2f * density) + offset)
                canvas.drawPath(arrowPath, gripPaint)
            }
        }

        private fun drawCapsule(canvas: Canvas) {
            val capsuleWidth = contentW * 0.32f
            val capsuleHeight = max(2f * density, contentW * 0.0085f)
            val cx = width / 2f
            val cy = height / 2f
            capsuleRect.set(
                cx - capsuleWidth / 2f,
                cy - capsuleHeight / 2f,
                cx + capsuleWidth / 2f,
                cy + capsuleHeight / 2f
            )
            canvas.drawRoundRect(capsuleRect, capsuleHeight / 2f, capsuleHeight / 2f, capsulePaint)
        }

        private fun handle(event: MotionEvent): Boolean {
            if (menuOpen) return true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (controlsLocked) return true
                    val x = event.x
                    when {
                        x <= gripWidth -> {
                            resizing = true
                            resizingLeft = true
                            resizeDownX = event.rawX
                            host.onResizeBegin(true)
                        }

                        x >= width - gripWidth -> {
                            resizing = true
                            resizingLeft = false
                            resizeDownX = event.rawX
                            host.onResizeBegin(false)
                        }

                        else -> {
                            capsuleDownY = event.rawY
                            capsuleDy = 0f
                            capsuleDirection = 0
                            controlsLocked = true
                            host.onCapsuleBegin()
                        }
                    }
                    return true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (resizing) {
                        host.onResizeDelta(event.rawX - resizeDownX)
                    } else if (controlsLocked) {
                        capsuleDy = event.rawY - capsuleDownY
                        val threshold = 64f * density
                        val next = when {
                            capsuleDy > threshold -> 1
                            capsuleDy < -threshold -> -1
                            else -> 0
                        }
                        if (next != capsuleDirection) {
                            capsuleDirection = next
                            performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                        }
                        host.onCapsuleDelta(capsuleDy)
                    }
                    return true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (resizing) {
                        resizing = false
                        host.onResizeEnd()
                        host.onRaise()
                    } else if (controlsLocked) {
                        controlsLocked = false
                        val threshold = 64f * density
                        val direction = when {
                            capsuleDy > threshold -> 1
                            capsuleDy < -threshold -> -1
                            else -> 0
                        }
                        host.onCapsuleRelease(direction)
                    }
                    return true
                }
            }
            return false
        }
    }

    // ------------------------------------------------------------------ menu button

    private inner class MenuButton(context: Context, private val glyph: Int) : View(context) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xF2212121.toInt() }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x33FFFFFF
            style = Paint.Style.STROKE
            strokeWidth = 1f * density
        }
        private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 2.2f * density
        }
        private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
        private val rect = RectF()
        private val arc = RectF()
        private val arrow = Path()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            rect.set(0f, 0f, width.toFloat(), height.toFloat())
            canvas.drawRoundRect(rect, 8f * density, 8f * density, bgPaint)
            canvas.drawRoundRect(rect, 8f * density, 8f * density, strokePaint)
            val cx = width / 2f
            val cy = height / 2f
            when (glyph) {
                GLYPH_BACK -> drawBack(canvas, cx, cy)
                GLYPH_ROTATE -> drawRotate(canvas, cx, cy)
            }
        }

        private fun drawBack(canvas: Canvas, cx: Float, cy: Float) {
            val half = 5.4f * density
            canvas.drawLine(cx + half, cy, cx - half, cy, glyphPaint)
            val head = 3.6f * density
            canvas.drawLine(cx - half, cy, cx - half + head, cy - head, glyphPaint)
            canvas.drawLine(cx - half, cy, cx - half + head, cy + head, glyphPaint)
        }

        private fun drawRotate(canvas: Canvas, cx: Float, cy: Float) {
            val radius = 6.2f * density
            arc.set(cx - radius, cy - radius, cx + radius, cy + radius)
            canvas.drawArc(arc, 40f, 275f, false, glyphPaint)
            val angle = Math.toRadians(40.0)
            val tipX = cx + (radius * Math.cos(angle)).toFloat()
            val tipY = cy - (radius * Math.sin(angle)).toFloat()
            val size = 3.4f * density
            arrow.reset()
            arrow.moveTo(tipX, tipY)
            arrow.lineTo(tipX + size, tipY - size * 0.4f)
            arrow.lineTo(tipX - size * 0.2f, tipY + size)
            arrow.close()
            canvas.drawPath(arrow, arrowPaint)
        }
    }

    private fun dp(value: Int): Int = (value * density).toInt()
}
