package io.github.axonex.mifreeform.sys

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import kotlin.math.max

/**
 * Content view of a floating window. Hosts the surface that backs the virtual display,
 * the control bar and the bottom-right resize grip.
 */
class FreeFormView(
    context: Context,
    useSurfaceView: Boolean,
    private val host: ControlBarView.Host,
    private val onSurfaceReady: (Surface) -> Unit,
    private val onForwardTouch: (MotionEvent) -> Unit,
    private val onResizeRequest: (Int, Int) -> Unit
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val handleSize = 34f * density

    val bar = ControlBarView(context, host)

    private val preview: View
    private var textureView: TextureView? = null
    private var surfaceView: SurfaceView? = null

    private var contentW = 0
    private var contentH = 0

    private var resizing = false
    private var downX = 0f
    private var downY = 0f
    private var startW = 0
    private var startH = 0

    private val gripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x99FFFFFF.toInt()
        strokeWidth = 1.6f * density
        style = Paint.Style.STROKE
    }

    private val grip = object : View(context) {
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            for (i in 0..2) {
                val offset = (i * 7f + 5f) * density
                canvas.drawLine(w - offset, h - 8f * density, w - 8f * density, h - offset, gripPaint)
            }
        }
    }

    init {
        setBackgroundColor(0xFF1B1B1B.toInt())
        preview = if (useSurfaceView) createSurfaceView() else createTextureView()
        preview.setOnTouchListener { _, event ->
            onForwardTouch(event)
            if (event.actionMasked == MotionEvent.ACTION_UP) host.onRaise()
            true
        }
        addView(preview, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, barHeightPx()))
        addView(grip, LayoutParams(handleSize.toInt(), handleSize.toInt()))

        grip.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    resizing = true
                    downX = event.rawX
                    downY = event.rawY
                    startW = contentW
                    startH = contentH
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (resizing) {
                        val w = startW + (event.rawX - downX).toInt()
                        val h = startH + (event.rawY - downY).toInt()
                        onResizeRequest(w, h)
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    resizing = false
                    host.onRaise()
                    true
                }

                else -> false
            }
        }
    }

    private fun barHeightPx(): Int = (40f * density).toInt()

    private fun createTextureView(): View {
        val tv = TextureView(context)
        tv.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                if (contentW > 0 && contentH > 0) st.setDefaultBufferSize(contentW, contentH)
                onSurfaceReady(Surface(st))
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                if (contentW > 0 && contentH > 0) st.setDefaultBufferSize(contentW, contentH)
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
                onSurfaceReady(holder.surface)
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

            override fun surfaceDestroyed(holder: SurfaceHolder) {}
        })
        surfaceView = sv
        return sv
    }

    fun setContentSize(width: Int, height: Int) {
        contentW = max(1, width)
        contentH = max(1, height)
        try {
            textureView?.surfaceTexture?.setDefaultBufferSize(contentW, contentH)
            surfaceView?.holder?.setFixedSize(contentW, contentH)
        } catch (t: Throwable) {
        }
        requestLayout()
    }

    fun contentWidth(): Int = contentW
    fun contentHeight(): Int = contentH

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        val barHeight = barHeightPx()
        val contentH = max(0, height - barHeight)

        bar.measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(barHeight, MeasureSpec.EXACTLY)
        )
        preview.measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(contentH, MeasureSpec.EXACTLY)
        )
        grip.measure(
            MeasureSpec.makeMeasureSpec(handleSize.toInt(), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(handleSize.toInt(), MeasureSpec.EXACTLY)
        )
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val width = r - l
        val height = b - t
        val barHeight = barHeightPx()
        val contentH = max(0, height - barHeight)
        preview.layout(0, 0, width, contentH)
        bar.layout(0, contentH, width, height)
        val hs = handleSize.toInt()
        grip.layout(width - hs, contentH - hs, width, contentH)
    }
}
