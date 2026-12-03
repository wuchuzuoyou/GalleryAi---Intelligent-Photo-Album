# DCP 相机外观：光子相机逆向 + GalleryAI 落地

**日期**：2026-11-25 　**版本**：vc202 / v4.11.0（真机未验）
**样本**：`base.apk` = `com.hinnka.mycamera` 1.29.0（光子相机，62.2 MB）
**输入 profile**：Xiaomi 17 Ultra 超广角 / 主摄 / 长焦 Adobe Standard（各 ~120 KB）
**代码**：`app/src/main/java/com/galleryai/dcp/`、`tools/dcp/`

---

## 1. 一句话结论

光子相机**没有自己实现 DCP 解析**：它把 Adobe DNG SDK 编进 `libmy-native-lib.so`
（可见 `dng_camera_profile::ReadHueSatMap`、`HueSatMapForWhite_Dual`、
`NormalizeForwardMatrix`、`RefBaselineHueSatMap` 等符号），用 `DcpNativeBridge.parseDcpToJson`
把 profile 摊平成 JSON 交给 Kotlin，再上传成 `sampler3D` 纹理，由 GLSL 在
**ProPhoto 工作空间**里按 Adobe 的顺序施加：HueSatMap → 曝光偏移 → LookTable → ProfileToneCurve。

GalleryAI 不能照抄——它处理的是**已显影的 JPEG/HEIF**，不是传感器 RAW。所以本模式只搬
profile 的「外观层」（HueSatMap / LookTable / ToneCurve / BaselineExposure），
相机矩阵（ColorMatrix / ForwardMatrix）不参与，见 §4。

---

## 2. 证据链

| 证据 | 内容 |
|---|---|
| APK 包名 | `com.hinnka.mycamera`，versionCode 170 / 1.29.0，minSdk 30 |
| 内置 profile | `assets/dcp/` 10 份：Canon R6 III、Pixel 10 Pro XL、Hasselblad X1D-50、Leica M8、OPPO Find X8 Ultra、Panasonic DC-S9、RICOH GR IV×2、Samsung S26 Ultra、Xiaomi 17 Ultra Wide |
| 原生库 | `lib/arm64-v8a/libmy-native-lib.so` 含 DNG SDK 符号：`dng_camera_profile::ReadHueSatMap`、`HueSatMapForWhite_Dual/Triple`、`SetHueSatDeltas1/2/3`、`ValidForwardMatrix`、`NormalizeForwardMatrix`、`RefBaselineHueSatMap`、`BuildHueSatMapEncodingTable` |
| JNI 边界 | `Java_com_hinnka_mycamera_raw_DcpNativeBridge_parseDcpToJson`；Kotlin 侧类 `com.hinnka.mycamera.raw.DcpHueSatMap`、`DcpToneCurve`、`DcpTextureResources.uploadTexture`、`DcpNativeBridge` |
| 着色器 | `classes.dex` 里保留完整 GLSL 源码字符串（`#version 300 es/310 es`），共 224 段；含 `dngApplyHueSatMap`、`applyDcpHsvMap`、`applyAdobeProfilePipeline`、`applyAdobeCurve`、`adobeRgbTone`、`sampleProfileToneCurve` |
| 日志文案 | `Resolved RAW DCP plan in ProPhoto`、`RAW DCP render plan is not ProPhoto`、`DNG matrix policy selected ForwardMatrix`、`Ignoring unusable ForwardMatrix set; using ColorMatrix only`、`Ignoring ProfileToneCurve for Photon HDR capture` |
| 数据库字段 | `gallery_media.rawDcpId / editRawDcpId / rawProfileToneMap / rawDcpRenderPlan...`（Raw DCP 是持久化的编辑参数） |

> dex 里那 224 段 GLSL 是从 `classes.dex` 的字符串池直接捞出来的（`[\x09\x0a\x20-\x7e]{300,}` +
> `#version` 过滤），不是猜的；`dngApplyHueSatMap` 等函数的逐行语义可直接引用。

---

## 3. 光子相机的 DCP 管线（还原）

### 3.1 解析

1. `DcpNativeBridge.parseDcpToJson(bytes)` → DNG SDK `dng_camera_profile::ReadProfile` 级别的解析。
2. 双光源 profile（CalibrationIlluminant1 = StdA / 2 = D65）按白点用
   `HueSatMapForWhite_Dual` 插值出当前白平衡下的 HueSatMap（不是二选一）。
3. 输出给 Kotlin 的是：矩阵、dims、两张 HueSatMap、LookTable、ToneCurve、编码方式、
   baseline exposure offset。Kotlin 再 `uploadTexture` 成 `sampler3D`。

### 3.2 渲染（关键顺序）

