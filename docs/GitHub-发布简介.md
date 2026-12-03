# GalleryAI — GitHub 发布简介（可直接粘贴）

> 生成于 2026-11-21，基于仓库实测状态：`master` @ `81087e2`，vc201 / v4.10.2，174 commits，MIT。
> 敏感信息前置扫描已过：git 历史无 `.jks`/`keystore`，已跟踪文件中无明文 API Key。

---

## 1. 一句话定位

> **全离线的 Android 相册：谷歌相册观感 + 端侧 AI 构图 + 3D LUT 影调，照片不出设备。**

---

## 2. About（仓库简介栏，≤350 字符）

**中文（推荐）**

```
隐私优先的 Android 相册：justified 拼贴浏览 + Ultra HDR 查看器 + 端侧 AI 构图（YOLO11n-pose / GAIC / NIMA / U²-Net，ONNX Runtime CPU）+ 33³ 3D LUT 调色与 HDR 增益图保留导出。全部推理在本机完成，云端 AI 可选且默认关闭。Kotlin · Compose · Hilt · MIT
```

**英文（备选）**

```
A privacy-first Android gallery: Photos-style justified grid, Ultra HDR viewer, on-device AI composition (YOLO11n-pose, GAIC, NIMA, U²-Net via ONNX Runtime) and 33³ 3D LUT grading with HDR gain-map preserving export. Everything runs on-device; cloud AI is opt-in.
```

---

## 3. Topics

```
android  kotlin  jetpack-compose  gallery  photo-editor  onnxruntime
image-processing  3d-lut  privacy-first  offline-first  ultra-hdr  hilt
computer-vision  yolo  aesthetic-assessment  android-app
```

> 建议控制在 12 个以内；`3d-lut`、`offline-first`、`ultra-hdr` 是差异化标签，优先保留。

---

## 4. README 首屏简介（替换现有 README 前 11 行）

```markdown
# GalleryAI

[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
![Platform](https://img.shields.io/badge/Android-14%2B%20%C2%B7%20arm64--v8a-3ddc84)
![Kotlin](https://img.shields.io/badge/Kotlin-2.x-7f52ff)

**隐私优先的 Android 相册。** 谷歌相册式的照片流，加上一套完整跑在设备上的
AI 构图与影调工作流——所有模型都在本机推理，照片不出设备；云端视觉大模型是可选增强，
默认关闭，仓库不含任何凭据。

GalleryAI 把三件事做在同一个 App 里：

- **看得舒服**：justified 拼贴网格（3.4 密度）、捏合切挡、FastScroller 快滚、液态玻璃底栏；
  查看器支持 Ultra HDR / XDR 增益图与分层解码，大图不 OOM。
- **拍得更好**：端侧多模型协同——YOLO11n-pose 判断姿态与视线、GAICv2 做整图美学初筛、
  NIMA 打分、U²-Net 分割主体、ML Kit 找人脸，再交给构图规则轴与硬约束漏斗产出候选裁切。
  24 张基准图在小米 14 Ultra 上热态 P50 约 2.0 s。
- **调得准**：33³ 3D LUT 三线性采样（零分配）、`.cube` 导入、CIEDE2000 肤色安全校准；
  AI 只做推荐，渲染与导出走自研管线——JPEG q98 baseline、EXIF 继承、HDR gainmap 保留。

技术栈：Kotlin + Jetpack Compose + Hilt + Room + Paging3 + ONNX Runtime（CPU EP），
RAW 解码走 libraw NDK 模块，仅 arm64-v8a，Android 14（API 34）起。

- 当前版本：`versionName 4.10.2` / `versionCode 201`
- 许可证：MIT（模型与 LUT 资产不随仓库分发，构建时缺失会自动降级，见「资产需自备」）
```

> 首屏刻意不堆功能表格：GitHub 访客在前 20 行决定要不要 star，先给「是什么 + 凭什么可信」。

---

## 5. 英文简介（可作 `README.en.md` 或 About 展开）

```markdown
# GalleryAI

**A privacy-first Android gallery with on-device AI composition.**

A Photos-style justified grid, an Ultra HDR / XDR viewer, a multi-model AI framing
pipeline (YOLO11n-pose for pose & gaze, GAICv2 for scene-level aesthetics, NIMA for
aesthetic scoring, U²-Net for subject segmentation, ML Kit for faces), and a 33³ 3D LUT
grading engine with CIEDE2000 skin-safe calibration.

Every model runs locally through ONNX Runtime's CPU EP — photos never leave the device.
Cloud vision models are strictly opt-in, disabled by default, and the repository ships
no credentials. Exports preserve EXIF and the Ultra HDR gain map.

Kotlin · Jetpack Compose · Hilt · Room · Paging3 · ONNX Runtime · libraw (NDK) · MIT
```

---

## 6. 首个 Release 文案（v4.10.2 / vc201）

```markdown
## GalleryAI v4.10.2 — first public build

First open-source snapshot of GalleryAI: a privacy-first Android gallery with
on-device AI composition and 3D LUT grading.

**Composition v2.0**
- YOLO11n-pose + GAICv2 MobileNetV2 on-device models (pure ONNX, opset 17)
- Three orthogonal crop slots with abstention gating; hard-constraint shortlist funnel
- Native C++17 LSD horizon estimation (`libcomposition_geom`, arm64-v8a / x86_64)
- Side-face gaze inference fallback; head-to-edge safety constraint
- Three-tier privacy modes with a cloud kill-switch for sensitive directories

**Performance (Xiaomi 14 Ultra, 24-image benchmark)**
- Warm P50 7,928 ms → 2,055 ms across v4.10.0 → v4.10.2
- ONNX Runtime native allocations after release: 129 MB → 41 MB

**Notes**
- 405 JVM unit tests, all green
- Models and LUT assets are NOT bundled (licensing) — the app degrades gracefully
- arm64-v8a only, Android 14+ (API 34)
```

---

## 7. 发布前需要先修的事实漂移（否则简介写不实）

| 位置 | 现状 | 应为 |
|---|---|---|
| `README.md:7` | `versionName 3.10.20` / `versionCode 109` | `4.10.2` / `201` |
| `README.md:71` | "LUT 拼图（34 个 PNG）" | 仓库实际不含 LUT（已 gitignore），不要写死数量 |
| `README.md:118` | "约 30 个 JVM 单测" | 405 个（`:app` 37 + `:feature:composition` 368） |
| `README.md` 功能表 | 缺构图 v2.0（YOLO pose / GAIC / NDK LSD / 私密熔断） | 补一行或指向 CHANGELOG |
| `docs/ARCHITECTURE.md:4` | "版本 3.10.20（vc109）" | 已落后 90 余个版本，模块表缺 `perception/ ranking/ cloud/ geometry/` |

---

## 8. 两个发布前提醒

1. **商标**：`watermark/` 下有 `HasselbladRenderer` / `LeicaRenderer`（相机水印逆向），
   README 目前**未提及**，这是稳妥的做法。若要在简介里写水印能力，建议改称「相机水印模板」
   并去掉厂商名；`NOTICE` 已有第三方声明，但商标使用仍建议保守。
2. **远端**：`origin` 指向本地 `galleryai-full-history.bundle`，本地 `master` 领先 12 个提交。
   建 GitHub 仓库后应新增 `github` 远端再 push，**不要**覆盖 origin，否则丢失本地 bundle 备份链。
