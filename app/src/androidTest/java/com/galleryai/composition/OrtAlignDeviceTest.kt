package com.galleryai.composition

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 16 KB 页对齐冒烟：onnxruntime 的两个 .so 是从 AAR 提取后重排的，
 * 这里只验证它们能被 linker 真正加载（对齐错误会在 loadLibrary 直接抛）。
 */
@RunWith(AndroidJUnit4::class)
class OrtAlignDeviceTest {
    @Test
    fun nativeLibrariesLoad() {
        System.loadLibrary("onnxruntime")
        System.loadLibrary("onnxruntime4j_jni")
        val clazz = Class.forName("ai.onnxruntime.OrtEnvironment")
        val env = clazz.getMethod("getEnvironment").invoke(null)
        val version = clazz.getMethod("getVersion").invoke(env)
        android.util.Log.i("OrtAlign", "onnxruntime loaded, version=$version")
    }
}
