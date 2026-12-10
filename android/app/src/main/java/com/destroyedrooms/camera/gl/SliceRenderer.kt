package com.destroyedrooms.camera.gl

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.core.content.ContextCompat
import com.destroyedrooms.camera.effect.SliceParams
import com.destroyedrooms.camera.media.VideoRecorder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.opengles.GL10

/**
 * Renders the slice effect on the GPU.
 *
 * Camera frames arrive as an external OES texture (zero-copy from the camera HAL) and are
 * remapped by a fragment shader in a single full-screen pass. While recording, the same pass
 * is drawn a second time into the video encoder's input surface, so recorded frames never
 * touch the CPU either. The GLSurfaceView only redraws when a new camera frame arrives or a
 * setting changes.
 *
 * Also acts as the CameraX [Preview.SurfaceProvider].
 */
class SliceRenderer(
    private val view: GLSurfaceView,
    /** Called on the main thread when the GL context was recreated and the camera must be re-attached. */
    private val onSurfaceTextureRecreated: () -> Unit,
) : GLSurfaceView.Renderer, Preview.SurfaceProvider {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val mainExecutor = ContextCompat.getMainExecutor(view.context)

    // Written from the UI thread, read on the GL thread.
    @Volatile private var params = SliceParams()
    @Volatile private var still: Bitmap? = null
    @Volatile private var stillDirty = false
    @Volatile private var rotationDegrees = 0
    /** Rotation still to apply after the SurfaceTexture transform matrix. */
    @Volatile private var textureRotationDegrees = 0
    @Volatile private var bufferSize: Size? = null
    @Volatile private var clearColor = floatArrayOf(0f, 0f, 0f, 1f)

    // GL thread only.
    private var oesProgram: SliceProgram? = null
    private var texProgram: SliceProgram? = null
    private var oesTexture = 0
    private var stillTexture = 0
    private var stillSize: Size? = null
    private var surfaceTexture: SurfaceTexture? = null
    private var contextGeneration = 0
    private var pendingRequest: SurfaceRequest? = null
    private var hasCameraFrame = false
    private val frameAvailable = AtomicBoolean(false)
    private var viewWidth = 0
    private var viewHeight = 0
    private val stMatrix = FloatArray(16)
    private val orientMatrix = FloatArray(16)
    private val texMatrix = FloatArray(16)
    private val identity = FloatArray(16).also { Matrix.setIdentityM(it, 0) }

    private var recorder: VideoRecorder? = null
    private var encoderSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    // ---- UI-thread API --------------------------------------------------------------------

    fun setParams(value: SliceParams) {
        params = value
        view.requestRender()
    }

    /** Shows a still image instead of the camera; null returns to the camera. */
    fun setStill(bitmap: Bitmap?) {
        still = bitmap
        stillDirty = true
        view.requestRender()
    }

    fun setClearColor(r: Float, g: Float, b: Float) {
        clearColor = floatArrayOf(r, g, b, 1f)
        view.requestRender()
    }

    /** Upright size of the live camera frames, once known. */
    fun liveFrameSize(): Size? {
        val size = bufferSize ?: return null
        return if (rotationDegrees % 180 == 0) size else Size(size.height, size.width)
    }

    fun startRecording(newRecorder: VideoRecorder) = view.queueEvent {
        try {
            encoderSurface = createEncoderSurface(newRecorder.inputSurface)
            recorder = newRecorder
        } catch (e: Exception) {
            Log.e(TAG, "Could not attach encoder surface", e)
            newRecorder.finishVideo()
        }
    }

    fun stopRecording() = view.queueEvent {
        val active = recorder ?: return@queueEvent
        recorder = null
        if (encoderSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(EGL14.eglGetCurrentDisplay(), encoderSurface)
            encoderSurface = EGL14.EGL_NO_SURFACE
        }
        active.finishVideo()
    }

    // ---- CameraX surface provider (main thread) -------------------------------------------

    override fun onSurfaceRequested(request: SurfaceRequest) {
        view.queueEvent { serveRequest(request) }
    }

    private fun serveRequest(request: SurfaceRequest) {
        val texture = surfaceTexture
        if (texture == null) {
            pendingRequest?.willNotProvideSurface()
            pendingRequest = request
            return
        }
        val resolution = request.resolution
        texture.setDefaultBufferSize(resolution.width, resolution.height)
        bufferSize = resolution
        hasCameraFrame = false
        val surface = Surface(texture)
        request.setTransformationInfoListener(mainExecutor) { info ->
            rotationDegrees = info.rotationDegrees
            // When the camera writes its orientation into the Surface, getTransformMatrix()
            // already rotates the frame upright (the activity is portrait-locked), so applying
            // rotationDegrees again would rotate twice and swap the axes.
            textureRotationDegrees = if (info.hasCameraTransform()) 0 else info.rotationDegrees
            view.requestRender()
        }
        request.provideSurface(surface, mainExecutor) { surface.release() }
    }

    // ---- GLSurfaceView.Renderer (GL thread) -----------------------------------------------

    override fun onSurfaceCreated(unused: GL10?, config: javax.microedition.khronos.egl.EGLConfig?) {
        oesProgram = SliceProgram(external = true)
        texProgram = SliceProgram(external = false)

        oesTexture = createTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        surfaceTexture?.release()
        surfaceTexture = SurfaceTexture(oesTexture).apply {
            setOnFrameAvailableListener {
                frameAvailable.set(true)
                view.requestRender()
            }
        }
        hasCameraFrame = false
        stillTexture = 0
        stillDirty = true

        contextGeneration++
        pendingRequest?.let { pendingRequest = null; serveRequest(it) }
        if (contextGeneration > 1) mainHandler.post(onSurfaceTextureRecreated)
    }

    override fun onSurfaceChanged(unused: GL10?, width: Int, height: Int) {
        viewWidth = width
        viewHeight = height
    }

    override fun onDrawFrame(unused: GL10?) {
        val color = clearColor
        GLES20.glViewport(0, 0, viewWidth, viewHeight)
        GLES20.glClearColor(color[0], color[1], color[2], color[3])
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        val currentParams = params
        val stillBitmap = still
        if (stillDirty) {
            stillDirty = false
            uploadStill(stillBitmap)
        }

        if (stillBitmap != null) {
            val size = stillSize ?: return
            drawLetterboxed(texProgram!!, GLES20.GL_TEXTURE_2D, stillTexture, identity, size, currentParams)
            return
        }

        val texture = surfaceTexture ?: return
        var newFrame = false
        if (frameAvailable.getAndSet(false)) {
            texture.updateTexImage()
            texture.getTransformMatrix(stMatrix)
            hasCameraFrame = true
            newFrame = true
        }
        val content = liveFrameSize()
        if (!hasCameraFrame || content == null) return

        orientationMatrix(textureRotationDegrees, orientMatrix)
        Matrix.multiplyMM(texMatrix, 0, stMatrix, 0, orientMatrix, 0)
        val program = oesProgram!!
        drawLetterboxed(program, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexture, texMatrix, content, currentParams)

        val activeRecorder = recorder
        if (newFrame && activeRecorder != null) {
            drawToEncoder(activeRecorder, program, texMatrix, content, currentParams)
        }
    }

    // ---- drawing helpers ------------------------------------------------------------------

    private fun drawLetterboxed(program: SliceProgram, target: Int, texture: Int, matrix: FloatArray, content: Size, p: SliceParams) {
        val contentAspect = content.width.toFloat() / content.height
        val viewAspect = viewWidth.toFloat() / viewHeight
        val (w, h) = if (viewAspect > contentAspect) {
            (viewHeight * contentAspect).toInt() to viewHeight
        } else {
            viewWidth to (viewWidth / contentAspect).toInt()
        }
        GLES20.glViewport((viewWidth - w) / 2, (viewHeight - h) / 2, w, h)
        program.draw(target, texture, matrix, p.resolve(contentAspect))
    }

    private fun drawToEncoder(rec: VideoRecorder, program: SliceProgram, matrix: FloatArray, content: Size, p: SliceParams) {
        val display = EGL14.eglGetCurrentDisplay()
        val context = EGL14.eglGetCurrentContext()
        val screenDraw = EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW)
        val screenRead = EGL14.eglGetCurrentSurface(EGL14.EGL_READ)
        if (!EGL14.eglMakeCurrent(display, encoderSurface, encoderSurface, context)) {
            Log.w(TAG, "eglMakeCurrent(encoder) failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
            return
        }
        GLES20.glViewport(0, 0, rec.size.width, rec.size.height)
        program.draw(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexture, matrix, p.resolve(content.width.toFloat() / content.height))
        EGLExt.eglPresentationTimeANDROID(display, encoderSurface, rec.nextVideoPtsNs())
        EGL14.eglSwapBuffers(display, encoderSurface)
        EGL14.eglMakeCurrent(display, screenDraw, screenRead, context)
        rec.drainVideo()
    }

    private fun createEncoderSurface(surface: Surface): EGLSurface {
        val display = EGL14.eglGetCurrentDisplay()
        val context = EGL14.eglGetCurrentContext()
        val configId = IntArray(1)
        EGL14.eglQueryContext(display, context, EGL14.EGL_CONFIG_ID, configId, 0)
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        EGL14.eglChooseConfig(display, intArrayOf(EGL14.EGL_CONFIG_ID, configId[0], EGL14.EGL_NONE), 0, configs, 0, 1, count, 0)
        val eglSurface = EGL14.eglCreateWindowSurface(display, configs[0], surface, intArrayOf(EGL14.EGL_NONE), 0)
        check(eglSurface != EGL14.EGL_NO_SURFACE) { "eglCreateWindowSurface failed: 0x${Integer.toHexString(EGL14.eglGetError())}" }
        return eglSurface
    }

    private fun uploadStill(bitmap: Bitmap?) {
        if (stillTexture != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(stillTexture), 0)
            stillTexture = 0
        }
        stillSize = null
        if (bitmap == null || bitmap.isRecycled) return
        stillTexture = createTexture(GLES20.GL_TEXTURE_2D)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        stillSize = Size(bitmap.width, bitmap.height)
    }

    private fun createTexture(target: Int): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        GLES20.glBindTexture(target, ids[0])
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return ids[0]
    }

    companion object {
        private const val TAG = "SliceRenderer"
        private const val EGL_RECORDABLE_ANDROID = 0x3142

        /** Configures [view] for this renderer: GLES 2, an encoder-compatible config, on-demand rendering. */
        fun attach(view: GLSurfaceView, onSurfaceTextureRecreated: () -> Unit): SliceRenderer {
            val renderer = SliceRenderer(view, onSurfaceTextureRecreated)
            view.setEGLContextClientVersion(2)
            view.setEGLConfigChooser(RecordableConfigChooser())
            view.preserveEGLContextOnPause = true
            view.setRenderer(renderer)
            view.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
            return renderer
        }

        /**
         * Maps upright image coordinates (origin top-left, y down) to SurfaceTexture coordinates
         * (origin bottom-left) of a camera buffer that must be rotated [degrees] clockwise to
         * be upright. Column-major, as GL expects.
         */
        private fun orientationMatrix(degrees: Int, out: FloatArray) {
            // out = (a00 * x + a01 * y + tx, a10 * x + a11 * y + ty)
            val (a00, a01, tx, a10, a11, ty) = when ((degrees % 360 + 360) % 360) {
                90 -> Affine(0f, 1f, 0f, 1f, 0f, 0f)
                180 -> Affine(-1f, 0f, 1f, 0f, 1f, 0f)
                270 -> Affine(0f, -1f, 1f, -1f, 0f, 1f)
                else -> Affine(1f, 0f, 0f, 0f, -1f, 1f)
            }
            out.fill(0f)
            out[0] = a00; out[1] = a10
            out[4] = a01; out[5] = a11
            out[10] = 1f
            out[12] = tx; out[13] = ty; out[15] = 1f
        }

        private data class Affine(val a00: Float, val a01: Float, val tx: Float, val a10: Float, val a11: Float, val ty: Float)
    }

    /** Prefers an RGBA8888 config the video encoder can render into. */
    private class RecordableConfigChooser : GLSurfaceView.EGLConfigChooser {
        override fun chooseConfig(egl: EGL10, display: javax.microedition.khronos.egl.EGLDisplay): javax.microedition.khronos.egl.EGLConfig {
            val base = intArrayOf(
                EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8, EGL10.EGL_ALPHA_SIZE, 8,
                EGL10.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            )
            val attempts = listOf(base + intArrayOf(EGL_RECORDABLE_ANDROID, 1, EGL10.EGL_NONE), base + EGL10.EGL_NONE)
            for (attribs in attempts) {
                val configs = arrayOfNulls<javax.microedition.khronos.egl.EGLConfig>(1)
                val count = IntArray(1)
                if (egl.eglChooseConfig(display, attribs, configs, 1, count) && count[0] > 0) return configs[0]!!
            }
            error("No suitable EGL config")
        }
    }
}

