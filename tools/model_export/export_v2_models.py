#!/usr/bin/env python3
"""
GalleryAI 智能构图 v2.0 —— Phase 2 端侧模型 ONNX 导出与算子校验脚手架。

用途:
  1. 将 YOLO11n-pose 导出为轻量端侧 ONNX（Opset 17 / 384x384），放至
     feature/composition/src/main/assets/models/yolo11n_pose.onnx；
  2. 将 GAICv2 MobileNetV2 (`GAIC-mobilenetv2-reddim16.pth`) 的 RoIAlignAvg / RoDAlignAvg
     以纯 PyTorch `grid_sample + avg_pool2d` 拆解导出为纯标准 Opset 17 ONNX，放至
     feature/composition/src/main/assets/models/gaic_mobilenetv2.onnx。

运行前置依赖:
  pip install torch torchvision onnx onnxruntime ultralytics gdown
"""

from __future__ import annotations

import argparse
from pathlib import Path


def check_deps() -> dict[str, bool]:
    status = {}
    for pkg in ("torch", "torchvision", "onnx", "onnxruntime", "ultralytics"):
        try:
            __import__(pkg)
            status[pkg] = True
        except Exception:
            status[pkg] = False
    return status


def export_yolo11n_pose(out_dir: Path, imgsz: int = 384) -> Path:
    from ultralytics import YOLO  # type: ignore
    import onnx  # type: ignore

    out_dir.mkdir(parents=True, exist_ok=True)
    model = YOLO("yolo11n-pose.pt")
    exported = model.export(format="onnx", imgsz=imgsz, opset=17, simplify=True, dynamic=False)
    dst = out_dir / "yolo11n_pose.onnx"
    Path(exported).replace(dst)

    m = onnx.load(str(dst))
    ops = sorted({n.op_type for n in m.graph.node})
    print(f"[YOLO11n-pose] exported -> {dst} ({dst.stat().st_size / 1e6:.2f} MB), ops={len(ops)}")
    return dst


