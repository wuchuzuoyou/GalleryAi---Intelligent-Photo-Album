import zipfile
import re

z = zipfile.ZipFile(r"D:/下载/miuix-0.9.3.zip")
base = "miuix-0.9.3/miuix-ui/src/commonMain/kotlin/top/yukonga/miuix/kmp/"

# NavigationBarItem:全库搜(可能在 basic/Component.kt 或独立文件)
found = []
for n in z.namelist():
    if not n.endswith(".kt") or "/miuix-ui/src/commonMain/" not in n:
        continue
    d = z.read(n).decode(errors="ignore")
    if "NavigationBarItem" in d and "fun " in d:
        for m in re.finditer(r"@Composable\s*\nfun NavigationBarItem\(([\s\S]{0,1100}?)\):", d) or re.finditer(r"fun NavigationBarItem\(([\s\S]{0,1100}?)\):", d):
            found.append(n.split("/")[-1] + ":\n" + m.group(0)[:1100])
            break

# OverlayDialog 完整参数 + summary/content 参数
od = z.read(base + "overlay/OverlayDialog.kt").decode()
m = re.search(r"fun OverlayDialog\(([\s\S]{0,1600}?)\):", od)
found.append("OverlayDialog FULL:\n" + (m.group(1)[:1500] if m else "nf"))

open(r"<USER_HOME>/AppData/Local/Temp/miuix_api4.txt", "w", encoding="utf-8").write("\n\n====\n\n".join(found))
print("written", len(found))
