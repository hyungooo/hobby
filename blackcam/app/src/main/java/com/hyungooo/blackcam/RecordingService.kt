package com.hyungooo.blackcam

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.MediaActionSound
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageCapture
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.video.ExperimentalPersistentRecording
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.video.VideoRecordEvent.Finalize
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.LiveData
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 카메라를 소유하고 촬영하는 포그라운드 서비스.
 *
 * 화면(Activity)이 아니라 이 서비스의 수명 주기에 카메라를 묶기 때문에, 앱을 닫거나 최근 앱에서 지워도
 * 촬영이 이어진다. 끝나는 경우는 사용자가 저장을 누르거나, 저장 공간이 없거나, 오류가 반복될 때뿐이다.
 */
@androidx.annotation.OptIn(ExperimentalPersistentRecording::class)
class RecordingService : LifecycleService() {

    private var provider: ProcessCameraProvider? = null
    private lateinit var selector: CameraSelector
    private lateinit var videoCapture: VideoCapture<androidx.camera.video.Recorder>
    private var imageCapture: ImageCapture? = null

    /** 참조를 놓치면 GC가 녹화를 끝내 버리므로 반드시 필드로 들고 있어야 한다. */
    private var recording: Recording? = null
    private var restartPolicy = RestartPolicy()
    private var withAudio = false
    private var userStopped = false
    private var startTimedOut = false
    private var lastStartId = 0