def export_gaic_mobilenetv2(out_dir: Path, ckpt_path: Path) -> Path:
    import onnx  # type: ignore
    import torch  # type: ignore
    import torch.nn as nn  # type: ignore
    import torch.nn.functional as F  # type: ignore
    from torchvision.models.mobilenetv2 import mobilenet_v2 as MobileNetV2  # type: ignore

    class MobileNetV2Base(nn.Module):
        def __init__(self) -> None:
            super().__init__()
            model = MobileNetV2(weights=None)
            self.feature3 = nn.Sequential(model.features[:7])
            self.feature4 = nn.Sequential(model.features[7:14])
            self.feature5 = nn.Sequential(model.features[14:-1])

        def forward(self, x: torch.Tensor):
            f3 = self.feature3(x)
            f4 = self.feature4(f3)
            f5 = self.feature5(f4)
            return f3, f4, f5

    class PureRoIAlignAvg(nn.Module):
        def __init__(self, aligned_h: int = 9, aligned_w: int = 9, spatial_scale: float = 1.0 / 16.0):
            super().__init__()
            self.ah = aligned_h + 1
            self.aw = aligned_w + 1
            self.scale = spatial_scale

        def forward(self, feat: torch.Tensor, boxes: torch.Tensor) -> torch.Tensor:
            H = feat.shape[2]
            W = feat.shape[3]
            K = boxes.shape[0]
            Hf = H.to(feat.dtype) if isinstance(H, torch.Tensor) else float(H)
            Wf = W.to(feat.dtype) if isinstance(W, torch.Tensor) else float(W)
            x1 = boxes[:, 0] * self.scale
            y1 = boxes[:, 1] * self.scale
            x2 = boxes[:, 2] * self.scale
            y2 = boxes[:, 3] * self.scale
            rw = torch.clamp(x2 - x1 + 1.0, min=0.0)
            rh = torch.clamp(y2 - y1 + 1.0, min=0.0)
            bh = rh / float(self.ah - 1)
            bw = rw / float(self.aw - 1)
            ph = torch.arange(self.ah, dtype=feat.dtype, device=feat.device).view(1, self.ah, 1)
            pw = torch.arange(self.aw, dtype=feat.dtype, device=feat.device).view(1, 1, self.aw)
            h = ph * bh.view(K, 1, 1) + y1.view(K, 1, 1)
            w = pw * bw.view(K, 1, 1) + x1.view(K, 1, 1)
            gx = (2.0 * w / (Wf - 1.0) - 1.0).expand(K, self.ah, self.aw)
            gy = (2.0 * h / (Hf - 1.0) - 1.0).expand(K, self.ah, self.aw)
            grid = torch.stack((gx, gy), dim=-1)
            sampled = F.grid_sample(
                feat.expand(K, -1, -1, -1), grid, mode="bilinear", padding_mode="border", align_corners=True
            )
            inb = ((h >= 0.0) & (h < Hf) & (w >= 0.0) & (w < Wf)).to(feat.dtype).unsqueeze(1)
            return F.avg_pool2d(sampled * inb, kernel_size=2, stride=1)

    class PureRoDAlignAvg(nn.Module):
        def __init__(self, aligned_h: int = 9, aligned_w: int = 9, spatial_scale: float = 1.0 / 16.0):
            super().__init__()
            self.ah = aligned_h + 1
            self.aw = aligned_w + 1
            self.scale = spatial_scale

        def forward(self, feat: torch.Tensor, boxes: torch.Tensor) -> torch.Tensor:
            H = feat.shape[2]
            W = feat.shape[3]
            K = boxes.shape[0]
            Hf = H.to(feat.dtype) if isinstance(H, torch.Tensor) else float(H)
            Wf = W.to(feat.dtype) if isinstance(W, torch.Tensor) else float(W)
            x1 = boxes[:, 0] * self.scale
            y1 = boxes[:, 1] * self.scale
            x2 = boxes[:, 2] * self.scale
            y2 = boxes[:, 3] * self.scale
            bh = (Hf - 1.001) / float(self.ah - 1)
            bw = (Wf - 1.001) / float(self.aw - 1)
            ph = torch.arange(self.ah, dtype=feat.dtype, device=feat.device).view(1, self.ah, 1)
            pw = torch.arange(self.aw, dtype=feat.dtype, device=feat.device).view(1, 1, self.aw)
            h = ph * bh
            w = pw * bw
            gx = (2.0 * w / (Wf - 1.0) - 1.0).expand(1, self.ah, self.aw)
            gy = (2.0 * h / (Hf - 1.0) - 1.0).expand(1, self.ah, self.aw)
            grid = torch.stack((gx, gy), dim=-1)
            base_rod = F.grid_sample(feat, grid, mode="bilinear", padding_mode="border", align_corners=True)
            inside = (
                (h >= y1.view(K, 1, 1)) & (h <= y2.view(K, 1, 1))
                & (w >= x1.view(K, 1, 1)) & (w <= x2.view(K, 1, 1))
            )
            mask = (~inside).to(feat.dtype).unsqueeze(1)
            return F.avg_pool2d(base_rod.expand(K, -1, -1, -1) * mask, kernel_size=2, stride=1)

    class GAICMobileNetV2Export(nn.Module):
        def __init__(self) -> None:
            super().__init__()
            self.Feat_ext = MobileNetV2Base()
            self.DimRed = nn.Conv2d(448, 16, kernel_size=1, padding=0)
            self.RoIAlign = PureRoIAlignAvg(9, 9, 1.0 / 16.0)
            self.RoDAlign = PureRoDAlignAvg(9, 9, 1.0 / 16.0)
            self.FC_layers = nn.Sequential(
                nn.Sequential(nn.Conv2d(32, 768, kernel_size=9, padding=0), nn.ReLU(inplace=True)),
                nn.Sequential(nn.Conv2d(768, 128, kernel_size=1), nn.ReLU(inplace=True)),
                nn.Conv2d(128, 1, kernel_size=1),
            )

        def forward(self, im_data: torch.Tensor, boxes: torch.Tensor) -> torch.Tensor:
            f3, f4, f5 = self.Feat_ext(im_data)
            f3 = F.interpolate(f3, size=f4.shape[2:], mode="bilinear", align_corners=True)
            f5 = F.interpolate(f5, size=f4.shape[2:], mode="bilinear", align_corners=True)
            cat_feat = torch.cat((f3, f4, 0.5 * f5), 1)
            red_feat = self.DimRed(cat_feat)
            roi_feat = self.RoIAlign(red_feat, boxes)
            rod_feat = self.RoDAlign(red_feat, boxes)
            return self.FC_layers(torch.cat((roi_feat, rod_feat), 1)).reshape(-1)

    out_dir.mkdir(parents=True, exist_ok=True)
    net = GAICMobileNetV2Export()
    net.load_state_dict(torch.load(str(ckpt_path), map_location="cpu"), strict=True)
    net.eval()

    dst = out_dir / "gaic_mobilenetv2.onnx"
    dummy_img = torch.randn(1, 3, 256, 384)
    dummy_boxes = torch.tensor([[10.0, 10.0, 350.0, 240.0], [100.0, 80.0, 220.0, 180.0]], dtype=torch.float32)
    torch.onnx.export(
        net,
        (dummy_img, dummy_boxes),
        str(dst),
        input_names=["image", "boxes"],
        output_names=["scores"],
        dynamic_axes={"image": {2: "H", 3: "W"}, "boxes": {0: "K"}, "scores": {0: "K"}},
        opset_version=17,
        dynamo=False,
    )
    m = onnx.load(str(dst))
    ops = sorted({n.op_type for n in m.graph.node})
    print(f"[GAIC-MobileNetV2] exported -> {dst} ({dst.stat().st_size / 1e6:.2f} MB), ops={len(ops)}")
    return dst


def main() -> None:
    parser = argparse.ArgumentParser(description="Export v2.0 ONNX models for GalleryAI")
    parser.add_argument("--out", type=Path, default=Path("feature/composition/src/main/assets/models"))
    parser.add_argument("--check", action="store_true", help="Only verify installed Python ML stack")
    parser.add_argument("--yolo", action="store_true", help="Export YOLO11n-pose Opset 17 ONNX")
    parser.add_argument("--gaic", type=Path, help="Path to GAIC-mobilenetv2-reddim16.pth to export GAIC ONNX")
    args = parser.parse_args()

    deps = check_deps()
    print("Python ML dependency check:", deps)
    if args.check:
        return
    if args.yolo:
        if not (deps["ultralytics"] and deps["onnx"]):
            raise SystemExit("Missing dependencies: pip install torch torchvision onnx onnxruntime ultralytics")
        export_yolo11n_pose(args.out)
    if args.gaic:
        if not (deps["torch"] and deps["torchvision"] and deps["onnx"]):
            raise SystemExit("Missing dependencies: pip install torch torchvision onnx onnxruntime")
        export_gaic_mobilenetv2(args.out, args.gaic)


if __name__ == "__main__":
    main()
