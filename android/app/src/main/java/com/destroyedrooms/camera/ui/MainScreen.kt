package com.destroyedrooms.camera.ui

import android.opengl.GLSurfaceView
import android.os.SystemClock
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.destroyedrooms.camera.MainViewModel
import com.destroyedrooms.camera.effect.SliceParams
import kotlinx.coroutines.delay
import java.io.File
import kotlin.math.roundToInt

/** Operations that need the camera or the GL renderer, implemented by the activity. */
interface CameraActions {
    fun requestPermissions()
    fun takePhoto()
    fun startRecording()
    fun stopRecording()
    fun setPreviewBackground(red: Float, green: Float, blue: Float)
}

@Composable
fun MainScreen(vm: MainViewModel, previewView: GLSurfaceView, actions: CameraActions, dark: Boolean) {
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.messages.collect { snackbar.showSnackbar(it) } }

    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let(vm::loadImage)
    }

    val background = MaterialTheme.colorScheme.background
    SideEffect { actions.setPreviewBackground(background.red, background.green, background.blue) }

    val recording = vm.recordingSince != null

    Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Header(
                dark = dark,
                galleryEnabled = !recording && !vm.busy,
                onGallery = { pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                onToggleTheme = { vm.setDarkTheme(!dark) },
            )

            Box(Modifier.weight(1f).fillMaxWidth()) {
                AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
                if (!vm.hasCameraPermission && vm.still == null) {
                    PermissionPrompt(Modifier.align(Alignment.Center), actions::requestPermissions)
                }
                vm.recordingSince?.let { RecordingBadge(it, Modifier.align(Alignment.TopCenter).padding(12.dp)) }
                if (vm.busy) CircularProgressIndicator(Modifier.align(Alignment.Center))
            }

            SettingsPanel(
                params = vm.params,
                onChange = { vm.params = it },
            )

            if (vm.still == null) {
                CameraBar(
                    recording = recording,
                    enabled = vm.hasCameraPermission && !vm.busy,
                    canFlip = vm.canSwitchCamera && !recording,
                    onFlip = vm::flipCamera,
                    onShutter = actions::takePhoto,
                    onRecord = { if (recording) actions.stopRecording() else actions.startRecording() },
                )
            } else {
                StillBar(
                    enabled = !vm.busy,
                    onRetake = { vm.still = null },
                    onSave = vm::saveStill,
                    onShare = vm::shareStill,
                )
            }
        }
    }

    vm.lastVideo?.let { file ->
        VideoDialog(
            file = file,
            busy = vm.busy,
            onSave = vm::saveVideo,
            onShare = vm::shareVideo,
            onDismiss = { vm.lastVideo = null },
        )
    }
}

@Composable
private fun Header(dark: Boolean, galleryEnabled: Boolean, onGallery: () -> Unit, onToggleTheme: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Destroyed Rooms", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        TextButton(onClick = onGallery, enabled = galleryEnabled) { Text("Gallery") }
        TextButton(onClick = onToggleTheme) { Text(if (dark) "Light" else "Dark") }
    }
}

@Composable
private fun PermissionPrompt(modifier: Modifier, onGrant: () -> Unit) {
    Column(modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Allow camera access to see the live effect, or pick a photo from the gallery.")
        Spacer(Modifier.height(12.dp))
        Button(onClick = onGrant) { Text("Allow camera") }
    }
}

@Composable
private fun RecordingBadge(since: Long, modifier: Modifier) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(since) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            delay(250)
        }
    }
    val seconds = ((now - since) / 1000).coerceAtLeast(0)
    Text(
        text = "● REC %d:%02d".format(seconds / 60, seconds % 60),
        color = Color.White,
        fontWeight = FontWeight.Bold,
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(Color(0xCCDC3545))
            .padding(horizontal = 12.dp, vertical = 4.dp),
    )
}

