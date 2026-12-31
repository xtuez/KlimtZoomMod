package com.xtuez.klimt

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

object VerticalZoomOverlay : SensorEventListener {
    private const val TAG_GRIP = "KlimtGrip"
    private const val SENSOR_TYPE_IMU_HAND_DETECT = 33171120

    // 0 = OFF, 1 = Auto, 2 = Left, 3 = Right
    @Volatile var mode: Int = 1
    // 0 = Fast, 1 = Balanced, 2 = Stable
    @Volatile var sensitivity: Int = 1
    // Kecepatan panning/tilting (rad/s) untuk meredam jedug saat handover lensa Main <-> Tele
    @Volatile var currentGyroSpeed: Float = 0f

    @Volatile private var isProMode: Boolean = false
    @Volatile private var isFrontCamera: Boolean = false
    @Volatile private var isLandscape: Boolean = false
    @Volatile private var isNativeSliding: Boolean = false

    private var currentSideRight: Boolean = true
    private var pendingSideRight: Boolean? = null
    private var consecutiveCount: Int = 0
    private var lastSwitchMs: Long = 0L

    private var activeZoom: Float = 1.0f

    private var presets: List<Float> = listOf(0.6f, 1f, 2f, 5f, 10f, 15f)
    private var onZoomClick: ((Float) -> Unit)? = null
    private var onZoomSlide: ((Float) -> Unit)? = null
    private var onSlideStateChanged: ((Boolean) -> Unit)? = null
    private var onOverlaySupportChanged: ((Boolean) -> Unit)? = null

    private var activityRef: WeakReference<Activity>? = null
    private var barView: ArcZoomBarView? = null
    private var nativeAnchorRef: WeakReference<View>? = null
    private var preDrawListener: android.view.ViewTreeObserver.OnPreDrawListener? = null
    private var isNativeAnchorHidden: Boolean = false
    private var sensorManager: SensorManager? = null
    private var isSensorRegistered: Boolean = false

    private val mainHandler = Handler(Looper.getMainLooper())

    fun attach(
        activity: Activity,
        initialPresets: List<Float>,
        zoomClickCallback: (Float) -> Unit,
        zoomSlideCallback: ((Float) -> Unit)? = null,
        slideStateCallback: ((Boolean) -> Unit)? = null,
        overlaySupportCallback: ((Boolean) -> Unit)? = null
    ) {
        activityRef = WeakReference(activity)
        presets = initialPresets
        onZoomClick = zoomClickCallback
        onZoomSlide = zoomSlideCallback
        onSlideStateChanged = slideStateCallback
        onOverlaySupportChanged = overlaySupportCallback
        isNativeSliding = false
        pendingSideRight = null
        consecutiveCount = 0

        mainHandler.post {
            ensureViewAttached(activity)
            barView?.setPresets(presets)
            barView?.setCurrentZoom(activeZoom)
            barView?.setSideRight(currentSideRight)
            applySideLayout(animate = false)
            applyVisibility(animateFade = false)
            registerSensors(activity)
        }
    }

    fun onPause(activity: Activity) {
        if (activityRef?.get() === activity) {
            unregisterSensors()
            onSlideStateChanged?.invoke(false)
        }
    }

    fun onDestroy(activity: Activity) {
        if (activityRef?.get() === activity) {
            unregisterSensors()
            onSlideStateChanged?.invoke(false)
            mainHandler.post {
                detachPreDraw()
                (barView?.parent as? ViewGroup)?.removeView(barView)
                barView = null
            }
            activityRef = null
        }
    }

    private fun detachPreDraw() {
        val anchor = nativeAnchorRef?.get()
        val l = preDrawListener
        if (anchor != null && l != null && anchor.viewTreeObserver.isAlive) {
            try { anchor.viewTreeObserver.removeOnPreDrawListener(l) } catch (_: Throwable) {}
        }
        preDrawListener = null
        nativeAnchorRef = null
        isNativeAnchorHidden = false
    }

    fun updatePresets(newPresets: List<Float>) {
        if (newPresets == presets) return
        presets = newPresets
        mainHandler.post {
            barView?.setPresets(presets)
            applyVisibility(animateFade = false)
        }
    }

    fun updateState(proMode: Boolean, frontCamera: Boolean) {
        if (isProMode == proMode && isFrontCamera == frontCamera) return
        isProMode = proMode
        isFrontCamera = frontCamera
        mainHandler.post { applyVisibility(animateFade = false) }
    }

