# -*- coding: utf-8 -*-
"""
v3.6:MUSIQ ONNX batch 维手术(模式式)。
v2.4.0 教训重演:导出图把 batch=1 写死在 Reshape 形状常量里
([1,50,384]/[1,50,6,64]/[1,1,50,1]/[1,1,1,50] 等,50 = token 序列长)。
ORT 加载时据此融合出 gemm_input_reshape{50,384},batch>1 即崩。
修补规则:所有 Reshape 形状常量(含 Constant 节点产出)满足
"首维==1 且其余维度含 50" → 首维改 -1(自动推导 batch)。权重一律不碰。
"""
import os
import sys

import numpy as np
import onnx
import onnxruntime as ort
from onnx import numpy_helper

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "tools", "iqa_models", "musiq_model.onnx")
DST = os.path.join(ROOT, "tools", "iqa_models", "musiq_model_batch.onnx")

SEQ_LEN = 50


def patch_shape(arr):
    """首维==1 且其余含 SEQ_LEN → 首维 -1。返回是否修改。"""
    a = arr.tolist() if isinstance(arr, np.ndarray) else list(arr)
    if len(a) >= 2 and a[0] == 1 and SEQ_LEN in a[1:]:
        a[0] = -1
        return True, a
    return False, a


def main():
    model = onnx.load(SRC, load_external_data=True)
    patched = []

    # 1) initializer 里的形状常量
    for init in list(model.graph.initializer):
        if init.data_type == onnx.TensorProto.INT64:
            arr = numpy_helper.to_array(init)
            if arr.ndim == 1:
                changed, new = patch_shape(arr)
                if changed:
                    new_t = numpy_helper.from_array(np.array(new, dtype=np.int64), init.name)
                    init.CopyFrom(new_t)
                    patched.append((init.name, new))

    # 2) Constant 节点产出的形状常量
    for n in model.graph.node:
        if n.op_type == "Constant":
            for attr in n.attribute:
                if attr.name == "value" and attr.t.data_type == onnx.TensorProto.INT64:
                    arr = numpy_helper.to_array(attr.t)
                    if arr.ndim == 1:
                        changed, new = patch_shape(arr)
                        if changed:
                            attr.t.CopyFrom(
                                numpy_helper.from_array(np.array(new, dtype=np.int64), attr.t.name)
                            )
                            patched.append((n.name, new))

    print("patched %d constants:" % len(patched))
    for name, shape in patched:
        print("  ", name, shape)

    onnx.save(model, DST)
    print("saved ->", DST, "%.1f MB" % (os.path.getsize(DST) / 1048576.0))

    # 验证:batch=1/3/4 可跑,且批内与单张结果一致
    s = ort.InferenceSession(DST, providers=["CPUExecutionProvider"])
    rng = np.random.default_rng(0)
    x = rng.standard_normal((4, 3, 224, 224)).astype(np.float32)
    out_b = s.run(None, {"input": x})[0].reshape(4)
    for i in range(4):
        out_1 = s.run(None, {"input": x[i:i + 1]})[0].reshape(1)
        assert abs(out_b[i] - out_1[0]) < 1e-2, (i, out_b[i], out_1[0])
    print("batch check OK; sample scores:", np.round(out_b, 2).tolist())


if __name__ == "__main__":
    sys.exit(main())
