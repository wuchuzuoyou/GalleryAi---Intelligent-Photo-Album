import zipfile

z = zipfile.ZipFile(r"D:/下载/miuix-0.9.3.zip")
base = "miuix-0.9.3/miuix-ui/src/commonMain/kotlin/top/yukonga/miuix/kmp/"
print(z.read(base + "theme/MiuixTheme.kt").decode()[:2200])
print("=== Scaffold head ===")
print(z.read(base + "basic/Scaffold.kt").decode()[:800])
