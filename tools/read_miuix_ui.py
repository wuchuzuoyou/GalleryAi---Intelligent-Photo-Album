import zipfile
import re

z = zipfile.ZipFile(r"D:/下载/miuix-0.9.3.zip")
base = "miuix-0.9.3/miuix-ui/src/commonMain/kotlin/top/yukonga/miuix/kmp/"
out = []

# NavigationBarItem 完整签名
d = z.read(base + "basic/NavigationBar.kt").decode()
m = re.search(r"fun NavigationBarItem\(([\s\S]{0,900}?)\)", d)
out.append("== NavigationBarItem ==\n" + (m.group(0)[:900] if m else "NOT FOUND"))

# SearchBar 签名
s = z.read(base + "basic/SearchBar.kt").decode()
m = re.search(r"fun (\w*SearchBar\w*)\(([\s\S]{0,800}?)\)", s)
out.append("== SearchBar ==\n" + (m.group(0)[:800] if m else "NOT FOUND"))

# TopAppBar 签名
t = z.read(base + "basic/TopAppBar.kt").decode()
m = re.search(r"fun TopAppBar\(([\s\S]{0,700}?)\)", t)
out.append("== TopAppBar ==\n" + (m.group(0)[:700] if m else "NOT FOUND"))

# overlay 目录内容(可能是对话框)
ov = [n for n in z.namelist() if "/overlay/" in n and n.endswith(".kt")]
out.append("== overlay files ==\n" + "\n".join(" " + n.split("/")[-1] for n in ov))

# Scaffold 签名
sc = z.read(base + "basic/Scaffold.kt").decode()
m = re.search(r"fun Scaffold\(([\s\S]{0,700}?)\)", sc)
out.append("== Scaffold ==\n" + (m.group(0)[:700] if m else "NOT FOUND"))

open(r"<USER_HOME>/AppData/Local/Temp/miuix_api2.txt", "w", encoding="utf-8").write("\n\n".join(out))
print("written")
