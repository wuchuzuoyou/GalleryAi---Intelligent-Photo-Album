import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.dagger.hilt.android")
    id("com.google.devtools.ksp")
}

// 正式签名:signing/keystore.properties 存在时用专用 keystore,否则回退 debug 签名
val keystorePropsFile = rootProject.file("signing/keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) {
        keystorePropsFile.inputStream().use { load(it) }
    }
}

/**
 * 本机模拟器验收专用开关:`./gradlew :app:assembleRelease -PabiX86=true`
 *
 * 用途:真机不可达时用 android-35 x86_64 AVD 做 UI 视觉验收。此时**只出 x86_64 包**,
 * 并跳过 libraw 原生构建——`thirdparty/jpegbuild/libjpeg.a` 是 arm64 预编译产物,
 * 链接 x86_64 会报 `is incompatible with elf_x86_64`;水印/相册链路不碰 HNCS,
 * native 缺席不影响验收。**归档包与真机安装包一律不带这个参数。**
 */
val verifyX86 = project.hasProperty("abiX86")
val anyCamDeviceTest = project.hasProperty("anycamDeviceTest")
// 临时包：加 applicationIdSuffix 以便与正式包共存（-PtempPackage=true）
val tempPackage = project.hasProperty("tempPackage")
val noFilm = project.hasProperty("noFilm")
val jcamRuntime = rootProject.file("local-jcam-runtime")
val hasJcamRuntime = !noFilm && jcamRuntime.resolve("assets/jtl-runtime.zip").isFile

