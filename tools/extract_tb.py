import zipfile
import re

z = zipfile.ZipFile(r"D:/下载/miuix-0.9.3.zip")
t = z.read("miuix-0.9.3/miuix-ui/src/commonMain/kotlin/top/yukonga/miuix/kmp/basic/TopAppBar.kt").decode()
i = t.find("fun TopAppBar(")
open(r"<USER_HOME>/AppData/Local/Temp/tb.kt", "w", encoding="utf-8").write(t[i:i + 1400])
print("ok")
