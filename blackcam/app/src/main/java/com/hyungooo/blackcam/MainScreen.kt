package com.hyungooo.blackcam

import android.net.Uri
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

private val Red = Color(0xFFFF3B30)
private val Muted = Color(0xFF9E9E9E)

private val Black = darkColorScheme(
    primary = Color.White,
    onPrimary = Color.Black,
    background = Color.Black,
    onBackground = Color.White,
    surface = Color.Black,
    onSurface = Color.White,
    onSurfaceVariant = Color(0xFFBDBDBD),
    secondaryContainer = Color(0xFF2C2C2C),
    onSecondaryContainer = Color.White,
    outline = Color(0xFF5A5A5A),
    outlineVariant = Color(0xFF3A3A3A),
)

/** 시스템 설정과 상관없이 늘 검은 화면. */
@Composable
fun BlackCamTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = Black, content = content)

@Composable
fun MainScreen(
    state: RecorderState,
    batteryRestricted: Boolean,
    onRecord: (front: Boolean, fhd: Boolean, audio: Boolean) -> Unit,
    onSave: () -> Unit,
    onPhoto: (front: Boolean) -> Unit,
    onOpenLast: (Uri) -> Unit,
    onBatterySettings: () -> Unit,
    onAppSettings: () -> Unit,
) {
    var front by rememberSaveable { mutableStateOf(false) }
    var fhd by rememberSaveable { mutableStateOf(true) }
    var audio by rememberSaveable { mutableStateOf(true) }
    val idle = state.phase == Phase.IDLE
    val recording = state.phase == Phase.RECORDING

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.safeDrawingPadding(), contentAlignment = Alignment.Center) {
            Column(
                Modifier
                    .widthIn(max = 480.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                Status(state)
                Elapsed(state)

                if (idle) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(!front, { front = false }, { Text(stringResource(R.string.lens_back)) })
                        FilterChip(front, { front = true }, { Text(stringResource(R.string.lens_front)) })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(fhd, { fhd = true }, { Text("1080p") })
                        FilterChip(!fhd, { fhd = false }, { Text("720p") })
                        FilterChip(audio, { audio = !audio }, { Text(stringResource(R.string.audio)) })
                    }
                }

                Button(
                    onClick = { if (recording) onSave() else onRecord(front, fhd, audio) },
                    enabled = recording || (idle && !state.photoBusy),
                    modifier = Modifier.fillMaxWidth().height(72.dp),
                    colors = if (recording) {
                        ButtonDefaults.buttonColors()
                    } else {
                        ButtonDefaults.buttonColors(containerColor = Red, contentColor = Color.White)
                    },
                ) {
                    Text(
                        stringResource(if (idle || state.phase == Phase.STARTING) R.string.btn_record else R.string.btn_save),
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                OutlinedButton(
                    onClick = { onPhoto(front) },
                    enabled = (idle || recording) && !state.photoBusy,
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                ) { Text(stringResource(R.string.btn_photo)) }

                Hint(stringResource(if (idle) R.string.hint_idle else R.string.hint_recording))

                if (state.cameraBlocked) Notice(stringResource(R.string.notif_blocked_text))
                state.message?.let { Notice(stringResource(it.text)) }
                if (state.message == Message.CAMERA_PERMISSION) {
                    TextButton(onAppSettings) { Text(stringResource(R.string.btn_app_settings)) }
                }
                if (idle) state.lastUri?.let { uri ->
                    TextButton({ onOpenLast(uri) }) { Text(stringResource(R.string.btn_open_last)) }
                }
                if (idle && batteryRestricted) {
                    Hint(stringResource(R.string.hint_battery))
                    TextButton(onBatterySettings) { Text(stringResource(R.string.btn_battery)) }
                }
            }
        }
    }
}

@Composable
private fun Status(state: RecorderState) {
    val label = when (state.phase) {
        Phase.IDLE -> R.string.status_idle
        Phase.STARTING -> R.string.status_starting
        Phase.RECORDING -> if (state.cameraBlocked) R.string.status_blocked else R.string.status_recording
        Phase.SAVING -> R.string.status_saving
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val dot = if (state.phase == Phase.RECORDING && !state.cameraBlocked) Red else Muted
        Box(Modifier.size(12.dp).background(dot, CircleShape))
        Text(stringResource(label), style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun Elapsed(state: RecorderState) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val running = state.phase == Phase.RECORDING
    LaunchedEffect(running) {
        while (running) {
            now = SystemClock.elapsedRealtime()
            delay(500)
        }
    }
    Text(
        formatElapsed(if (running) now - state.startedAt else 0),
        fontSize = 56.sp,
        fontWeight = FontWeight.Light,
        style = MaterialTheme.typography.displayLarge.copy(fontFeatureSettings = "tnum"),
    )
}

@Composable
private fun Hint(text: String) =
    Text(text, color = Muted, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)

@Composable
private fun Notice(text: String) =
    Text(text, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
