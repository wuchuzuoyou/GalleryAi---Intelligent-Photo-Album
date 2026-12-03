import glob
import zipfile
import os

# 找 foundation-android 的 aar
cands = glob.glob(
    r"<USER_HOME>/.gradle/caches/modules-2/files-2.1/androidx.compose.foundation/foundation-android/*/*/*.aar"
)
print("aars:")
for c in cands:
    print(" ", c)
latest = max(cands, key=os.path.getmtime)
print("using:", latest)

z = zipfile.ZipFile(latest)
jar = z.read("classes.jar")
open(r"<USER_HOME>/AppData/Local/Temp/foundation_classes.jar", "wb").write(jar)
print("extracted")
