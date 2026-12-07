package com.destroyedrooms.camera.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Binds CameraX Preview (into the GL renderer) and ImageCapture, all 16:9. */
class CameraController(private val context: Context) {
    private var provider: ProcessCameraProvider? = null
    private var preview: Preview? = null
    private var imageCapture: ImageCapture? = null
    private val captureExecutor = Executors.newSingleThreadExecutor()

    suspend fun bind(owner: LifecycleOwner, lensFacing: Int, surfaceProvider: Preview.SurfaceProvider) {
        val cameraProvider = provider ?: ProcessCameraProvider.awaitInstance(context).also { provider = it }
        val facing = if (cameraProvider.hasCamera(selector(lensFacing))) lensFacing else otherLens(lensFacing)

        val newPreview = Preview.Builder()
            .setResolutionSelector(resolution(Size(1920, 1080)))
            .build()
        val newCapture = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setResolutionSelector(resolution(Size(MAX_STILL_EDGE, MAX_STILL_EDGE * 9 / 16)))
            .build()

        cameraProvider.unbindAll()
        newPreview.setSurfaceProvider(ContextCompat.getMainExecutor(context), surfaceProvider)
        cameraProvider.bindToLifecycle(owner, selector(facing), newPreview, newCapture)
        preview = newPreview
        imageCapture = newCapture
    }

    /** Requests a fresh surface, e.g. after the GL context was recreated. */
    fun refreshSurface(surfaceProvider: Preview.SurfaceProvider) {
        preview?.setSurfaceProvider(ContextCompat.getMainExecutor(context), surfaceProvider)
    }

    fun unbind() {
        provider?.unbindAll()
        preview = null
        imageCapture = null
    }

    suspend fun hasBothLenses(): Boolean {
        val cameraProvider = provider ?: ProcessCameraProvider.awaitInstance(context).also { provider = it }
        return cameraProvider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) &&
            cameraProvider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)
    }

    /** Captures an upright still, decoded off the main thread. */
    suspend fun takePhoto(): Bitmap {
        val capture = imageCapture ?: error("Camera is not running")
        return suspendCancellableCoroutine { continuation ->
            capture.takePicture(captureExecutor, object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val result = runCatching { image.use { upright(it) } }
                    result.onSuccess { continuation.resume(it) }
                    result.onFailure { continuation.resumeWithException(it) }
                }

                override fun onError(exception: ImageCaptureException) {
                    continuation.resumeWithException(exception)
                }
            })
        }
    }

    private fun upright(image: ImageProxy): Bitmap {
        val bitmap = image.toBitmap()
        val rotation = image.imageInfo.rotationDegrees
        val longEdge = maxOf(bitmap.width, bitmap.height)
        val scale = minOf(1f, MAX_STILL_EDGE.toFloat() / longEdge)
        if (rotation == 0 && scale == 1f) return bitmap
        val matrix = Matrix().apply {
            postRotate(rotation.toFloat())
            postScale(scale, scale)
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also {
            if (it !== bitmap) bitmap.recycle()
        }
    }

    private fun selector(lensFacing: Int) = CameraSelector.Builder().requireLensFacing(lensFacing).build()

    private fun otherLens(lensFacing: Int) =
        if (lensFacing == CameraSelector.LENS_FACING_BACK) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK

    private fun resolution(target: Size) = ResolutionSelector.Builder()
        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
        .setResolutionStrategy(ResolutionStrategy(target, ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
        .build()

    companion object {
        /** Long edge of stills kept in memory for editing and export. */
        const val MAX_STILL_EDGE = 2560
    }
}
