package com.bibicam.app.processing

import android.content.Context
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.AttributeSet
import android.util.Log
import android.view.TextureView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * View preview berbasis TextureView + OpenGL ES 3.0 (EGL14) untuk:
 * - Merender preview Camera2 langsung di GPU (30-60 fps).
 * - Menghitung Focus Peaking proporsional (~1.15 dp di layar) via shader GPU tanpa loop Bitmap CPU.
 * - Melewati shader peaking 100% saat OFF atau opacity == 0.
 * - Menjaga clipping rapi di dalam area viewfinder Compose (tidak pernah menimpa menu).
 * - Mengelola siklus hidup SurfaceTexture kamera secara aman agar bebas layar hitam & "surface was abandoned".
 */
class FocusPeakingGlView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : TextureView(context, attrs), TextureView.SurfaceTextureListener {

    interface GlSurfaceCallback {
        fun onCameraSurfaceReady(surfaceTexture: SurfaceTexture, viewWidth: Int, viewHeight: Int)
        fun onCameraSurfaceSizeChanged(viewWidth: Int, viewHeight: Int)
        fun onCameraSurfaceDestroyed()
    }

    var surfaceCallback: GlSurfaceCallback? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var glThread: HandlerThread? = null
    private var glHandler: Handler? = null

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var outputSurfaceTexture: SurfaceTexture? = null

    private var cameraOesTexId = 0
    private var cameraInputSurfaceTexture: SurfaceTexture? = null
    @Volatile
    private var cameraSurfaceReleased = true
    @Volatile
    private var isDestroyed = false

    private var gainMapTexId = 0
    private var hasValidGainMap = false
    @Volatile
    private var pendingGainGrid: GainMapGrid? = null
    @Volatile
    private var pendingGainClear = false

    // Shader programs
    private var passthroughProg = 0
    private var edgeProg = 0
    private var temporalProg = 0
    private var compositeProg = 0
    private var bokehProg = 0

    // Uniform locations (passthrough)
    private var ptCamTexLoc = -1
    private var ptGainTexLoc = -1
    private var ptApplyGainLoc = -1
    private var ptCamUvMatLoc = -1

    // Uniform locations (edge)
    private var edCamTexLoc = -1
    private var edCamUvMatLoc = -1
    private var edSampleStepLoc = -1
    private var edLowLoc = -1
    private var edHighLoc = -1
    private var edIsoLoc = -1

    // Uniform locations (temporal)
    private var tmCurrEdgeLoc = -1
    private var tmPrevPeakLoc = -1
    private var tmStepLoc = -1
    private var tmResetLoc = -1

    // Uniform locations (composite)
    private var cpCamTexLoc = -1
    private var cpGainTexLoc = -1
    private var cpPeakTexLoc = -1
    private var cpApplyGainLoc = -1
    private var cpCamUvMatLoc = -1
    private var cpPeakColorLoc = -1
    private var cpPeakOpacityLoc = -1

    // Uniform locations (bokeh + optional peaking)
    private var bkCamTexLoc = -1
    private var bkGainTexLoc = -1
    private var bkPeakTexLoc = -1
    private var bkApplyGainLoc = -1
    private var bkCamUvMatLoc = -1
    private var bkPeakColorLoc = -1
    private var bkPeakOpacityLoc = -1
    private var bkStyleLoc = -1
    private var bkIntensityLoc = -1
    private var bkRadiusLoc = -1
    private var bkCenterLoc = -1
    private var bkAspectLoc = -1
    private var bkTexelStepLoc = -1

    // Offscreen FBOs (Edge + 2 Ping-Pong Temporal)
    private var fboWidth = 0
    private var fboHeight = 0
    private var edgeFbo = 0
    private var edgeTex = 0
    private val peakFbos = IntArray(2)
    private val peakTexs = IntArray(2)
    private var peakPingIdx = 0
    private var resetHistory = true

    // Viewport & transform state
    @Volatile
    private var viewW = 1
    @Volatile
    private var viewH = 1
    @Volatile
    private var previewBufW = 1280
    @Volatile
    private var previewBufH = 960
    @Volatile
    private var displayRotDeg = 0

