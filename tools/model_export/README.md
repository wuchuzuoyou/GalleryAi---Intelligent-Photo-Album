# Phase 2 端侧模型导出指引 (`tools/model_export`)

1. 当前工程使用 `com.microsoft.onnxruntime:onnxruntime-android:1.19.2`（CPU EP + 多线程），端侧导出需遵守：
   - **ONNX Opset**：固定 Opset 17 / 18，静态输入尺寸以减少内存抖动；
   - **GAICv2 / CACNet**：将 PyTorch 源码里的 `RoDAlign` 替换为标准 `torchvision.ops.roi_align` 组合或整图池化差值，避免导出自定义 CUDA 算子；
   - **YOLO11n-pose**：`python tools/model_export/export_v2_models.py --yolo` 一键导出至 `feature/composition/src/main/assets/models/`，后续直接接入 [HardConstraintFilter.kt](../../feature/composition/src/main/java/com/galleryai/composition/ranking/HardConstraintFilter.kt) 的 `PoseKeypoints17` 接口。

2. 验证当前 Python 环境依赖：
```powershell
python tools/model_export/export_v2_models.py --check
```
