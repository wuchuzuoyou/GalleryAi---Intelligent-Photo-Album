# GalleryAI

Android 相册应用：**本地媒体库浏览 + 端侧 AI 构图分析 / 智能裁剪 / 3D LUT 调色 / 胶片显影**。

全部推理在设备本地完成（ONNX Runtime + ML Kit），照片不出设备；云端视觉大模型是**可选**能力，默认关闭且仓库不含任何凭据。

- 版本：`versionName 6.0` / `versionCode 302`
- 技术栈：Kotlin + Jetpack Compose + Hilt + Room + Paging3 + ONNX Runtime
- 平台要求：Android 14（API 34）及以上，**仅 arm64-v8a**

---

## 功能

| 模块 | 能力 |
|---|---|
| 媒体库 | MediaStore 扫描 + Paging3 分页；自适应 justified 拼贴挡（3.4 密度）、捏合切挡、FastScroller、拖动多选 |
| 查看器 | 大图分层解码、缩放平移、Ultra HDR / XDR 增益图、视频播放（Media3） |
| 搜索 | ML Kit 图像标注（语义标签）+ 中文 OCR 全文索引；时间语义查询（「去年夏天」） |
| AI 构图 | 构图规则评分、多候选裁剪框生成、NIMA 美学评分、U²-Net 主体分割与主体保护 |
| LUT 调色 | 33³ 3D LUT 三线性采样、内置 LUT 目录 + 用户 `.cube` 导入、AI 影调融合、肤色安全（CIEDE2000） |
| 胶片显影 | DNG/RAW 端侧显影管线（支持多机型风格与物理胶片模拟、P0/P1 加速与全分辨率导出） |
| 裁剪导出 | JPEG q98 baseline、EXIF 继承、HDR gainmap 保留 |
| 云端 AI（可选） | OpenAI 兼容 `/chat/completions` 协议的照片评议与影调建议；失败一律回退离线结果 |

---

## 快速开始

```bash
# 环境:JDK 17 + Android SDK(compileSdk 37);Gradle 用仓库自带的 wrapper
./gradlew :app:assembleDebug          # 调试包
./gradlew :app:assembleRelease        # 发布包(未配置 keystore 时回退 debug 签名)
```

Android Studio 直接打开仓库根目录即可（AGP 9.2.1 / Gradle 9.6.1 由 wrapper 下载）。

### 签名（可选）

默认用 debug 签名。要出正式签名包，自己生成 keystore 后放 `signing/keystore.properties`：

```properties
storeFile=signing/galleryai-release.jks
storePassword=***
keyAlias=galleryai
keyPassword=***
```

`signing/` 已在 `.gitignore` 中，凭据不会进仓库。

### 云端 AI Key（可选）

仓库**不含任何 API Key**。源码里的 `VisionConfig` 从构建期注入读取：

```bash
# 方式一:Gradle 属性
./gradlew -PVISION_API_KEY=你的Key :app:assembleDebug
# 方式二:环境变量
VISION_API_KEY=你的Key ./gradlew :app:assembleDebug
```

不注入时的行为：`VisionConfig.hasBuiltInKey()` 为 false，App 内「AI 增强」需用户在设置页填写自己的 Key（支持智谱 / 通义 / Kimi / 硅基流动 / OpenAI / Ollama 等 OpenAI 兼容端点）。

---

## ⚠️ 资产需自备（重要）

出于版权原因，以下资产**不随仓库分发**，构建出的 App 在缺少它们时会**自动降级**，不会崩溃：

| 资产 | 路径 | 缺失时的行为 | 自备方式 |
|---|---|---|---|
| LUT 拼图（34 个 PNG） | `feature/composition/src/main/assets/luts/` | 内置 LUT 不可用，`.cube` 导入功能不受影响 | 用 `tools/lut/` 下的 `scan_luts.py → make_shortlist.py → lut_pack.py → gen_kotlin.py` 从自有 LUT 库生成 |
| NIMA 美学评分模型 | `.../assets/models/nima_mobilenetv2.onnx` | 跳过美学评分，构图评分照常 | 自行导出 MobileNetV2-NIMA 到 ONNX |
| U²-Net 主体分割模型 | `.../assets/models/u2netp.onnx` | 跳过主体分割，构图评分照常 | U²-Net-lite（u2netp）转 ONNX |
| 预编译原生库（onnxruntime 16 KB 重排版、`libc++_shared`、机型派生库） | `app/src/main/jniLibs/` | 回退到 AAR 自带的 4 KB 对齐库；个别机型特性不可用 | 从对应 AAR 提取，或用 `llvm-objcopy` 重排 16 KB 页对齐 |
| 显影 look 资产（ARRI / 富士 X100VI / anycam） | `app/src/main/assets/film/` | 对应胶片风格与机型引擎不可选，基础显影链路照常 | 从自有相机 look 库转换后按 `FilmEngineOrder` 的命名放入 |
| 内置 LUT 拼图（app 模块 67 张） | `app/src/main/assets/luts/` | 调色面板内置 LUT 列表为空，`.cube` 导入不受影响 | 同 feature 模块，`gen_kotlin.py` 一起生成 |