    // Live peaking parameters (thread-safe)
    @Volatile
    private var peakingEnabled = false
    @Volatile
    private var peakingOpacity = 0f
    @Volatile
    private var peakingColorR = 1.0f
    @Volatile
    private var peakingColorG = 0.16f
    @Volatile
    private var peakingColorB = 0.16f
    @Volatile
    private var peakingLevel = 1 // 0=Rendah, 1=Sedang, 2=Tinggi
    @Volatile
    private var currentIso = 100f
    @Volatile
    private var flatFieldEnabled = true
    @Volatile
    private var framePending = false
    @Volatile
    private var hasReceivedCameraFrame = false

    // Live optical bokeh parameters (thread-safe)
    @Volatile
    private var bokehStyleId = 0
    @Volatile
    private var bokehIntensity = 0.65f
    @Volatile
    private var bokehFocusRadius = 0.28f
    @Volatile
    private var bokehFocusX = 0.5f
    @Volatile
    private var bokehFocusY = 0.5f

    private val stMatrix = FloatArray(16)
    private val cropMatrix = FloatArray(16)
    private val camUvMatrix = FloatArray(16)
    private val density = context.resources.displayMetrics.density.coerceAtLeast(1f)

    private val quadBuffer: FloatBuffer = ByteBuffer.allocateDirect(QUAD_VERTICES.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(QUAD_VERTICES)
            position(0)
        }

    init {
        isOpaque = true
        surfaceTextureListener = this
    }

    val isCameraSurfaceReady: Boolean
        get() {
            val st = cameraInputSurfaceTexture ?: return false
            return !cameraSurfaceReleased && !st.isReleased
        }

    fun getCameraInputSurfaceTexture(): SurfaceTexture? {
        return if (isCameraSurfaceReady) cameraInputSurfaceTexture else null
    }

    fun updatePeakingParams(
        enabled: Boolean,
        opacity: Float,
        colorArgb: Int,
        level: Int
    ) {
        val wasActive = peakingEnabled && peakingOpacity > 0.005f
        peakingEnabled = enabled
        peakingOpacity = opacity.coerceIn(0f, 1f)
        peakingColorR = Color.red(colorArgb) / 255f
        peakingColorG = Color.green(colorArgb) / 255f
        peakingColorB = Color.blue(colorArgb) / 255f
        peakingLevel = level.coerceIn(0, 2)
        val nowActive = peakingEnabled && peakingOpacity > 0.005f
        if (nowActive && !wasActive) {
            resetHistory = true
        }
        requestRenderFrame()
    }

    fun updateBokehParams(config: BokehConfig) {
        bokehStyleId = config.style.id
        bokehIntensity = config.intensity.coerceIn(0f, 1f)
        bokehFocusRadius = config.focusRadius.coerceIn(0.12f, 0.55f)
        bokehFocusX = config.focusX.coerceIn(0f, 1f)
        bokehFocusY = config.focusY.coerceIn(0f, 1f)
        requestRenderFrame()
    }

    fun updateIso(iso: Int) {
        val safeIso = iso.coerceIn(50, 12800).toFloat()
        currentIso = currentIso * 0.80f + safeIso * 0.20f
    }

    fun updatePreviewGeometry(bufferWidth: Int, bufferHeight: Int, displayRotationDegrees: Int) {
        val changed = previewBufW != bufferWidth || previewBufH != bufferHeight || displayRotDeg != displayRotationDegrees
        previewBufW = bufferWidth.coerceAtLeast(1)
        previewBufH = bufferHeight.coerceAtLeast(1)
        displayRotDeg = ((displayRotationDegrees % 360) + 360) % 360
        if (changed) {
            resetHistory = true
            requestRenderFrame()
        }
    }

    fun setFlatFieldEnabled(enabled: Boolean) {
        flatFieldEnabled = enabled
        requestRenderFrame()
    }

