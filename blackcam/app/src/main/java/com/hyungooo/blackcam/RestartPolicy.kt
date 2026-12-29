package com.hyungooo.blackcam

/** 인코더 오류처럼 예상하지 못한 이유로 녹화가 끝났을 때, 새 파일로 이어서 촬영할지 정한다. */
class RestartPolicy(
    private val maxFailures: Int = 5,
    private val stableMillis: Long = 10_000,
) {
    private var failures = 0

    /** 다시 시작하기 전에 기다릴 시간(ms). null이면 그만둔다. */
    fun nextDelay(recordedMillis: Long): Long? {
        if (recordedMillis >= stableMillis) failures = 0
        failures++
        return if (failures > maxFailures) null else (failures - 1) * 1_000L
    }
}

fun formatElapsed(millis: Long): String {
    val s = (millis / 1000).coerceAtLeast(0)
    return "%02d:%02d:%02d".format(java.util.Locale.ROOT, s / 3600, s / 60 % 60, s % 60)
}
