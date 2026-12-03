# -*- coding: utf-8 -*-
"""验证 release APK 的 dex 特征(防 Gradle up-to-date 出陈货)。"""
import zipfile

z = zipfile.ZipFile(r"<home>/AndroidStudioProjects/GalleryAI/app/build/outputs/apk/release/app-release.apk")
names = [n for n in z.namelist() if n.startswith("classes") and n.endswith(".dex")]
found_eff = False
found_v = b"3.10.35" in b"".join(z.read(n) for n in names)
for n in names:
    if b"effectiveModel" in z.read(n):
        found_eff = True
print("dex count:", len(names))
print("effectiveModel in dex:", found_eff)
print("versionName 3.10.35 in dex:", found_v)
