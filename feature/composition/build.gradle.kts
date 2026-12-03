plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.dagger.hilt.android")
    id("com.google.devtools.ksp")
}

// 可选的云端视觉模型 Key(开源构建默认不内置):
//   ./gradlew -PVISION_API_KEY=xxx :app:assembleDebug
//   VISION_API_KEY=xxx ./gradlew :app:assembleRelease
// 未设置时注入空串 → App 内提示用户在设置页填写自己的 Key。
val visionApiKey: String = providers.gradleProperty("VISION_API_KEY").orNull
    ?: System.getenv("VISION_API_KEY")
    ?: ""

android {
    namespace = "com.galleryai.composition"
    compileSdk = 37

    defaultConfig {
        minSdk = 34
        consumerProguardFiles("consumer-rules.pro")
        buildConfigField("String", "VISION_API_KEY", "\"$visionApiKey\"")
        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=c++_static", "-DCMAKE_BUILD_TYPE=Release")
                abiFilters("arm64-v8a", "x86_64")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        // VisionConfig 需要 BuildConfig.VISION_API_KEY 读取构建时注入的凭据
        buildConfig = true
    }

    // JVM 单测:android.* 框架方法(如 android.util.Log)返回默认值而非抛
    // "not mocked"——解析层 catch 内的日志调用才能在单测里走通
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.08.00")
    api(composeBom)
    api("androidx.compose.ui:ui")
    api("androidx.compose.material3:material3")
    // icons 系列已从新 BOM 冻结移除,显式钉版本
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    // miuix(HyperOS 风格组件库):裁剪页/分析页与主工程同组件语言
    implementation("top.yukonga.miuix.kmp:miuix-ui:0.9.3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.navigation:navigation-compose:2.10.0")

    // Hilt DI
    implementation("com.google.dagger:hilt-android:2.60.1")
    ksp("com.google.dagger:hilt-compiler:2.60.1")
    implementation("androidx.hilt:hilt-navigation-compose:1.4.0")

    // ONNX Runtime (NIMA 美学评分 + 徕卡一瞬 M9 的 StyleTrans)
    // ★ 曾经为了 HTP 切到 onnxruntime-android-qnn:1.23.2，现已回退到普通版，理由：
    //   QNN 版能加载后端（LoadBackend/InitializeBackend 都成功，QNN build
    //   v2.37.1），但 `QnnDevice_create` 恒失败：
    //     QNN_DEVICE_ERROR_INVALID_CONFIG: Invalid config values
    //   试过 10 组 provider 选项（backend_path 路径、htp_performance_mode 四档、
    //   soc_model=30/36/43/57/69/87/557、htp_arch=68/75/557、fp16=1、
    //   finalize=2、offload_graph_io_quantization=0）全部同一错误；失败发生在
    //   InitializeBackend 之后 **1 ms**、且全量 logcat 无任何 adsprpc/fastrpc 活动，
    //   说明是 QNN host 侧的配置结构校验就拒了，根本没碰 DSP。换 ROM 自带的
    //   /odm/lib64/libQnnHtp.so 则 `Unable to load backend`（ABI 不兼容）。
    //   ——详见 F:/m9/port/qnn_probe.py / qnn_fast.py / qnn_deep.py 的注释与实测记录。
    //   既然 HTP 用不了，QNN 版就是纯负担：它自带整套 QNN 运行库
    //   （libQnnHtpPrepare.so 一个就 69 MB），APK 从 151 MB 涨到 204 MB。
    // 普通版 1.19.2 是 P1/P2 验收时用的那一份，API 已逐条 javap 核对：
    //   addCPU/addNnapi/addXnnpack/setIntraOpNumThreads/setOptimizationLevel/
    //   createSession(byte[],opts)/getVersion(实例方法) 全都在。
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.19.2")

    // 采纳埋点:composition 模块自有小库(analysis/adoption 事件),
    // 与 app 的媒体库 DB 分离,保持 feature 可独立复用
    implementation("androidx.room:room-runtime:2.8.4")
    implementation("androidx.room:room-ktx:2.8.4")
    ksp("androidx.room:room-compiler:2.8.4")

    // ML Kit 人脸检测
    implementation("com.google.mlkit:face-detection:16.1.6")
    // P1 主体感知:U²-Net-lite 自托管 ONNX(assets/models/u2netp.onnx)。
    // 注:ML Kit Subject Segmentation 为受限 beta(Maven 无公开构件),故弃用。
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.8.1")

    // Coil 图片加载
    implementation("io.coil-kt:coil-compose:2.7.0")

    testImplementation("junit:junit:4.13.2")
    // JVM 单测用真实 org.json(Android SDK 版本在 JVM 上未 mock 会抛异常)
    testImplementation("org.json:json:20240303")
}
