package com.xtuez.klimt

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.hypot

object ModSettingsTab {

    private val ALL_PRESETS = listOf(0.6f, 1f, 1.5f, 2f, 3f, 5f, 6f, 10f, 15f, 20f, 25f, 30f)

    fun buildView(
        context: Context,
        initialPresets: List<Float>,
        initialSmoothnessMs: Long,
        initialBezier: FloatArray,
        onPresetsChanged: (List<Float>) -> Unit,
        onSmoothnessChanged: (Long) -> Unit,
        onBezierChanged: (Float, Float, Float, Float) -> Unit
    ): View {
        fun dp(v: Int): Int = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics
        ).toInt()

        fun roundedBg(color: Int, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
        }

        val scroll = ScrollView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.BLACK)
            isFillViewport = true
        }

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(36))
        }
        scroll.addView(root)

        fun createCard(title: String, subtitle: String? = null): LinearLayout {
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(Color.parseColor("#1C1C1E"), 18)
                setPadding(dp(16), dp(16), dp(16), dp(16))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(14) }
            }
            card.addView(TextView(context).apply {
                text = title
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                paint.isFakeBoldText = true
            })
            if (subtitle != null) {
                card.addView(TextView(context).apply {
                    text = subtitle
                    setTextColor(Color.parseColor("#8E8E93"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setPadding(0, dp(3), 0, dp(12))
                })
            }
            root.addView(card)
            return card
        }

        // ==================== CARD 1: ZOOM PRESETS ====================
        val presetCard = createCard(
            "Zoom Presets",
            "Tap to toggle buttons shown on camera bar & slider"
        )
        val activeSet = initialPresets.toMutableSet()

        fun formatZoom(z: Float): String =
            if (z == z.toInt().toFloat()) "${z.toInt()}x" else "${z}x"

        val cols = 4
        var rowLayout: LinearLayout? = null
        ALL_PRESETS.forEachIndexed { idx, zoomVal ->
            if (idx % cols == 0) {
                rowLayout = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(8) }
                }
                presetCard.addView(rowLayout)
            }
            val btn = TextView(context).apply {
                text = formatZoom(zoomVal)
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                paint.isFakeBoldText = true
                layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                    marginEnd = if ((idx + 1) % cols == 0) 0 else dp(8)
                }
            }

            fun refreshBtn() {
                val selected = activeSet.any { kotlin.math.abs(it - zoomVal) < 0.05f }
                btn.background = roundedBg(
                    if (selected) Color.parseColor("#FFAA00") else Color.parseColor("#2C2C2E"),
                    12
                )
                btn.setTextColor(if (selected) Color.BLACK else Color.WHITE)
            }
            refreshBtn()

            btn.setOnClickListener {
                val existing = activeSet.firstOrNull { kotlin.math.abs(it - zoomVal) < 0.05f }
                if (existing != null) {
                    if (activeSet.size > 2) activeSet.remove(existing)
                } else {
                    activeSet.add(zoomVal)
                }
                refreshBtn()
                onPresetsChanged(activeSet.sorted())
            }
            rowLayout?.addView(btn)
        }

        // ==================== CARD 2: SMOOTHNESS DURATION ====================
        val smoothCard = createCard("Smoothness Duration")
        val smoothValueText = TextView(context).apply {
            text = "$initialSmoothnessMs ms"
            setTextColor(Color.parseColor("#FFAA00"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            paint.isFakeBoldText = true
            setPadding(0, dp(4), 0, dp(8))
        }
        smoothCard.addView(smoothValueText)

        val seekBar = SeekBar(context).apply {
            max = 1350 // 150..1500 ms
            progress = (initialSmoothnessMs.toInt() - 150).coerceIn(0, 1350)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    val ms = (progress + 150).toLong()
                    smoothValueText.text = "$ms ms"
                    if (fromUser) onSmoothnessChanged(ms)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        smoothCard.addView(seekBar)

        // ==================== CARD 3: EASING GRAPH ====================
        val bezierCard = createCard("Easing Graph", "Drag blue & orange handles to customize curve")
        val coordsText = TextView(context).apply {
            setTextColor(Color.parseColor("#AEAEB2"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, 0, 0, dp(10))
        }
        bezierCard.addView(coordsText)

        fun updateCoordsLabel(x1: Float, y1: Float, x2: Float, y2: Float) {
            coordsText.text = String.format("cubic-bezier(%.2f, %.2f, %.2f, %.2f)", x1, y1, x2, y2)
        }
        updateCoordsLabel(initialBezier[0], initialBezier[1], initialBezier[2], initialBezier[3])

        val graphView = BezierGraphView(
            context,
            initialBezier[0], initialBezier[1], initialBezier[2], initialBezier[3]
        ) { x1, y1, x2, y2 ->
            updateCoordsLabel(x1, y1, x2, y2)
            onBezierChanged(x1, y1, x2, y2)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(210)
            ).apply { bottomMargin = dp(12) }
            background = roundedBg(Color.parseColor("#121214"), 14)
        }
        bezierCard.addView(graphView)

        // Quick curve presets
        val curvePresets = listOf(
            "Linear" to floatArrayOf(0.0f, 0.0f, 1.0f, 1.0f),
            "Ease Out" to floatArrayOf(0.22f, 1.0f, 0.36f, 1.0f),
            "Smooth" to floatArrayOf(0.30f, 0.0f, 0.28f, 1.0f),
            "Snappy" to floatArrayOf(0.15f, 0.85f, 0.20f, 1.0f)
        )
        val presetRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        curvePresets.forEachIndexed { idx, (label, pts) ->
            presetRow.addView(TextView(context).apply {
                text = label
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                background = roundedBg(Color.parseColor("#2C2C2E"), 10)
                layoutParams = LinearLayout.LayoutParams(0, dp(34), 1f).apply {
                    marginEnd = if (idx == curvePresets.lastIndex) 0 else dp(6)
                }
                setOnClickListener {
                    graphView.setPoints(pts[0], pts[1], pts[2], pts[3])
                    updateCoordsLabel(pts[0], pts[1], pts[2], pts[3])
                    onBezierChanged(pts[0], pts[1], pts[2], pts[3])
                }
            })
        }
        bezierCard.addView(presetRow)

        return scroll
    }

    private class BezierGraphView(
        context: Context,
        private var x1: Float,
        private var y1: Float,
        private var x2: Float,
        private var y2: Float,
        private val onChange: (Float, Float, Float, Float) -> Unit
    ) : View(context) {

        private var activeHandle = 0 // 1 = P1, 2 = P2
        private val pad = 36f

        private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#2C2C2E")
            strokeWidth = 2f
        }
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#555558")
            strokeWidth = 3f
        }
        private val curvePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFAA00")
            style = Paint.Style.STROKE
            strokeWidth = 7f
        }
        private val p1Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0A84FF")
        }
        private val p2Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FF9F0A")
        }
        private val path = Path()

        fun setPoints(nx1: Float, ny1: Float, nx2: Float, ny2: Float) {
            x1 = nx1; y1 = ny1; x2 = nx2; y2 = ny2
            invalidate()
        }

        private fun toScreenX(v: Float) = pad + v * (width - pad * 2f)
        private fun toScreenY(v: Float) = (height - pad) - v * (height - pad * 2f)

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width - pad * 2f
            val h = height - pad * 2f
            if (w <= 0f || h <= 0f) return

            // Grid 4x4
            for (i in 0..4) {
                val gx = pad + w * (i / 4f)
                val gy = pad + h * (i / 4f)
                canvas.drawLine(gx, pad, gx, height - pad, gridPaint)
                canvas.drawLine(pad, gy, width - pad, gy, gridPaint)
            }

            val sx0 = toScreenX(0f); val sy0 = toScreenY(0f)
            val sx1 = toScreenX(x1); val sy1 = toScreenY(y1)
            val sx2 = toScreenX(x2); val sy2 = toScreenY(y2)
            val sx3 = toScreenX(1f); val sy3 = toScreenY(1f)

            canvas.drawLine(sx0, sy0, sx1, sy1, linePaint)
            canvas.drawLine(sx3, sy3, sx2, sy2, linePaint)

            path.reset()
            path.moveTo(sx0, sy0)
            path.cubicTo(sx1, sy1, sx2, sy2, sx3, sy3)
            canvas.drawPath(path, curvePaint)

            canvas.drawCircle(sx1, sy1, 18f, p1Paint)
            canvas.drawCircle(sx2, sy2, 18f, p2Paint)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val w = (width - pad * 2f).coerceAtLeast(1f)
            val h = (height - pad * 2f).coerceAtLeast(1f)
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    val d1 = hypot(event.x - toScreenX(x1), event.y - toScreenY(y1))
                    val d2 = hypot(event.x - toScreenX(x2), event.y - toScreenY(y2))
                    activeHandle = if (d1 <= d2) 1 else 2
                    updateFromTouch(event.x, event.y, w, h)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (activeHandle != 0) updateFromTouch(event.x, event.y, w, h)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    activeHandle = 0
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
            return super.onTouchEvent(event)
        }

        private fun updateFromTouch(tx: Float, ty: Float, w: Float, h: Float) {
            val nx = ((tx - pad) / w).coerceIn(0f, 1f)
            val ny = (((height - pad) - ty) / h).coerceIn(0f, 1f)
            if (activeHandle == 1) {
                x1 = nx; y1 = ny
            } else if (activeHandle == 2) {
                x2 = nx; y2 = ny
            }
            invalidate()
            onChange(x1, y1, x2, y2)
        }
    }
}