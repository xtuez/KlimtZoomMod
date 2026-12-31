package com.xtuez.klimt

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Range
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.TextView
import kotlin.math.hypot
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

class MainHook : IXposedHookLoadPackage {

    private var prefs: XSharedPreferences? = null
    private var internalPrefs: android.content.SharedPreferences? = null
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private var lastPrefsReloadMs: Long = 0L

    // Settings dari KlimtZoomMod app
    private var smoothnessMs: Long = 450L
    private var bezierX1: Float = 0.22f
    private var bezierY1: Float = 1.00f
    private var bezierX2: Float = 0.36f
    private var bezierY2: Float = 1.00f
    private var enabledPresets: List<Float> = listOf(0.6f, 1f, 2f, 5f, 10f, 15f)
    @Volatile private var frontMirrorEnabled: Boolean = true
    @Volatile private var isProMode: Boolean = false
    @Volatile private var verticalZoomMode: Int = 1
    @Volatile private var verticalZoomSens: Int = 1
    @Volatile private var hideNativeBar: Boolean = false
    @Volatile private var isCloneSliding: Boolean = false
    private var nativeToggleViewRef: WeakReference<View>? = null
    private var cameraActivityRef: WeakReference<android.app.Activity>? = null
    @Volatile private var nativeRequestedVisibility: Int = View.VISIBLE
    @Volatile private var didForceHideNativeBar: Boolean = false
    @Volatile private var isInternalVisSet: Boolean = false

    private fun setNativeBarVisibilityInternal(bar: View, vis: Int) {
        isInternalVisSet = true
        try {
            bar.visibility = vis
        } finally {
            isInternalVisSet = false
        }
    }

    private fun syncNativeBarVisibility() {
        mainHandler.post {
            var nativeBar = nativeToggleViewRef?.get()
            if (nativeBar == null) {
                nativeBar = findNativeToggleView(cameraActivityRef?.get()?.window?.decorView)
                if (nativeBar != null) nativeToggleViewRef = WeakReference(nativeBar)
            }
            val bar = nativeBar ?: return@post
            VerticalZoomOverlay.reparentToNativeLayer(bar)
            val forceHide = hideNativeBar && VerticalZoomOverlay.isOverlaySupportedNow()
            bar.animate().cancel()
            if (forceHide) {
                if (bar.visibility != View.GONE) {
                    didForceHideNativeBar = true
                    bar.alpha = 0f
                    setNativeBarVisibilityInternal(bar, View.INVISIBLE)
                }
            } else if (didForceHideNativeBar) {
                didForceHideNativeBar = false
                if (bar.visibility != View.GONE) {
                    setNativeBarVisibilityInternal(bar, nativeRequestedVisibility)
                    if (nativeRequestedVisibility == View.VISIBLE) {
                        bar.alpha = if (isCloneSliding) 0f else 1f
                    }
                }
            } else if (bar.visibility == View.VISIBLE) {
                bar.alpha = if (isCloneSliding) 0f else 1f
            }
        }
    }
    private val nativeSlideResetRunnable = Runnable {
        VerticalZoomOverlay.setNativeSliding(false)
    }

    private fun findNativeToggleView(root: View?): View? {
        if (root == null) return null
        val name = root.javaClass.name
        if (name.contains("ZoomRatioToggleView")) return root
        if (root is android.view.ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findNativeToggleView(root.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }
    private fun isProModule(mode: Int): Boolean = mode == 167 || mode == 180 || mode == 164 || mode == 227

    @Volatile private var activeZmRef: WeakReference<Any>? = null

    // State animasi tombol bawaan (Choreographer VSync + Cubic Bezier)
    @Volatile private var isOurAnimRunning: Boolean = false
    @Volatile private var isInternalSet: Boolean = false
    @Volatile private var isButtonUiLocked: Boolean = false
    @Volatile private var lastButtonTriggerMs: Long = 0L
    @Volatile private var btnAnimZmRef: WeakReference<Any>? = null
    @Volatile private var btnStartZoom: Float = 1.0f
    @Volatile private var btnTargetZoom: Float = 1.0f
    @Volatile private var btnStartTimeMs: Long = 0L
    @Volatile private var btnDurationMs: Long = 450L

    private var lastHalZoomSendMs: Long = 0L
    private var lastHalZoomSent: Float = -1f

    private fun shouldSendHalZoom(z: Float, force: Boolean = false): Boolean {
        val now = SystemClock.uptimeMillis()
        if (force) {
            lastHalZoomSendMs = now
            lastHalZoomSent = z
            return true
        }
        // 12ms: tidak pernah skip frame di layar 60Hz (16.67ms), tapi tetap menahan di 120Hz/144Hz
        if ((now - lastHalZoomSendMs) < 12L) return false
        if (lastHalZoomSent > 0f && abs(z - lastHalZoomSent) / lastHalZoomSent < 0.002f) return false
        lastHalZoomSendMs = now
        lastHalZoomSent = z
        return true
    }

    private val buttonFrameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!isOurAnimRunning) return
            val zm = btnAnimZmRef?.get()
            if (zm == null) {
                isOurAnimRunning = false
                return
            }

            val elapsed = SystemClock.uptimeMillis() - btnStartTimeMs
            val t = (elapsed.toFloat() / btnDurationMs.toFloat()).coerceIn(0f, 1f)
            val eased = evalCubicBezier(t, bezierX1, bezierY1, bezierX2, bezierY2)

            val logStart = ln(btnStartZoom.coerceAtLeast(0.1f))
            val logEnd = ln(btnTargetZoom.coerceAtLeast(0.1f))
            val z = exp(logStart + (logEnd - logStart) * eased)

            if (t < 1f && shouldSendHalZoom(z)) {
                applyZoomInternal(zm, z, 2)
            }

            if (t >= 1f) {
                shouldSendHalZoom(btnTargetZoom, force = true)
                applyZoomInternal(zm, btnTargetZoom, 2)
                isInternalSet = true
                try {
                    XposedHelpers.callMethod(zm, "u0", 2)
                } catch (_: Throwable) {
                } finally {
                    isInternalSet = false
                }
                isButtonUiLocked = false
                isOurAnimRunning = false
            } else {
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
    }

    // State smooth chase loop untuk slider / pinch
    @Volatile private var isVideoRecording: Boolean = false
    @Volatile private var isSliderChasing: Boolean = false
    @Volatile private var sliderTargetZoom: Float = 1.0f
    @Volatile private var sliderCurrentZoom: Float = 1.0f
    @Volatile private var sliderAction: Int = 2
    private var lastSliderFrameNanos: Long = 0L

    private fun computeSafeRecDurationMs(startZoom: Float, targetZoom: Float, recNow: Boolean): Long {
        var dur = (smoothnessMs * 2L).coerceIn(300L, 3000L)
        val crossesTele = (startZoom < 5.0f && targetZoom >= 5.0f) || (startZoom >= 5.0f && targetZoom < 5.0f)
        if (crossesTele) {
            val gyro = VerticalZoomOverlay.currentGyroSpeed
            if (gyro > 0.25f) {
                // Tambah waktu pre-warm/sync OIS saat sedang panning/tilting (maks +45%)
                val extraFactor = 1.0f + ((gyro - 0.25f) * 0.35f).coerceIn(0f, 0.45f)
                dur = (dur * extraFactor).toLong().coerceIn(350L, 3500L)
            }
        }
        return dur
    }

    private val sliderFrameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!isSliderChasing) {
                lastSliderFrameNanos = 0L
                return
            }
            val zm = activeZmRef?.get()
            if (zm == null) {
                isSliderChasing = false
                lastSliderFrameNanos = 0L
                return
            }

            val logCurr = ln(sliderCurrentZoom.coerceAtLeast(0.1f))
            val logTarg = ln(sliderTargetZoom.coerceAtLeast(0.1f))
            val logDiff = logTarg - logCurr
            if (abs(logDiff) <= 0.004f) {
                sliderCurrentZoom = sliderTargetZoom
                isSliderChasing = false
                lastSliderFrameNanos = 0L
                shouldSendHalZoom(sliderCurrentZoom, force = true)
                applyZoomInternal(zm, sliderCurrentZoom, sliderAction)
                return
            }