```
RAW → 去马赛克/镜头阴影/坏点 → 归一化(黑白电平)
   → ColorMatrix 或 ForwardMatrix  ──►  ProPhoto(D50) 线性
   → ProfileHueSatMap（线性域，sampler3D）
   → ProfileLookTable（sampler3D）
   → ProfileExposureRamp / LinearGain（BaselineExposureOffset）
   → ProfileToneCurve（adobeRgbTone，保色相）
   → 引擎影调（PGTM/HDR/AgX…）→ 编码 sRGB
```

- **曝光那一步有两条分支**（`blob_2.glsl:249-259`，以 `uProfileExposureRampEnabled` 区分）：
  - 关闭：`HueSat → LookTable → 曝光`（曝光算子退化为 `color * uProfileExposureLinearGain`，
    即纯 `2^BaselineExposure` 增益）——**GalleryAI 走这条**；
  - 打开：`HueSat → 曝光 → LookTable`，曝光算子换成带黑位/肩部的 ramp
    （`black/radius/slope/qScale`），用于保高光的 HDR 通路。
  两条分支只有"曝光算子"和一个顺序差别；三份目标 profile 的 `BaselineExposureOffset = 0`
  （增益 1.0）时二者等价，所以对拍测试无法区分——以 GLSL 证据为准，不靠猜。

- **矩阵策略**：`ForwardMatrix` 可用就用它（`DNG matrix policy selected ForwardMatrix`），
  不可用/退化才回退 `ColorMatrix`；两者都不可用则单位矩阵。
- **HueSatMap 算子**：RGB→HSV（h∈[0,6)，s=Δ/max，v=max），查表得到
  `(色相偏移°, 饱和度倍率, 明度倍率)`，`h += Δ°·6/360`、`s *= ks`（clamp 0..1）、`v *= kv`。
  表轴为 hue(90) × sat(30) × value(1)：hue 首尾环绕，sat/value 端点复制；value>1 时才三线性。
- **HDR overrange**：`encodeProfileOverrangeValue(v)=v(256+v)/(256(1+v))` 把 >1 的值压进
  [0,1] 查表，出来再 `decode` 回，保证高光不被裁；`preserveHighlights` 时明度不 clamp。
- **ToneCurve**：不是逐通道曲线，而是 `adobeRgbTone` —— 只把 max/min 过曲线，
  mid 按 `(oldMid-oldMin)/(oldMax-oldMin)` 比例插值（dng_sdk 同款），避免去饱和。
- **AE 统计也走 profile**：`profileSceneInput()` 先矩阵 + HueSat，再加权
  `(20,40,1)/61` 求亮度，说明 DCP 参与曝光决策，而不只是"滤镜"。

### 3.3 三份目标文件的实测参数

| 项 | 值 |
|---|---|
| 容器 | `IIRC`（0x4352）私有魔数，布局同 TIFF（4 字节头 + IFD） |
| ColorMatrix1/2 | 有（StdA / D65），例：主摄 1.1728, -0.6534, -0.0214 / … |
| ForwardMatrix1/2 | 有（ProPhoto D50 正向矩阵） |
| HueSatMap | 90×30×1，Data1/Data2 各 8100 float |
| LookTable | 36×8×16，13824 float |
| ToneCurve / BaselineExposure | **无**（都是 0） |
| 表轴实际存储 | **hue 最慢 → sat → value 最快**（与部分文档"hue 最快"相反；错序会让整图泛绿） |
| 数值特征 | 饱和度倍率 1.0–1.9、明度倍率 1.0–1.6、色相偏移仅 ±2°；三份 "Adobe Standard" 的色相曲线完全一致，只差饱和/明度幅度 → 这批 profile 是**外观型/合成型**，不是 Adobe 官方标定曲线 |

> 实测这三份 profile 更像"高饱和 punch"预设：在已显影照片上平均 ΔE76 约 3.6（长焦）～25（纯色天空）。

---

## 4. GalleryAI 的取舍：只搬"外观层"

DCP 的 ColorMatrix 描述 **传感器线性 RGB → XYZ(D50)**，前提是白平衡前的 RAW。
对 JPEG 再乘一遍 = 二次显影：实测整图偏色、肤色发绿、白点被破坏（见 §6 的踩坑记录）。
因此新模式固定走：

```
sRGB/P3 编码值 → 线性 → ProPhoto(D50)
   → HueSatMap（双光源按权重插值）
   → LookTable
   → ProfileToneCurve（有才走 adobeRgbTone）
   → BaselineExposureOffset
   → 回原色域 → 编码
```

- **强度**：在线性 ProPhoto 域混合，`t=0` 逐像素位级等于输入（有单测）。
- **光源**：面板给「日光 D65 / 暖光 StdA」两档，即 Data2/Data1 的权重 1/0。
- **色域**：sRGB 源回 sRGB；Display P3 源解码保持 P3、走 P3 矩阵，成片不被压回 sRGB。
- **HDR**：源带 gainmap 时迁移到成片（渲染只作用于 SDR 底图），沿用 LUT 线口径。
- **文案不吹**：面板写"色相/饱和/影调层"，脚注明确"相机矩阵对已显影照片不施加"。