    fun setNativeSliding(sliding: Boolean) {
        if (isNativeSliding == sliding) return
        isNativeSliding = sliding
        mainHandler.post { applyVisibility(animateFade = true) }
    }

    fun updateMode(newMode: Int) {
        mode = newMode.coerceIn(0, 3)
        mainHandler.post {
            when (mode) {
                2 -> currentSideRight = false
                3 -> currentSideRight = true
            }
            applySideLayout(animate = true)
            applyVisibility(animateFade = false)
        }
    }

    fun updateSensitivity(newSens: Int) {
        sensitivity = newSens.coerceIn(0, 2)
    }

    fun updateActiveZoom(zoom: Float) {
        if (abs(activeZoom - zoom) < 0.005f) return
        activeZoom = zoom
        mainHandler.post { barView?.setCurrentZoom(zoom) }
    }

    // Dipertahankan sebagai no-op agar hook di MainHook.kt tetap kompatibel
    fun onActivityTouch(event: MotionEvent, screenW: Int, screenH: Int) {}

    private fun dp(ctx: Context, v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics)

    fun reparentToNativeLayer(nativeBar: View) {
        mainHandler.post {
            val v = barView ?: return@post
            val dm = nativeBar.resources.displayMetrics
            var childInContainer: View = nativeBar
            var p = nativeBar.parent
            var targetContainer: FrameLayout? = null
            while (p is ViewGroup) {
                if (p is FrameLayout && p.id != android.R.id.content &&
                    p.width >= (dm.widthPixels * 0.85f) && p.height >= (dm.heightPixels * 0.6f)
                ) {
                    targetContainer = p
                    break
                }
                childInContainer = p
                p = p.parent
            }
            val container = targetContainer ?: return@post
            // Cari container parent dari ZoomRatioToggleView (zoom_toggle_button_layout / bottom_zoom_toggle)
            val anchorView = (nativeBar.parent as? View) ?: childInContainer
            if (nativeAnchorRef?.get() !== anchorView) {
                detachPreDraw()
                nativeAnchorRef = WeakReference(anchorView)
                val listener = android.view.ViewTreeObserver.OnPreDrawListener {
                    val hidden = !anchorView.isShown || anchorView.alpha < 0.05f
                    if (hidden != isNativeAnchorHidden) {
                        isNativeAnchorHidden = hidden
                        applyVisibility(animateFade = false)
                    }
                    true
                }
                preDrawListener = listener
                if (anchorView.viewTreeObserver.isAlive) {
                    anchorView.viewTreeObserver.addOnPreDrawListener(listener)
                }
            }

            // Taruh di belakang childInContainer agar semua popup/menu/drawer selalu di atas ArcZoomBarView
            val targetIdx = container.indexOfChild(childInContainer).coerceIn(0, container.childCount)
            if (v.parent === container && container.indexOfChild(v) <= targetIdx) return@post

            (v.parent as? ViewGroup)?.removeView(v)
            v.elevation = 0f
            v.translationZ = 0f
            val lp = (v.layoutParams as? FrameLayout.LayoutParams) ?: FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
            val safeIdx = container.indexOfChild(childInContainer).coerceIn(0, container.childCount)
            container.addView(v, safeIdx, lp)
        }
    }

    private fun ensureViewAttached(activity: Activity) {
        val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        val existing = barView
        if (existing != null && existing.parent === root) return

        (existing?.parent as? ViewGroup)?.removeView(existing)

        val v = ArcZoomBarView(activity)
        val lp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM or (if (currentSideRight) Gravity.END else Gravity.START)
            val edgeMargin = dp(activity, 8f).toInt()
            marginStart = edgeMargin
            marginEnd = edgeMargin
            bottomMargin = dp(activity, 276f).toInt()
        }