            val dtSec = if (lastSliderFrameNanos > 0L) {
                ((frameTimeNanos - lastSliderFrameNanos) / 1_000_000_000f).coerceIn(0.004f, 0.05f)
            } else {
                0.016f
            }
            lastSliderFrameNanos = frameTimeNanos

            // Respons slider berbasis waktu (frame-rate independent) agar tidak tertinggal dari jari
            val followRate = (3800f / smoothnessMs.toFloat()).coerceIn(4.5f, 16f)
            val alpha = (1f - exp(-followRate * dtSec)).coerceIn(0.08f, 0.65f)
            var logStep = logDiff * alpha

            // Gyro-Aware Handover Brake: redam kecepatan zoom di ambang Main <-> Tele (4.4x..5.35x) saat panning/tilting
            val inTeleHandoverZone = (sliderCurrentZoom in 4.4f..5.35f) ||
                (sliderCurrentZoom < 5.0f && sliderTargetZoom >= 5.0f && sliderCurrentZoom >= 4.2f) ||
                (sliderCurrentZoom >= 5.0f && sliderTargetZoom < 5.0f && sliderCurrentZoom <= 5.6f)
            if (inTeleHandoverZone) {
                val gyro = VerticalZoomOverlay.currentGyroSpeed
                if (gyro > 0.25f) {
                    val damp = (1.0f - ((gyro - 0.25f) * 0.45f)).coerceIn(0.32f, 1.0f)
                    logStep *= damp
                    val maxStep = (0.022f * (dtSec / 0.016f)).coerceIn(0.012f, 0.045f)
                    logStep = logStep.coerceIn(-maxStep, maxStep)
                }
            }

            sliderCurrentZoom = exp(logCurr + logStep)

            if (shouldSendHalZoom(sliderCurrentZoom)) {
                applyZoomInternal(zm, sliderCurrentZoom, sliderAction)
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != "com.android.camera") return

        XposedBridge.log("KlimtZoomMod: Attached to com.android.camera (Native Stock Bar v4)")
        prefs = XSharedPreferences("com.xtuez.klimt", "klimt_zoom_prefs")
        reloadPrefs(force = true)

