# -*- coding: utf-8 -*-
"""试 MUSIQ 批推理在不同 ORT 优化级别下的可用性。"""
import numpy as np
import onnxruntime as ort

PATH = "tools/iqa_models/musiq_model_batch.onnx"
LEVELS = [
    ("DISABLE_ALL", ort.GraphOptimizationLevel.ORT_DISABLE_ALL),
    ("BASIC", ort.GraphOptimizationLevel.ORT_ENABLE_BASIC),
    ("EXTENDED", ort.GraphOptimizationLevel.ORT_ENABLE_EXTENDED),
    ("ALL", ort.GraphOptimizationLevel.ORT_ENABLE_ALL),
]

x = np.random.randn(4, 3, 224, 224).astype(np.float32)
for name, lvl in LEVELS:
    so = ort.SessionOptions()
    so.graph_optimization_level = lvl
    try:
        s = ort.InferenceSession(PATH, so, providers=["CPUExecutionProvider"])
        ob = s.run(None, {"input": x})[0].reshape(4)
        singles = [float(s.run(None, {"input": x[i:i + 1]})[0].reshape(1)[0]) for i in range(4)]
        ok = max(abs(ob[i] - singles[i]) for i in range(4)) < 1e-2
        print(name, "batchOK", np.round(ob, 2).tolist(), "single", np.round(singles, 2).tolist(), "consistent", ok)
    except Exception as e:
        print(name, "FAIL", str(e)[:160])
