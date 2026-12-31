package com.xtuez.klimt

import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.hypot

object ModSettingsTab {

    private val ALL_PRESETS = listOf(0.6f, 1f, 1.5f, 2f, 3f, 5f, 6f, 10f, 15f, 20f, 25f, 30f)
    private const val KSU_ASSET_NAME = "KlimtCameraFix-Combined-KSU.zip"

    private val COLOR_BG = Color.BLACK
    private val COLOR_CARD = Color.parseColor("#1C1C1E")
    private val COLOR_CHIP_OFF = Color.parseColor("#2C2C2E")
    private val COLOR_DIVIDER = Color.parseColor("#2C2C2E")
    private val COLOR_ACCENT = Color.parseColor("#3482FF")
    private val COLOR_SUBTEXT = Color.parseColor("#8E8E93")
    private val COLOR_GREEN = Color.parseColor("#30D158")
    private val COLOR_ORANGE = Color.parseColor("#FF9F0A")

    fun buildView(
        context: Context,
        initialPresets: List<Float>,
        initialSmoothnessMs: Long,
        initialBezier: FloatArray,
        onPresetsChanged: (List<Float>) -> Unit,
        onSmoothnessChanged: (Long) -> Unit,
        onBezierChanged: (Float, Float, Float, Float) -> Unit,
        initialFrontMirror: Boolean = true,
        onFrontMirrorChanged: ((Boolean) -> Unit)? = null,
        initialVerticalZoomMode: Int = 1,
        onVerticalZoomModeChanged: ((Int) -> Unit)? = null,
        initialVerticalSens: Int = 1,
        onVerticalSensChanged: ((Int) -> Unit)? = null,
        initialHideNativeBar: Boolean = false,
        onHideNativeBarChanged: ((Boolean) -> Unit)? = null
    ): View {
        val mainHandler = Handler(Looper.getMainLooper())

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
            setBackgroundColor(COLOR_BG)
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_ALWAYS
        }

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(42))
        }
        scroll.addView(root)

        fun addSectionHeader(label: String, topDp: Int = 14) {
            root.addView(TextView(context).apply {
                text = label
                setTextColor(COLOR_SUBTEXT)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(dp(14), dp(topDp), dp(14), dp(8))
            })
        }

        fun createCard(): LinearLayout {
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(COLOR_CARD, 20)
                setPadding(dp(18), dp(16), dp(18), dp(16))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
            }
            root.addView(card)
            return card
        }

        fun addDivider(parent: LinearLayout, verticalDp: Int = 14) {
            parent.addView(View(context).apply {
                setBackgroundColor(COLOR_DIVIDER)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    1
                ).apply {
                    topMargin = dp(verticalDp)
                    bottomMargin = dp(verticalDp)
                }
            })
        }

        fun addToggleRow(
            parent: LinearLayout,
            title: String,
            subtitle: String?,
            initialChecked: Boolean,
            onToggle: (Boolean) -> Unit
        ): HyperSwitchView {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            val textCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(12)
                }
            }
            textCol.addView(TextView(context).apply {
                text = title
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            })
            if (subtitle != null) {
                textCol.addView(TextView(context).apply {
                    text = subtitle
                    setTextColor(COLOR_SUBTEXT)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    setPadding(0, dp(3), 0, 0)
                })
            }
            val sw = HyperSwitchView(context, initialChecked).apply {
                onCheckedChanged = onToggle
            }
            row.addView(textCol)
            row.addView(sw)
            row.setOnClickListener { sw.toggle() }
            parent.addView(row)
            return sw
        }

        // ==================== SECTION 1: ZOOM PRESETS ====================
        addSectionHeader("Zoom presets", topDp = 4)
        val presetCard = createCard()
        presetCard.addView(TextView(context).apply {
            text = "Active zoom buttons"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        })
        presetCard.addView(TextView(context).apply {
            text = "Tap to toggle presets shown on camera bar & smart arc"
            setTextColor(COLOR_SUBTEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, dp(3), 0, dp(14))
        })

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
                    ).apply { bottomMargin = if (idx + cols < ALL_PRESETS.size) dp(8) else 0 }
                }
                presetCard.addView(rowLayout)
            }
            val btn = TextView(context).apply {
                text = formatZoom(zoomVal)
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                paint.isFakeBoldText = true
                layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f).apply {
                    marginEnd = if ((idx + 1) % cols == 0) 0 else dp(8)
                }
            }

            fun refreshBtn() {
                val selected = activeSet.any { abs(it - zoomVal) < 0.05f }
                btn.background = roundedBg(if (selected) COLOR_ACCENT else COLOR_CHIP_OFF, 14)
                btn.setTextColor(if (selected) Color.WHITE else Color.parseColor("#D1D1D6"))
            }
            refreshBtn()

            btn.setOnClickListener {
                val existing = activeSet.firstOrNull { abs(it - zoomVal) < 0.05f }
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

        // ==================== SECTION 2: ANIMATION & CURVE ====================
        addSectionHeader("Zoom animation")
        val animCard = createCard()

        val smoothHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }
        smoothHeader.addView(TextView(context).apply {
            text = "Smoothness duration"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        val smoothValueText = TextView(context).apply {
            text = "$initialSmoothnessMs ms"
            setTextColor(COLOR_ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            paint.isFakeBoldText = true
        }
        smoothHeader.addView(smoothValueText)
        animCard.addView(smoothHeader)

        val initFrac = ((initialSmoothnessMs - 150L).toFloat() / 1350f).coerceIn(0f, 1f)
        val hyperSlider = HyperSliderView(context, initFrac).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(36)
            )
            onFractionChanged = { f ->
                val ms = (150L + (f * 1350f).toLong()).coerceIn(150L, 1500L)
                smoothValueText.text = "$ms ms"
                onSmoothnessChanged(ms)
            }
        }
        animCard.addView(hyperSlider)

        addDivider(animCard, verticalDp = 16)

        animCard.addView(TextView(context).apply {
            text = "Easing curve"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        })
        val coordsText = TextView(context).apply {
            setTextColor(COLOR_SUBTEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, dp(3), 0, dp(12))
        }
        animCard.addView(coordsText)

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
                dp(205)
            ).apply { bottomMargin = dp(12) }
            background = roundedBg(Color.parseColor("#121214"), 16)
        }
        animCard.addView(graphView)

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
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                background = roundedBg(COLOR_CHIP_OFF, 12)
                layoutParams = LinearLayout.LayoutParams(0, dp(36), 1f).apply {
                    marginEnd = if (idx == curvePresets.lastIndex) 0 else dp(6)
                }
                setOnClickListener {
                    graphView.setPoints(pts[0], pts[1], pts[2], pts[3])
                    updateCoordsLabel(pts[0], pts[1], pts[2], pts[3])
                    onBezierChanged(pts[0], pts[1], pts[2], pts[3])
                }
            })
        }
        animCard.addView(presetRow)

        // ==================== SECTION 3: SMART SIDE ZOOM & CAMERA ====================
        addSectionHeader("Smart side zoom & video")
        val sideCard = createCard()

        sideCard.addView(TextView(context).apply {
            text = "Vertical side zoom"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        })
        sideCard.addView(TextView(context).apply {
            text = "Auto-detect left/right hand grip via Xiaomi IMU sensor"
            setTextColor(COLOR_SUBTEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, dp(3), 0, dp(12))
        })

        val sideRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val sideLabels = listOf("OFF", "Auto", "Left", "Right")
        var selectedSideMode = initialVerticalZoomMode.coerceIn(0, 3)
        val sideButtons = mutableListOf<TextView>()

        fun refreshSideButtons() {
            sideButtons.forEachIndexed { idx, tv ->
                val active = (idx == selectedSideMode)
                tv.background = roundedBg(if (active) COLOR_ACCENT else COLOR_CHIP_OFF, 14)
                tv.setTextColor(if (active) Color.WHITE else Color.parseColor("#D1D1D6"))
                tv.paint.isFakeBoldText = active
            }
        }

        sideLabels.forEachIndexed { idx, label ->
            val btn = TextView(context).apply {
                text = label
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(dp(8), dp(10), dp(8), dp(10))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = dp(6)
                }
                setOnClickListener {
                    selectedSideMode = idx
                    refreshSideButtons()
                    onVerticalZoomModeChanged?.invoke(idx)
                }
            }
            sideButtons.add(btn)
            sideRow.addView(btn)
        }
        refreshSideButtons()
        sideCard.addView(sideRow)

        sideCard.addView(TextView(context).apply {
            text = "Grip auto-detect sensitivity"
            setTextColor(COLOR_SUBTEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, dp(14), 0, dp(8))
        })

        val sensRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val sensLabels = listOf("Fast", "Balanced", "Stable")
        var selectedSens = initialVerticalSens.coerceIn(0, 2)
        val sensButtons = mutableListOf<TextView>()

        fun refreshSensButtons() {
            sensButtons.forEachIndexed { idx, tv ->
                val active = (idx == selectedSens)
                tv.background = roundedBg(if (active) COLOR_ACCENT else COLOR_CHIP_OFF, 14)
                tv.setTextColor(if (active) Color.WHITE else Color.parseColor("#D1D1D6"))
                tv.paint.isFakeBoldText = active
            }
        }

        sensLabels.forEachIndexed { idx, label ->
            val btn = TextView(context).apply {
                text = label
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(dp(8), dp(9), dp(8), dp(9))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = dp(6)
                }
                setOnClickListener {
                    selectedSens = idx
                    refreshSensButtons()
                    onVerticalSensChanged?.invoke(idx)
                }
            }
            sensButtons.add(btn)
            sensRow.addView(btn)
        }
        refreshSensButtons()
        sideCard.addView(sensRow)

        addDivider(sideCard, verticalDp = 16)

        addToggleRow(
            parent = sideCard,
            title = "Front camera mirror",
            subtitle = "Mirror recorded video when switching to front camera",
            initialChecked = initialFrontMirror,
            onToggle = { checked -> onFrontMirrorChanged?.invoke(checked) }
        )

        addDivider(sideCard, verticalDp = 16)

        addToggleRow(
            parent = sideCard,
            title = "Hide native zoom bar",
            subtitle = "Always hide stock zoom buttons on modes that support Smart Side Zoom",
            initialChecked = initialHideNativeBar,
            onToggle = { checked -> onHideNativeBarChanged?.invoke(checked) }
        )

        // ==================== SECTION 4: SYSTEM / KSU MODULE FLASHER ====================
        addSectionHeader("System module (Root / KSU)")
        val ksuCard = createCard()

        val ksuHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val ksuTitleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(10)
            }
        }
        ksuTitleCol.addView(TextView(context).apply {
            text = "Camera HAL Fix (KSU)"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        })
        val ksuDesc = TextView(context).apply {
            text = "Fixes Tele EIS jitter & enables UW/Tele pre-warm (satsettings)"
            setTextColor(COLOR_SUBTEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, dp(3), 0, 0)
        }
        ksuTitleCol.addView(ksuDesc)

        val ksuStatusBadge = TextView(context).apply {
            text = "Checking..."
            setTextColor(COLOR_SUBTEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            paint.isFakeBoldText = true
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = roundedBg(COLOR_CHIP_OFF, 12)
        }
        ksuHeader.addView(ksuTitleCol)
        ksuHeader.addView(ksuStatusBadge)
        ksuCard.addView(ksuHeader)

        val ksuBtnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        }
        val ksuFlashBtn = TextView(context).apply {
            text = "Flash KSU Module"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            paint.isFakeBoldText = true
            background = roundedBg(COLOR_ACCENT, 14)
            layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f)
            isEnabled = false
            alpha = 0.5f
        }
        val ksuRebootBtn = TextView(context).apply {
            text = "Reboot"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            paint.isFakeBoldText = true
            background = roundedBg(COLOR_CHIP_OFF, 14)
            layoutParams = LinearLayout.LayoutParams(dp(96), dp(42)).apply {
                marginStart = dp(8)
            }
            visibility = View.GONE
        }
        ksuBtnRow.addView(ksuFlashBtn)
        ksuBtnRow.addView(ksuRebootBtn)
        ksuCard.addView(ksuBtnRow)

        fun checkKsuStatus() {
            Thread {
                val satText = try {
                    File("/odm/etc/camera/xiaomi/satsettings.json").readText()
                } catch (_: Throwable) {
                    ""
                }
                val hisText = try {
                    File("/odm/etc/camera/HIS_LensConf.json").readText()
                } catch (_: Throwable) {
                    ""
                }
                val hasSat = satText.contains("3") && satText.contains("4") && satText.contains("18")
                val teleIdx = hisText.indexOf("tele5LensConf")
                val teleChunk = if (teleIdx >= 0) hisText.substring(teleIdx, (teleIdx + 400).coerceAtMost(hisText.length)) else ""
                val hasHis = teleChunk.contains("\"debugEnableHIS\"") && teleChunk.contains("false")

                mainHandler.post {
                    ksuDesc.text = "Fixes Tele EIS jitter & enables UW/Tele pre-warm (satsettings)"
                    when {
                        hasSat && hasHis -> {
                            ksuStatusBadge.text = "Installed"
                            ksuStatusBadge.setTextColor(COLOR_GREEN)
                            ksuFlashBtn.text = "Re-flash Module"
                            ksuFlashBtn.background = roundedBg(COLOR_CHIP_OFF, 14)
                        }
                        hasHis || hasSat -> {
                            ksuStatusBadge.text = "Update Ready"
                            ksuStatusBadge.setTextColor(COLOR_ORANGE)
                            ksuFlashBtn.text = "Update KSU Module"
                            ksuFlashBtn.background = roundedBg(COLOR_ACCENT, 14)
                        }
                        else -> {
                            ksuStatusBadge.text = "Not Installed"
                            ksuStatusBadge.setTextColor(COLOR_ORANGE)
                            ksuFlashBtn.text = "Flash KSU Module"
                            ksuFlashBtn.background = roundedBg(COLOR_ACCENT, 14)
                        }
                    }
                    ksuFlashBtn.isEnabled = true
                    ksuFlashBtn.alpha = 1f
                }
            }.start()
        }

        ksuFlashBtn.setOnClickListener {
            try {
                val intent = Intent("com.xtuez.klimt.ACTION_KSU_FLASH").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            } catch (t: Throwable) {
                Toast.makeText(context, "Cannot launch flasher: ${t.message}", Toast.LENGTH_LONG).show()
            }
        }

        ksuRebootBtn.setOnClickListener {
            try {
                val intent = Intent("com.xtuez.klimt.ACTION_KSU_REBOOT").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            } catch (t: Throwable) {
                Toast.makeText(context, "Cannot reboot: ${t.message}", Toast.LENGTH_LONG).show()
            }
        }

        checkKsuStatus()

        return scroll
    }

    // ==================== HYPEROS PILL SWITCH ====================
    private class HyperSwitchView(
        context: Context,
        initialChecked: Boolean
    ) : View(context) {

        var isChecked: Boolean = initialChecked
            private set
        var onCheckedChanged: ((Boolean) -> Unit)? = null

        private var animProgress: Float = if (initialChecked) 1f else 0f
        private var animator: ValueAnimator? = null

        private val wPx = dp(50f)
        private val hPx = dp(28f)
        private val thumbPad = dp(3f)
        private val trackRect = RectF()
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }

        private fun dp(v: Float): Float =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(wPx.toInt(), hPx.toInt())
        }

        fun toggle() {
            setChecked(!isChecked, notify = true)
        }

        fun setChecked(checked: Boolean, notify: Boolean = false) {
            if (isChecked == checked) return
            isChecked = checked
            animator?.cancel()
            animator = ValueAnimator.ofFloat(animProgress, if (checked) 1f else 0f).apply {
                duration = 180L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    animProgress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
            if (notify) onCheckedChanged?.invoke(checked)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.action == MotionEvent.ACTION_UP) {
                toggle()
                return true
            }
            return event.action == MotionEvent.ACTION_DOWN || super.onTouchEvent(event)
        }

        override fun onDraw(canvas: Canvas) {
            val r = height / 2f
            trackRect.set(0f, 0f, width.toFloat(), height.toFloat())
            trackPaint.color = blendColor(Color.parseColor("#48484A"), COLOR_ACCENT, animProgress)
            canvas.drawRoundRect(trackRect, r, r, trackPaint)

            val thumbR = (height / 2f) - thumbPad
            val minCx = thumbPad + thumbR
            val maxCx = width - thumbPad - thumbR
            val cx = minCx + (maxCx - minCx) * animProgress
            canvas.drawCircle(cx, height / 2f, thumbR, thumbPaint)
        }

        private fun blendColor(c1: Int, c2: Int, frac: Float): Int {
            val inv = 1f - frac
            val a = (Color.alpha(c1) * inv + Color.alpha(c2) * frac).toInt()
            val r = (Color.red(c1) * inv + Color.red(c2) * frac).toInt()
            val g = (Color.green(c1) * inv + Color.green(c2) * frac).toInt()
            val b = (Color.blue(c1) * inv + Color.blue(c2) * frac).toInt()
            return Color.argb(a, r, g, b)
        }
    }

    // ==================== HYPEROS THICK PILL SLIDER ====================
    private class HyperSliderView(
        context: Context,
        initialFraction: Float
    ) : View(context) {

        private var fraction: Float = initialFraction.coerceIn(0f, 1f)
        var onFractionChanged: ((Float) -> Unit)? = null

        private val trackRect = RectF()
        private val fillRect = RectF()
        private val trackBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#3A3A3C")
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_ACCENT
        }
        private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
        }

        private fun dp(v: Float): Float =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val r = h / 2f
            trackRect.set(0f, 0f, w, h)
            canvas.drawRoundRect(trackRect, r, r, trackBgPaint)

            val fillW = (h + (w - h) * fraction).coerceIn(h, w)
            fillRect.set(0f, 0f, fillW, h)
            canvas.drawRoundRect(fillRect, r, r, fillPaint)

            val thumbR = (h / 2f) - dp(5f)
            val thumbCx = fillW - r
            canvas.drawCircle(thumbCx, r, thumbR, thumbPaint)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.action) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    val h = height.toFloat()
                    val usable = (width - h).coerceAtLeast(1f)
                    val newF = ((event.x - h / 2f) / usable).coerceIn(0f, 1f)
                    if (abs(newF - fraction) > 0.001f) {
                        fraction = newF
                        invalidate()
                        onFractionChanged?.invoke(fraction)
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }

    // ==================== BEZIER GRAPH ====================
    private class BezierGraphView(
        context: Context,
        private var x1: Float,
        private var y1: Float,
        private var x2: Float,
        private var y2: Float,
        private val onChange: (Float, Float, Float, Float) -> Unit
    ) : View(context) {

        private var activeHandle = 0
        private val pad = 36f

        private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#242426")
            strokeWidth = 2f
        }
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#48484A")
            strokeWidth = 3f
        }
        private val curvePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_ACCENT
            style = Paint.Style.STROKE
            strokeWidth = 7f
            strokeCap = Paint.Cap.ROUND
        }
        private val p1Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
        }
        private val p2Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_ACCENT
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

            canvas.drawCircle(sx1, sy1, 17f, p1Paint)
            canvas.drawCircle(sx2, sy2, 17f, p2Paint)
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
