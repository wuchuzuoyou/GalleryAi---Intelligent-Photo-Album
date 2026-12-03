import zipfile, io
from PIL import Image

z = zipfile.ZipFile(r"app\build\outputs\apk\release\app-release.apk")
names = [n for n in z.namelist() if "ic_launcher" in n]
print("entries in APK:")
for n in names:
    print(" ", n)

for n in names:
    if "foreground" in n and "xxxhdpi" in n:
        im = Image.open(io.BytesIO(z.read(n)))
        b = im.getbbox()
        print(n, im.size, "bbox:", b, "span: %.1f%%" % ((b[2] - b[0]) / im.size[0] * 100))

for n in names:
    if n.endswith(".xml") and "anydpi" in n:
        print(n, "content:")
        print(z.read(n).decode("utf-8"))