        // Inisialisasi internalPrefs langsung saat com.android.camera start agar tidak menunggu buka Settings
        try {
            XposedHelpers.findAndHookMethod(
                android.app.Application::class.java,
                "onCreate",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val app = param.thisObject as? android.content.Context ?: return
                        if (internalPrefs == null) {
                            internalPrefs = app.getSharedPreferences(
                                "klimt_zoom_mod_internal",
                                android.content.Context.MODE_PRIVATE
                            )
                            reloadPrefs(force = true)
                        }
                    }
                }
            )
        } catch (_: Throwable) {
        }

        hookStockZoomButtons(lpparam.classLoader)
        hookButtonTapHijack(lpparam.classLoader)
        hookSliderPanelRange(lpparam.classLoader)
        hookNativeZoomManager(lpparam.classLoader)
        hookCameraSettingsModTab(lpparam.classLoader)
        hookSwitchCameraInRecording(lpparam.classLoader)
        hookVerticalZoomOverlay()
    }

    private fun hookSwitchCameraInRecording(classLoader: ClassLoader) {
        try {
            // 1. Unlock feature flag isSupportSwitchCameraInRecording -> Zf.b.e.A6()
            val featureClass = XposedHelpers.findClassIfExists("Zf.b", classLoader)
            if (featureClass != null) {
                val configType = featureClass.getDeclaredField("e").type
                XposedHelpers.findAndHookMethod(
                    configType,
                    "A6",
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            param.result = true
                        }
                    }
                )
                XposedBridge.log("KlimtZoomMod: Unlocked ${configType.name}.A6() (SwitchCameraInRecording)")
            }

            // 2. Bypass batasan resolusi/FPS di ComponentConfigVideoQuality (z2.i0.E)
            val qualityClass = XposedHelpers.findClassIfExists("z2.i0", classLoader)
            if (qualityClass != null) {
                XposedHelpers.findAndHookMethod(
                    qualityClass,
                    "E",
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            param.result = true
                        }
                    }
                )
                XposedBridge.log("KlimtZoomMod: Unlocked z2.i0.E() (isCurrentQualitySupportSwitch)")
            }

            // 3. Tangkap resolusi video dari MediaCodec.configure()
            XposedHelpers.findAndHookMethod(
                android.media.MediaCodec::class.java,
                "configure",
                android.media.MediaFormat::class.java,
                android.view.Surface::class.java,
                android.media.MediaCrypto::class.java,
                Int::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val format = param.args[0] as? android.media.MediaFormat ?: return
                        val mime = try { format.getString(android.media.MediaFormat.KEY_MIME) } catch (_: Throwable) { null } ?: return
                        if (mime.startsWith("video/")) {
                            val w = try { format.getInteger(android.media.MediaFormat.KEY_WIDTH) } catch (_: Throwable) { 0 }
                            val h = try { format.getInteger(android.media.MediaFormat.KEY_HEIGHT) } catch (_: Throwable) { 0 }
                            if (w > 1 && h > 1) {
                                VideoSwitchSurfaceProxy.updateVideoSize(w, h)
                            }
                        }
                    }
                }
            )

            // 4. Lacak kamera awal & atur status rotate180 saat switch
            var isNormalVideoMode = false
            var initialRecordIsFront = false
            var initialRecordIsPortrait = true
            var activeVideoModRef: WeakReference<Any>? = null

            // Tangkap orientasi pasti yang dikunci ke file MP4 (default 0 = Landscape, 90/270 = Portrait)
            try {
                XposedBridge.hookAllConstructors(
                    android.media.MediaMuxer::class.java,
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            initialRecordIsPortrait = false
                            VideoSwitchSurfaceProxy.isPortrait = false
                            android.util.Log.e("KlimtZoomMod", "Muxer created -> reset isPortrait=false")
                        }
                    }
                )
                XposedHelpers.findAndHookMethod(
                    android.media.MediaMuxer::class.java,
                    "setOrientationHint",
                    Int::class.javaPrimitiveType,
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val hint = param.args[0] as? Int ?: return
                            initialRecordIsPortrait = (hint == 90 || hint == 270)
                            VideoSwitchSurfaceProxy.isPortrait = initialRecordIsPortrait
                            android.util.Log.e("KlimtZoomMod", "Muxer hint=$hint -> isPortrait=$initialRecordIsPortrait")
                        }
                    }
                )
            } catch (_: Throwable) {
            }

            // Matikan flip/recordSwitch di level HAL khusus mode Video agar mtkcam tidak memutar frame secara acak
            try {
                XposedHelpers.findAndHookMethod(
                    android.hardware.camera2.CaptureRequest.Builder::class.java,
                    "set",
                    android.hardware.camera2.CaptureRequest.Key::class.java,
                    Any::class.java,
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (!isNormalVideoMode) return
                            val key = param.args[0] as? android.hardware.camera2.CaptureRequest.Key<*> ?: return
                            val name = key.name ?: return
                            if (name == "xiaomi.flip.enabled" ||
                                name == "com.mediatek.control.capture.flipmode" ||
                                name == "com.xiaomi.camera.video.recordSwitch"
                            ) {
                                when (val raw = param.args[1]) {
                                    is Boolean -> param.args[1] = false
                                    is Byte -> param.args[1] = 0.toByte()
                                    is Int -> param.args[1] = 0
                                    is IntArray -> param.args[1] = IntArray(raw.size)
                                    is ByteArray -> param.args[1] = ByteArray(raw.size)
                                }
                            }
                        }
                    }
                )
            } catch (_: Throwable) {
            }

            // Reset isNormalVideoMode saat keluar dari VideoModule (pindah ke Photo) agar mirror foto tetap normal
            try {
                val baseModuleClass = XposedHelpers.findClassIfExists("com.android.camera.module.BaseModule", classLoader)
                if (baseModuleClass != null) {
                    XposedHelpers.findAndHookMethod(
                        baseModuleClass,
                        "onPause",
                        object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                val modIdx = try { XposedHelpers.getIntField(param.thisObject, "mModuleIndex") } catch (_: Throwable) { -1 }
                                if (modIdx == 162) {
                                    isNormalVideoMode = false
                                }
                            }
                        }
                    )
                }
            } catch (_: Throwable) {
            }

            val videoModuleClass = XposedHelpers.findClassIfExists("com.android.camera.module.VideoModule", classLoader)
            if (videoModuleClass != null) {
                XposedHelpers.findAndHookMethod(
                    videoModuleClass,
                    "onCameraOpened",
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            activeVideoModRef = WeakReference(param.thisObject)
                            val modIdx = try { XposedHelpers.getIntField(param.thisObject, "mModuleIndex") } catch (_: Throwable) { 0 }
                            if (modIdx > 0) isProMode = isProModule(modIdx)
                            isNormalVideoMode = (modIdx == 162)

                            val isFront = try {
                                val camMgr = XposedHelpers.getObjectField(param.thisObject, "mCameraManager")
                                (XposedHelpers.callMethod(camMgr, "c0") as? Boolean) ?: false
                            } catch (_: Throwable) {
                                false
                            }

                            val isRecording = try {
                                (XposedHelpers.callMethod(param.thisObject, "isRecording") as? Boolean) ?: false
                            } catch (_: Throwable) {
                                false
                            }

                            VideoSwitchSurfaceProxy.isFrontCamera = isFront
                            VideoSwitchSurfaceProxy.frontMirrorEnabled = frontMirrorEnabled
                            VerticalZoomOverlay.updateState(isProMode, isFront)
                            if (!isRecording) {
                                initialRecordIsFront = isFront
                                VideoSwitchSurfaceProxy.rotate180 = false
                                VideoSwitchSurfaceProxy.release()
                                android.util.Log.e("KlimtZoomMod", "onCameraOpened[!rec]: initFront=$isFront, rot=false")
                            } else if (isNormalVideoMode) {
                                val needRotate = initialRecordIsPortrait && (isFront != initialRecordIsFront)
                                VideoSwitchSurfaceProxy.rotate180 = needRotate
                                android.util.Log.e(
                                    "KlimtZoomMod",
                                    "VideoSwitch state: needRotate=$needRotate (initFront=$initialRecordIsFront, nowFront=$isFront, isPortrait=$initialRecordIsPortrait)"
                                )
                            }
                        }
                    }
                )

                XposedHelpers.findAndHookMethod(
                    videoModuleClass,
                    "onStartRecorderSucceed",
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            initialRecordIsFront = try {
                                val camMgr = XposedHelpers.getObjectField(param.thisObject, "mCameraManager")
                                (XposedHelpers.callMethod(camMgr, "c0") as? Boolean) ?: false
                            } catch (_: Throwable) {
                                false
                            }
                            isVideoRecording = true
                            VideoSwitchSurfaceProxy.isFrontCamera = initialRecordIsFront
                            VideoSwitchSurfaceProxy.frontMirrorEnabled = frontMirrorEnabled
                            VideoSwitchSurfaceProxy.rotate180 = false
                            android.util.Log.e("KlimtZoomMod", "onStartRecorderSucceed: initFront=$initialRecordIsFront, rot=false")
                        }
                    }
                )
            }

            // 4b. Reset flag rotasi saat stop (jangan release ImageReader di sini agar sesi berikutnya tidak mati)
            val recorderClass = XposedHelpers.findClassIfExists("Jr.w", classLoader)
            if (recorderClass != null) {
                val cleanupHook = object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        isVideoRecording = false
                        VideoSwitchSurfaceProxy.rotate180 = false
                        android.util.Log.e("KlimtZoomMod", "Jr.w.stop(): rot=false")
                    }
                }
                XposedBridge.hookAllMethods(recorderClass, "stop", cleanupHook)

                // Pastikan orientasi & kamera awal selalu refresh tepat saat mulai merekam
                XposedBridge.hookAllMethods(recorderClass, "start", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val mod = activeVideoModRef?.get() ?: return
                        initialRecordIsFront = try {
                            val camMgr = XposedHelpers.getObjectField(mod, "mCameraManager")
                            (XposedHelpers.callMethod(camMgr, "c0") as? Boolean) ?: initialRecordIsFront
                        } catch (_: Throwable) {
                            initialRecordIsFront
                        }
                        VideoSwitchSurfaceProxy.isFrontCamera = initialRecordIsFront
                        VideoSwitchSurfaceProxy.frontMirrorEnabled = frontMirrorEnabled
                        VideoSwitchSurfaceProxy.rotate180 = false
                        android.util.Log.e("KlimtZoomMod", "Jr.w.start(): initFront=$initialRecordIsFront, rot=false")
                    }
                })
            }

            // 5. Sisipkan GLProxy Surface di RecorderController.m() sejak awal rekaman
            val surfaceUtilClass = XposedHelpers.findClassIfExists("ot.g0", classLoader)
            val recorderCtrlClass = XposedHelpers.findClassIfExists("com.android.camera.module.video.D", classLoader)
            if (recorderCtrlClass != null) {
                XposedHelpers.findAndHookMethod(
                    recorderCtrlClass,
                    "m",
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            if (!isNormalVideoMode) return
                            val realSurface = param.result as? android.view.Surface ?: return
                            val realSize = try {
                                surfaceUtilClass?.let {
                                    XposedHelpers.callStaticMethod(it, "d", realSurface) as? android.util.Size
                                }
                            } catch (_: Throwable) {
                                null
                            }
                            val proxy = VideoSwitchSurfaceProxy.obtainProxySurface(
                                realSurface,
                                realSize?.width ?: 0,
                                realSize?.height ?: 0
                            )
                            if (proxy != null) {
                                param.result = proxy
                            }
                        }
                    }
                )
                XposedBridge.log("KlimtZoomMod: Hooked RecorderController.m() (GLProxy Full)")
            }
        } catch (t: Throwable) {
            XposedBridge.log("KlimtZoomMod: Hook SwitchCameraInRecording failed -> ${t.message}")
        }
    }

    private fun hookCameraSettingsModTab(classLoader: ClassLoader) {
        try {
            val prefActClass = XposedHelpers.findClassIfExists(
                "com.android.camera.CameraPreferenceActivity",
                classLoader
            ) ?: return
            val fragClass = XposedHelpers.findClassIfExists(
                "androidx.fragment.app.Fragment",
                classLoader
            ) ?: return

            // 1. Tambah tab ke-4 "Mod" di sebelah "General"
            XposedHelpers.findAndHookMethod(
                prefActClass,
                "ws",
                android.os.Bundle::class.java,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? android.content.Context ?: return
                        if (internalPrefs == null) {
                            internalPrefs = activity.applicationContext.getSharedPreferences(
                                "klimt_zoom_mod_internal",
                                android.content.Context.MODE_PRIVATE
                            )
                        }
                        val actionBar = XposedHelpers.callMethod(param.thisObject, "getAppCompatActionBar") ?: return
                        val tab = XposedHelpers.callMethod(actionBar, "f") ?: return
                        XposedHelpers.callMethod(tab, "e", "Mod")
                        val args = android.os.Bundle().apply { putBoolean("klimt_mod_tab", true) }
                        XposedHelpers.callMethod(actionBar, "j", args, tab, fragClass, "klimt_mod_tab")
                    }
                }
            )

            // 2. Render isi UI ModSettingsTab saat tab "Mod" dibuka
            XposedHelpers.findAndHookMethod(
                fragClass,
                "onCreateView",
                android.view.LayoutInflater::class.java,
                ViewGroup::class.java,
                android.os.Bundle::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val args = XposedHelpers.callMethod(param.thisObject, "getArguments") as? android.os.Bundle
                        if (args?.getBoolean("klimt_mod_tab", false) != true) return

                        val inflater = param.args[0] as android.view.LayoutInflater
                        val ctx = inflater.context
                        if (internalPrefs == null) {
                            internalPrefs = ctx.applicationContext.getSharedPreferences(
                                "klimt_zoom_mod_internal",
                                android.content.Context.MODE_PRIVATE
                            )
                        }
                        reloadPrefs(force = true)

                        param.result = ModSettingsTab.buildView(
                            context = ctx,
                            initialPresets = enabledPresets,
                            initialSmoothnessMs = smoothnessMs,
                            initialBezier = floatArrayOf(bezierX1, bezierY1, bezierX2, bezierY2),
                            onPresetsChanged = { list ->
                                enabledPresets = list
                                internalPrefs?.edit()
                                    ?.putString("enabled_presets", list.joinToString(","))
                                    ?.putLong("last_updated", System.currentTimeMillis())
                                    ?.apply()
                            },
                            onSmoothnessChanged = { ms ->
                                smoothnessMs = ms
                                internalPrefs?.edit()
                                    ?.putLong("smoothness_ms", ms)
                                    ?.putLong("last_updated", System.currentTimeMillis())
                                    ?.apply()
                            },
                            onBezierChanged = { x1, y1, x2, y2 ->
                                bezierX1 = x1; bezierY1 = y1; bezierX2 = x2; bezierY2 = y2
                                internalPrefs?.edit()
                                    ?.putFloat("bezier_x1", x1)
                                    ?.putFloat("bezier_y1", y1)
                                    ?.putFloat("bezier_x2", x2)
                                    ?.putFloat("bezier_y2", y2)
                                    ?.putLong("last_updated", System.currentTimeMillis())
                                    ?.apply()
                            },
                            initialFrontMirror = frontMirrorEnabled,
                            onFrontMirrorChanged = { enabled ->
                                frontMirrorEnabled = enabled
                                VideoSwitchSurfaceProxy.frontMirrorEnabled = enabled
                                internalPrefs?.edit()
                                    ?.putBoolean("front_mirror", enabled)
                                    ?.putLong("last_updated", System.currentTimeMillis())
                                    ?.apply()
                            },
                            initialVerticalZoomMode = verticalZoomMode,
                            onVerticalZoomModeChanged = { mode ->
                                verticalZoomMode = mode
                                VerticalZoomOverlay.updateMode(mode)
                                internalPrefs?.edit()
                                    ?.putInt("vertical_zoom_mode", mode)
                                    ?.putLong("last_updated", System.currentTimeMillis())
                                    ?.apply()
                            },
                            initialVerticalSens = verticalZoomSens,
                            onVerticalSensChanged = { sens ->
                                verticalZoomSens = sens
                                VerticalZoomOverlay.updateSensitivity(sens)
                                internalPrefs?.edit()
                                    ?.putInt("vertical_zoom_sens", sens)
                                    ?.putLong("last_updated", System.currentTimeMillis())
                                    ?.apply()
                            },
                            initialHideNativeBar = hideNativeBar,
                            onHideNativeBarChanged = { hidden ->
                                hideNativeBar = hidden
                                internalPrefs?.edit()
                                    ?.putBoolean("hide_native_bar", hidden)
                                    ?.putLong("last_updated", System.currentTimeMillis())
                                    ?.apply()
                                syncNativeBarVisibility()
                            }
                        )
                    }
                }
            )
            XposedBridge.log("KlimtZoomMod: Hooked CameraPreferenceActivity Mod tab successfully")
        } catch (t: Throwable) {
            XposedBridge.log("KlimtZoomMod: Hook Mod tab failed -> ${t.message}")
        }
    }

    private fun expandRangeIfRear(range: Range<Float>): Range<Float> {
        if (range.upper <= 2.5f) return range // Jangan ubah kamera depan
        reloadPrefs()
        val maxPreset = enabledPresets.maxOrNull() ?: 15f
        return if (maxPreset > range.upper) Range(range.lower, maxPreset) else range
    }

    private fun hookSliderPanelRange(classLoader: ClassLoader) {
        try {
            val panelClass = XposedHelpers.findClassIfExists(
                "com.xiaomi.camera.features.zoompanel.ui.view.ScaleZoomPanelView",
                classLoader
            ) ?: return

            XposedHelpers.findAndHookMethod(
                panelClass,
                "setRange",
                Float::class.javaPrimitiveType,
                Float::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val max = param.args[1] as? Float ?: return
                        if (max <= 2.5f) return
                        reloadPrefs()
                        val maxPreset = enabledPresets.maxOrNull() ?: 15f
                        if (maxPreset > max) {
                            param.args[1] = maxPreset
                        }
                    }
                }
            )
            XposedBridge.log("KlimtZoomMod: Hooked ScaleZoomPanelView.setRange()")
        } catch (t: Throwable) {
            XposedBridge.log("KlimtZoomMod: Hook ScaleZoomPanelView failed -> ${t.message}")
        }
    }

    private fun hookButtonTapHijack(classLoader: ClassLoader) {
        // 1. Blokir langsung di sumber klik tombol: ToggleInputHandler (com.xiaomi.camera.features.zoom.ui.view.toggle.a)
        try {
            val handlerClass = XposedHelpers.findClassIfExists(
                "com.xiaomi.camera.features.zoom.ui.view.toggle.a",
                classLoader
            )
            if (handlerClass != null) {
                XposedHelpers.findAndHookMethod(
                    handlerClass,
                    "onClick",
                    View::class.java,
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val clickedView = param.args[0] as? View ?: return
                            val zm = activeZmRef?.get() ?: return

                            val targetZoom = extractZoomRatioFromView(clickedView) ?: return
                            val currentZoom = try {
                                (XposedHelpers.callMethod(zm, "k1") as? Float) ?: 1.0f
                            } catch (_: Throwable) {
                                1.0f
                            }

                            // Jika klik tombol yang sedang aktif (misal 1x -> 28mm/35mm), biarkan bawaan
                            if (abs(targetZoom - currentZoom) < 0.02f) return

                            // MATIKAN total klik bawaan HyperOS supaya tidak memicu animasi ganda
                            param.result = null

                            reloadPrefs(force = true)
                            isSliderChasing = false
                            lastButtonTriggerMs = SystemClock.uptimeMillis()
                            animateNativeZoomTo(zm, targetZoom, "a.onClick")
                        }
                    }
                )
                XposedBridge.log("KlimtZoomMod: Hooked ToggleInputHandler (a.onClick) successfully")
            }
        } catch (t: Throwable) {
            XposedBridge.log("KlimtZoomMod: Hook a.onClick failed -> ${t.message}")
        }

        // 1b. Bajak langsung P4.J.tt(targetZoom, action, z10) -> video tetap Bezier smooth, tapi UI tombol langsung snap ke target
        try {
            val fragClass = XposedHelpers.findClassIfExists("P4.J", classLoader)
            if (fragClass != null) {
                // Blokir update teks & bulatan tombol (qt) selama animasi tombol berjalan agar angka tidak menghitung / nyangkut
                XposedHelpers.findAndHookMethod(
                    fragClass,
                    "qt",
                    Int::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType,
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (isButtonUiLocked) {
                                param.result = null
                            }
                        }
                    }
                )

                XposedHelpers.findAndHookMethod(
                    fragClass,
                    "tt",
                    Float::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType,
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            val targetZoom = (param.args[0] as? Float)?.coerceAtLeast(0.1f) ?: return
                            val anim = XposedHelpers.getObjectField(param.thisObject, "n") as? ValueAnimator ?: return
                            val liveZoom = try {
                                activeZmRef?.get()?.let { XposedHelpers.callMethod(it, "k1") as? Float }
                            } catch (_: Throwable) {
                                null
                            }
                            val startZoom = (liveZoom ?: XposedHelpers.getFloatField(param.thisObject, "l")).coerceAtLeast(0.1f)

                            reloadPrefs(force = true)
                            isSliderChasing = false
                            isOurAnimRunning = true
                            Choreographer.getInstance().removeFrameCallback(sliderFrameCallback)

                            // Langsung snap bulatan & angka tombol ke targetZoom tanpa animasi hitung
                            val fragObj = param.thisObject
                            val isRec = try {
                                (XposedHelpers.callMethod(fragObj, "bt") as? Boolean) ?: false
                            } catch (_: Throwable) {
                                false
                            }
                            isButtonUiLocked = false
                            XposedHelpers.setFloatField(fragObj, "l", targetZoom)
                            XposedHelpers.callMethod(fragObj, "qt", 0, isRec)
                            isButtonUiLocked = true

                            val targetDuration = computeSafeRecDurationMs(startZoom, targetZoom, isVideoRecording || isRec)
                            val logStart = ln(startZoom)
                            val logEnd = ln(targetZoom)

                            // Hapus updater spline bawaan (P4.x), tapi biarkan listener P4.J$e agar slider tetap normal
                            anim.removeAllUpdateListeners()
                            anim.setFloatValues(0f, 1f)
                            anim.duration = targetDuration
                            anim.interpolator = android.animation.TimeInterpolator { input ->
                                evalCubicBezier(input, bezierX1, bezierY1, bezierX2, bezierY2)
                            }
                            anim.setCurrentPlayTime(0L)
                            anim.addUpdateListener { a ->
                                val fraction = a.animatedValue as Float
                                val z = exp(logStart + (logEnd - logStart) * fraction)
                                if (!shouldSendHalZoom(z, force = (fraction >= 0.999f))) return@addUpdateListener
                                isInternalSet = true
                                try {
                                    XposedHelpers.callStaticMethod(fragClass, "pt", z, 2)
                                    VerticalZoomOverlay.updateActiveZoom(z)
                                } finally {
                                    isInternalSet = false
                                }
                            }
                            anim.addListener(object : AnimatorListenerAdapter() {
                                override fun onAnimationEnd(animation: Animator) {
                                    isButtonUiLocked = false
                                    isOurAnimRunning = false
                                }
                                override fun onAnimationCancel(animation: Animator) {
                                    isButtonUiLocked = false
                                    isOurAnimRunning = false
                                }
                            })

                            android.util.Log.d(
                                "KlimtZoomMod",
                                "P4.J.tt hijacked: $startZoom -> $targetZoom | ms=$targetDuration | bezier=($bezierX1,$bezierY1,$bezierX2,$bezierY2)"
                            )
                        }
                    }
                )
                XposedBridge.log("KlimtZoomMod: Hooked P4.J.tt() + qt() UI lock successfully")
            }
        } catch (t: Throwable) {
            XposedBridge.log("KlimtZoomMod: Hook P4.J.tt failed -> ${t.message}")
        }

        // 1c. Blokir P4.D.accept(Object) agar onAnimationStart tidak mengirim targetZoom langsung ke HAL
        try {
            val dClass = XposedHelpers.findClassIfExists("P4.D", classLoader)
            if (dClass != null) {
                XposedHelpers.findAndHookMethod(
                    dClass,
                    "accept",
                    Any::class.java,
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            param.result = null
                            android.util.Log.d("KlimtZoomMod", "Blocked P4.D.accept()!")
                        }
                    }
                )
                XposedBridge.log("KlimtZoomMod: Hooked P4.D.accept() successfully")
            }
        } catch (t: Throwable) {
            XposedBridge.log("KlimtZoomMod: Hook P4.D.accept failed -> ${t.message}")
        }

        // 1d. Blokir P4.x.onAnimationUpdate agar spline bawaan (mentok 5x) tidak sempat menembak frame ke-0
        try {
            val splineUpdaterClass = XposedHelpers.findClassIfExists("P4.x", classLoader)
            if (splineUpdaterClass != null) {
                XposedHelpers.findAndHookMethod(
                    splineUpdaterClass,
                    "onAnimationUpdate",
                    ValueAnimator::class.java,
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            param.result = null
                        }
                    }
                )
                XposedBridge.log("KlimtZoomMod: Blocked P4.x.onAnimationUpdate() successfully")
            }
        } catch (t: Throwable) {
            XposedBridge.log("KlimtZoomMod: Hook P4.x failed -> ${t.message}")
        }

        // 1e. Blokir P4.a.onAnimationUpdate & bajak P4.d.Js(View) untuk tombol preset di bawah slider
        try {
            val sliderBtnUpdaterClass = XposedHelpers.findClassIfExists("P4.a", classLoader)
            if (sliderBtnUpdaterClass != null) {
                XposedHelpers.findAndHookMethod(
                    sliderBtnUpdaterClass,
                    "onAnimationUpdate",
                    ValueAnimator::class.java,
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            param.result = null
                        }
                    }
                )
            }

            val sliderBtnListenerClass = XposedHelpers.findClassIfExists("P4.c", classLoader)
            if (sliderBtnListenerClass != null) {
                XposedHelpers.findAndHookMethod(
                    sliderBtnListenerClass,
                    "onAnimationStart",
                    Animator::class.java,
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            param.result = null
                        }
                    }
                )
            }

            val sliderBtnFragClass = XposedHelpers.findClassIfExists("P4.d", classLoader)
            if (sliderBtnFragClass != null) {
                XposedHelpers.findAndHookMethod(
                    sliderBtnFragClass,
                    "Js",
                    View::class.java,
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            val view = param.args[0] as? View ?: return
                            val anim = XposedHelpers.getObjectField(param.thisObject, "e") as? ValueAnimator ?: return
                            val targetZoom = try {
                                (XposedHelpers.getObjectField(view.tag, "b") as? Float)?.coerceAtLeast(0.1f)
                            } catch (_: Throwable) {
                                null
                            } ?: return

                            val zm = activeZmRef?.get() ?: return
                            val startZoom = try {
                                (XposedHelpers.callMethod(zm, "k1") as? Float)?.coerceAtLeast(0.1f) ?: 1.0f
                            } catch (_: Throwable) {
                                1.0f
                            }

                            reloadPrefs(force = true)
                            isSliderChasing = false
                            isOurAnimRunning = true
                            Choreographer.getInstance().removeFrameCallback(sliderFrameCallback)

                            val targetDuration = computeSafeRecDurationMs(startZoom, targetZoom, isVideoRecording)
                            val logStart = ln(startZoom)
                            val logEnd = ln(targetZoom)

                            anim.removeAllUpdateListeners()
                            anim.setFloatValues(0f, 1f)
                            anim.duration = targetDuration
                            anim.interpolator = android.animation.TimeInterpolator { input ->
                                evalCubicBezier(input, bezierX1, bezierY1, bezierX2, bezierY2)
                            }
                            anim.setCurrentPlayTime(0L)
                            anim.addUpdateListener { a ->
                                val fraction = a.animatedValue as Float
                                val z = exp(logStart + (logEnd - logStart) * fraction)
                                if (!shouldSendHalZoom(z, force = (fraction >= 0.999f))) return@addUpdateListener
                                applyZoomInternal(zm, z, 4)
                            }
                            anim.addListener(object : AnimatorListenerAdapter() {
                                override fun onAnimationEnd(animation: Animator) {
                                    isOurAnimRunning = false
                                }
                                override fun onAnimationCancel(animation: Animator) {
                                    isOurAnimRunning = false
                                }
                            })

                            android.util.Log.d(
                                "KlimtZoomMod",
                                "P4.d.Js hijacked: $startZoom -> $targetZoom | ms=$targetDuration"
                            )
                        }
                    }
                )
                XposedBridge.log("KlimtZoomMod: Hooked P4.d.Js() + blocked P4.a successfully")
            }
        } catch (t: Throwable) {
            XposedBridge.log("KlimtZoomMod: Hook P4.d.Js failed -> ${t.message}")
        }

        // 2. Pengaman tambahan: blokir Rm.e.a & jn.h.b (Zoom2:DataLayer) saat animasi kita jalan
        try {
            val repoClass = XposedHelpers.findClassIfExists("Rm.e", classLoader)
            if (repoClass != null) {
                XposedHelpers.findAndHookMethod(
                    repoClass,
                    "a",
                    Float::class.javaPrimitiveType,
                    Float::class.javaPrimitiveType,
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (isOurAnimRunning && !isInternalSet) {
                                param.result = null
                            }
                        }
                    }
                )
            }
        } catch (_: Throwable) {
        }

        try {
            val zoom2DataClass = XposedHelpers.findClassIfExists("jn.h", classLoader)
            if (zoom2DataClass != null) {
                XposedHelpers.findAndHookMethod(
                    zoom2DataClass,
                    "b",
                    Float::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (isOurAnimRunning && !isInternalSet) {
                                param.result = null
                            }
                        }
                    }
                )
            }
        } catch (_: Throwable) {
        }
    }

    private fun extractZoomRatioFromView(view: View): Float? {
        try {
            val r = XposedHelpers.callMethod(view, "getZoomRatio") as? Float
            if (r != null && r > 0f) return r
        } catch (_: Throwable) {
        }

        val parent = view.parent as? ViewGroup
        if (parent != null) {
            try {
                val arr = XposedHelpers.callMethod(parent, "getZoomArray") as? FloatArray
                if (arr != null && arr.isNotEmpty()) {
                    val tagIdx = view.tag as? Int
                    if (tagIdx != null && tagIdx in arr.indices) return arr[tagIdx]
                    val childIdx = parent.indexOfChild(view)
                    if (childIdx in arr.indices) return arr[childIdx]
                }
            } catch (_: Throwable) {
            }
        }

        val text = try {
            XposedHelpers.callMethod(view, "getCurrentText") as? String
        } catch (_: Throwable) {
            (view as? TextView)?.text?.toString()
        }
        return text?.replace("Ã—", "")?.replace("x", "", ignoreCase = true)?.trim()?.toFloatOrNull()
    }

    private fun hookStockZoomButtons(classLoader: ClassLoader) {
        // 1. Legacy & Video pipeline: com.android.camera.data.data.j.V() & j.U()
        try {
            val dataClass = XposedHelpers.findClassIfExists("com.android.camera.data.data.j", classLoader)
            if (dataClass != null) {
                XposedHelpers.findAndHookMethod(
                    dataClass,
                    "V",
                    Int::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType,
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            // param.args[1] di j.V() adalah isRecording, bukan isFront
                            val mode = param.args[0] as? Int ?: -1
                            if (mode > 0) isProMode = isProModule(mode)
                            val original = param.result as? FloatArray
                            val isFrontArr = (original != null && (original.maxOrNull() ?: 0f) <= 2.5f)
                            VerticalZoomOverlay.updateState(isProMode, VideoSwitchSurfaceProxy.isFrontCamera || isFrontArr)
                            if (isProMode || original == null || original.size <= 1 || isFrontArr) return

                            reloadPrefs()
                            val minAllowed = original.minOrNull() ?: 0.6f
                            val custom = enabledPresets
                                .filter { it >= minAllowed - 0.05f }
                                .sorted()
                                .toFloatArray()

                            if (custom.size >= 2) {
                                param.result = custom
                            }
                        }
                    }
                )

                // Hook j.T(int, boolean) yang memasok deretan tombol preset di bawah slider (ZoomIndexButtonsLayout)
                XposedHelpers.findAndHookMethod(
                    dataClass,
                    "T",
                    Int::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType,
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            val mode = param.args[0] as? Int ?: -1
                            if (mode > 0) isProMode = isProModule(mode)
                            if (isProMode) return
                            val original = param.result as? FloatArray ?: return
                            if (original.size <= 1) return
                            if ((original.maxOrNull() ?: 0f) <= 2.5f) return

                            reloadPrefs()
                            val minAllowed = original.minOrNull() ?: 0.6f
                            val custom = enabledPresets
                                .filter { it >= minAllowed - 0.05f }
                                .sorted()
                                .toFloatArray()

                            if (custom.size >= 2) {
                                param.result = custom
                            }
                        }
                    }
                )

                // Hook j.U(int) yang dipanggil saat mode recording aktif
                XposedHelpers.findAndHookMethod(
                    dataClass,
                    "U",
                    Int::class.javaPrimitiveType,
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            val mode = param.args[0] as? Int ?: -1
                            if (mode > 0) isProMode = isProModule(mode)
                            if (isProMode) return
                            val original = param.result as? FloatArray ?: return
                            if (original.size <= 1) return
                            if ((original.maxOrNull() ?: 0f) <= 2.5f) return

                            reloadPrefs()
                            val minAllowed = original.minOrNull() ?: 0.6f
                            val custom = enabledPresets
                                .filter { it >= minAllowed - 0.05f }
                                .sorted()
                                .toFloatArray()

                            if (custom.size >= 2) {
                                param.result = custom
                            }
                        }
                    }
                )
            }
        } catch (t: Throwable) {
            XposedBridge.log("KlimtZoomMod: Hook j.V()/U() failed -> ${t.message}")
        }

        // 1b. Pengaman di level View: cegah ZoomRatioToggleView menimpa array tombol saat mulai rekam
        try {
            val toggleViewClass = XposedHelpers.findClassIfExists(
                "com.xiaomi.camera.features.zoom.ui.view.toggle.ZoomRatioToggleView",
                classLoader
            )
            if (toggleViewClass != null) {
                val replaceArrayHook = object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        (param.thisObject as? View)?.let {
                            nativeToggleViewRef = WeakReference(it)
                            syncNativeBarVisibility()
                        }
                        if (isProMode) return
                        val original = param.args.firstOrNull() as? FloatArray ?: return
                        if (original.size <= 1) return
                        if ((original.maxOrNull() ?: 0f) <= 2.5f) return

                        reloadPrefs()
                        val minAllowed = original.minOrNull() ?: 0.6f
                        val custom = enabledPresets
                            .filter { it >= minAllowed - 0.05f }
                            .sorted()
                            .toFloatArray()

                        if (custom.size >= 2) {
                            param.args[0] = custom
                        }
                    }
                }
                XposedBridge.hookAllMethods(toggleViewClass, "setZoomArray", replaceArrayHook)
                XposedBridge.hookAllMethods(toggleViewClass, "g", replaceArrayHook)
            }
            val visHook = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    (param.thisObject as? View)?.let { nativeToggleViewRef = WeakReference(it) }
                    if (isInternalVisSet) return
                    val reqVis = param.args[0] as? Int ?: return
                    nativeRequestedVisibility = reqVis
                    if (reqVis == View.VISIBLE && hideNativeBar && VerticalZoomOverlay.isOverlaySupportedNow()) {
                        didForceHideNativeBar = true
                        param.args[0] = View.INVISIBLE
                    }
                }
            }
            for (clsName in listOf(
                "com.android.camera.ui.zoom.ZoomRatioToggleView",
                "com.xiaomi.camera.features.zoom.ui.view.toggle.ZoomRatioToggleView"
            )) {
                try {
                    val cls = XposedHelpers.findClassIfExists(clsName, classLoader) ?: continue
                    XposedHelpers.findAndHookMethod(
                        cls,
                        "setVisibility",
                        Int::class.javaPrimitiveType,
                        visHook
                    )
                } catch (_: Throwable) {
                }
            }
        } catch (t: Throwable) {
            XposedBridge.log("KlimtZoomMod: Hook ZoomRatioToggleView array failed -> ${t.message}")
        }

        // 2. New MVI pipeline: Rm.e.f() -> Qm.b
        try {
            val repoClass = XposedHelpers.findClassIfExists("Rm.e", classLoader)
            if (repoClass != null) {
                XposedHelpers.findAndHookMethod(
                    repoClass,
                    "f",
                    object : XC_MethodHook() {
                        @Suppress("UNCHECKED_CAST")
                        override fun afterHookedMethod(param: MethodHookParam) {
                            val isFront = try {
                                XposedHelpers.callMethod(param.thisObject, "i") as? Boolean ?: false
                            } catch (_: Throwable) {
                                false
                            }
                            if (isFront) return

                            val configObj = param.result ?: return
                            reloadPrefs()

                            var rangeField: java.lang.reflect.Field? = null
                            var arrayField: java.lang.reflect.Field? = null

                            for (field in configObj.javaClass.declaredFields) {
                                field.isAccessible = true
                                val v = field.get(configObj)
                                if (v is Range<*>) {
                                    rangeField = field
                                } else if (v is FloatArray) {
                                    arrayField = field
                                }
                            }

                            if (isProMode) return
                            val origArray = arrayField?.get(configObj) as? FloatArray ?: return
                            if (origArray.size <= 1) return
                            if ((origArray.maxOrNull() ?: 0f) <= 2.5f) return

                            val origRange = rangeField?.get(configObj) as? Range<Float>
                            if (origRange != null && origRange.upper <= 2.5f) return
                            val lower = origRange?.lower ?: (origArray.minOrNull() ?: 0.6f)
                            if (origRange != null) {
                                rangeField?.set(configObj, expandRangeIfRear(origRange))
                            }

                            val custom = enabledPresets
                                .filter { it >= lower - 0.05f }
                                .sorted()
                                .toFloatArray()

                            if (custom.size >= 2) {
                                arrayField.set(configObj, custom)
                            }
                        }
                    }
                )
            }
        } catch (t: Throwable) {
            XposedBridge.log("KlimtZoomMod: Hook Rm.e.f() failed -> ${t.message}")
        }
    }

    private fun hookNativeZoomManager(classLoader: ClassLoader) {
        try {
            val zoomManagerClass = XposedHelpers.findClassIfExists("r9.e", classLoader) ?: return

            // Perlebar semua sumber Range<Float> di ZoomManager (Video & Photo)
            XposedHelpers.findAndHookMethod(
                zoomManagerClass,
                "s8",
                Range::class.java,
                object : XC_MethodHook() {
                    @Suppress("UNCHECKED_CAST")
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        activeZmRef = WeakReference(param.thisObject)
                        val r = param.args[0] as? Range<Float> ?: return
                        param.args[0] = expandRangeIfRear(r)
                    }
                }
            )

            val expandRangeHook = object : XC_MethodHook() {
                @Suppress("UNCHECKED_CAST")
                override fun afterHookedMethod(param: MethodHookParam) {
                    activeZmRef = WeakReference(param.thisObject)
                    val r = param.result as? Range<Float> ?: return
                    param.result = expandRangeIfRear(r)
                }
            }

            // Hook di r9.e dan subclass VideoZoomManager (s9.L) agar batas max tidak turun ke 5x saat merekam
            val videoZmClass = XposedHelpers.findClassIfExists("s9.L", classLoader)
            for (cls in listOfNotNull(zoomManagerClass, videoZmClass)) {
                for (rangeMethod in listOf("P0", "f5", "r4", "a6")) {
                    try {
                        XposedHelpers.findAndHookMethod(cls, rangeMethod, expandRangeHook)
                    } catch (_: Throwable) {
                    }
                }
            }

            // Ubah default zoom saat buka kamera / pindah mode (U1):
            // Jika 1x disembunyikan, otomatis pakai preset terkecil >= 1.0x (misal 1.5x)
            val defaultZoomHook = object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val origDefault = param.result as? Float ?: return
                    if (abs(origDefault - 1.0f) >= 0.05f) return

                    // Jangan ubah kamera depan
                    val isFront = try {
                        val ref = XposedHelpers.getObjectField(param.thisObject, "b") as? WeakReference<*>
                        val module = ref?.get()
                        val camMgr = module?.let { XposedHelpers.callMethod(it, "getCameraManager") }
                        (camMgr?.let { XposedHelpers.callMethod(it, "c0") } as? Boolean) ?: false
                    } catch (_: Throwable) {
                        false
                    }
                    VerticalZoomOverlay.updateState(isProMode, isFront)
                    if (isFront) return
                    val has1x = enabledPresets.any { abs(it - 1.0f) < 0.05f }
                    if (!has1x) {
                        val fallbackDefault = enabledPresets.filter { it >= 1.0f }.minOrNull()
                        if (fallbackDefault != null) {
                            param.result = fallbackDefault
                        }
                    }
                }
            }
            for (cls in listOfNotNull(zoomManagerClass, videoZmClass)) {
                try {
                    XposedHelpers.findAndHookMethod(
                        cls,
                        "U1",
                        Int::class.javaPrimitiveType,
                        defaultZoomHook
                    )
                } catch (_: Throwable) {
                }
            }

            // Cegah ZoomManager memangkas tombol zoom saat mulai merekam (isRecordingOrPausing = true)
            XposedHelpers.findAndHookMethod(
                zoomManagerClass,
                "h0",
                Boolean::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val isRecording = param.args[0] as? Boolean ?: return
                        if (isRecording) {
                            param.args[0] = false
                        }
                    }
                }
            )

            // Blokir setZoomRatio() & u0() (onZoomingActionEnd) bawaan saat animasi tombol kita jalan
            XposedHelpers.findAndHookMethod(
                zoomManagerClass,
                "setZoomRatio",
                Float::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (isOurAnimRunning && !isInternalSet) {
                            param.result = null
                        }
                    }
                }
            )

            XposedHelpers.findAndHookMethod(
                zoomManagerClass,
                "u0",
                Int::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!isInternalSet && !isCloneSliding) {
                            mainHandler.removeCallbacks(nativeSlideResetRunnable)
                            VerticalZoomOverlay.setNativeSliding(false)
                        }
                        if (isOurAnimRunning && !isInternalSet) {
                            param.result = null
                        }
                    }
                }
            )

            // 1. Blokir qc() dari P4.J$e.onAnimationStart agar HAL tidak mengambil alih zoom sensor video
            XposedHelpers.findAndHookMethod(
                zoomManagerClass,
                "qc",
                Float::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val action = param.args[1] as? Int ?: return
                        if (action == 0 || action == 25 || action == 4) {
                            val returnType = (param.method as? java.lang.reflect.Method)?.returnType
                            when (returnType) {
                                Void.TYPE -> param.result = null
                                Boolean::class.javaPrimitiveType -> param.result = true
                            }
                        }
                    }
                }
            )

            // 2. Intercept F0: biarkan tombol (action 0, 8, 25) jalan mulus lewat animator P4.J,
            // sedangkan slider / pinch tetap pakai smooth chase loop
            XposedHelpers.findAndHookMethod(
                zoomManagerClass,
                "F0",
                Float::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (isInternalSet) return

                        val targetZoom = param.args[0] as? Float ?: return
                        val action = param.args[1] as? Int ?: return
                        activeZmRef = WeakReference(param.thisObject)

                        // Biarkan step animasi dari tombol (P4.J) langsung lewat tanpa gangguan
                        if (action == 0 || action == 25 || action == 8) {
                            isSliderChasing = false
                            return
                        }

                        // Kunci total semua panggilan F0 dari luar selama animasi tombol berjalan
                        if (isOurAnimRunning) {
                            param.result = false
                            return
                        }

                        // Smooth chase loop untuk slider / pinch
                        if (targetZoom > 0f) {
                            if (!isCloneSliding) {
                                VerticalZoomOverlay.setNativeSliding(true)
                                mainHandler.removeCallbacks(nativeSlideResetRunnable)
                                mainHandler.postDelayed(nativeSlideResetRunnable, 1500L)
                            }
                            reloadPrefs()
                            sliderTargetZoom = targetZoom
                            sliderAction = action

                            if (!isSliderChasing) {
                                sliderCurrentZoom = try {
                                    (XposedHelpers.callMethod(param.thisObject, "k1") as? Float)?.coerceAtLeast(0.1f) ?: targetZoom
                                } catch (_: Throwable) {
                                    targetZoom
                                }
                                isSliderChasing = true
                                mainHandler.post {
                                    Choreographer.getInstance().removeFrameCallback(sliderFrameCallback)
                                    Choreographer.getInstance().postFrameCallback(sliderFrameCallback)
                                }
                            }
                            param.result = false
                        }
                    }
                }
            )
        } catch (t: Throwable) {
            XposedBridge.log("KlimtZoomMod: Error hook r9.e -> ${t.message}")
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun animateNativeZoomTo(zm: Any, targetZoom: Float, source: String = "qc/F0") {
        val startZoom = try {
            (XposedHelpers.callMethod(zm, "k1") as? Float)?.coerceAtLeast(0.1f) ?: 1.0f
        } catch (_: Throwable) {
            1.0f
        }

        val clampedTarget = try {
            val range = XposedHelpers.callMethod(zm, "P0") as? Range<Float>
            range?.clamp(targetZoom) ?: targetZoom
        } catch (_: Throwable) {
            targetZoom
        }.coerceAtLeast(0.1f)

        if (abs(clampedTarget - startZoom) < 0.005f) {
            isOurAnimRunning = false
            return
        }

        btnAnimZmRef = WeakReference(zm)
        btnStartZoom = startZoom
        btnTargetZoom = clampedTarget
        btnDurationMs = computeSafeRecDurationMs(startZoom, clampedTarget, isVideoRecording)
        btnStartTimeMs = SystemClock.uptimeMillis()
        isButtonUiLocked = false
        isOurAnimRunning = true

        val trace = Throwable().stackTrace
            .filter {
                val c = it.className
                !c.startsWith("com.xtuez.") &&
                !c.startsWith("de.robv.") &&
                !c.startsWith("org.matrix.") &&
                !c.startsWith("Vector_")
            }
            .take(8)
            .joinToString(" <- ") { "${it.className}.${it.methodName}" }
        android.util.Log.d("KlimtZoomMod", "BTN[$source]: $startZoom -> $clampedTarget | CALLER: $trace")

        val startLoop = {
            Choreographer.getInstance().removeFrameCallback(buttonFrameCallback)
            Choreographer.getInstance().postFrameCallback(buttonFrameCallback)
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            startLoop()
        } else {
            mainHandler.post(startLoop)
        }
    }

    private fun evalCubicBezier(t: Float, x1: Float, y1: Float, x2: Float, y2: Float): Float {
        if (t <= 0f) return 0f
        if (t >= 1f) return 1f
        var lo = 0f
        var hi = 1f
        var u = t
        repeat(14) {
            u = (lo + hi) * 0.5f
            val inv = 1f - u
            val x = 3f * inv * inv * u * x1 + 3f * inv * u * u * x2 + u * u * u
            if (x < t) lo = u else hi = u
        }
        val inv = 1f - u
        return (3f * inv * inv * u * y1 + 3f * inv * u * u * y2 + u * u * u).coerceIn(0f, 1f)
    }

    private fun applyZoomInternal(zm: Any, zoomRatio: Float, action: Int) {
        isInternalSet = true
        try {
            XposedHelpers.callMethod(zm, "F0", zoomRatio, action)
            VerticalZoomOverlay.updateActiveZoom(zoomRatio)
        } catch (_: Throwable) {
        } finally {
            isInternalSet = false
        }
    }

    private fun reloadPrefs(force: Boolean = false) {
        val now = SystemClock.uptimeMillis()
        if (!force && (now - lastPrefsReloadMs) < 1000L) return
        lastPrefsReloadMs = now

        val ip = internalPrefs ?: return
        val map = ip.all
        if (map.isEmpty()) return

        smoothnessMs = ((map["smoothness_ms"] as? Number)?.toLong() ?: smoothnessMs).coerceIn(150L, 1500L)
        val rawPresets = ip.getString("enabled_presets", null)
        if (rawPresets != null) {
            val parsed = rawPresets.split(",").mapNotNull { it.trim().toFloatOrNull() }.filter { it > 0f }
            if (parsed.isNotEmpty()) enabledPresets = parsed
        }
        bezierX1 = ((map["bezier_x1"] as? Number)?.toFloat() ?: bezierX1).coerceIn(0f, 1f)
        bezierY1 = ((map["bezier_y1"] as? Number)?.toFloat() ?: bezierY1).coerceIn(0f, 1f)
        bezierX2 = ((map["bezier_x2"] as? Number)?.toFloat() ?: bezierX2).coerceIn(0f, 1f)
        bezierY2 = ((map["bezier_y2"] as? Number)?.toFloat() ?: bezierY2).coerceIn(0f, 1f)
        frontMirrorEnabled = ip.getBoolean("front_mirror", frontMirrorEnabled)
        VideoSwitchSurfaceProxy.frontMirrorEnabled = frontMirrorEnabled
        verticalZoomMode = ip.getInt("vertical_zoom_mode", verticalZoomMode).coerceIn(0, 3)
        verticalZoomSens = ip.getInt("vertical_zoom_sens", verticalZoomSens).coerceIn(0, 2)
        hideNativeBar = ip.getBoolean("hide_native_bar", hideNativeBar)
        VerticalZoomOverlay.updateMode(verticalZoomMode)
        VerticalZoomOverlay.updateSensitivity(verticalZoomSens)
        VerticalZoomOverlay.updatePresets(enabledPresets)
        syncNativeBarVisibility()
    }

    private fun hookVerticalZoomOverlay() {
        try {
            XposedHelpers.findAndHookMethod(
                android.app.Activity::class.java,
                "onResume",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val act = param.thisObject as? android.app.Activity ?: return
                        if (act.javaClass.name != "com.android.camera.Camera") return
                        cameraActivityRef = WeakReference(act)
                        reloadPrefs(force = true)
                        VerticalZoomOverlay.updateMode(verticalZoomMode)
                        VerticalZoomOverlay.updateState(isProMode, VideoSwitchSurfaceProxy.isFrontCamera)
                        VerticalZoomOverlay.attach(
                            activity = act,
                            initialPresets = enabledPresets,
                            zoomClickCallback = { targetZoom ->
                                val zm = activeZmRef?.get() ?: return@attach
                                reloadPrefs(force = true)
                                isSliderChasing = false
                                lastButtonTriggerMs = SystemClock.uptimeMillis()
                                animateNativeZoomTo(zm, targetZoom, "VerticalOverlay")
                            },
                            zoomSlideCallback = { liveZoom ->
                                val zm = activeZmRef?.get() ?: return@attach
                                reloadPrefs()
                                isOurAnimRunning = false
                                isButtonUiLocked = false
                                if (!isSliderChasing) {
                                    sliderCurrentZoom = try {
                                        (XposedHelpers.callMethod(zm, "k1") as? Float)?.coerceAtLeast(0.1f) ?: liveZoom
                                    } catch (_: Throwable) {
                                        liveZoom
                                    }
                                    lastSliderFrameNanos = 0L
                                }
                                sliderTargetZoom = liveZoom
                                sliderAction = 2
                                if (!isSliderChasing) {
                                    isSliderChasing = true
                                    Choreographer.getInstance().removeFrameCallback(sliderFrameCallback)
                                    Choreographer.getInstance().postFrameCallback(sliderFrameCallback)
                                }
                            },
                            slideStateCallback = { sliding ->
                                isCloneSliding = sliding
                                mainHandler.post {
                                    var nativeBar = nativeToggleViewRef?.get()
                                    if (nativeBar == null) {
                                        nativeBar = findNativeToggleView(act.window?.decorView)
                                        if (nativeBar != null) nativeToggleViewRef = WeakReference(nativeBar)
                                    }
                                    nativeBar?.let { bar ->
                                        bar.animate().cancel()
                                        if (hideNativeBar && VerticalZoomOverlay.isOverlaySupportedNow()) {
                                            didForceHideNativeBar = true
                                            bar.alpha = 0f
                                            setNativeBarVisibilityInternal(bar, View.INVISIBLE)
                                        } else if (sliding) {
                                            bar.animate().alpha(0f).setDuration(75L).start()
                                        } else if (nativeRequestedVisibility == View.VISIBLE) {
                                            setNativeBarVisibilityInternal(bar, View.VISIBLE)
                                            bar.animate().alpha(1f).setDuration(120L).start()
                                        }
                                    }
                                }
                            },
                            overlaySupportCallback = { _ ->
                                syncNativeBarVisibility()
                            }
                        )
                        mainHandler.postDelayed({ syncNativeBarVisibility() }, 300L)
                        mainHandler.postDelayed({ syncNativeBarVisibility() }, 800L)
                    }
                }
            )
            XposedHelpers.findAndHookMethod(
                android.app.Activity::class.java,
                "onPause",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val act = param.thisObject as? android.app.Activity ?: return
                        if (act.javaClass.name == "com.android.camera.Camera") {
                            VerticalZoomOverlay.onPause(act)
                        }
                    }
                }
            )
            XposedHelpers.findAndHookMethod(
                android.app.Activity::class.java,
                "onDestroy",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val act = param.thisObject as? android.app.Activity ?: return
                        if (act.javaClass.name == "com.android.camera.Camera") {
                            VerticalZoomOverlay.onDestroy(act)
                        }
                    }
                }
            )
            XposedHelpers.findAndHookMethod(
                android.app.Activity::class.java,
                "dispatchTouchEvent",
                android.view.MotionEvent::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val act = param.thisObject as? android.app.Activity ?: return
                        if (act.javaClass.name != "com.android.camera.Camera") return
                        val ev = param.args[0] as? android.view.MotionEvent ?: return
                        val dm = act.resources.displayMetrics
                        VerticalZoomOverlay.onActivityTouch(ev, dm.widthPixels, dm.heightPixels)
                    }
                }
            )
        } catch (t: Throwable) {
            XposedBridge.log("KlimtZoomMod: Hook VerticalZoomOverlay failed -> ${t.message}")
        }
    }
}