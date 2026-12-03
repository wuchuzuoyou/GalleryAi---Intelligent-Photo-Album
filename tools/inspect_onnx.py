import zipfile

z = zipfile.ZipFile(r"D:/下载/miuix-0.9.3.zip") if False else None

# 1) 当前线上模型与候选模型资产
import os
paths = [
    r"<PROJECT_ROOT>/feature/composition/src/main/assets/models/nima_mobilenetv2.onnx",
]
bd = r"<PROJECT_ROOT>/scripts/_nima_build"
for root, _, files in os.walk(bd):
    for f in files:
        if f.endswith((".onnx", ".h5")):
            paths.append(os.path.join(root, f))
for p in paths:
    print(os.path.getsize(p) if os.path.exists(p) else "MISSING", p)

# 2) 用 ONNX 读取线上模型的算子/输入/元数据(判断架构与 ConvInteger)
try:
    import onnx
    m = onnx.load(paths[0])
    ops = {}
    for n in m.graph.node:
        ops[n.op_type] = ops.get(n.op_type, 0) + 1
    print("== deployed model ops ==")
    print(sorted(ops.items(), key=lambda x: -x[1])[:12])
    print("inputs:", [(i.name, [d.dim_value or d.dim_param for d in i.type.tensor_type.shape.dim]) for i in m.graph.input])
    print("outputs:", [o.name for o in m.graph.output])
    print("producer:", m.producer_name, m.producer_version)
    print("ir/opusset:", m.ir_version, [op.version for op in m.opset_import])
except Exception as e:
    print("onnx inspect failed:", e)
