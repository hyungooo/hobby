package com.hyungooo.blackcam

import android.net.Uri
import androidx.annotation.StringRes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class Phase { IDLE, STARTING, RECORDING, SAVING }

enum class Message(@param:StringRes val text: Int) {
    VIDEO_SAVED(R.string.msg_video_saved),
    PHOTO_SAVED(R.string.msg_photo_saved),
    PHOTO_FAILED(R.string.msg_photo_failed),
    PHOTO_UNAVAILABLE(R.string.msg_photo_unavailable),
    CAMERA_PERMISSION(R.string.msg_camera_permission),
    START_FAILED(R.string.msg_start_failed),
    NOTHING_SAVED(R.string.msg_nothing_saved),
    STORAGE_FULL(R.string.msg_storage_full),
    FAILED(R.string.msg_failed),
    RESTARTED(R.string.msg_restarted),
    INTERRUPTED_RECOVERED(R.string.msg_interrupted_recovered),
    INTERRUPTED_LOST(R.string.msg_interrupted_lost),
}

data class RecorderState(
    val phase: Phase = Phase.IDLE,
    /** 촬영 버튼을 누른 뒤 실제 촬영이 시작된 시각(SystemClock.elapsedRealtime). */
    val startedAt: Long = 0,
    /** 다른 앱이 카메라를 가져가는 등 영상이 들어오지 않는 상태. */
    val cameraBlocked: Boolean = false,
    val photoBusy: Boolean = false,
    val message: Message? = null,
    val lastUri: Uri? = null,
)

/** 서비스와 화면이 함께 보는 상태. 화면이 사라져도 서비스가 계속 갱신한다. */
object Recorder {
    private val mutable = MutableStateFlow(RecorderState())
    val state: StateFlow<RecorderState> = mutable.asStateFlow()

    fun update(change: RecorderState.() -> RecorderState) = mutable.update { it.change() }
}
