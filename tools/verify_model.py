import numpy as np
import onnx
import onnxruntime as ort

path = r"app\src\main\assets\models\nima_mobilenetv2.onnx"

# 1) node names containing 'quant'
m = onnx.load(path)
qnames = [n.name for n in m.graph.node if "quant" in (n.name or "").lower()]
print("nodes with 'quant' in NAME:", qnames[:10], "... total:", len(qnames))

# 2) run on CPU EP
so = ort.SessionOptions()
sess = ort.InferenceSession(path, so, providers=["CPUExecutionProvider"])
print("providers:", sess.get_providers())
x = np.random.rand(1, 224, 224, 3).astype(np.float32)
out = sess.run(None, {"x": x})
print("output shape:", out[0].shape, "dtype:", out[0].dtype)
print("output values:", np.round(out[0][0], 4))
s = float(np.sum(np.arange(1, 11) * out[0][0]))
print("NIMA mean score: %.3f" % s)
print("OK - model runs on plain CPU EP")
