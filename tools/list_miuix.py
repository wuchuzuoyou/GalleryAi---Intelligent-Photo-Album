import zipfile
import collections

z = zipfile.ZipFile(r"D:/下载/miuix-0.9.3.zip")
ui = [n for n in z.namelist() if "/miuix-ui/src/commonMain/" in n and n.endswith(".kt")]
print("miuix-ui kt files:", len(ui))
dirs = collections.Counter("/".join(n.split("/")[5:-1]) for n in ui)
for d, c in sorted(dirs.items()):
    print(f"{c:3d}  {d}")