android {
    namespace = "com.galleryai"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.galleryai"
        minSdk = 34
        targetSdk = 35
        versionCode = 302
        versionName = "6.0"
        buildConfigField("boolean", "ENABLE_FILM", (!noFilm).toString())
        manifestPlaceholders["appLabel"] = project.findProperty("appLabel")?.toString()
            ?: if (tempPackage) "GalleryAI Apple" else "@string/app_name"
        if (anyCamDeviceTest) {
            testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        }
        // 只保留 arm64:APK 从 ~190MB 降到 ~60MB,传输损坏/解析失败概率大幅下降
        ndk {
            // 本机模拟器验收专用:`-PabiX86=true` 时只出 x86_64 包(见 verifyX86 注释)
            if (verifyX86) abiFilters.add("x86_64") else abiFilters.add("arm64-v8a")
        }
        // HNCS:libraw NDK 解码模块(app/src/main/cpp,LibRaw 0.22.1 @ b860248)
        if (!verifyX86) {
            externalNativeBuild {
                cmake {
                    arguments += listOf("-DANDROID_STL=c++_static", "-DCMAKE_BUILD_TYPE=Release")
                }
            }
        }
    }

    signingConfigs {
        getByName("debug") {
            // 兜底签名
        }
        if (keystorePropsFile.exists()) {
            create("release") {
                storeFile = rootProject.file(keystoreProps["storeFile"] as String)
                storePassword = keystoreProps["storePassword"] as String
                keyAlias = keystoreProps["keyAlias"] as String
                keyPassword = keystoreProps["keyPassword"] as String
            }
        }
    }

    buildTypes {
        debug {
            if (anyCamDeviceTest) {
                applicationIdSuffix = ".anycamtest"
                versionNameSuffix = "-anycam-test"
            }
            if (keystorePropsFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        release {
            if (tempPackage) {
                // 临时包：独立 applicationId + 版本名后缀，可与正式包同时安装、各自独立 prefs/数据库
                applicationIdSuffix = ".temp"
                versionNameSuffix = if (noFilm) "-temp-nofilm" else "-temp"
            } else if (noFilm) {
                versionNameSuffix = "-nofilm"
            }
            // 混淆关闭(2026-09-20):①本机 LSPosed 模块(PhoenixRenderEngine)按类名
            // hook 本应用,R8 改名后钩子静默失效(构图入口被注入面板遮挡且钩子断);
            // ②省去每版 R8 校验成本。个人分发,体积不敏感;release 的流畅度收益
            // 来自非 debuggable(AOT/JIT 路径),与混淆无关(实测 p50 12ms)。
            isMinifyEnabled = false
            signingConfig = if (keystorePropsFile.exists()) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // HNCS:libraw NDK 模块(app/src/main/cpp/CMakeLists.txt)
    if (!verifyX86) {
        externalNativeBuild {
            cmake {
                path = file("src/main/cpp/CMakeLists.txt")
                version = "3.22.1"
            }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    if (anyCamDeviceTest) {
        sourceSets.getByName("androidTest").assets.srcDir("src/test/resources/film")
    }
    if (hasJcamRuntime && !verifyX86) {
        sourceSets.getByName("main").apply {
            assets.directories.add(jcamRuntime.resolve("assets").path)
            jniLibs.directories.add(jcamRuntime.resolve("jniLibs").path)
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        // 徕卡一瞬 M3(2026-10-01):libgallery_m3_device.so 必须以"落盘 ELF"形态
        // 提取到 nativeLibraryDir 才能被 exec(targetSdk 29+ 禁止执行 data 目录文件);
        // useLegacyPackaging=true 让 AGP 把 jniLibs 解压安装而非压缩驻留 APK。
        jniLibs {
            useLegacyPackaging = true
            // 16 KB 页(2026-12-02):onnxruntime 的 AAR 里仍是 4 KB 对齐，且无法重链接，
            // 这里改用 app/src/main/jniLibs 里重排过的同版本库，冲突时取这一份。
            pickFirsts += setOf(
                "lib/arm64-v8a/libonnxruntime.so",
                "lib/arm64-v8a/libonnxruntime4j_jni.so",
            )
        }
    }
}

dependencies {
    implementation(project(":feature:composition"))

    // v4.6.0：原 M9/P3 需要的 onnxruntime-android 显式声明已随 M9 模式移除。
    // app 模块已无 ai.onnxruntime.* 引用；:feature:composition 仍以其自身依赖运行
    // （NIMA/u2netp 构图模型），运行时由 Gradle 传递，无需在此重复声明。

    // Jetpack Compose BOM
    val composeBom = platform("androidx.compose:compose-bom:2026.08.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    // icons 系列已从新 BOM 冻结移除,显式钉版本
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // AndroidX
    implementation("androidx.core:core-ktx:1.13.1")
    // HNCS:Lab L 通道管线(Lut/CLAHE/SatMult),与 lutpack 契约对拍验证过的版本
    implementation("org.opencv:opencv:4.11.0")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.navigation:navigation-compose:2.10.0")

    // Hilt DI
    implementation("com.google.dagger:hilt-android:2.60.1")
    ksp("com.google.dagger:hilt-compiler:2.60.1")
    implementation("androidx.hilt:hilt-navigation-compose:1.4.0")

    // androidTest:HNCS 从零验证仪表化测试(HncsVerificationTest,真机数值级断言)
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")

    // miuix(HyperOS 风格组件库)
    implementation("top.yukonga.miuix.kmp:miuix-ui:0.9.3")
    implementation("top.yukonga.miuix.kmp:miuix-preference:0.9.3")
    // Android Liquid Glass(Kyant0/AndroidLiquidGlass,Backdrop API):
    // 液态玻璃折射 + 实时模糊统一管线,替代 miuix-blur(伪影)与 Haze(性能)
    implementation("io.github.kyant0:backdrop:2.0.1")
    // Capsule 等 SDF 形状:透镜折射在曲面端更顺滑(官方示例同款)
    implementation("io.github.kyant0:shapes:1.2.1")

    // Coil 图片加载
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("io.coil-kt:coil-video:2.7.0")

    // Accompanist 权限
    implementation("com.google.accompanist:accompanist-permissions:0.36.0")

    // 视频播放 (Media3)
    implementation("androidx.media3:media3-exoplayer:1.11.0")
    implementation("androidx.media3:media3-ui:1.11.0")

    // 分页 (大媒体库)
    implementation("androidx.paging:paging-runtime:3.3.2")
    implementation("androidx.paging:paging-compose:3.3.2")

    // Room (收藏/语义标签索引)
    implementation("androidx.room:room-runtime:2.8.4")
    implementation("androidx.room:room-ktx:2.8.4")
    ksp("androidx.room:room-compiler:2.8.4")

    // WorkManager (后台打标)
    implementation("androidx.work:work-runtime-ktx:2.11.2")
    implementation("androidx.hilt:hilt-work:1.4.0")
    ksp("androidx.hilt:hilt-compiler:1.4.0")

    // ML Kit 离线图像标注 (语义搜索)
    implementation("com.google.mlkit:image-labeling:17.0.9")
    // OCR 全文搜索(小米相册 Lucene+OCR 方案的等价实现):端侧中文文字识别
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.8.1")

    testImplementation("junit:junit:4.13.2")
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.incremental", "true")
}
