package com.destroyedrooms.camera

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.camera.core.CameraSelector
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.destroyedrooms.camera.camera.CameraController
import com.destroyedrooms.camera.effect.SliceBitmapEffect
import com.destroyedrooms.camera.effect.SliceParams
import com.destroyedrooms.camera.media.MediaExport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import java.io.File

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val context: Context get() = getApplication()
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var params by mutableStateOf(SliceParams())
    /** The photo being edited; null means live camera. */
    var still by mutableStateOf<Bitmap?>(null)
    var lensFacing by mutableIntStateOf(CameraSelector.LENS_FACING_BACK)
    var canSwitchCamera by mutableStateOf(false)
    var hasCameraPermission by mutableStateOf(false)
    var hasAudioPermission by mutableStateOf(false)
    /** elapsedRealtime when recording started, or null. */
    var recordingSince by mutableStateOf<Long?>(null)
    var lastVideo by mutableStateOf<File?>(null)
    var busy by mutableStateOf(false)
    /** null follows the system setting. */
    var darkTheme by mutableStateOf(if (prefs.contains(KEY_DARK)) prefs.getBoolean(KEY_DARK, false) else null)
        private set

    private val messageChannel = Channel<String>(Channel.BUFFERED)
    val messages = messageChannel.receiveAsFlow()

    init {
        // Recordings and shared files are temporary; anything worth keeping was saved to the gallery.
        viewModelScope.launch(Dispatchers.IO) {
            listOf("videos", "shared").forEach { File(context.cacheDir, it).listFiles()?.forEach(File::delete) }
        }
    }

    fun message(text: String) {
        messageChannel.trySend(text)
    }

    fun setDarkTheme(dark: Boolean) {
        darkTheme = dark
        prefs.edit { putBoolean(KEY_DARK, dark) }
    }

    fun flipCamera() {
        lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
    }

    fun loadImage(uri: Uri) = runBusy("Could not load the selected image.") {
        still = MediaExport.decodeImage(context, uri, CameraController.MAX_STILL_EDGE)
    }

    fun saveStill() = runBusy("Could not save the image.") {
        val result = SliceBitmapEffect.render(still ?: return@runBusy, params)
        try {
            MediaExport.saveImage(context, result)
            message("Saved to Pictures/DestroyedRooms")
        } finally {
            result.recycle()
        }
    }

    fun shareStill() = runBusy("Could not share the image.") {
        val result = SliceBitmapEffect.render(still ?: return@runBusy, params)
        try {
            MediaExport.shareImage(context, result)
        } finally {
            result.recycle()
        }
    }

    fun onRecordingFinished(file: File?) {
        recordingSince = null
        busy = false
        if (file != null) lastVideo = file else message("Recording failed.")
    }

    fun saveVideo() = runBusy("Could not save the video.") {
        MediaExport.saveVideo(context, lastVideo ?: return@runBusy)
        message("Saved to Movies/DestroyedRooms")
    }

    fun shareVideo() {
        lastVideo?.let { MediaExport.shareVideo(context, it) }
    }

    private fun runBusy(errorMessage: String, block: suspend () -> Unit) {
        if (busy) return
        viewModelScope.launch {
            busy = true
            try {
                block()
            } catch (e: Exception) {
                message(errorMessage)
            } finally {
                busy = false
            }
        }
    }

    private companion object {
        const val KEY_DARK = "dark_theme"
    }
}