### 4.1 机型无关（v4.11.2）

外观层不含任何传感器/机身参数，所以"哪台机拍的"本来就不该影响可用性。v4.11.2 把残留的
机型耦合全部拆掉：

| 位置 | v4.11.0（有耦合） | v4.11.2（无关） |
|---|---|---|
| 物理焦距兜底 | `× 6.5`（17 Ultra 超广小底量级） | `× 2.6`（手机主摄像量级）：14 Ultra 主摄 8.7mm → 22.6mm |
| 可用性 | 面板提示"非 17 Ultra 照片…"，读起来像不支持 | 任何机型同一套逻辑，文案只说明来源 |
| 机身识别 | `model.contains("17 Ultra")` 决定「自动匹配」 | 只影响一句提示；认不出（EXIF 内部代号）就返回 null |
| 「自动」角标 | 按 `guess.lens`，默认值也会被标成自动 | 必须真读到 35mm 等效焦距才标 |

镜头阈值本身可跨机型复用：14 Ultra 的 12 / 23 / 75 / 120mm 与 17 Ultra 的 14 / 23 / 75mm
在 <18 / 18~50 / >50 三档里落点一致。相机内部代号（如 13 Ultra 的 `2304FPN6DC`）不做猜测，
因为猜错比不显示更糟。

---

## 5. 实现清单

| 文件 | 作用 |
|---|---|
| `app/src/main/java/com/galleryai/dcp/DcpProfile.kt` | TIFF/IFD 解析（含 `IIRC` 容器）、profile 模型、三支镜头目录、EXIF 焦距自动选镜头 |
| `app/src/main/java/com/galleryai/dcp/DcpRenderer.kt` | 唯一渲染口径：矩阵、8bit 解码表、4096 段编码表、HSV 表采样、adobeRgbTone、分条带多线程 |
| `app/src/main/java/com/galleryai/viewmodel/DcpViewModel.kt` | 底图解码、预览节流(60ms)、强度/光源、全图导出（P3/EXIF/gainmap） |
| `app/src/main/java/com/galleryai/ui/photos/DcpProfileSheet.kt` | 底部面板：三镜头卡 + 光源 + 强度 + 按住对比 + 保存 |
| `app/src/main/java/com/galleryai/ui/photos/PhotoViewerScreen.kt` | 顶栏 `DCP` 入口、面板宿主、预览覆盖层优先级（DCP > HNCS > LUT）、HDR 强制 SDR、返回/翻页清理 |
| `feature/composition/.../MiuiIcons.kt` | 新增 `MiDcp`（机身+镜头圈），与 `MiTune`/`MiLut` 区分 |
| `app/src/test/java/com/galleryai/dcp/DcpRendererTest.kt` | 解析断言、705 色对拍、中性色、strength=0 位级恒等 |
| `tools/dcp/dcp_reference.py` | Python 参考实现（母本），CLI：`inspect` / `render` |
| `tools/dcp/gen_fixtures.py` | 生成 `app/src/test/resources/dcp_fixture.tsv` |
| `app/src/main/assets/dcp/*.dcp` | 三份 profile（360 KB） |

性能：预览按屏幕长边解码并封顶 2048；渲染分条带跑在 2–6 个 daemon 线程上；
导出走原图全分辨率（`decodeRegion` → 渲染 → `saveBitmap`）。

---

## 6. 验证与踩坑

**已做**

1. Python 参考实现 ↔ Kotlin 渲染器 **705 组颜色**（6³ 立方 + 灰阶 + 肤色/天空/植被）
   在 3 组参数（strength 1 / 0.6、光源 D65 / StdA）下逐像素一致，容差 ≤2/255。
2. 中性灰阶（12–255）在 strength=1 下通道差 ≤3/255 —— profile 不污染白点。
3. `strength=0` 位级恒等（覆盖"关闭"语义）。
4. 三张基准图 A/B（Python 侧）：ΔE76 均值 3.65 / 9.21 / 25.18（广角 profile），
   天空类高饱和场景变化最大，符合"高饱和外观"的预期。

**踩过的坑（都留了防线）**

| 坑 | 症状 | 处置 |
|---|---|---|
| 表轴顺序按文档"hue 最快"读 | 整图泛绿、白衬衫变青 | 用总变差法在 10 份 DCP 上判定实际为 hue 最慢；解析器按实测顺序 |
| sRGB→ProPhoto 矩阵转置/合成顺序错 | 中性灰被染色（ProPhoto 里白=0.64,1.32,1.03） | 单测固化"中性保持"，矩阵改为行主序 + 正确乘法顺序 |
| 对 JPEG 施加 ColorMatrix | 肤色发绿、整体偏色 | 架构上就不做；面板文案写明 |
| `profile.poolSize` | 编译错（ExecutorService 无此属性） | 线程数单独存 `workerCount` |
| KDoc 里写 `assets/dcp/*.dcp` | Kotlin 嵌套注释 → "Unclosed comment" | 改成"assets/dcp 目录下的三份 .dcp" |

