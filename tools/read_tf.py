import zipfile

z = zipfile.ZipFile(r"D:/下载/miuix-0.9.3.zip")
base = "miuix-0.9.3/miuix-ui/src/commonMain/kotlin/top/yukonga/miuix/kmp/"
d = z.read(base + "basic/TextField.kt").decode()
i = d.find("fun TextField(")
print(d[max(0, i - 200):i + 1500])
print("=== Button ===")
b = z.read(base + "basic/Button.kt").decode()
j = b.find("fun Button(")
print(b[max(0, j - 300):j + 900])
