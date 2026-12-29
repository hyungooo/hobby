package com.hyungooo.blackcam

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.OrientationEventListener
import android.view.Surface
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private var rotation = Surface.ROTATION_0
    private var batteryRestricted by mutableStateOf(false)
    private var afterPermission: () -> Unit = {}

    private val orientation by lazy {
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(degrees: Int) {
                if (degrees == ORIENTATION_UNKNOWN) return
                rotation = when (degrees) {
                    in 45..134 -> Surface.ROTATION_270
                    in 135..224 -> Surface.ROTATION_180
                    in 225..314 -> Surface.ROTATION_90
                    else -> Surface.ROTATION_0
                }
            }
        }
    }

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (granted(Manifest.permission.CAMERA)) {
            afterPermission()
        } else {
            Recorder.update { copy(message = Message.CAMERA_PERMISSION) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.dark(Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        setContent {
            val state by Recorder.state.collectAsStateWithLifecycle()
            BlackCamTheme {
                MainScreen(
                    state = state,
                    batteryRestricted = batteryRestricted,
                    onRecord = ::record,
                    onSave = { RecordingService.save(this) },
                    onPhoto = ::photo,
                    onOpenLast = ::open,
                    onBatterySettings = { launch(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) },
                    onAppSettings = {
                        launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
                    },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        orientation.enable()
        batteryRestricted = !getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
    }

    override fun onStop() {
        orientation.disable()
        super.onStop()
    }

    private fun record(front: Boolean, fhd: Boolean, audio: Boolean) {
        val wanted = buildList {
            add(Manifest.permission.CAMERA)
            if (audio) add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        withPermissions(wanted) { RecordingService.start(this, front, fhd, audio, rotation) }
    }

    private fun photo(front: Boolean) {
        if (Recorder.state.value.phase == Phase.RECORDING) {
            RecordingService.photo(this, rotation)
        } else {
            withPermissions(listOf(Manifest.permission.CAMERA)) {
                lifecycleScope.launch { takeSinglePhoto(this@MainActivity, this@MainActivity, front, rotation) }
            }
        }
    }

    /** 카메라만 필수다. 마이크나 알림을 거부해도 소리 없이, 또는 알림 없이 촬영할 수 있다. */
    private fun withPermissions(wanted: List<String>, action: () -> Unit) {
        val missing = wanted.filterNot(::granted)
        if (missing.isEmpty()) return action()
        afterPermission = action
        permissions.launch(missing.toTypedArray())
    }

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun open(uri: Uri) =
        launch(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))

    private fun launch(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            // 해당 화면이 없는 기기에서는 아무 일도 하지 않는다.
        }
    }
}