    fun setFlatFieldProfile(profile: FlatFieldProfile?) {
        if (profile == null) {
            pendingGainGrid = null
            pendingGainClear = true
            requestRenderFrame()
            return
        }
        val gw = profile.gridWidth
        val gh = profile.gridHeight
        val count = gw * gh
        if (count <= 0 || profile.gainR.size < count) return
        val packed = FloatArray(count * 3)
        for (i in 0 until count) {
            val gVal = (profile.gainGr[i] + profile.gainGb[i]) * 0.5f
            val base = i * 3
            packed[base] = profile.gainR[i]
            packed[base + 1] = gVal
            packed[base + 2] = profile.gainB[i]
        }
        pendingGainGrid = GainMapGrid(gw, gh, packed, isIdentity = false)
        pendingGainClear = false
        requestRenderFrame()
    }

    fun requestRenderFrame() {
        val handler = glHandler ?: return
        if (isDestroyed || !hasReceivedCameraFrame) return
        handler.post { drawFrameInternal(consumeNewFrame = false) }
    }

    // === TextureView.SurfaceTextureListener ===

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        viewW = width.coerceAtLeast(1)
        viewH = height.coerceAtLeast(1)
        outputSurfaceTexture = surface
        isDestroyed = false
        startGlThreadAndInit(surface, viewW, viewH)
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        viewW = width.coerceAtLeast(1)
        viewH = height.coerceAtLeast(1)
        resetHistory = true
        glHandler?.post {
            if (isDestroyed || eglDisplay == EGL14.EGL_NO_DISPLAY) return@post
            ensurePeakingFbos(viewW, viewH)
            drawFrameInternal(consumeNewFrame = false)
        }
        surfaceCallback?.onCameraSurfaceSizeChanged(viewW, viewH)
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        isDestroyed = true
        // Wajib tutup Camera2 terlebih dahulu SEBELUM SurfaceTexture kamera dilepas (anti "surface was abandoned")
        surfaceCallback?.onCameraSurfaceDestroyed()
        releaseGlSynchronously()
        outputSurfaceTexture = null
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit

    // === EGL14 & GL Thread ===

    private fun startGlThreadAndInit(outputSt: SurfaceTexture, w: Int, h: Int) {
        stopGlThreadOnly()
        val thread = HandlerThread("BibiCamGlThread").also { it.start() }
        glThread = thread
        val handler = Handler(thread.looper)
        glHandler = handler
        handler.post {
            if (!initEgl(outputSt)) {
                Log.e(TAG, "Gagal menginisialisasi EGL14 untuk preview GPU.")
                releaseEglOnGlThread()
                return@post
            }
            if (!initGlResources(w, h)) {
                Log.e(TAG, "Gagal mengompilasi shader Focus Peaking OpenGL ES 3.0.")
                releaseEglOnGlThread()
                return@post
            }
            val inputSt = cameraInputSurfaceTexture ?: return@post
            mainHandler.post {
                if (!isDestroyed && !cameraSurfaceReleased && !inputSt.isReleased) {
                    surfaceCallback?.onCameraSurfaceReady(inputSt, viewW, viewH)
                }
            }
        }
    }

    private fun releaseGlSynchronously() {
        val handler = glHandler
        if (handler != null) {
            val latch = CountDownLatch(1)
            handler.post {
                try {
                    releaseEglOnGlThread()
                } finally {
                    latch.countDown()
                }
            }
            runCatching { latch.await(800, TimeUnit.MILLISECONDS) }
        }
        stopGlThreadOnly()
    }

    private fun stopGlThreadOnly() {
        val t = glThread
        glThread = null
        glHandler = null
        if (t != null) {
            t.quitSafely()
            runCatching { t.join(400) }
        }
    }

    private fun initEgl(outputSt: SurfaceTexture): Boolean {
        eglDisplay = EGL14.EGL_NO_DISPLAY
        eglContext = EGL14.EGL_NO_CONTEXT
        eglSurface = EGL14.EGL_NO_SURFACE

        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (display == EGL14.EGL_NO_DISPLAY) return false
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) return false
        eglDisplay = display

