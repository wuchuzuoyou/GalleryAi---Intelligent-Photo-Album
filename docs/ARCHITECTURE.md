# GalleryAI 架构梳理

> 面向第一次接手代码的人。读完这份文档应该能定位「某个功能在哪、改它要动哪几处」。
> 版本：3.10.20（versionCode 109）

## 1. 模块划分

| 模块 | 类型 | 职责 | 规模 |
|---|---|---|---|
| `:app` | application | 媒体库浏览、查看器、搜索、设置、相册/收藏 | 约 9.5k 行 / 45 文件 |
| `:feature:composition` | library | 构图分析、裁剪、LUT 调色、结果页、云端 AI | 约 15k 行 / 45 文件 |

依赖方向单向：`app → feature:composition`。composition 不反向依赖宿主，通过
`CompositionRoutes` + `compositionGraph()` 把三条路由挂进宿主的 NavHost，
分析 → 裁剪 → 结果全链路自治（`feature/.../navigation/CompositionRoutes.kt`）。

```
宿主 navigate("composition/analyze/{uri}")
     └─ composition 内部: analyze → crop → result（结束后清掉两级栈）
```

## 2. `:app` 包结构

```
com.galleryai/
├── GalleryAiApp.kt          @HiltAndroidApp
├── MainActivity.kt          setContent { AppNavHost() },edge-to-edge
├── data/
│   ├── MediaRepository.kt       MediaStore 查询 + ContentObserver + 打标调度
│   ├── MediaStoreScanner.kt     分页游标扫描
│   ├── MediaStoreThumbFetcher.kt 缩略图抓取
│   ├── MediaPacking.kt          justified 拼贴行打包(**纯函数**,单测覆盖)
│   ├── db/GalleryDatabase.kt    Room:收藏表 + 标签表
│   ├── tagging/                 ML Kit 图像标注 + WorkManager 后台打标
│   └── ocr/OcrIndexer.kt        中文 OCR 全文索引
├── ui/
│   ├── AppNavHost.kt            导航图 + SharedTransitionLayout
│   ├── MainScreen.kt            底部导航容器
│   ├── photos/                  PhotosScreen(拼贴页) / PhotoViewerScreen /
│   │                            ZoomableImage / FastScroller / HdrXdr /
│   │                            VideoPlayer / ViewerLutSheet / MediaPermissionGate
│   ├── albums/                  CollectionsScreen / AlbumDetailScreen / FavoritesScreen
│   ├── search/                  SearchScreen / TimeQuery(「去年夏天」类时间语义)
│   ├── settings/                SettingsScreen / AnimationSettingsScreen /
│   │                            GlassSettingsScreen / LutLibraryScreen
│   └── components/              MediaThumbnail / GlassNavBar(液态玻璃) /
│                                SelectionBars / SelectionDragSelect /
│                                DragGestureInspector / liquid/DampedDragAnimation
├── ui/animation/                OppoInterpolators(曲线) / SharedScopes(共享元素)
└── viewmodel/                   LibraryViewModel / SearchViewModel / ViewerLutViewModel
```

## 3. `:feature:composition` 包结构

```
com.galleryai.composition/
├── engine/
│   ├── ComposeEngine.kt          编排层:并发调度候选、汇总评分(核心入口)
│   ├── CompositionRules.kt       规则评分各轴(三分/水平/主体/留白/引导线…)
│   ├── CropCandidateGenerator.kt 候选裁剪框生成
│   ├── CropGeometry.kt           裁剪几何运算(旋转/框变换,单测覆盖)
│   ├── RotationMath.kt           旋转与拉直数学
│   ├── WindowScorer.kt           滑窗打分
│   ├── HeatmapPolicy.kt          热力图策略
│   ├── SubjectSegmenter.kt       U²-Net 主体分割(ONNX,缺失则降级)
│   ├── SubjectProtection.kt      主体保护:裁剪不得切掉主体
│   ├── FaceAnalyzer.kt           ML Kit 人脸检测
│   ├── NimaScorer.kt             NIMA 美学评分(ONNX,缺失则降级)
│   ├── ScenePresets.kt           场景预设
│   ├── CompositionAdvisor.kt     建议文案生成
│   ├── CritiquePhrases.kt        评议话术
│   ├── CompositionSession.kt     一次分析的会话状态
│   ├── AnalysisCache.kt          分析结果缓存
│   ├── AnalysisFailure.kt        失败语义(可重试/永久失败)
│   ├── CompositionWarmup.kt      预热(模型/内核)
│   ├── CompositionMetrics.kt     耗时与质量埋点
│   └── lut/                      见下节
├── ai/
│   ├── VisionEnhancer.kt         云端 OpenAI 兼容协议调用 + VisionConfig
│   └── VisionCache.kt            云端结果缓存
├── ui/  analyze / crop / result / lut / icons
├── viewmodel/  AnalyzeViewModel / CropViewModel / ResultViewModel
├── model/CompositionScore.kt     评分数据模型
├── data/CompositionFeedbackDb.kt 采纳埋点(feature 自有 Room,与宿主库分离)
└── util/  Cancellation.kt / ImageUtils.kt
```