/** The effect shader for one texture type. */
private class SliceProgram(external: Boolean) {
    private val program: Int
    private val aPosition: Int
    private val uTexMatrix: Int
    private val uLogical: Int
    private val uTile: Int
    private val uStep: Int
    private val uStart: Int
    private val uTexture: Int

    init {
        val header = if (external) {
            "#extension GL_OES_EGL_image_external : require\n$PRECISION\nuniform samplerExternalOES uTex;\n"
        } else {
            "$PRECISION\nuniform sampler2D uTex;\n"
        }
        program = link(VERTEX, header + FRAGMENT_BODY)
        aPosition = GLES20.glGetAttribLocation(program, "aPos")
        uTexMatrix = GLES20.glGetUniformLocation(program, "uTexMatrix")
        uLogical = GLES20.glGetUniformLocation(program, "uLogical")
        uTile = GLES20.glGetUniformLocation(program, "uTile")
        uStep = GLES20.glGetUniformLocation(program, "uStep")
        uStart = GLES20.glGetUniformLocation(program, "uStart")
        uTexture = GLES20.glGetUniformLocation(program, "uTex")
    }

    fun draw(target: Int, texture: Int, texMatrix: FloatArray, slice: com.destroyedrooms.camera.effect.ResolvedSlice) {
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(target, texture)
        GLES20.glUniform1i(uTexture, 0)
        GLES20.glUniformMatrix4fv(uTexMatrix, 1, false, texMatrix, 0)
        GLES20.glUniform2f(uLogical, slice.logicalWidth, slice.logicalHeight)
        GLES20.glUniform1f(uTile, slice.tile)
        GLES20.glUniform1f(uStep, slice.step)
        GLES20.glUniform2f(uStart, slice.startX, slice.startY)
        GLES20.glEnableVertexAttribArray(aPosition)
        GLES20.glVertexAttribPointer(aPosition, 2, GLES20.GL_FLOAT, false, 0, QUAD)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPosition)
    }

    companion object {
        private val QUAD = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).position(0)
        }

        private const val PRECISION = """
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif"""

        private const val VERTEX = """
attribute vec2 aPos;
varying vec2 vUv;
void main() {
    vUv = vec2(aPos.x * 0.5 + 0.5, 0.5 - aPos.y * 0.5); // origin top-left
    gl_Position = vec4(aPos, 0.0, 1.0);
}"""

        // Same formula as SliceBitmapEffect.axisMap.
        private const val FRAGMENT_BODY = """
uniform mat4 uTexMatrix;
uniform vec2 uLogical;
uniform float uTile;
uniform float uStep;
uniform vec2 uStart;
varying vec2 vUv;

float remap(float p, float size, float start) {
    float c = floor(p / uTile);
    return mod(start + c * uStep + (p - c * uTile), size);
}

void main() {
    vec2 p = vUv * uLogical;
    vec2 q = vec2(remap(p.x, uLogical.x, uStart.x), remap(p.y, uLogical.y, uStart.y)) / uLogical;
    gl_FragColor = texture2D(uTex, (uTexMatrix * vec4(q, 0.0, 1.0)).xy);
}"""

        private fun compile(type: Int, source: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) {
                val log = GLES20.glGetShaderInfoLog(shader)
                GLES20.glDeleteShader(shader)
                error("Shader compile failed: $log")
            }
            return shader
        }

        private fun link(vertex: String, fragment: String): Int {
            val program = GLES20.glCreateProgram()
            GLES20.glAttachShader(program, compile(GLES20.GL_VERTEX_SHADER, vertex))
            GLES20.glAttachShader(program, compile(GLES20.GL_FRAGMENT_SHADER, fragment))
            GLES20.glLinkProgram(program)
            val status = IntArray(1)
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
            check(status[0] != 0) { "Program link failed: ${GLES20.glGetProgramInfoLog(program)}" }
            return program
        }
    }
}
