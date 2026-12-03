import zipfile
import re

z = zipfile.ZipFile(r"D:/下载/miuix-0.9.3.zip")
out = []

# NavigationBarItem 在哪个文件
hits = [n for n in z.namelist() if n.endswith(".kt") and "/miuix-ui/src/commonMain/" in n
        and b"fun NavigationBarItem" in z.read(n)]
out.append("NavigationBarItem defined in: " + ", ".join(n.split("/")[-1] for n in hits))

for n in hits:
    d = z.read(n).decode()
    for m in re.finditer(r"fun NavigationBarItem\(([\s\S]{0,1000}?)\)[\s\S]{0,50}?\{", d):
        out.append("== sig ==\n" + m.group(0)[:1000])
        break

# OverlayDialog 签名
od = z.read("miuix-0.9.3/miuix-ui/src/commonMain/kotlin/top/yukonga/miuix/kmp/overlay/OverlayDialog.kt").decode()
m = re.search(r"fun OverlayDialog\(([\s\S]{0,1200}?)\)", od)
out.append("== OverlayDialog ==\n" + (m.group(0)[:1200] if m else "NOT FOUND"))

open(r"<USER_HOME>/AppData/Local/Temp/miuix_api3.txt", "w", encoding="utf-8").write("\n\n".join(out))
print("written")
