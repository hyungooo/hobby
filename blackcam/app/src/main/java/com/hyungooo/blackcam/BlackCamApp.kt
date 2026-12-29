package com.hyungooo.blackcam

import android.app.Application
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

class BlackCamApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /**
     * 프로세스가 새로 뜰 때 한 번만 실행된다. 지난 촬영이 저장 전에 끊겼다면 남은 영상을 찾아 알린다.
     * 새 촬영은 이 작업이 끝난 뒤에 시작하므로, 촬영 중인 파일을 건드리지 않는다.
     */
    lateinit var recovery: Deferred<Message?>
        private set

    override fun onCreate() {
        super.onCreate()
        Notifications.createChannels(this)
        recovery = scope.async {
            val startedAt = sessionStartedAt
            if (startedAt == 0L) return@async null
            val recovered = MediaFiles.recoverVideosSince(this@BlackCamApp, startedAt)
            sessionStartedAt = 0
            val message = if (recovered > 0) Message.INTERRUPTED_RECOVERED else Message.INTERRUPTED_LOST
            Recorder.update { copy(message = message) }
            message
        }
    }

    /** 촬영을 시작한 시각(초). 정상적으로 끝나면 0이므로, 새 프로세스에서 0이 아니면 촬영이 끊긴 것이다. */
    var sessionStartedAt: Long
        get() = prefs.getLong(KEY_STARTED_AT, 0)
        set(value) = prefs.edit(commit = true) { putLong(KEY_STARTED_AT, value) }

    private val prefs by lazy { getSharedPreferences("session", MODE_PRIVATE) }

    private companion object {
        const val KEY_STARTED_AT = "started_at"
    }
}
