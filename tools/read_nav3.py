import zipfile
import re

z = zipfile.ZipFile(r"D:/下载/miuix-0.9.3.zip")
out = []

c = z.read("miuix-0.9.3/miuix-ui/src/commonMain/kotlin/top/yukonga/miuix/kmp/theme/Colors.kt").decode()
i = c.find("class Colors")
seg = c[i:i + 6000]
fields = re.findall(r"^\s*(?:val|var)\s+(\w+)", seg, re.M)
out.append("Colors members: " + ", ".join(fields))

d = z.read("miuix-0.9.3/miuix-ui/src/commonMain/kotlin/top/yukonga/miuix/kmp/basic/NavigationBar.kt").decode()
for m in re.finditer(r"@Composable\s*\nfun (NavigationBarItem[^(]*)\(([^)]{0,900})\)", d):
    out.append("fun " + m.group(1) + "(" + m.group(2)[:800] + ")")

p = "miuix-0.9.3/miuix-preference/src/commonMain/kotlin/top/yukonga/miuix/kmp/preference/"
pref = [n for n in z.namelist() if n.startswith(p) and n.endswith(".kt")]
out.append("preference files: " + ", ".join(n.split("/")[-1] for n in pref))

open(r"<USER_HOME>/AppData/Local/Temp/miuix_api.txt", "w", encoding="utf-8").write("\n\n".join(out))
print("written")