        val es3Attribs = intArrayOf(
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_DEPTH_SIZE, 0,
            EGL14.EGL_STENCIL_SIZE, 0,
            EGL14.EGL_NONE
        )
        val es2Attribs = intArrayOf(
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_DEPTH_SIZE, 0,
            EGL14.EGL_STENCIL_SIZE, 0,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        val chosen = (EGL14.eglChooseConfig(display, es3Attribs, 0, configs, 0, 1, numConfigs, 0) && numConfigs[0] > 0) ||
            (EGL14.eglChooseConfig(display, es2Attribs, 0, configs, 0, 1, numConfigs, 0) && numConfigs[0] > 0)
        if (!chosen) {
            return false
        }
        val config = configs[0] ?: return false

        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
        val ctx = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
        if (ctx == null || ctx == EGL14.EGL_NO_CONTEXT) return false
        eglContext = ctx

        val surfAttribs = intArrayOf(EGL14.EGL_NONE)
        val surf = EGL14.eglCreateWindowSurface(display, config, outputSt, surfAttribs, 0)
        if (surf == null || surf == EGL14.EGL_NO_SURFACE) return false
        eglSurface = surf

        return EGL14.eglMakeCurrent(display, surf, surf, ctx)
    }

    private fun initGlResources(w: Int, h: Int): Boolean {
        passthroughProg = PreviewGlRenderer.linkProgram(
            PreviewGlRenderer.FULLSCREEN_VERTEX_SHADER,
            PreviewGlRenderer.FRAGMENT_SHADER_PASSTHROUGH
        )
        edgeProg = PreviewGlRenderer.linkProgram(
            PreviewGlRenderer.FULLSCREEN_VERTEX_SHADER,
            PreviewGlRenderer.FRAGMENT_SHADER_PEAKING_EDGE
        )
        temporalProg = PreviewGlRenderer.linkProgram(
            PreviewGlRenderer.FULLSCREEN_VERTEX_SHADER,
            PreviewGlRenderer.FRAGMENT_SHADER_PEAKING_TEMPORAL
        )
        compositeProg = PreviewGlRenderer.linkProgram(
            PreviewGlRenderer.FULLSCREEN_VERTEX_SHADER,
            PreviewGlRenderer.FRAGMENT_SHADER_COMPOSITE
        )
        bokehProg = PreviewGlRenderer.linkProgram(
            PreviewGlRenderer.FULLSCREEN_VERTEX_SHADER,
            PreviewGlRenderer.FRAGMENT_SHADER_BOKEH
        )
        if (passthroughProg == 0 || edgeProg == 0 || temporalProg == 0 || compositeProg == 0) {
            return false
        }

        // Uniform lookup sekali saja (nol overhead per frame)
        ptCamTexLoc = GLES30.glGetUniformLocation(passthroughProg, "uCameraTex")
        ptGainTexLoc = GLES30.glGetUniformLocation(passthroughProg, "uGainMapTex")
        ptApplyGainLoc = GLES30.glGetUniformLocation(passthroughProg, "uApplyGain")
        ptCamUvMatLoc = GLES30.glGetUniformLocation(passthroughProg, "uCamUvMatrix")

        edCamTexLoc = GLES30.glGetUniformLocation(edgeProg, "uCameraTex")
        edCamUvMatLoc = GLES30.glGetUniformLocation(edgeProg, "uCamUvMatrix")
        edSampleStepLoc = GLES30.glGetUniformLocation(edgeProg, "uSampleStep")
        edLowLoc = GLES30.glGetUniformLocation(edgeProg, "uEdgeLow")
        edHighLoc = GLES30.glGetUniformLocation(edgeProg, "uEdgeHigh")
        edIsoLoc = GLES30.glGetUniformLocation(edgeProg, "uIsoValue")

        tmCurrEdgeLoc = GLES30.glGetUniformLocation(temporalProg, "uCurrEdgeTex")
        tmPrevPeakLoc = GLES30.glGetUniformLocation(temporalProg, "uPrevPeakingTex")
        tmStepLoc = GLES30.glGetUniformLocation(temporalProg, "uSampleStep")
        tmResetLoc = GLES30.glGetUniformLocation(temporalProg, "uResetHistory")

        cpCamTexLoc = GLES30.glGetUniformLocation(compositeProg, "uCameraTex")
        cpGainTexLoc = GLES30.glGetUniformLocation(compositeProg, "uGainMapTex")
        cpPeakTexLoc = GLES30.glGetUniformLocation(compositeProg, "uPeakingTex")
        cpApplyGainLoc = GLES30.glGetUniformLocation(compositeProg, "uApplyGain")
        cpCamUvMatLoc = GLES30.glGetUniformLocation(compositeProg, "uCamUvMatrix")
        cpPeakColorLoc = GLES30.glGetUniformLocation(compositeProg, "uPeakingColor")
        cpPeakOpacityLoc = GLES30.glGetUniformLocation(compositeProg, "uPeakingOpacity")

        if (bokehProg != 0) {
            bkCamTexLoc = GLES30.glGetUniformLocation(bokehProg, "uCameraTex")
            bkGainTexLoc = GLES30.glGetUniformLocation(bokehProg, "uGainMapTex")
            bkPeakTexLoc = GLES30.glGetUniformLocation(bokehProg, "uPeakingTex")
            bkApplyGainLoc = GLES30.glGetUniformLocation(bokehProg, "uApplyGain")
            bkCamUvMatLoc = GLES30.glGetUniformLocation(bokehProg, "uCamUvMatrix")
            bkPeakColorLoc = GLES30.glGetUniformLocation(bokehProg, "uPeakingColor")
            bkPeakOpacityLoc = GLES30.glGetUniformLocation(bokehProg, "uPeakingOpacity")
            bkStyleLoc = GLES30.glGetUniformLocation(bokehProg, "uBokehStyle")
            bkIntensityLoc = GLES30.glGetUniformLocation(bokehProg, "uBokehIntensity")
            bkRadiusLoc = GLES30.glGetUniformLocation(bokehProg, "uBokehRadius")
            bkCenterLoc = GLES30.glGetUniformLocation(bokehProg, "uBokehCenter")
            bkAspectLoc = GLES30.glGetUniformLocation(bokehProg, "uViewAspect")
            bkTexelStepLoc = GLES30.glGetUniformLocation(bokehProg, "uBokehTexelStep")
        }

        // OES texture untuk input frame Camera2
        val texArr = IntArray(2)
        GLES30.glGenTextures(2, texArr, 0)
        cameraOesTexId = texArr[0]
        gainMapTexId = texArr[1]

        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraOesTexId)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        // GainMap float texture default
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, gainMapTexId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        hasReceivedCameraFrame = false
        cameraSurfaceReleased = false
        cameraInputSurfaceTexture = SurfaceTexture(cameraOesTexId).apply {
            setOnFrameAvailableListener({
                framePending = true
                glHandler?.post { drawFrameInternal(consumeNewFrame = true) }
            }, glHandler)
        }

