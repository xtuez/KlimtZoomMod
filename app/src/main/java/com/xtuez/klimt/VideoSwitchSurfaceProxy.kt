package com.xtuez.klimt

import android.graphics.ImageFormat
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object VideoSwitchSurfaceProxy {

    private const val TAG = "KlimtZoomMod"
    private const val EGL_RECORDABLE_ANDROID = 0x3142

    @Volatile var rotate180: Boolean = false
    @Volatile var isFrontCamera: Boolean = false
    @Volatile var isPortrait: Boolean = true
    @Volatile var frontMirrorEnabled: Boolean = true
    @Volatile private var videoWidth: Int = 1920
    @Volatile private var videoHeight: Int = 1080
    @Volatile private var pushedFrames: Int = 0
    @Volatile private var lastLoggedRotate: Boolean = false
    @Volatile private var currentProxySurface: Surface? = null

    private var glThread: HandlerThread? = null
    private var glHandler: Handler? = null

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    private var boundRealSurface: Surface? = null
    private var imageReader: ImageReader? = null

    private var texY: Int = 0
    private var texU: Int = 0
    private var texV: Int = 0
    private var program: Int = 0
    private var aPosLoc: Int = -1
    private var aTexLoc: Int = -1
    private var uFlipXLoc: Int = -1
    private var uFlipYLoc: Int = -1
    private var uTexYLoc: Int = -1
    private var uTexULoc: Int = -1
    private var uTexVLoc: Int = -1

    private var yScratch: ByteBuffer? = null
    private var uScratch: ByteBuffer? = null
    private var vScratch: ByteBuffer? = null

    private val vertexBuf: FloatBuffer = ByteBuffer.allocateDirect(8 * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
            position(0)
        }

    private val texCoordBuf: FloatBuffer = ByteBuffer.allocateDirect(8 * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(floatArrayOf(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f))
            position(0)
        }

    private val VERTEX_SHADER = """
        #version 300 es
        in vec4 aPosition;
        in vec2 aTexCoord;
        out vec2 vTexCoord;
        void main() {
            gl_Position = aPosition;
            vTexCoord = aTexCoord;
        }
    """.trimIndent()

    private val FRAGMENT_SHADER = """
        #version 300 es
        precision mediump float;
        in vec2 vTexCoord;
        uniform sampler2D uTexY;
        uniform sampler2D uTexU;
        uniform sampler2D uTexV;
        uniform float uFlipX;
        uniform float uFlipY;
        out vec4 fragColor;
        void main() {
            vec2 tc = vTexCoord;
            if (uFlipX > 0.5) tc.x = 1.0 - tc.x;
            if (uFlipY > 0.5) tc.y = 1.0 - tc.y;
            float y = texture(uTexY, tc).r;
            float u = texture(uTexU, tc).r - 0.5;
            float v = texture(uTexV, tc).r - 0.5;
            float r = clamp(y + 1.402 * v, 0.0, 1.0);
            float g = clamp(y - 0.344136 * u - 0.714136 * v, 0.0, 1.0);
            float b = clamp(y + 1.772 * u, 0.0, 1.0);
            fragColor = vec4(r, g, b, 1.0);
        }
    """.trimIndent()

    private fun ensureThread(): Handler {
        val existing = glHandler
        if (existing != null && glThread?.isAlive == true) return existing
        val t = HandlerThread("KlimtGLProxy", android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { start() }
        val h = Handler(t.looper)
        glThread = t
        glHandler = h
        return h
    }

    fun updateVideoSize(width: Int, height: Int) {
        if (width <= 1 || height <= 1) return
        videoWidth = width
        videoHeight = height
    }

    fun obtainProxySurface(realSurface: Surface, reqWidth: Int = 0, reqHeight: Int = 0): Surface? {
        if (!realSurface.isValid) return null
        if (reqWidth > 1 && reqHeight > 1) {
            videoWidth = reqWidth
            videoHeight = reqHeight
        }
        val handler = ensureThread()
        val latch = CountDownLatch(1)
        var result: Surface? = null

        handler.post {
            try {
                val existingSurface = currentProxySurface
                val sameSize = (imageReader?.width == videoWidth && imageReader?.height == videoHeight)
                if (boundRealSurface === realSurface && existingSurface != null && existingSurface.isValid && sameSize && eglSurface != EGL14.EGL_NO_SURFACE) {
                    result = existingSurface
                    Log.e(TAG, "GLProxy(Full) reused: ${videoWidth}x${videoHeight}, rotate180=$rotate180")
                } else {
                    releaseInternal()
                    if (initEglAndReader(realSurface)) {
                        result = currentProxySurface
                    }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "GLProxy(Full) obtainProxySurface failed", t)
                releaseInternal()
                result = null
            } finally {
                latch.countDown()
            }
        }

        if (!latch.await(2000, TimeUnit.MILLISECONDS)) {
            Log.e(TAG, "GLProxy(Full) obtainProxySurface TIMEOUT")
            return null
        }
        return result
    }

    fun release() {
        val handler = glHandler ?: return
        if (boundRealSurface == null && eglDisplay == EGL14.EGL_NO_DISPLAY && imageReader == null) return
        val latch = CountDownLatch(1)
        handler.post {
            try {
                releaseInternal()
            } finally {
                latch.countDown()
            }
        }
        latch.await(800, TimeUnit.MILLISECONDS)
    }

    private fun initEglAndReader(realSurface: Surface): Boolean {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) return false

        val version = IntArray(2)
        if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) return false

        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        if (!EGL14.eglChooseConfig(eglDisplay, attribs, 0, configs, 0, 1, numConfigs, 0) || numConfigs[0] <= 0) {
            return false
        }
        val config = configs[0] ?: return false

        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
        if (eglContext == EGL14.EGL_NO_CONTEXT) return false

        eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, config, realSurface, intArrayOf(EGL14.EGL_NONE), 0)
        if (eglSurface == EGL14.EGL_NO_SURFACE) return false

        if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) return false

        val vShader = compileShader(GLES30.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fShader = compileShader(GLES30.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        if (vShader == 0 || fShader == 0) return false

        program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vShader)
        GLES30.glAttachShader(program, fShader)
        GLES30.glLinkProgram(program)
        GLES30.glDeleteShader(vShader)
        GLES30.glDeleteShader(fShader)

        aPosLoc = GLES30.glGetAttribLocation(program, "aPosition")
        aTexLoc = GLES30.glGetAttribLocation(program, "aTexCoord")
        uFlipXLoc = GLES30.glGetUniformLocation(program, "uFlipX")
        uFlipYLoc = GLES30.glGetUniformLocation(program, "uFlipY")
        uTexYLoc = GLES30.glGetUniformLocation(program, "uTexY")
        uTexULoc = GLES30.glGetUniformLocation(program, "uTexU")
        uTexVLoc = GLES30.glGetUniformLocation(program, "uTexV")

        val texIds = IntArray(3)
        GLES30.glGenTextures(3, texIds, 0)
        texY = texIds[0]; texU = texIds[1]; texV = texIds[2]
        for (id in texIds) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        }

        val reader = try {
            ImageReader.newInstance(
                videoWidth,
                videoHeight,
                ImageFormat.YUV_420_888,
                4,
                HardwareBuffer.USAGE_VIDEO_ENCODE or HardwareBuffer.USAGE_CPU_READ_OFTEN
            )
        } catch (_: Throwable) {
            ImageReader.newInstance(videoWidth, videoHeight, ImageFormat.YUV_420_888, 4)
        }

        reader.setOnImageAvailableListener({ r -> onImageAvailable(r) }, glHandler)
        imageReader = reader
        currentProxySurface = reader.surface
        boundRealSurface = realSurface
        pushedFrames = 0
        lastLoggedRotate = rotate180
        Log.e(TAG, "GLProxy(Full) ready: ${videoWidth}x${videoHeight}, rotate180=$rotate180, front=$isFrontCamera, mirror=$frontMirrorEnabled")
        return true
    }

    private fun prepareUploadBuffer(src: ByteBuffer, requiredBytes: Int, slot: Int): ByteBuffer {
        src.position(0)
        if (src.remaining() >= requiredBytes) return src

        var scratch = when (slot) {
            0 -> yScratch
            1 -> uScratch
            else -> vScratch
        }
        if (scratch == null || scratch.capacity() < requiredBytes) {
            scratch = ByteBuffer.allocateDirect(requiredBytes)
            when (slot) {
                0 -> yScratch = scratch
                1 -> uScratch = scratch
                else -> vScratch = scratch
            }
        }
        scratch.clear()
        scratch.put(src)
        scratch.position(0)
        return scratch
    }

    private fun onImageAvailable(reader: ImageReader) {
        val image = try {
            reader.acquireLatestImage()
        } catch (_: Throwable) {
            null
        } ?: return

        try {
            if (eglDisplay == EGL14.EGL_NO_DISPLAY || eglSurface == EGL14.EGL_NO_SURFACE) return
            if (EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW) != eglSurface) {
                if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) return
            }

            val imgW = image.width
            val imgH = image.height
            val uvW = imgW / 2
            val uvH = imgH / 2

            val pY = image.planes[0]
            val pU = image.planes[1]
            val pV = image.planes[2]

            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)

            val yUpload = prepareUploadBuffer(pY.buffer, pY.rowStride * imgH, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texY)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, pY.rowStride)
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, imgW, imgH, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, yUpload)

            val uUpload = prepareUploadBuffer(pU.buffer, pU.rowStride * uvH, 1)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texU)
            if (pU.pixelStride == 2) {
                GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, pU.rowStride / 2)
                GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RG8, uvW, uvH, 0, GLES30.GL_RG, GLES30.GL_UNSIGNED_BYTE, uUpload)
            } else {
                GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, pU.rowStride)
                GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, uvW, uvH, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, uUpload)
            }

            val vUpload = prepareUploadBuffer(pV.buffer, pV.rowStride * uvH, 2)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texV)
            if (pV.pixelStride == 2) {
                GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, pV.rowStride / 2)
                GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RG8, uvW, uvH, 0, GLES30.GL_RG, GLES30.GL_UNSIGNED_BYTE, vUpload)
            } else {
                GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, pV.rowStride)
                GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, uvW, uvH, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, vUpload)
            }

            GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 0)

            val q = IntArray(1)
            EGL14.eglQuerySurface(eglDisplay, eglSurface, EGL14.EGL_WIDTH, q, 0)
            val vw = if (q[0] > 1) q[0] else videoWidth
            EGL14.eglQuerySurface(eglDisplay, eglSurface, EGL14.EGL_HEIGHT, q, 0)
            val vh = if (q[0] > 1) q[0] else videoHeight

            val rot = rotate180
            val doMirror = isFrontCamera && frontMirrorEnabled
            var flipX = rot
            var flipY = rot
            if (doMirror) {
                if (isPortrait) {
                    flipY = !flipY
                } else {
                    flipX = !flipX
                }
            }
            GLES30.glViewport(0, 0, vw, vh)
            GLES30.glUseProgram(program)

            GLES30.glUniform1i(uTexYLoc, 0)
            GLES30.glUniform1i(uTexULoc, 1)
            GLES30.glUniform1i(uTexVLoc, 2)
            GLES30.glUniform1f(uFlipXLoc, if (flipX) 1.0f else 0.0f)
            GLES30.glUniform1f(uFlipYLoc, if (flipY) 1.0f else 0.0f)

            GLES30.glEnableVertexAttribArray(aPosLoc)
            GLES30.glVertexAttribPointer(aPosLoc, 2, GLES30.GL_FLOAT, false, 0, vertexBuf)
            GLES30.glEnableVertexAttribArray(aTexLoc)
            GLES30.glVertexAttribPointer(aTexLoc, 2, GLES30.GL_FLOAT, false, 0, texCoordBuf)

            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

            GLES30.glDisableVertexAttribArray(aPosLoc)
            GLES30.glDisableVertexAttribArray(aTexLoc)

            val ts = if (image.timestamp > 0L) image.timestamp else SystemClock.elapsedRealtimeNanos()
            EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, ts)
            val ok = EGL14.eglSwapBuffers(eglDisplay, eglSurface)
            if (!ok) {
                Log.e(TAG, "GLProxy(Full) eglSwapBuffers failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
            } else {
                pushedFrames++
                if (pushedFrames == 1 || rot != lastLoggedRotate) {
                    lastLoggedRotate = rot
                    Log.e(TAG, "GLProxy(Full) frame #$pushedFrames pushed: ${vw}x${vh}, rotate180=$rot")
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "GLProxy(Full) onImageAvailable error", t)
        } finally {
            try { image.close() } catch (_: Throwable) {}
        }
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        return shader
    }

    private fun releaseInternal() {
        try {
            imageReader?.setOnImageAvailableListener(null, null)
            imageReader?.close()
        } catch (_: Throwable) {}
        imageReader = null
        currentProxySurface = null
        boundRealSurface = null

        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            try {
                val ids = intArrayOf(texY, texU, texV).filter { it != 0 }.toIntArray()
                if (ids.isNotEmpty()) GLES30.glDeleteTextures(ids.size, ids, 0)
                texY = 0; texU = 0; texV = 0
                if (program != 0) {
                    GLES30.glDeleteProgram(program)
                    program = 0
                }
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglSurface)
                if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
                EGL14.eglTerminate(eglDisplay)
            } catch (_: Throwable) {}
        }
        eglSurface = EGL14.EGL_NO_SURFACE
        eglContext = EGL14.EGL_NO_CONTEXT
        eglDisplay = EGL14.EGL_NO_DISPLAY
        Log.e(TAG, "GLProxy(Full) released (pushed=$pushedFrames)")
    }
}