        root.addView(v, lp)
        barView = v
    }

    private fun applySideLayout(animate: Boolean) {
        val bar = barView ?: return
        val lp = bar.layoutParams as? FrameLayout.LayoutParams ?: return
        val targetGravity = Gravity.BOTTOM or (if (currentSideRight) Gravity.END else Gravity.START)
        if (lp.gravity == targetGravity && bar.isSideRight() == currentSideRight) return

        if (animate && bar.visibility == View.VISIBLE && !isNativeSliding) {
            bar.animate().cancel()
            bar.animate().alpha(0f).setDuration(55L).withEndAction {
                lp.gravity = targetGravity
                bar.layoutParams = lp
                bar.setSideRight(currentSideRight)
                if (shouldBeVisible()) {
                    bar.animate().alpha(1f).setDuration(90L).start()
                }
            }.start()
        } else {
            lp.gravity = targetGravity
            bar.layoutParams = lp
            bar.setSideRight(currentSideRight)
        }
    }

    fun isOverlaySupportedNow(): Boolean =
        (mode != 0) && !isProMode && !isFrontCamera && !isLandscape && presets.size >= 2

    private fun shouldBeVisible(): Boolean =
        isOverlaySupportedNow() && !isNativeSliding && !isNativeAnchorHidden

    private fun applyVisibility(animateFade: Boolean) {
        onOverlaySupportChanged?.invoke(isOverlaySupportedNow())
        val bar = barView ?: return
        val show = shouldBeVisible()
        bar.animate().cancel()
        if (animateFade) {
            if (show) {
                if (bar.visibility != View.VISIBLE) {
                    bar.alpha = 0f
                    bar.visibility = View.VISIBLE
                }
                bar.animate().alpha(1f).setDuration(110L).start()
            } else if (bar.visibility == View.VISIBLE) {
                bar.animate().alpha(0f).setDuration(75L).withEndAction {
                    if (!shouldBeVisible()) {
                        bar.visibility = View.GONE
                    }
                }.start()
            }
        } else {
            bar.alpha = 1f
            bar.visibility = if (show) View.VISIBLE else View.GONE
        }
    }

    private fun registerSensors(context: Context) {
        if (isSensorRegistered) return
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        sensorManager = sm
        try {
            sm.getDefaultSensor(SENSOR_TYPE_IMU_HAND_DETECT)?.let {
                sm.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
            }
            // Gravity hanya untuk deteksi landscape (bukan untuk pindah kanan/kiri)
            val grav = sm.getDefaultSensor(Sensor.TYPE_GRAVITY)
                ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            grav?.let {
                sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL)
            }
            sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let {
                sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
            }
            isSensorRegistered = true
        } catch (_: Throwable) {
        }
    }

    private fun unregisterSensors() {
        if (!isSensorRegistered) return
        try {
            sensorManager?.unregisterListener(this)
        } catch (_: Throwable) {
        }
        isSensorRegistered = false
        currentGyroSpeed = 0f
    }

    private fun handleImuHand(isRight: Boolean, conf: Float) {
        if (mode != 1 || isLandscape) return
        if (barView?.isUserInteracting() == true) return

        val now = SystemClock.uptimeMillis()
        val minConf = when (sensitivity) {
            0 -> 0.65f
            2 -> 0.80f
            else -> 0.70f
        }
        if (conf < minConf) return

        val requiredCount = when (sensitivity) {
            0 -> 1
            2 -> 2
            else -> if (conf >= 0.88f) 1 else 2
        }
        val cooldownMs = when (sensitivity) {
            0 -> 300L
            2 -> 650L
            else -> 450L
        }

        if (pendingSideRight == isRight) {
            consecutiveCount++
        } else {
            pendingSideRight = isRight
            consecutiveCount = 1
        }

        if (isRight != currentSideRight &&
            consecutiveCount >= requiredCount &&
            (now - lastSwitchMs) >= cooldownMs
        ) {
            Log.d(TAG_GRIP, "SWITCH -> ${if (isRight) "R" else "L"} (conf=${"%.2f".format(conf)} cnt=$consecutiveCount)")
            currentSideRight = isRight
            lastSwitchMs = now
            mainHandler.post { applySideLayout(animate = true) }
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            SENSOR_TYPE_IMU_HAND_DETECT -> {
                // Pemetaan terverifikasi di Xiaomi Klimt:
                // 0.0 / 1.0 = Tangan Kiri, 2.0 = Tangan Kanan, < 0 (-1.0 / -2.0) = Idle / Transisi
                val hand = event.values.getOrNull(0) ?: return
                val conf = (event.values.getOrNull(1) ?: 0f).coerceIn(0f, 1f)
                val v2 = event.values.getOrNull(2) ?: 0f
                Log.d(TAG_GRIP, "IMU: v0=$hand conf=${"%.2f".format(conf)} v2=${"%.2f".format(v2)}")

                when {
                    abs(hand - 2.0f) < 0.05f -> handleImuHand(isRight = true, conf = conf)
                    abs(hand - 0.0f) < 0.05f || abs(hand - 1.0f) < 0.05f -> handleImuHand(isRight = false, conf = conf)
                    else -> {
                        pendingSideRight = null
                        consecutiveCount = 0
                    }
                }
            }
            Sensor.TYPE_GYROSCOPE -> {
                val gx = event.values[0]
                val gy = event.values[1]
                val gz = event.values[2]
                val mag = sqrt(gx * gx + gy * gy + gz * gz)
                currentGyroSpeed = (currentGyroSpeed * 0.55f) + (mag * 0.45f)
            }
            Sensor.TYPE_GRAVITY, Sensor.TYPE_ACCELEROMETER -> {
                val gx = event.values[0]
                val gy = event.values[1]
                val nowLandscape = abs(gx) > abs(gy) * 1.35f && abs(gx) > 5.0f
                if (nowLandscape != isLandscape) {
                    isLandscape = nowLandscape
                    mainHandler.post { applyVisibility(animateFade = false) }
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private class ArcZoomBarView(context: Context) : View(context) {
        private var sortedAsc: List<Float> = listOf(0.6f, 1.5f, 3f, 6f, 15f, 30f)
        private var minZoom: Float = 0.6f
        private var maxZoom: Float = 30f
        private var currentZoom: Float = 1.0f
        private var sideRight: Boolean = true

        private var isTouchingBar: Boolean = false
        private var isSliding: Boolean = false
        private var downAngleDeg: Float = 0f
        private var downZoom: Float = 1.0f
        private var downX: Float = 0f
        private var downY: Float = 0f
        private val touchSlop: Float = dp(10f)

        private val arcRadius: Float = dp(112f)
        private val pillThickness: Float = dp(38f)
        private val edgePad: Float = dp(24f)
        private val activeCircleRadius: Float = dp(15.5f)

        private val arcBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(72, 18, 18, 18)
            style = Paint.Style.STROKE
            strokeWidth = pillThickness
            strokeCap = Paint.Cap.ROUND
        }
        private val activeCirclePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(115, 0, 0, 0)
            style = Paint.Style.FILL
        }
        private val textInactivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(235, 255, 255, 255)
            textSize = sp(11.2f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        private val textActivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFCE00")
            textSize = sp(11.2f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        private val liveBadgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFCE00")
            textSize = sp(13f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(140, 255, 255, 255)
            strokeWidth = dp(1.3f)
            strokeCap = Paint.Cap.ROUND
        }
        private val tickMajorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(230, 255, 255, 255)
            strokeWidth = dp(1.8f)
            strokeCap = Paint.Cap.ROUND
        }
        private val centerIndicatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFCE00")
            strokeWidth = dp(2.8f)
            strokeCap = Paint.Cap.ROUND
        }
        private val arcOval = RectF()

        private fun dp(v: Float): Float =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

        private fun sp(v: Float): Float =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

        fun isUserInteracting(): Boolean = isTouchingBar || isSliding

        fun isSideRight(): Boolean = sideRight

        fun setSideRight(right: Boolean) {
            if (sideRight != right) {
                sideRight = right
                invalidate()
            }
        }

        fun setPresets(list: List<Float>) {
            sortedAsc = list.sorted()
            minZoom = (sortedAsc.minOrNull() ?: 0.6f).coerceAtLeast(0.5f)
            maxZoom = (sortedAsc.maxOrNull() ?: 30f).coerceAtLeast(minZoom + 0.5f)
            invalidate()
        }

        fun setCurrentZoom(z: Float) {
            if (!isSliding) {
                currentZoom = z
                invalidate()
            }
        }

        private fun arcCenterX(): Float = if (sideRight) (width - edgePad) else edgePad
        private fun arcCenterY(): Float = height - edgePad

        private fun computeIndicatorFrac(zoom: Float): Float {
            val count = sortedAsc.size
            if (count <= 1) return 0f
            val z = zoom.coerceIn(sortedAsc.first(), sortedAsc.last())
            for (i in 0 until count - 1) {
                val z0 = sortedAsc[i]
                val z1 = sortedAsc[i + 1]
                if (z <= z1 || i == count - 2) {
                    val seg = if (z1 > z0) {
                        ((ln(z.coerceAtLeast(0.1f)) - ln(z0.coerceAtLeast(0.1f))) /
                            (ln(z1.coerceAtLeast(0.1f)) - ln(z0.coerceAtLeast(0.1f)))).coerceIn(0f, 1f)
                    } else 0f
                    return ((i + seg) / (count - 1).toFloat()).coerceIn(0f, 1f)
                }
            }
            return 1f
        }

        private fun angleForFrac(frac: Float): Float {
            return if (sideRight) {
                180f + frac * 90f
            } else {
                360f - frac * 90f
            }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val size = (arcRadius + edgePad * 2f).toInt()
            setMeasuredDimension(size, size)
        }

        private fun formatLabel(r: Float, withX: Boolean): String {
            val base = if (abs(r - r.toInt().toFloat()) < 0.05f) {
                "${r.toInt()}"
            } else {
                String.format("%.1f", r).replace(",", ".")
            }
            return if (withX) "${base}\u00D7" else base
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = arcCenterX()
            val cy = arcCenterY()

            arcOval.set(cx - arcRadius, cy - arcRadius, cx + arcRadius, cy + arcRadius)
            val startAngle = if (sideRight) 180f else 270f
            canvas.drawArc(arcOval, startAngle, 90f, false, arcBgPaint)

            if (isSliding) {
                val midAngleDeg = if (sideRight) 225f else 315f
                val logMin = ln(minZoom.toDouble())
                val logMax = ln(maxZoom.toDouble())
                val logCur = ln(currentZoom.coerceIn(minZoom, maxZoom).toDouble())
                val degPerLog = 58.0

                val totalTicks = 70
                for (i in 0..totalTicks) {
                    val frac = i.toDouble() / totalTicks
                    val tickLog = logMin + frac * (logMax - logMin)
                    val deltaDeg = ((tickLog - logCur) * degPerLog).toFloat()
                    val tickAngle = if (sideRight) (midAngleDeg + deltaDeg) else (midAngleDeg - deltaDeg)

                    val inRange = if (sideRight) (tickAngle in 182f..268f) else (tickAngle in 272f..358f)
                    if (!inRange) continue

                    val rad = Math.toRadians(tickAngle.toDouble())
                    val isMajor = (i % 5 == 0)
                    val halfLen = if (isMajor) dp(7f) else dp(4f)
                    val distFrac = (abs(tickAngle - midAngleDeg) / 45f).coerceIn(0f, 1f)
                    val alphaFade = ((1f - distFrac * 0.7f) * 255).toInt().coerceIn(40, 230)

                    val p = if (isMajor) tickMajorPaint else tickPaint
                    p.alpha = alphaFade
                    val r1 = arcRadius - halfLen
                    val r2 = arcRadius + halfLen
                    canvas.drawLine(
                        (cx + r1 * cos(rad)).toFloat(),
                        (cy + r1 * sin(rad)).toFloat(),
                        (cx + r2 * cos(rad)).toFloat(),
                        (cy + r2 * sin(rad)).toFloat(),
                        p
                    )
                }

                val midRad = Math.toRadians(midAngleDeg.toDouble())
                val ir1 = arcRadius - dp(11.5f)
                val ir2 = arcRadius + dp(11.5f)
                canvas.drawLine(
                    (cx + ir1 * cos(midRad)).toFloat(),
                    (cy + ir1 * sin(midRad)).toFloat(),
                    (cx + ir2 * cos(midRad)).toFloat(),
                    (cy + ir2 * sin(midRad)).toFloat(),
                    centerIndicatorPaint
                )

                val labelR = arcRadius - dp(34f)
                val lx = (cx + labelR * cos(midRad)).toFloat()
                val ly = (cy + labelR * sin(midRad)).toFloat()
                canvas.drawText(formatLabel(currentZoom, true), lx, ly, liveBadgePaint)
                return
            }

            val count = sortedAsc.size.coerceAtLeast(2)
            val indicatorFrac = computeIndicatorFrac(currentZoom)
            val indDeg = angleForFrac(indicatorFrac)
            val indRad = Math.toRadians(indDeg.toDouble())
            val indX = (cx + arcRadius * cos(indRad)).toFloat()
            val indY = (cy + arcRadius * sin(indRad)).toFloat()

            // Gambar label preset yang tidak tertutup bulatan indikator yang sedang bergeser
            for ((idx, ratio) in sortedAsc.withIndex()) {
                val frac = idx.toFloat() / (count - 1)
                val deg = angleForFrac(frac)
                val rad = Math.toRadians(deg.toDouble())
                val bx = (cx + arcRadius * cos(rad)).toFloat()
                val by = (cy + arcRadius * sin(rad)).toFloat()

                val distToInd = hypot(bx - indX, by - indY)
                if (distToInd < activeCircleRadius * 1.15f) continue

                val label = formatLabel(ratio, withX = false)
                val baseline = by - (textInactivePaint.descent() + textInactivePaint.ascent()) / 2f
                canvas.drawText(label, bx, baseline, textInactivePaint)
            }

            // Gambar bulatan indikator yang meluncur halus + angka zoom live di dalamnya
            canvas.drawCircle(indX, indY, activeCircleRadius, activeCirclePaint)
            val liveLabel = formatLabel(currentZoom, withX = true)
            val liveBaseline = indY - (textActivePaint.descent() + textActivePaint.ascent()) / 2f
            canvas.drawText(liveLabel, indX, liveBaseline, textActivePaint)
        }

        private fun touchAngleDeg(x: Float, y: Float): Float {
            var deg = Math.toDegrees(atan2((y - arcCenterY()).toDouble(), (x - arcCenterX()).toDouble())).toFloat()
            if (deg < 0f) deg += 360f
            return deg
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val cx = arcCenterX()
            val cy = arcCenterY()

            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    val dist = hypot(event.x - cx, event.y - cy)
                    if (abs(dist - arcRadius) > pillThickness * 0.85f) {
                        return false
                    }
                    parent?.requestDisallowInterceptTouchEvent(true)
                    isTouchingBar = true
                    downX = event.x
                    downY = event.y
                    downAngleDeg = touchAngleDeg(event.x, event.y)
                    downZoom = currentZoom.coerceIn(minZoom, maxZoom)
                    isSliding = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val moveDist = hypot(event.x - downX, event.y - downY)
                    if (!isSliding && moveDist > touchSlop) {
                        isSliding = true
                        onSlideStateChanged?.invoke(true)
                    }
                    if (isSliding) {
                        val curDeg = touchAngleDeg(event.x, event.y)
                        var deltaDeg = curDeg - downAngleDeg
                        if (deltaDeg > 180f) deltaDeg -= 360f
                        if (deltaDeg < -180f) deltaDeg += 360f
                        val signedDeg = if (sideRight) -deltaDeg else deltaDeg
                        val degPerLog = 58.0
                        val logMin = ln(minZoom.toDouble())
                        val logMax = ln(maxZoom.toDouble())
                        val nextLog = (ln(downZoom.toDouble()) + (signedDeg / degPerLog)).coerceIn(logMin, logMax)
                        val nextZoom = exp(nextLog).toFloat()
                        currentZoom = nextZoom
                        activeZoom = nextZoom
                        onZoomSlide?.invoke(nextZoom)
                        invalidate()
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    parent?.requestDisallowInterceptTouchEvent(false)
                    isTouchingBar = false
                    if (isSliding) {
                        isSliding = false
                        onSlideStateChanged?.invoke(false)
                        invalidate()
                    } else if (event.action == MotionEvent.ACTION_UP) {
                        val count = sortedAsc.size.coerceAtLeast(2)
                        var bestRatio = sortedAsc.first()
                        var bestDist = Float.MAX_VALUE
                        for ((idx, ratio) in sortedAsc.withIndex()) {
                            val frac = idx.toFloat() / (count - 1)
                            val rad = Math.toRadians(angleForFrac(frac).toDouble())
                            val bx = (cx + arcRadius * cos(rad)).toFloat()
                            val by = (cy + arcRadius * sin(rad)).toFloat()
                            val d = hypot(event.x - bx, event.y - by)
                            if (d < bestDist) {
                                bestDist = d
                                bestRatio = ratio
                            }
                        }
                        // Jangan langsung lompat ke bestRatio; biarkan animasi Bezier menggeser indikator & angkanya
                        onZoomClick?.invoke(bestRatio)
                    }
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }
}
