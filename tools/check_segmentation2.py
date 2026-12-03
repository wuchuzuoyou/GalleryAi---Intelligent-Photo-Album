import urllib.request

d = urllib.request.urlopen(
    "https://dl.google.com/android/maven2/com/google/mlkit/maven-metadata.xml", timeout=30
).read() if False else None

# google maven 没有整组列表接口,改为抓取 mlkit 常见分割相关构件名
import urllib.error
cands = [
    "subject-segmentation",
    "segmentation",
    "subject-segmentation-common",
]
for c in cands:
    for group in ["com.google.mlkit", "com.google.android.gms"]:
        u = f"https://dl.google.com/android/maven2/{group.replace('.', '/')}/{c}/maven-metadata.xml"
        try:
            d = urllib.request.urlopen(u, timeout=20).read().decode()
            print("==", group, c, "EXISTS")
            print(d[-400:])
        except urllib.error.HTTPError as e:
            print("==", group, c, e.code)
