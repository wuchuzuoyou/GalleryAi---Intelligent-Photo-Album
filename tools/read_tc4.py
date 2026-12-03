import zipfile
import re

z = zipfile.ZipFile(r"D:/download_placeholder.zip") if False else zipfile.ZipFile(r"D:/下载/miuix-0.9.3.zip")
d = z.read(
    "miuix-0.9.3/miuix-ui/src/commonMain/kotlin/top/yukonga/miuix/kmp/theme/ThemeController.kt"
).decode()
# 找 colorSchemeMode 属性完整声明(可能有自定义 setter)
for m in re.finditer(r"(var colorSchemeMode[^\n]*\n(?:[^\n]*\n){0,8})", d):
    print(m.group(1))
# 类里所有 var 声明
i = d.find("class ThemeController")
seg = d[i:i + 1200]
print(seg[:1100])
