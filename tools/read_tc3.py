import zipfile
import re

z = zipfile.ZipFile(r"D:/下载/miuix-0.9.3.zip")
d = z.read(
    "miuix-0.9.3/miuix-ui/src/commonMain/kotlin/top/yukonga/miuix/kmp/theme/ThemeController.kt"
).decode()
print([m.group(1) for m in re.finditer(r"fun (\w+)\(", d)])
# colorSchemeMode 的完整声明
i = d.find("colorSchemeMode")
print(d[i - 100:i + 400])
