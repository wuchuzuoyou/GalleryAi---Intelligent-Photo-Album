import zipfile

z = zipfile.ZipFile(r"D:/下载/miuix-0.9.3.zip")
d = z.read("miuix-0.9.3/miuix-ui/src/commonMain/kotlin/top/yukonga/miuix/kmp/theme/ThemeController.kt").decode()
i = d.find("class ThemeController")
print(d[i:i + 2000])
