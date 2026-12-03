package com.galleryai.composition.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.galleryai.composition.util.rethrowIfCancellation
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

data class FaceInfo(
    val boundingBox: RectF,
    val centerX: Float,
    val centerY: Float,
    /** M6(ws-01):朝向,-1 = 朝画面左,0 = 正面/未知,+1 = 朝画面右。 */
    val facingDir: Int = 0,
)

@Singleton
class FaceAnalyzer @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val detector by lazy {
        val options = FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            // M6:地标模式——双眼 + 鼻基用于估算视线朝向(留白轴 ws-01 的方向证据)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
            .setMinFaceSize(0.1f)
            .build()
        FaceDetection.getClient(options)
    }

    suspend fun detectFaces(bitmap: Bitmap): List<FaceInfo> = withContext(Dispatchers.Default) {
        // 全路径防护(含 fromBitmap):ML Kit 内部任何异常都降级为"无人脸",
        // 不让单点故障杀死整个分析
        try {
            val image = InputImage.fromBitmap(bitmap, 0)
            val faces = suspendCancellableCoroutine<List<com.google.mlkit.vision.face.Face>> { cont ->
                detector.process(image)
                    .addOnSuccessListener { result -> cont.resume(result) }
                    .addOnFailureListener { cont.resume(emptyList()) }
            }
            faces.map { face ->
                val box = face.boundingBox
                FaceInfo(
                    boundingBox = RectF(
                        box.left.toFloat() / bitmap.width,
                        box.top.toFloat() / bitmap.height,
                        box.right.toFloat() / bitmap.width,
                        box.bottom.toFloat() / bitmap.height,
                    ),
                    centerX = box.centerX().toFloat() / bitmap.width,
                    centerY = box.centerY().toFloat() / bitmap.height,
                    facingDir = estimateFacingDir(face, box),
                )
            }
        } catch (t: Throwable) {
            t.rethrowIfCancellation()
            android.util.Log.e("FaceAnalyzer", "detectFaces degraded", t)
            emptyList()
        }
    }

    /**
     * M6(ws-01):由地标估算脸部朝向——鼻基相对双眼连线中点的水平偏移。
     * 头转向画面左时,鼻基投影向画面左移(纯图像空间几何,与前后置摄像头无关)。
     * 偏移 > 8% 脸宽才判定(正面/小偏转的噪声区返回 0 = 未知)。
     */
    private fun estimateFacingDir(
        face: com.google.mlkit.vision.face.Face,
        box: android.graphics.Rect,
    ): Int {
        return try {
            val nose = face.getLandmark(com.google.mlkit.vision.face.FaceLandmark.NOSE_BASE)
            val eyeL = face.getLandmark(com.google.mlkit.vision.face.FaceLandmark.LEFT_EYE)
            val eyeR = face.getLandmark(com.google.mlkit.vision.face.FaceLandmark.RIGHT_EYE)
            if (nose == null || eyeL == null || eyeR == null) return 0
            val eyeMidX = (eyeL.position.x + eyeR.position.x) / 2f
            val offset = nose.position.x - eyeMidX
            val faceW = box.width().toFloat().coerceAtLeast(1f)
            if (offset > faceW * 0.08f) 1
            else if (offset < -faceW * 0.08f) -1
            else 0
        } catch (t: Throwable) {
            t.rethrowIfCancellation()
            0
        }
    }
}