    private var cameraState: LiveData<CameraState>? = null
    private var cameraOpen = false
    private var watchdog: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        lastStartId = startId
        when (intent?.action) {
            ACTION_START -> start(intent)
            ACTION_SAVE -> save()
            ACTION_PHOTO -> takePhoto(intent.getIntExtra(EXTRA_ROTATION, Surface.ROTATION_0))
            ACTION_REPOST -> if (Recorder.state.value.phase == Phase.IDLE) stopSelf(startId) else refreshNotification()
            null -> reportInterruption(startId)
        }
        // 시스템이 프로세스를 죽이면 null 인텐트로 다시 살아난다. 백그라운드에서는 카메라를 새로 켤 수 없으므로
        // (사용 중 권한 제한) 촬영을 재개하는 대신 끊겼다는 사실을 알린다.
        return START_STICKY
    }

    private fun reportInterruption(startId: Int) {
        lifecycleScope.launch {
            (application as BlackCamApp).recovery.await()?.let { Notifications.alert(this@RecordingService, it) }
            stopSelf(startId)
        }
    }

    // region 시작

    private fun start(intent: Intent) {
        val fresh = Recorder.state.value.phase == Phase.IDLE
        if (fresh) {
            withAudio = intent.getBooleanExtra(EXTRA_AUDIO, true) && granted(Manifest.permission.RECORD_AUDIO)
            Recorder.update { copy(phase = Phase.STARTING, cameraBlocked = false, message = null) }
        }
        try {
            val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or
                if (withAudio) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
            ServiceCompat.startForeground(
                this,
                Notifications.RECORDING_ID,
                Notifications.recording(this, Recorder.state.value),
                // 카메라·마이크 타입 상수는 API 30부터 있다. 29에서는 매니페스트에 적힌 타입을 쓴다.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) type
                else ServiceInfo.FOREGROUND_SERVICE_TYPE_MANIFEST,
            )
        } catch (e: Exception) {
            Log.e(TAG, "startForeground rejected", e)
            if (fresh) finish(Message.START_FAILED)
            return
        }
        if (!fresh) return

        userStopped = false
        startTimedOut = false
        restartPolicy = RestartPolicy()
        acquireWakeLock()
        lifecycleScope.launch {
            try {
                (application as BlackCamApp).recovery.await()
                bindCamera(intent)
                actionSound.play(MediaActionSound.START_VIDEO_RECORDING)
                delay(START_SOUND_MS) // 시작음이 영상에 들어가지 않게 한다.
                (application as BlackCamApp).sessionStartedAt = System.currentTimeMillis() / 1000
                startFile()
                startWatchdog()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Could not start recording", e)
                finish(Message.START_FAILED)
            }
        }
    }

    private suspend fun bindCamera(intent: Intent) {
        val provider = ProcessCameraProvider.awaitInstance(this).also { provider = it }
        val preferred = if (intent.getBooleanExtra(EXTRA_FRONT, false)) {
            CameraSelector.DEFAULT_FRONT_CAMERA
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }
        selector = if (provider.hasCamera(preferred)) preferred else provider.availableCameraInfos.first().cameraSelector

        val quality = if (intent.getBooleanExtra(EXTRA_FHD, true)) Quality.FHD else Quality.HD
        val rotation = intent.getIntExtra(EXTRA_ROTATION, Surface.ROTATION_0)
        val recorder = androidx.camera.video.Recorder.Builder()
            .setQualitySelector(QualitySelector.from(quality, FallbackStrategy.lowerQualityOrHigherThan(quality)))
            .build()
        videoCapture = VideoCapture.Builder(recorder).setTargetRotation(rotation).build()
        imageCapture = ImageCapture.Builder().setTargetRotation(rotation).build()
        bind()
    }

    private fun bind() {
        val provider = provider ?: return
        provider.unbindAll()
        val camera = try {
            provider.bindToLifecycle(this, selector, *listOfNotNull(videoCapture, imageCapture).toTypedArray())
        } catch (e: IllegalArgumentException) {
            // 동영상과 사진을 동시에 못 쓰는 기기에서는 동영상을 우선한다.
            if (imageCapture == null) throw e
            Log.w(TAG, "Photo during video unsupported", e)
            imageCapture = null
            provider.unbindAll()
            provider.bindToLifecycle(this, selector, videoCapture)
        }
        cameraState?.removeObservers(this)
        cameraState = camera.cameraInfo.cameraState.also { live ->
            live.observe(this) { state ->
                cameraOpen = state.type == CameraState.Type.OPEN
                if (cameraOpen) setBlocked(false)
                state.error?.let { Log.w(TAG, "Camera ${state.type}, error ${it.code}") }
            }
        }
    }

    /** 새 파일로 녹화를 시작한다. persistent라서 카메라를 다시 연결해도 같은 파일에 이어진다. */
    @SuppressLint("MissingPermission")
    private fun startFile() {
        recording = videoCapture.output
            .prepareRecording(this, MediaFiles.videoOutput(this))
            .apply { if (withAudio) withAudioEnabled() }
            .asPersistentRecording()
            .start(ContextCompat.getMainExecutor(this), ::onRecordEvent)
    }

    // endregion

    // region 촬영 중

    private fun onRecordEvent(event: VideoRecordEvent) {
        when (event) {
            is VideoRecordEvent.Start -> {
                if (startTimedOut || Recorder.state.value.phase != Phase.STARTING) return
                Recorder.update { copy(phase = Phase.RECORDING, startedAt = SystemClock.elapsedRealtime()) }
                refreshNotification()
            }
            is Finalize -> onFinalized(event)
        }
    }

    private fun onFinalized(event: Finalize) {
        recording = null
        val uri = event.outputResults.outputUri.takeIf { it != Uri.EMPTY && event.error !in UNUSABLE_ERRORS }
        if (uri != null) Recorder.update { copy(lastUri = uri) }
        if (event.hasError()) Log.w(TAG, "Recording finalized with error ${event.error}", event.cause)

        when {
            startTimedOut -> finish(Message.START_FAILED)
            userStopped -> finish(if (uri != null) Message.VIDEO_SAVED else Message.NOTHING_SAVED)
            event.error == Finalize.ERROR_INSUFFICIENT_STORAGE -> finishUnexpectedly(Message.STORAGE_FULL)
            else -> restartAfterFailure(event.recordingStats.recordedDurationNanos / 1_000_000)
        }
    }

    private fun restartAfterFailure(recordedMillis: Long) {
        val wait = restartPolicy.nextDelay(recordedMillis) ?: return finishUnexpectedly(Message.FAILED)
        lifecycleScope.launch {
            delay(wait)
            if (userStopped || startTimedOut) return@launch
            try {
                startFile()
                Recorder.update { copy(message = Message.RESTARTED) }
            } catch (e: Exception) {
                Log.e(TAG, "Restart failed", e)
                restartAfterFailure(0)
            }
        }
    }

    /** 다른 앱이 카메라를 가져가면 사용자에게 알리고, 돌려받을 때까지 주기적으로 다시 연결한다. */
    private fun startWatchdog() {
        watchdog = lifecycleScope.launch {
            var startingMillis = 0L
            var closedMillis = 0L
            while (isActive) {
                delay(WATCH_INTERVAL_MS)
                if (Recorder.state.value.phase == Phase.STARTING) {
                    startingMillis += WATCH_INTERVAL_MS
                    if (startingMillis < START_TIMEOUT_MS) continue
                    startTimedOut = true
                    recording?.stop() ?: finish(Message.START_FAILED)
                    return@launch
                }
                if (cameraOpen) {
                    closedMillis = 0
                    continue
                }
                closedMillis += WATCH_INTERVAL_MS
                setBlocked(true)
                if (closedMillis % REBIND_INTERVAL_MS == 0L) {
                    runCatching { bind() }.onFailure { Log.w(TAG, "Rebind failed", it) }
                }
            }
        }
    }

    private fun setBlocked(blocked: Boolean) {
        if (Recorder.state.value.cameraBlocked == blocked) return
        Recorder.update { copy(cameraBlocked = blocked) }
        refreshNotification()
    }

    private fun takePhoto(rotation: Int) {
        val phase = Recorder.state.value.phase
        if (phase == Phase.IDLE) return stopSelf(lastStartId)
        if (phase != Phase.RECORDING) return
        val capture = imageCapture ?: return Recorder.update { copy(message = Message.PHOTO_UNAVAILABLE) }
        capture.targetRotation = rotation
        capture.takePhotoToGallery(this)
    }

    // endregion

    // region 끝내기

    private fun save() {
        val phase = Recorder.state.value.phase
        if (phase == Phase.IDLE) return stopSelf(lastStartId)
        if (phase != Phase.RECORDING) return
        userStopped = true
        watchdog?.cancel()
        Recorder.update { copy(phase = Phase.SAVING) }
        refreshNotification()
        // 재시작을 기다리는 중이면 녹화가 없고, 앞 파일은 이미 저장되어 있다.
        recording?.stop() ?: finish(Message.VIDEO_SAVED)
    }

    private fun finishUnexpectedly(message: Message) {
        Notifications.alert(this, message)
        finish(message)
    }

    private fun finish(message: Message) {
        watchdog?.cancel()
        provider?.unbindAll()
        if (userStopped) actionSound.play(MediaActionSound.STOP_VIDEO_RECORDING)
        releaseWakeLock()
        (application as BlackCamApp).sessionStartedAt = 0
        Recorder.update { copy(phase = Phase.IDLE, cameraBlocked = false, message = message) }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf(lastStartId)
    }

    override fun onDestroy() {
        recording?.stop()
        releaseWakeLock()
        super.onDestroy()
    }

    // endregion

    private fun refreshNotification() {
        val state = Recorder.state.value
        if (state.phase != Phase.IDLE) {
            Notifications.post(this, Notifications.RECORDING_ID, Notifications.recording(this, state))
        }
    }

    /** 화면이 꺼져도 CPU가 잠들어 녹화가 끊기지 않게 한다. 저장하면 바로 놓는다. */
    @SuppressLint("WakelockTimeout")
    private fun acquireWakeLock() {
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BlackCam:recording")
            .apply { acquire() }
    }

    private fun releaseWakeLock() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
    }

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    companion object {
        private const val TAG = "RecordingService"
        private const val START_SOUND_MS = 400L
        private const val START_TIMEOUT_MS = 30_000L
        private const val WATCH_INTERVAL_MS = 10_000L
        private const val REBIND_INTERVAL_MS = 30_000L

        private const val ACTION_START = "start"
        private const val ACTION_SAVE = "save"
        private const val ACTION_PHOTO = "photo"
        const val ACTION_REPOST = "repost"
        private const val EXTRA_FRONT = "front"
        private const val EXTRA_FHD = "fhd"
        private const val EXTRA_AUDIO = "audio"
        private const val EXTRA_ROTATION = "rotation"

        private val UNUSABLE_ERRORS = setOf(
            Finalize.ERROR_NO_VALID_DATA,
            Finalize.ERROR_INVALID_OUTPUT_OPTIONS,
        )

        private fun intent(context: Context, action: String) =
            Intent(context, RecordingService::class.java).setAction(action)

        /** 화면이 보이는 상태에서만 불러야 한다. 백그라운드에서는 카메라 서비스를 시작할 수 없다. */
        fun start(context: Context, front: Boolean, fhd: Boolean, audio: Boolean, rotation: Int) =
            ContextCompat.startForegroundService(
                context,
                intent(context, ACTION_START)
                    .putExtra(EXTRA_FRONT, front)
                    .putExtra(EXTRA_FHD, fhd)
                    .putExtra(EXTRA_AUDIO, audio)
                    .putExtra(EXTRA_ROTATION, rotation),
            )

        fun save(context: Context) {
            context.startService(intent(context, ACTION_SAVE))
        }

        fun photo(context: Context, rotation: Int) {
            context.startService(intent(context, ACTION_PHOTO).putExtra(EXTRA_ROTATION, rotation))
        }
    }
}
