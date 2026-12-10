package com.xtuez.klimt

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot

class BezierGraphView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onCurveChanged: ((x1: Float, y1: Float, x2: Float, y2: Float) -> Unit)? = null

    private var px1 = 0.22f
    private var py1 = 1.00f
    private var px2 = 0.36f
    private var py2 = 1.00f

    private val bgPaint = Paint().apply { color = Color.parseColor("#181A1E") }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2E323A")
        style = Paint.Style.STROKE
        strokeWidth = dpToPx(1f)
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#262A32")
        strokeWidth = dpToPx(1f)
    }
    private val refLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#444A56")
        style = Paint.Style.STROKE
        strokeWidth = dpToPx(1.5f)
        pathEffect = DashPathEffect(floatArrayOf(dpToPx(4f), dpToPx(4f)), 0f)
    }
    private val tangentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#5FA8A8")
        style = Paint.Style.STROKE
        strokeWidth = dpToPx(2f)
    }
    private val curvePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = dpToPx(4.5f)
        strokeCap = Paint.Cap.ROUND
    }
    private val handleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#5FA8A8")
        style = Paint.Style.FILL
    }
    private val handleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = dpToPx(1.5f)
    }

    private val curvePath = Path()

    private var activeHandle = 0 // 0: none, 1: p1, 2: p2

    fun setControlPoints(x1: Float, y1: Float, x2: Float, y2: Float) {
        px1 = x1.coerceIn(0f, 1f)
        py1 = y1.coerceIn(0f, 1f)
        px2 = x2.coerceIn(0f, 1f)
        py2 = y2.coerceIn(0f, 1f)
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(width, width) // square
    }

    @SuppressLint("DrawAllocation")
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()

        // Background
        val radius = dpToPx(12f)
        canvas.drawRoundRect(0f, 0f, w, h, radius, radius, bgPaint)
        canvas.drawRoundRect(0f, 0f, w, h, radius, radius, borderPaint)

        // Grid
        for (i in 1..9) {
            val offset = w * (i / 10f)
            canvas.drawLine(offset, 0f, offset, h, gridPaint)
            canvas.drawLine(0f, offset, w, offset, gridPaint)
        }

        // Reference line (0,0 to 1,1) -> which maps to bottom-left to top-right
        // Math coords: origin is bottom-left
        canvas.drawLine(0f, h, w, 0f, refLinePaint)

        // Map control points to canvas coords
        val cx1 = px1 * w
        val cy1 = h - py1 * h
        val cx2 = px2 * w
        val cy2 = h - py2 * h

        // Tangent lines
        canvas.drawLine(0f, h, cx1, cy1, tangentPaint)
        canvas.drawLine(w, 0f, cx2, cy2, tangentPaint)

        // Bezier curve
        curvePath.reset()
        curvePath.moveTo(0f, h)
        curvePath.cubicTo(cx1, cy1, cx2, cy2, w, 0f)
        canvas.drawPath(curvePath, curvePaint)

        // Handles
        val handleRadius = dpToPx(11f)
        canvas.drawCircle(cx1, cy1, handleRadius, handleFillPaint)
        canvas.drawCircle(cx1, cy1, handleRadius, handleStrokePaint)

        canvas.drawCircle(cx2, cy2, handleRadius, handleFillPaint)
        canvas.drawCircle(cx2, cy2, handleRadius, handleStrokePaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val w = width.toFloat()
        val h = height.toFloat()

        // Map touch to math coords
        val tx = event.x
        val ty = event.y

        val cx1 = px1 * w
        val cy1 = h - py1 * h
        val cx2 = px2 * w
        val cy2 = h - py2 * h

        val hitRadius = dpToPx(32f)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val dist1 = hypot((tx - cx1).toDouble(), (ty - cy1).toDouble()).toFloat()
                val dist2 = hypot((tx - cx2).toDouble(), (ty - cy2).toDouble()).toFloat()

                activeHandle = when {
                    dist1 < hitRadius && dist1 <= dist2 -> 1
                    dist2 < hitRadius -> 2
                    dist1 < hitRadius -> 1
                    else -> 0
                }

                if (activeHandle != 0) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (activeHandle != 0) {
                    val newPx = (tx / w).coerceIn(0f, 1f)
                    val newPy = (1f - ty / h).coerceIn(0f, 1f)
                    if (activeHandle == 1) {
                        px1 = newPx
                        py1 = newPy
                    } else {
                        px2 = newPx
                        py2 = newPy
                    }
                    invalidate()
                    onCurveChanged?.invoke(px1, py1, px2, py2)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (activeHandle != 0) {
                    activeHandle = 0
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    private fun dpToPx(dp: Float): Float {
        return dp * context.resources.displayMetrics.density
    }
}
