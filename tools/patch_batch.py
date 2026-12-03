import onnx
import numpy as np

SRC = r"<PROJECT_ROOT>/feature/composition/src/main/assets/models/nima_mobilenetv2.onnx"
OUT = r"<USER_HOME>/AppData/Local/Temp/nima_dynamic_batch.onnx"

m = onnx.load(SRC)
inp = m.graph.input[0]
print("before:", [(d.dim_value, d.dim_param) for d in inp.type.tensor_type.shape.dim])
# batch 维改动态
d0 = inp.type.tensor_type.shape.dim[0]
d0.ClearField("dim_value")
d0.dim_param = "N"

# 检查 Squeeze 的 axes(opset13 用输入张量;若写死含 0 轴需修正)
for n in m.graph.node:
    if n.op_type == "Squeeze":
        axes_inputs = [i for i in n.input if i]
        print("Squeeze", n.name, "inputs:", axes_inputs)
        for ai in axes_inputs:
            for init in m.graph.initializer:
                if init.name == ai:
                    arr = onnx.numpy_helper.to_array(init)
                    print("   axes init:", arr.tolist())

onnx.checker.check_model(m)
onnx.save(m, OUT)
print("saved", OUT)

# 本地批量推理验证
import onnxruntime as ort
sess = ort.InferenceSession(OUT, providers=["CPUExecutionProvider"])
x = np.random.rand(3, 224, 224, 3).astype(np.float32)
out = sess.run(None, {sess.get_inputs()[0].name: x})
print("batch=3 output shape:", out[0].shape)
x1 = np.random.rand(1, 224, 224, 3).astype(np.float32)
out1 = sess.run(None, {sess.get_inputs()[0].name: x1})
print("batch=1 output shape:", out1[0].shape)
