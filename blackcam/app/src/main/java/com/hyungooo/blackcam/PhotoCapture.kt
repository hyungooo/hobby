package com.hyungooo.blackcam

import android.content.Context
import android.media.MediaActionSound
import android.util.Log
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CancellationException

/** 화면이나 서비스가 닫혀도 소리가 잘리지 않도록 프로세스에서 하나만 쓴다. */
val actionSound by lazy { MediaActionSound() }

/** 셔터음과 함께 찍어서 갤러리에 저장하고 결과를 [Recorder]에 알린다. */
fun ImageCapture.takePhotoToGallery(context: Context, onDone: () -> Unit = {}) {
    Recorder.update { copy(photoBusy = true) }
    actionSound.play(MediaActionSound.SHUTTER_CLICK)
    takePicture(
        MediaFiles.photoOutput(context),
        ContextCompat.getMainExecutor(context),
        object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(results: ImageCapture.OutputFileResults) {
                Recorder.update {
                    copy(photoBusy = false, message = Message.PHOTO_SAVED, lastUri = results.savedUri ?: lastUri)
                }
                onDone()
            }

            override fun onError(e: ImageCaptureException) {
                Log.w("PhotoCapture", "Photo failed", e)
                Recorder.update { copy(photoBusy = false, message = Message.PHOTO_FAILED) }
                onDone()
            }
        },
    )
}

/** 동영상을 촬영하지 않을 때의 사진 촬영. 화면이 떠 있는 동안만 카메라를 잠깐 연다. */
suspend fun takeSinglePhoto(
    context: Context,
    owner: LifecycleOwner,
    front: Boolean,
    rotation: Int,
) {
    Recorder.update { copy(photoBusy = true, message = null) }
    try {
        val provider = ProcessCameraProvider.awaitInstance(context)
        val preferred = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        val selector =
            if (provider.hasCamera(preferred)) preferred else provider.availableCameraInfos.first().cameraSelector
        val capture = ImageCapture.Builder().setTargetRotation(rotation).build()
        provider.unbindAll()
        provider.bindToLifecycle(owner, selector, capture)
        capture.takePhotoToGallery(context) { provider.unbind(capture) }
    } catch (e: CancellationException) {
        Recorder.update { copy(photoBusy = false) }
        throw e
    } catch (e: Exception) {
        Log.w("PhotoCapture", "Camera unavailable", e)
        Recorder.update { copy(photoBusy = false, message = Message.PHOTO_FAILED) }
    }
}