@Composable
private fun SettingsPanel(params: SliceParams, onChange: (SliceParams) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            LabeledSlider(
                label = "Band size",
                valueText = "${params.bandWidth} px",
                value = params.bandWidth.toFloat(),
                range = SliceParams.MIN_BAND.toFloat()..SliceParams.MAX_BAND.toFloat(),
                onChange = { onChange(params.copy(bandWidth = it.roundToInt())) },
                modifier = Modifier.weight(1f),
            )
            LabeledSlider(
                label = "Overlap",
                valueText = "${params.overlapPercent}%",
                value = params.overlapPercent.toFloat(),
                range = 0f..SliceParams.MAX_OVERLAP.toFloat(),
                onChange = { onChange(params.copy(overlapPercent = it.roundToInt())) },
                modifier = Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            LabeledSlider(
                label = "Column offset",
                valueText = "${(params.columnOffset * 100).roundToInt()}%",
                value = params.columnOffset,
                range = 0f..MAX_OFFSET,
                onChange = { onChange(params.copy(columnOffset = it)) },
                modifier = Modifier.weight(1f),
            )
            LabeledSlider(
                label = "Row offset",
                valueText = "${(params.rowOffset * 100).roundToInt()}%",
                value = params.rowOffset,
                range = 0f..MAX_OFFSET,
                onChange = { onChange(params.copy(rowOffset = it)) },
                modifier = Modifier.weight(1f),
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { onChange(SliceParams()) }) { Text("Reset") }
            TextButton(onClick = { onChange(SliceParams.random()) }) { Text("Randomize") }
        }
    }
}

private const val MAX_OFFSET = 0.999f

@Composable
private fun LabeledSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
            Text(valueText, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            modifier = Modifier.height(36.dp).semantics { contentDescription = label },
        )
    }
}

@Composable
private fun CameraBar(
    recording: Boolean,
    enabled: Boolean,
    canFlip: Boolean,
    onFlip: () -> Unit,
    onShutter: () -> Unit,
    onRecord: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedButton(onClick = onFlip, enabled = enabled && canFlip, modifier = Modifier.width(96.dp)) { Text("Flip") }
        RoundButton(
            description = "Take photo",
            enabled = enabled && !recording,
            onClick = onShutter,
        ) { Box(Modifier.size(56.dp).clip(CircleShape).background(MaterialTheme.colorScheme.onSurface)) }
        RoundButton(
            description = if (recording) "Stop recording" else "Record video",
            enabled = enabled || recording,
            onClick = onRecord,
        ) {
            val shape = if (recording) RoundedCornerShape(6.dp) else CircleShape
            val size = if (recording) 28.dp else 56.dp
            Box(Modifier.size(size).clip(shape).background(Color(0xFFDC3545)))
        }
    }
}

@Composable
private fun RoundButton(description: String, enabled: Boolean, onClick: () -> Unit, content: @Composable () -> Unit) {
    val alpha = if (enabled) 1f else 0.38f
    Box(
        Modifier
            .size(72.dp)
            .clip(CircleShape)
            .border(4.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = alpha), CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
private fun StillBar(enabled: Boolean, onRetake: () -> Unit, onSave: () -> Unit, onShare: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        OutlinedButton(onClick = onRetake, enabled = enabled, modifier = Modifier.weight(1f)) { Text("Camera") }
        Button(onClick = onSave, enabled = enabled, modifier = Modifier.weight(1f)) { Text("Save") }
        OutlinedButton(onClick = onShare, enabled = enabled, modifier = Modifier.weight(1f)) { Text("Share") }
    }
}

@Composable
private fun VideoDialog(file: File, busy: Boolean, onSave: () -> Unit, onShare: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Recording") },
        text = {
            AndroidView(
                factory = { context ->
                    VideoView(context).apply {
                        setVideoPath(file.absolutePath)
                        setOnPreparedListener { player ->
                            player.isLooping = true
                            start()
                        }
                    }
                },
                onRelease = { it.stopPlayback() },
                modifier = Modifier.fillMaxWidth().height(360.dp),
            )
        },
        confirmButton = {
            Row {
                TextButton(onClick = onShare, enabled = !busy) { Text("Share") }
                TextButton(onClick = onSave, enabled = !busy) { Text("Save") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
