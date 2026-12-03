import collections
import hashlib
import os
import zipfile

import onnx

z = zipfile.ZipFile(os.path.join(os.environ["TEMP"], "installed_base.apk"))
data = z.read("assets/models/nima_mobilenetv2.onnx")
print("installed model:", len(data), "bytes, md5=", hashlib.md5(data).hexdigest())

m = onnx.load_from_string(data)
c = collections.Counter(n.op_type for n in m.graph.node)
print("has ConvInteger:", c.get("ConvInteger", 0))
print("total Conv:", c.get("Conv", 0))
names_with_quant = [n.name for n in m.graph.node if "quant" in (n.name or "").lower()]
print("node names containing 'quant':", len(names_with_quant))