### 3.1 LUT 子系统（`engine/lut/`）

| 文件 | 职责 |
|---|---|
| `Lut3D.kt` | 33³ LUT 数据 + **三线性采样**（写调用方数组，零分配）；内存序 `[b][g][r]` |
| `LutCatalog.kt` | 内置 LUT 目录，**由 `tools/lut/gen_kotlin.py` 生成，不要手改** |
| `LutProfile.kt` | 单个 LUT 的画像：场景 / 意图 / 暖偏移 / 拼图指纹 |
| `LutAssets.kt` | `assets/luts/{id}.png` 拼图 → `Lut3D`，懒加载常驻 |
| `CubeParser.kt` | `.cube` 解析（用户导入） |
| `LutApply.kt` | 像素应用管线（sRGB 口径在此定义） |
| `LutProfiler.kt` | LUT 画像探针（与 Python 侧 `scan_luts.py` 对拍） |
| `LutRecommender.kt` / `LutRecommendationService.kt` | 场景 + 色彩统计 → LUT 推荐 |
| `LutAiFusion.kt` | 与云端 AI 影调建议融合 |
| `ColorStats.kt` | 色彩统计（饱和度/色相分布，推荐输入） |
| `LutLibraryManager.kt` | 导入 LUT 的持久化与私有目录管理 |
| `TileWriter.kt` | 拼图写回（导入 LUT 转拼图） |

改 LUT 库的正确流程（**不要手改 `LutCatalog.kt`**）：

```
换 .cube → tools/lut/scan_luts.py → make_shortlist.py → lut_pack.py → gen_kotlin.py
```

`sourceSha1`（母 cube 指纹）与 `assetSha1`（拼图指纹）必须同批产出，否则采样结果
会静默错误而不报错。

## 4. 关键链路

### 4.1 构图分析链路

```
AnalyzeScreen ─ AnalyzeViewModel ─ ComposeEngine.analyze()
   ├─ 解码(分层/区域解码,受内存预算约束)
   ├─ CropCandidateGenerator 生成 N 个候选框(Semaphore 限并发,async/awaitAll)
   ├─ 每候选: CompositionRules(规则轴) + NimaScorer(美学) + SubjectSegmenter(主体)
   │           + FaceAnalyzer(人脸) → CompositionScore
   ├─ SubjectProtection 过滤切掉主体的候选
   ├─ HeatmapPolicy / WindowScorer 打分排序
   ├─ (可选) VisionEnhancer 云端评议 → LutAiFusion / 结果增强
   └─ AnalysisCache 写入 → CompositionSession 持有结果
失败路径:AnalysisFailure 区分「可重试 / 永久失败」,UI 降级为离线结果,不阻塞不报错
```

### 4.2 导出链路

`CropScreen → ResultScreen`：裁剪几何（含旋转）→ LUT 应用 → JPEG q98 baseline
编码 → EXIF 继承 → Ultra HDR gainmap 保留 → 写回 MediaStore。

### 4.3 媒体库链路

`MediaRepository`（MediaStore + ContentObserver）→ Paging3 → `LibraryViewModel`
→ `PhotosScreen`：`MediaPacking` 把一页数据打包成 justified 行（纯函数，可单测），
捏合手势切密度挡，FastScroller 快速定位。

## 5. 性能与工程约束（改动前必读）

| 约束 | 原因 |
|---|---|
| `isMinifyEnabled = false`（**不要开 R8**） | 配套 Xposed/LSPosed 模块按类名 hook，混淆后钩子静默失效。release 流畅度收益来自非 debuggable，与混淆无关 |
| LUT 采样零分配 | 构图链路瓶颈是每候选数 MB 临时分配导致的 GC/带宽，不是算术 |
| ONNX 只用 CPU EP | 实测 XNNPACK EP 在 `createSession` 阶段触发 ORT C++ `std::terminate`（Java 无法 catch），「EP 失败自动回退」的假设不成立 |
| 分层解码内存预算 248MiB / 61MiB | 大图解码按区域进行，避免 OOM |
| 仅 arm64-v8a | APK 体积从 ~190MB 降到 ~60MB，降低传输损坏概率 |
| 拼贴密度 3.4 | 1.8 时代几乎全是两张/行的超大行；3.4 接近谷歌相册观感 |

## 6. 测试

```bash
./gradlew :app:testDebugUnitTest :feature:composition:testDebugUnitTest
```

- JVM 单测约 30 个（`unitTests.isReturnDefaultValues = true`，`android.util.Log` 不抛）
- 覆盖：构图规则轴、裁剪几何与降级、旋转数学、热力图策略、主体保护、
  LUT 三线性采样与 AI 融合（`lut_parity.json` 与 Python 侧对拍）、
  EXIF 变换、评分降级、取消语义
- 无 Instrumentation 测试

## 7. 工具脚本（`tools/`，非构建必需）

- `tools/lut/`：LUT 库扫描、筛选、拼图打包、Kotlin 目录生成（**LUT 维护入口**）
- 其余 `tools/*.py` / `tools/*.sh`：本机 adb 截图、帧率与耗时测量、APK 检查等
  一次性调试脚本，含大量本机绝对路径，**仅作参考**
