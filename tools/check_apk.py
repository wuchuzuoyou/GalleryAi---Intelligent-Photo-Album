import hashlib
import zipfile

src = open(r"app\src\main\assets\models\nima_mobilenetv2.onnx", "rb").read()
print("assets source model:", len(src), "bytes, md5=", hashlib.md5(src).hexdigest())

z = zipfile.ZipFile(r"app\build\outputs\apk\debug\app-debug.apk")
found = False
for n in z.namelist():
    if n.endswith(".onnx"):
        found = True
        data = z.read(n)
        print("APK packaged model:", n, len(data), "bytes, md5=", hashlib.md5(data).hexdigest())
        print("same as source:", hashlib.md5(data).hexdigest() == hashlib.md5(src).hexdigest())
if not found:
    print("!!! NO .onnx found in APK !!!")
