import zipfile, collections

def analyze(path, name):
    z = zipfile.ZipFile(path)
    total = sum(i.compress_size for i in z.infolist())
    abi = collections.defaultdict(int)
    assets = dex = res = other = 0
    for i in z.infolist():
        n = i.filename
        if n.startswith("lib/"):
            abi[n.split("/")[1]] += i.compress_size
        elif n.startswith("assets/"):
            assets += i.compress_size
        elif n.startswith("classes") and n.endswith(".dex"):
            dex += i.compress_size
        elif n.startswith("res/"):
            res += i.compress_size
        else:
            other += i.compress_size
    print("==== %s  total=%.1fMB" % (name, total / 1048576))
    for k, v in sorted(abi.items(), key=lambda x: -x[1]):
        print("  so-%-14s %6.1f MB" % (k, v / 1048576))
    print("  assets(NIMA模型等) %5.1f MB" % (assets / 1048576))
    print("  dex(代码)          %5.1f MB" % (dex / 1048576))
    print("  res(资源)          %5.1f MB" % (res / 1048576))
    print("  其他               %5.1f MB" % (other / 1048576))

analyze(r"<PROJECT_ROOT>\ComposeAI-v1.4.2-debug.apk",
        "OLD ComposeAI v1.4.2 debug (no abi filter)")
analyze(r"<PROJECT_ROOT>\app\build\outputs\apk\release\app-release.apk",
        "NEW GalleryAI release (arm64-v8a only)")
analyze(r"<PROJECT_ROOT>\app\build\outputs\apk\debug\app-debug.apk",
        "NEW GalleryAI debug (arm64-v8a only)")
