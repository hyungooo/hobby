package com.hyungooo.blackcam

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.camera.core.ImageCapture
import androidx.camera.video.MediaStoreOutputOptions
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 결과물을 MediaStore의 DCIM/BlackCam에 저장한다. 범위 지정 저장소를 따르므로 저장소 권한이 필요 없다.
 */
object MediaFiles {
    private const val TAG = "MediaFiles"
    private val folder = "${Environment.DIRECTORY_DCIM}/BlackCam"
    private val stamp = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS")

    private fun values(prefix: String, mime: String) = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "${prefix}_${LocalDateTime.now().format(stamp)}")
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
    }

    fun videoOutput(context: Context): MediaStoreOutputOptions =
        MediaStoreOutputOptions.Builder(
            context.contentResolver,
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
        ).setContentValues(values("VID", "video/mp4")).build()

    fun photoOutput(context: Context): ImageCapture.OutputFileOptions =
        ImageCapture.OutputFileOptions.Builder(
            context.contentResolver,
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            values("IMG", "image/jpeg"),
        ).build()

    /**
     * 저장을 누르기 전에 프로세스가 죽은 촬영의 파일을 찾는다. 재생되는 파일은 다시 스캔해서 갤러리에
     * 실제 길이와 크기가 보이게 하고, 그 개수를 돌려준다.
     */
    suspend fun recoverVideosSince(context: Context, startedAtSeconds: Long): Int = withContext(Dispatchers.IO) {
        try {
            val playable = videosSince(context, startedAtSeconds).filter { (uri, _) -> isPlayable(context, uri) }
            val paths = playable.map { it.second }.toTypedArray()
            if (paths.isNotEmpty()) MediaScannerConnection.scanFile(context, paths, null, null)
            playable.size
        } catch (e: Exception) {
            Log.w(TAG, "Recovery failed", e)
            0
        }
    }

    private fun videosSince(context: Context, startedAtSeconds: Long): List<Pair<Uri, String>> {
        val base = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        return context.contentResolver.query(
            base,
            arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATA),
            "${MediaStore.MediaColumns.OWNER_PACKAGE_NAME}=? AND ${MediaStore.MediaColumns.DATE_ADDED}>=?",
            arrayOf(context.packageName, startedAtSeconds.toString()),
            null,
        )?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(ContentUris.withAppendedId(base, cursor.getLong(0)) to cursor.getString(1))
                }
            }
        }.orEmpty()
    }

    private fun isPlayable(context: Context, uri: Uri): Boolean {
        val retriever = MediaMetadataRetriever()
        return try {
            context.contentResolver.openFileDescriptor(uri, "r")!!.use { retriever.setDataSource(it.fileDescriptor) }
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            (duration?.toLongOrNull() ?: 0) > 0
        } catch (e: Exception) {
            Log.w(TAG, "Unplayable leftover $uri", e)
            false
        } finally {
            retriever.release()
        }
    }
}