5. **桌面吞吐基线（v4.11.1 补测，`DcpPerfDumpTest`）**：

   | 配置 | 规模 | 线程 | 桌面 JVM 中位 |
   |---|---|---|---|
   | DCP 预览（当前参数） | 2.82 MP（长边 2048） | 6 | 105–114 ms（25–27 MP/s） |
   | LUT 预览（已上线参数） | 4.61 MP（1440p 长边） | 1 | ≈129 ms（由 2.82MP 的 79ms 折算） |

   逐像素成本 DCP ≈ LUT 的 8.8 倍（两张 HSV 表各 8 点取样 + 两次 HSV 往返），
   但线程数是 LUT 的 6 倍，wall time 反而持平或略优 —— **2048 封顶的规模选择站得住**，
   不必先降分辨率。真机数字仍以 `Dcp` tag 为准。

6. **高光截断影响实测**：主摄 profile 的 `val` 倍率最高 1.87，但真实样张里 `v*mv` 最大
   只到 1.00（img_03）/ 1.04（img_12），被内层"压回 1"的像素中"原本 v<0.95、有梯度可压"
   的占 0.0%。即这条 SDR 语义不导致高光压平，不做改动（光子相机 HDR 通路的
   overrange 编解码对我们无收益）。

7. **profile 资产性质（v4.11.1 实测统计，推翻"官方标定"的假设）**：

   | 表 | hue | sat | val |
   |---|---|---|---|
   | HueSat(StdA) | −1.96…+2.00° | 1.000…2.265 | 1.000…2.173 |
   | HueSat(D65) | −1.96…+2.00° | 1.000…1.962 | 1.000…1.866 |
   | LookTable | −18.48…+18.48° | 0.782…1.000 | 1.000…1.000 |

   HueSat 的 sat/val **最小值恰好 1.000**（只增不减），LookTable 的 sat **最大值恰好 1.000**
   （只减不增）、hue 完全对称 —— 真实 Adobe 标定 profile 的表是双边的。结论：这三份是
   "生成的外观增强 profile"，不是官方标定。100% 强度即原作者的设计值，但套在已显影
   JPEG 上偏重（img_12 灰蓝天空 → 浓蓝，平均饱和度 0.155 → 0.254）。若真机验收觉得过，
   **改默认强度（如 0.6）比改渲染口径更合适**——数据不动，只动默认值。

**未做（必须补）**

- 真机验证：打包时 `adb devices` 为空。需在 <device> 上验：入口可见性、面板高度与照片让位、
  滑杆跟手度、按住对比、保存后 EXIF/色域、P3 照片预览与成片是否一致、连续切换三支 profile
  是否有内存累积。
- 真机性能：预览（≤2048）与导出（12MP/50MP）耗时要打日志实测，`Dcp` tag 已埋
  `render ... in Xms` / `export ... cost=Xms`。若单帧 >300ms，优先做"中间结果缓存"而非降分辨率：
  改强度只需线性混合 + 回矩阵，可把成本降到 1/4~1/5。

---

## 7. 后续可做

0. **强度改增量渲染**（v4.11.1 已评估，未做）：把"profile 已作用"的 ProPhoto 线性结果缓存成
   16bit 定点缓冲，改强度时只做 `w + (p-w)*t` + 回矩阵 + 编码。内存代价 3 通道 × 2.8MP ≈ 17MB，
   收益是滑杆从 ~110ms 降到 ~25ms（桌面口径）。触发条件：真机实测单帧 >300ms。

1. **DNG/RAW 输入走完整 DCP**：`HncsSource` 已能解 RAW，但 libraw 当前输出的是
   已显影 sRGB。若要"真·相机显影"，需要拿到线性相机 RGB（`raw_image` + `cam_mul`），
   才能正当使用 ColorMatrix/ForwardMatrix，并与 HNCS 的 Lab 管线分层。
2. **profile 强度曲线**：现在强度是线性混合；Adobe 的"amount"语义在感知域更均匀，
   可加一版 sRGB 域混合做对照（改一处即可，但要重跑对拍）。
3. **自定义 DCP 导入**：解析器已通用（支持 tone curve / baseline exposure / 单光源），
   只差文件选择器 + 持久化。
4. **白点更聪明的插值**：现在只有两档光源；可按 EXIF 色温或画面估计 CCT，
   在 Data1/Data2 间连续插值（`HueSatMapForWhite_Dual` 的做法）。
