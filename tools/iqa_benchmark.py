# -*- coding: utf-8 -*-
"""
v3.6 NIMA 换代评测:候选 IQA 模型在基准集上的横向对比(PC 离线)。

模型:
  nima  —— 线上模型(MobileNet V1 224 NHWC,/127.5-1,输出 10 维 softmax,EMD 均值 1-10)
  musiq —— 候选(IQA-PyTorch 单尺度导出,NCHW [N,3,224,224],ImageNet 归一化,输出 0-100 标量)

指标:分数分布 / 两两 Spearman 排序相关性 / PC 单图延迟 / 模型体积。
用法:python tools/iqa_benchmark.py [--images benchmark_set]
结论写档:换代评估报告(仓库根目录)。
"""
import argparse
import csv
import os
import time

import numpy as np
from PIL import Image
import onnxruntime as ort

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
NIMA_PATH = os.path.join(
    ROOT, "feature", "composition", "src", "main", "assets", "models", "nima_mobilenetv2.onnx"
)
MUSIQ_PATH = os.path.join(ROOT, "tools", "iqa_models", "musiq_model.onnx")

IMAGENET_MEAN = np.array([0.485, 0.456, 0.406], dtype=np.float32)
IMAGENET_STD = np.array([0.229, 0.224, 0.225], dtype=np.float32)


def load_images(img_dir, size=224):
    files = sorted(
        f for f in os.listdir(img_dir)
        if f.lower().endswith((".jpg", ".jpeg", ".png"))
    )
    batch = []
    names = []
    for f in files:
        img = Image.open(os.path.join(img_dir, f)).convert("RGB").resize((size, size))
        batch.append(np.asarray(img, dtype=np.float32))
        names.append(f)
    return names, np.stack(batch)  # NHWC float32 [0,255]


def run_nima(batch):
    """NHWC /127.5-1 → [N,10] softmax → EMD 均值分(1-10)。"""
    sess = ort.InferenceSession(NIMA_PATH, providers=["CPUExecutionProvider"])
    x = (batch / 127.5 - 1.0).astype(np.float32)  # NHWC
    t0 = time.perf_counter()
    out = sess.run(None, {"x": x})[0]  # [N,10]
    dt = (time.perf_counter() - t0) / len(batch)
    probs = out / out.sum(axis=1, keepdims=True)
    scores = (probs * np.arange(1, 11, dtype=np.float32)).sum(axis=1)
    return scores * 10.0, dt  # 换算到 0-100 口径便于横向比较


def run_musiq(batch):
    """NCHW ImageNet 归一化 → 标量分(0-100)。
    必须用 patch 过的 musiq_model_batch.onnx + ORT_DISABLE_ALL:
    图内 batch 维写死的 Reshape 常量已改 -1,但 ORT ≥BASIC 的
    MatMul→Gemm 融合会重新生成 batch=1 的 reshape(gemm_input_reshape)。"""
    path = MUSIQ_PATH.replace("musiq_model.onnx", "musiq_model_batch.onnx")
    so = ort.SessionOptions()
    so.graph_optimization_level = ort.GraphOptimizationLevel.ORT_DISABLE_ALL
    sess = ort.InferenceSession(path, so, providers=["CPUExecutionProvider"])
    x = batch / 255.0
    x = (x - IMAGENET_MEAN) / IMAGENET_STD
    x = x.transpose(0, 3, 1, 2).astype(np.float32)  # NCHW
    t0 = time.perf_counter()
    out = sess.run(None, {"input": x})[0]
    dt = (time.perf_counter() - t0) / len(batch)
    return out.reshape(-1).astype(np.float64), dt


def spearman(a, b):
    """Spearman 秩相关(无 scipy 依赖)。"""
    ra = np.argsort(np.argsort(a)).astype(np.float64)
    rb = np.argsort(np.argsort(b)).astype(np.float64)
    ra -= ra.mean()
    rb -= rb.mean()
    denom = np.sqrt((ra ** 2).sum() * (rb ** 2).sum())
    return float((ra * rb).sum() / denom) if denom > 0 else float("nan")


def fmt_size(path):
    total = os.path.getsize(path)
    data = path + ".data"
    if os.path.exists(data):
        total += os.path.getsize(data)
    return total / 1048576.0


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--images", default=os.path.join(ROOT, "benchmark_set"))
    ap.add_argument("--csv", default=os.path.join(ROOT, "tools", "iqa_benchmark_scores.csv"))
    args = ap.parse_args()

    names, batch = load_images(args.images)
    print("images: %d  input: %s" % (len(names), batch.shape))

    results = {}
    for label, fn in (("nima", run_nima), ("musiq", run_musiq)):
        path = NIMA_PATH if label == "nima" else MUSIQ_PATH.replace(
            "musiq_model.onnx", "musiq_model_batch.onnx")
        scores, per_image_ms = fn(batch.copy())
        results[label] = scores
        print(
            "%-6s size=%.1fMB  per-image=%.1fms  mean=%.1f std=%.1f min=%.1f max=%.1f"
            % (label, fmt_size(path),
               per_image_ms * 1000, scores.mean(), scores.std(), scores.min(), scores.max())
        )

    print("spearman(nima, musiq) = %.4f" % spearman(results["nima"], results["musiq"]))

    with open(args.csv, "w", newline="", encoding="utf-8") as f:
        w = csv.writer(f)
        w.writerow(["image", "nima_0_100", "musiq_0_100"])
        for i, n in enumerate(names):
            w.writerow([n, "%.2f" % results["nima"][i], "%.2f" % results["musiq"][i]])
    print("per-image scores -> %s" % args.csv)


if __name__ == "__main__":
    main()
