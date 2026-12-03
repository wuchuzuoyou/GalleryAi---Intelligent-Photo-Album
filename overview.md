# GalleryAI v3.3.13 交付说明：小米「分级加载」方案评估 —— 实测证伪，全部回退

> 来源：`F:\work\小米相册照片元数据与云下载_分析报告.md`（反编译 com.miui.gallery 4.3.1.18）

## 结论（TL;DR）

按小米方案在查看器与网格完整实施了分级加载（THUMBNAIL → ORIGIN、checkValidFile 式复用、邻页预铺、网格 placeholder），随后真机 A/B 实测**证伪**：本地文件场景下无任何收益，反而在冷缓存路径上更慢。**全部代码已回退**，本版净改动仅版本号（vc53/3.3.13）+ 清除调试日志，无功能变更。

## 实施内容（已回退）

| 机制 | 小米做法 | 我们的实施 |
|---|---|---|
| 分档加载 | micro 270 / thumbnail 1080 / origin | 查看器 1024 档（≤`MAX_THUMB_SIZE` 走 `loadThumbnail` 2-8ms）→ 原图档挂 `placeholderMemoryCacheKey` 无缝升级 |
| 复用更高档 | `checkValidFile` | 原图已在内存缓存时跳过中间档 |
| HDR 判定 | — | 仅原图档就绪后上报 `hdrPages`（缩略图不带 gainmap） |
| 邻页预铺 | MICRO/THUMBNAIL 轻量路径 | 翻页预铺左右邻页 1024 缩略图，不预铺原图 |
| 网格先小后大 | — | 全尺寸请求挂 96px 低清缓存作 placeholder |

## A/B 实测数据（真机 <device>，Xiaomi 14 Ultra）

| 场景 | 基线（直接解原图） | 分级方案 | 结论 |
|---|---|---|---|
| 查看器冷缓存首帧 | 213ms | THUMB 218ms / ORIGIN 到位 427ms | 无收益反更慢 |
| 查看器热缓存翻页 | 流畅、连拍截图无空白期 | THUMB 命中 2ms | 基线本就无空白 |
| 网格快滚黑区占比 | 14-52% | 14-52%（黑区是照片深色内容本身，非加载空白；占位格 0/48） | 症状不存在 |

**根因**：小米三档方案为「云端下载」设计——270KB 缩略图 vs 12MB 原图的差距在网络传输。本应用照片全部为本地文件，`loadThumbnail` 与直接解原图都走本地 IO，无网络差距可消除，分档只剩多余的中间解码。

## 保留的经验（代码已回退，结论入库）

1. `placeholderMemoryCacheKey` / `memoryCacheKey` 是 `ImageRequest.Builder` / `ImageRequest` 的**成员方法**，不是扩展属性 —— 加 import 会 Unresolved reference。
2. **Coil 2.7.0 已移除 `priority` / `Priority`** API（遍历全部 coil aar 确认无 `Priority.class`）。
3. 评估性能方案前先测「症状是否存在」：网格黑区是照片内容而非加载空白；查看器基线本就无空白期 —— 没有症状就没有优化空间。

## 验证状态：已完成 ✅

- release 编译 BUILD SUCCESSFUL，APK 产出（vc53 / 3.3.13）
- 已清 TEMP_DIAG / FSDiag / TieredLoad 全部调试埋点（grep 确认无残留）
- 真机回归：快滚 janky 0.12%（1/860 帧）；拖动条从 20260911 成功跳到 19552994（最早批）
- 装机 vc53 确认无崩溃

## 最终改动文件

- `app/build.gradle.kts` — versionCode 53 / versionName 3.3.13
- `CHANGELOG.md` — v3.3.13 条目（评估与回退结论）
