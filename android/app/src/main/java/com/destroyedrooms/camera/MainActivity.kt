package com.destroyedrooms.camera

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.destroyedrooms.camera.camera.CameraController
import com.destroyedrooms.camera.gl.SliceRenderer
import com.destroyedrooms.camera.media.MediaExport
import com.destroyedrooms.camera.media.VideoRecorder
import com.destroyedrooms.camera.ui.AppTheme
import com.destroyedrooms.camera.ui.CameraActions
import com.destroyedrooms.camera.ui.MainScreen
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity(), CameraActions {
    private val vm: MainViewModel by viewModels()
    private lateinit var camera: CameraController
    private lateinit var glView: GLSurfaceView
    private lateinit var renderer: SliceRenderer

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refreshPermissions()
        if (!vm.hasCameraPermission) vm.message("Camera permission is needed for the live preview.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        camera = CameraController(this)
        glView = GLSurfaceView(this)
        renderer = SliceRenderer.attach(glView) { camera.refreshSurface(renderer) }

        refreshPermissions()
        if (!vm.hasCameraPermission || !vm.hasAudioPermission) requestPermissions()

        lifecycleScope.launch { snapshotFlow { vm.params }.collect(renderer::setParams) }
        lifecycleScope.launch { snapshotFlow { vm.still }.collect(renderer::setStill) }
        lifecycleScope.launch {
            snapshotFlow { Triple(vm.hasCameraPermission, vm.still == null, vm.lensFacing) }
                .collectLatest { (permitted, live, facing) ->
                    if (permitted && live) {
                        try {
                            camera.bind(this@MainActivity, facing, renderer)
                            vm.canSwitchCamera = camera.hasBothLenses()
                        } catch (e: Exception) {
                            vm.message("Camera is not available.")
                        }
                    } else {
                        camera.unbind()
                    }
                }
        }

        setContent {
            val dark = vm.darkTheme ?: isSystemInDarkTheme()
            LaunchedEffect(dark) {
                val style = if (dark) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            AppTheme(dark) {
                MainScreen(vm = vm, previewView = glView, actions = this, dark = dark)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        glView.onResume()
    }

    override fun onPause() {
        stopRecording() // queued on the GL thread before it pauses
        glView.onPause()
        super.onPause()
    }

    // ---- CameraActions --------------------------------------------------------------------

    override fun requestPermissions() {
        permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
    }

    override fun takePhoto() {
        if (vm.busy || vm.recordingSince != null) return
        lifecycleScope.launch {
            vm.busy = true
            try {
                vm.still = camera.takePhoto()
            } catch (e: Exception) {
                vm.message("Could not take the photo.")
            } finally {
                vm.busy = false
            }
        }
    }

    override fun startRecording() {
        if (vm.recordingSince != null || vm.busy) return
        val size = renderer.liveFrameSize() ?: return vm.message("Camera is not ready yet.")
        val recorder = try {
            VideoRecorder(MediaExport.newVideoFile(this), size, vm.hasAudioPermission, vm::onRecordingFinished)
        } catch (e: Exception) {
            return vm.message("Video recording is not supported on this device.")
        }
        vm.recordingSince = SystemClock.elapsedRealtime()
        renderer.startRecording(recorder)
    }

    override fun stopRecording() {
        if (vm.recordingSince == null) return
        vm.recordingSince = null
        vm.busy = true // until the file is finalized; cleared by onRecordingFinished
        renderer.stopRecording()
    }

    override fun setPreviewBackground(red: Float, green: Float, blue: Float) {
        renderer.setClearColor(red, green, blue)
    }

    private fun refreshPermissions() {
        vm.hasCameraPermission = granted(Manifest.permission.CAMERA)
        vm.hasAudioPermission = granted(Manifest.permission.RECORD_AUDIO)
    }

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
}