自备 LUT 时，把母 `.cube` 与生成的拼图、以及 `LutCatalog.kt`（由 `gen_kotlin.py` 生成）保持**同批产出**，否则 `sourceSha1`/`assetSha1` 对不上会静默不一致。

原生侧只保留 `app/src/main/cpp/thirdparty/jpegbuild/libjpeg.a`（libraw 链接所需）与其配置头；CMake 的中间产物（`.o`、`CMakeCache.txt`、`.ninja_*`）不入库，需要时按 `thirdparty/` 下的源码重新构建。

---

## 项目结构

```
GalleryAI/
├── app/                        # 宿主 App:媒体库 / 查看器 / 显影 / 搜索 / 设置
│   └── src/main/java/com/galleryai/
│       ├── data/               # MediaStore 扫描、拼贴行打包、Room DB、OCR、后台打标
│       ├── film/               # 胶片显影管线（DCP / X100VI / ARRI / FotuFilm / AnyCam 对齐引擎）
│       ├── jtl/                # JTL 原生加速显影封装
│       ├── ui/                 # photos / albums / search / settings / components(液态玻璃)
│       └── viewmodel/
└── feature/composition/        # 可独立复用的构图 feature 模块
    └── src/main/java/com/galleryai/composition/
        ├── engine/             # ComposeEngine、CompositionRules、NimaScorer、SubjectSegmenter
        │   └── lut/            # Lut3D 采样、LutCatalog、LutApply、LutAiFusion
        ├── ai/                 # VisionEnhancer(云端 OpenAI 兼容协议)
        ├── ui/                 # analyze / crop / result 三页 + 路由自洽
        └── navigation/         # CompositionRoutes:宿主只需 navigate("composition/analyze/{uri}")
```

模块边界：`feature:composition` 通过 `compositionGraph(navController)` 把自己三条路由挂到宿主导航图上，分析 → 裁剪 → 结果全链路自治，宿主不感知内部跳转。

---

## 设计约束（改动前请读）

- **不要开启 R8 混淆**：`isMinifyEnabled = false` 是刻意的。配套的 Xposed/LSPosed 模块（PhoenixRenderEngine）按类名 hook 本应用，混淆后钩子会静默失效。发布包的流畅度收益来自非 debuggable（AOT/JIT 路径），与混淆无关。
- **采样不分配内存**：`Lut3D` 三线性采样结果写入调用方数组。构图链路上每候选数 MB 的临时分配会直接变成 GC/带宽瓶颈。
- **坐标系口径**：`Lut3D` 的坐标与输出都是**非线性 sRGB 编码值 0..1**，内存序 `[b][g][r]`，与 `.cube` 行序一致。改色彩空间转换前先看 `LutApply` 文档。
- **ONNX EP 只用 CPU**：实测 XNNPACK EP 在 createSession 阶段会触发 ORT C++ 层 `std::terminate`（不可被 Java catch 捕获），不要加「EP 失败自动回退」的假设。

更多架构细节见 [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md)，版本历史见 [`CHANGELOG.md`](CHANGELOG.md)。

---

## 测试

```bash
./gradlew :app:testDebugUnitTest :feature:composition:testDebugUnitTest
```

约 490 个 JVM 单测（`:app` 122 项 + `:feature:composition` 371 项），覆盖构图规则、裁剪几何、LUT 采样与 AI 融合（含 `lut_parity.json` 对拍）、胶片显影引擎、DNG 元数据、搜索索引、EXIF 变换、评分降级与取消语义。

---

## 捐赠

捐赠完全自愿。**是否捐赠不会影响项目的功能、下载、更新、使用权限或问题反馈，任何功能均不会以捐赠为前提。**

收到的捐赠将全部用于购买 Token，以支持后续开发、调试和验证。捐赠不构成购买行为，也不附带功能、进度、支持优先级或其他回报承诺。

<img width="1260" height="1890" alt="1788187629390" src="https://github.com/user-attachments/assets/674f8f2f-c9a1-4d00-be90-caef6537ded5" />

---

## 许可证

本项目代码主要采用 **MIT** 许可证，见 [`LICENSE`](LICENSE)；部分派生模块遵循 **GPL-3.0-or-later**，第三方依赖、模型与资产的许可声明见 [`NOTICE`](NOTICE)。
