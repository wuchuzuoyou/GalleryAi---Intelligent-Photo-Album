import urllib.request

url = "https://github.com/danielgatis/rembg/releases/download/v0.0.0/u2netp.onnx"
dst = r"<PROJECT_ROOT>/feature/composition/src/main/assets/models/u2netp.onnx"
try:
    req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
    with urllib.request.urlopen(req, timeout=120) as r, open(dst, "wb") as f:
        f.write(r.read())
    import os
    print("downloaded:", os.path.getsize(dst))
except Exception as e:
    print("ERROR:", e)
