import zipfile

z = zipfile.ZipFile(r"D:/下载/miuix-0.9.3.zip")
tmp = r"<USER_HOME>/AppData/Local/Temp/"
pairs = [
    ("miuix-0.9.3/miuix-ui/src/commonMain/kotlin/top/yukonga/miuix/kmp/basic/NavigationBar.kt", "nb.kt"),
    ("miuix-0.9.3/miuix-ui/src/commonMain/kotlin/top/yukonga/miuix/kmp/overlay/OverlayDialog.kt", "od.kt"),
]
for entry, name in pairs:
    d = z.read(entry).decode()
    open(tmp + name, "w", encoding="utf-8").write(d)
    print(name, len(d))
