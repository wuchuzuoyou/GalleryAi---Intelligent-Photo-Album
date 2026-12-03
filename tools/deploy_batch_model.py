import onnx
import numpy as np
import shutil

TMP = r"<USER_HOME>/AppData/Local/Temp/nima_dynamic_batch.onnx"
DST = r"<PROJECT_ROOT>/feature/composition/src/main/assets/models/nima_mobilenetv2.onnx"

m = onnx.load(TMP)
# 输出形状声明的 batch 维也改动态(消除 ORT 形状校验警告)
for o in m.graph.output:
    dims = o.type.tensor_type.shape.dim
    if dims and dims[0].dim_value == 1:
        dims[0].ClearField("dim_value")
        dims[0].dim_param = "N"
onnx.checker.check_model(m)
onnx.save(m, TMP)

# 复检 + 本地批量/单张一致性验证
import onnxruntime as ort
sess = ort.InferenceSession(TMP, providers=["CPUExecutionProvider"])
x = np.random.rand(4, 224, 224, 3).astype(np.float32)
o4 = sess.run(None, {sess.get_inputs()[0].name: x})[0]
print("batch=4:", o4.shape)
# 同图两次推理一致性(批量内)
o1a = sess.run(None, {sess.get_inputs()[0].name: x[2:3]})[0]
o1b = sess.run(None, {sess.get_inputs()[0].name: x[2:3]})[0]
print("deterministic:", np.allclose(o1a, o1b))
# 批量内第 3 条与单张一致 → 批量无交叉污染
print("batch consistent:", np.allclose(o4[2:3], o1a, atol=1e-4))

# 部署到资产(原文件备份)
shutil.copy(DST, DST + ".bak")
onnx.save(m, DST)
print("deployed:", DST)