        Matrix.setIdentityM(stMatrix, 0)
        ensurePeakingFbos(w, h)
        return true
    }

    private fun ensurePeakingFbos(w: Int, h: Int) {
        // Batasi sisi terpanjang FBO peaking ke 1080px demi 60fps konsisten namun tetap sangat tajam
        val maxSide = maxOf(w, h).coerceAtLeast(1)
        val scale = if (maxSide > 1080) 1080f / maxSide.toFloat() else 1f
        val targetW = (w * scale).roundToInt().coerceAtLeast(64)
        val targetH = (h * scale).roundToInt().coerceAtLeast(64)
        if (edgeFbo != 0 && fboWidth == targetW && fboHeight == targetH) return

        deletePeakingFbos()
        fboWidth = targetW
        fboHeight = targetH

        val fbos = IntArray(3)
        val texs = IntArray(3)
        GLES30.glGenFramebuffers(3, fbos, 0)
        GLES30.glGenTextures(3, texs, 0)

        for (i in 0 until 3) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texs[i])
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
                fboWidth, fboHeight, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
            )
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbos[i])
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D, texs[i], 0
            )
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        edgeFbo = fbos[0]
        edgeTex = texs[0]
        peakFbos[0] = fbos[1]
        peakTexs[0] = texs[1]
        peakFbos[1] = fbos[2]
        peakTexs[1] = texs[2]
        resetHistory = true
    }

    private fun deletePeakingFbos() {
        if (edgeFbo != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(edgeFbo), 0)
            edgeFbo = 0
        }
        if (edgeTex != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(edgeTex), 0)
            edgeTex = 0
        }
        if (peakFbos[0] != 0 || peakFbos[1] != 0) {
            GLES30.glDeleteFramebuffers(2, peakFbos, 0)
            peakFbos[0] = 0
            peakFbos[1] = 0
        }
        if (peakTexs[0] != 0 || peakTexs[1] != 0) {
            GLES30.glDeleteTextures(2, peakTexs, 0)
            peakTexs[0] = 0
            peakTexs[1] = 0
        }
    }

    private fun updateCameraUvMatrix() {
        val vw = viewW.toFloat().coerceAtLeast(1f)
        val vh = viewH.toFloat().coerceAtLeast(1f)
        val bw = previewBufW.toFloat().coerceAtLeast(1f)
        val bh = previewBufH.toFloat().coerceAtLeast(1f)

        val isRot90or270 = displayRotDeg == 90 || displayRotDeg == 270
        val visualBufW = if (isRot90or270) bw else bh
        val visualBufH = if (isRot90or270) bh else bw
        val bufRatio = visualBufW / visualBufH
        val viewRatio = vw / vh

        val scaleX: Float
        val scaleY: Float
        if (bufRatio > viewRatio) {
            scaleX = viewRatio / bufRatio
            scaleY = 1f
        } else {
            scaleX = 1f
            scaleY = bufRatio / viewRatio
        }

        val uvRot = when (displayRotDeg) {
            90 -> -90f
            180 -> 180f
            270 -> 90f
            else -> 0f
        }

        Matrix.setIdentityM(cropMatrix, 0)
        Matrix.translateM(cropMatrix, 0, 0.5f, 0.5f, 0f)
        if (uvRot != 0f) {
            Matrix.rotateM(cropMatrix, 0, uvRot, 0f, 0f, 1f)
        }
        Matrix.scaleM(cropMatrix, 0, scaleX, scaleY, 1f)
        Matrix.translateM(cropMatrix, 0, -0.5f, -0.5f, 0f)

        Matrix.multiplyMM(camUvMatrix, 0, stMatrix, 0, cropMatrix, 0)
    }

    private fun drawFrameInternal(consumeNewFrame: Boolean) {
        if (isDestroyed || eglDisplay == EGL14.EGL_NO_DISPLAY || eglSurface == EGL14.EGL_NO_SURFACE) return
        val inputSt = cameraInputSurfaceTexture ?: return
        if (cameraSurfaceReleased || inputSt.isReleased) return

        if (consumeNewFrame || framePending) {
            framePending = false
            try {
                inputSt.updateTexImage()
                inputSt.getTransformMatrix(stMatrix)
                hasReceivedCameraFrame = true
            } catch (_: Exception) {
                return
            }
        }
        if (!hasReceivedCameraFrame) return

        // Upload Flat Field GainMap bila ada pembaruan (tidak mengganggu shader peaking)
        if (pendingGainClear) {
            pendingGainClear = false
            hasValidGainMap = false
        }
        pendingGainGrid?.let { grid ->
            pendingGainGrid = null
            hasValidGainMap = PreviewGlRenderer.uploadGainMapFloat(gainMapTexId, grid)
        }

        updateCameraUvMatrix()

        val applyGainInt = if (flatFieldEnabled && hasValidGainMap) 1 else 0
        val runPeaking = peakingEnabled && peakingOpacity > 0.005f && edgeFbo != 0
        val runBokeh = bokehStyleId > 0 && bokehIntensity > 0.01f && bokehProg != 0

        if (!runPeaking && !runBokeh) {
            // Saat OFF: lewati shader peaking & bokeh (1 pass passthrough saja)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glViewport(0, 0, viewW, viewH)
            GLES30.glUseProgram(passthroughProg)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraOesTexId)
            GLES30.glUniform1i(ptCamTexLoc, 0)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, gainMapTexId)
            GLES30.glUniform1i(ptGainTexLoc, 1)

            GLES30.glUniform1i(ptApplyGainLoc, applyGainInt)
            GLES30.glUniformMatrix4fv(ptCamUvMatLoc, 1, false, camUvMatrix, 0)
            drawQuad()
        } else if (!runPeaking && runBokeh) {
            // Bokeh optik real-time tanpa overhead shader focus peaking
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glViewport(0, 0, viewW, viewH)
            GLES30.glUseProgram(bokehProg)

            bindBokehUniforms(applyGainInt, peakTexId = peakTexs[0], effectivePeakingOpacity = 0f)
            drawQuad()
        } else {
            // Garis proporsional konsisten ~1.15 dp di layar pada semua resolusi preview & ukuran layar
            val lineWidthPx = (1.15f * density).coerceIn(1.5f, 4.5f)
            val stepX = lineWidthPx / viewW.toFloat().coerceAtLeast(1f)
            val stepY = lineWidthPx / viewH.toFloat().coerceAtLeast(1f)

            val edgeLow: Float
            val edgeHigh: Float
            when (peakingLevel) {
                0 -> { // Rendah
                    edgeLow = 0.22f
                    edgeHigh = 0.44f
                }
                2 -> { // Tinggi
                    edgeLow = 0.085f
                    edgeHigh = 0.22f
                }
                else -> { // Sedang (default)
                    edgeLow = 0.14f
                    edgeHigh = 0.32f
                }
            }

            // Pass 1: Deteksi tepi Sobel + pre-blur + sharpness + threshold adaptif ISO
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, edgeFbo)
            GLES30.glViewport(0, 0, fboWidth, fboHeight)
            GLES30.glUseProgram(edgeProg)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraOesTexId)
            GLES30.glUniform1i(edCamTexLoc, 0)
            GLES30.glUniformMatrix4fv(edCamUvMatLoc, 1, false, camUvMatrix, 0)
            GLES30.glUniform2f(edSampleStepLoc, stepX, stepY)
            GLES30.glUniform1f(edLowLoc, edgeLow)
            GLES30.glUniform1f(edHighLoc, edgeHigh)
            GLES30.glUniform1f(edIsoLoc, currentIso)
            drawQuad()

            // Pass 2: Penipisan ridge halus + tekan tepi terisolasi + stabilisasi temporal ping-pong
            val prevIdx = peakPingIdx
            val nextIdx = 1 - peakPingIdx
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, peakFbos[nextIdx])
            GLES30.glViewport(0, 0, fboWidth, fboHeight)
            GLES30.glUseProgram(temporalProg)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, edgeTex)
            GLES30.glUniform1i(tmCurrEdgeLoc, 0)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, peakTexs[prevIdx])
            GLES30.glUniform1i(tmPrevPeakLoc, 1)

            GLES30.glUniform2f(tmStepLoc, stepX, stepY)
            GLES30.glUniform1i(tmResetLoc, if (resetHistory) 1 else 0)
            drawQuad()

            peakPingIdx = nextIdx
            resetHistory = false

            // Pass 3: Komposisi frame penuh + Flat Field + (opsional Bokeh) + overlay Focus Peaking halus
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glViewport(0, 0, viewW, viewH)
            if (runBokeh) {
                GLES30.glUseProgram(bokehProg)
                bindBokehUniforms(applyGainInt, peakTexId = peakTexs[nextIdx], effectivePeakingOpacity = peakingOpacity)
            } else {
                GLES30.glUseProgram(compositeProg)

                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraOesTexId)
                GLES30.glUniform1i(cpCamTexLoc, 0)

                GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, gainMapTexId)
                GLES30.glUniform1i(cpGainTexLoc, 1)

                GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, peakTexs[nextIdx])
                GLES30.glUniform1i(cpPeakTexLoc, 2)

                GLES30.glUniform1i(cpApplyGainLoc, applyGainInt)
                GLES30.glUniformMatrix4fv(cpCamUvMatLoc, 1, false, camUvMatrix, 0)
                GLES30.glUniform3f(cpPeakColorLoc, peakingColorR, peakingColorG, peakingColorB)
                GLES30.glUniform1f(cpPeakOpacityLoc, peakingOpacity)
            }
            drawQuad()
        }

        EGL14.eglSwapBuffers(eglDisplay, eglSurface)
    }

    private fun bindBokehUniforms(applyGainInt: Int, peakTexId: Int, effectivePeakingOpacity: Float) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraOesTexId)
        GLES30.glUniform1i(bkCamTexLoc, 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, gainMapTexId)
        GLES30.glUniform1i(bkGainTexLoc, 1)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, peakTexId)
        GLES30.glUniform1i(bkPeakTexLoc, 2)

        GLES30.glUniform1i(bkApplyGainLoc, applyGainInt)
        GLES30.glUniformMatrix4fv(bkCamUvMatLoc, 1, false, camUvMatrix, 0)
        GLES30.glUniform3f(bkPeakColorLoc, peakingColorR, peakingColorG, peakingColorB)
        GLES30.glUniform1f(bkPeakOpacityLoc, effectivePeakingOpacity)

        val vw = viewW.toFloat().coerceAtLeast(1f)
        val vh = viewH.toFloat().coerceAtLeast(1f)
        val aspect = vw / vh
        val baseRadiusUv = (minOf(vw, vh) * 0.022f).coerceIn(8f, 36f)
        GLES30.glUniform1i(bkStyleLoc, bokehStyleId)
        GLES30.glUniform1f(bkIntensityLoc, bokehIntensity)
        GLES30.glUniform1f(bkRadiusLoc, bokehFocusRadius)
        // Konversi Y dari koordinat touch (0=atas) ke UV OpenGL (0=bawah)
        GLES30.glUniform2f(bkCenterLoc, bokehFocusX, 1f - bokehFocusY)
        GLES30.glUniform1f(bkAspectLoc, aspect)
        GLES30.glUniform2f(bkTexelStepLoc, baseRadiusUv / vw, baseRadiusUv / vh)
    }

    private fun drawQuad() {
        quadBuffer.position(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, quadBuffer)
        GLES30.glEnableVertexAttribArray(0)
        quadBuffer.position(2)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, quadBuffer)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
    }

    private fun releaseEglOnGlThread() {
        cameraSurfaceReleased = true
        hasReceivedCameraFrame = false
        runCatching {
            cameraInputSurfaceTexture?.setOnFrameAvailableListener(null)
            cameraInputSurfaceTexture?.release()
        }
        cameraInputSurfaceTexture = null

        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            deletePeakingFbos()
            if (passthroughProg != 0) {
                GLES30.glDeleteProgram(passthroughProg)
                passthroughProg = 0
            }
            if (edgeProg != 0) {
                GLES30.glDeleteProgram(edgeProg)
                edgeProg = 0
            }
            if (temporalProg != 0) {
                GLES30.glDeleteProgram(temporalProg)
                temporalProg = 0
            }
            if (compositeProg != 0) {
                GLES30.glDeleteProgram(compositeProg)
                compositeProg = 0
            }
            if (bokehProg != 0) {
                GLES30.glDeleteProgram(bokehProg)
                bokehProg = 0
            }
            if (cameraOesTexId != 0) {
                GLES30.glDeleteTextures(1, intArrayOf(cameraOesTexId), 0)
                cameraOesTexId = 0
            }
            if (gainMapTexId != 0) {
                GLES30.glDeleteTextures(1, intArrayOf(gainMapTexId), 0)
                gainMapTexId = 0
            }
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (eglSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(eglDisplay, eglSurface)
                eglSurface = EGL14.EGL_NO_SURFACE
            }
            if (eglContext != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglDestroyContext(eglDisplay, eglContext)
                eglContext = EGL14.EGL_NO_CONTEXT
            }
            // Jangan panggil eglTerminate() pada EGL_DEFAULT_DISPLAY yang dipakai bersama HWUI/RenderThread.
            EGL14.eglReleaseThread()
            eglDisplay = EGL14.EGL_NO_DISPLAY
        }
    }

    companion object {
        private const val TAG = "FocusPeakingGlView"
        private const val EGL_OPENGL_ES3_BIT = 0x0040

        // Interleaved (x, y, u, v) untuk full-screen quad
        private val QUAD_VERTICES = floatArrayOf(
            -1f, -1f, 0f, 0f,
             1f, -1f, 1f, 0f,
            -1f,  1f, 0f, 1f,
             1f,  1f, 1f, 1f
        )
    }
}
