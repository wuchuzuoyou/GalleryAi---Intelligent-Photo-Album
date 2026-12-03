import zipfile

z = zipfile.ZipFile(r"D:/下载/miuix-0.9.3.zip")
base = "miuix-0.9.3/miuix-ui/src/commonMain/kotlin/top/yukonga/miuix/kmp/"

def dump(name, marker, span=1100):
    d = z.read(base + name).decode()
    i = d.find(marker)
    print("==", name, "==")
    print(d[max(0, i - 100):i + span])
    print()

dump("basic/NavigationBar.kt", "fun NavigationBar")
dump("basic/SmallTitle.kt", "fun SmallTitle")

# Colors 字段
c = z.read(base + "theme/Colors.kt").decode()
i = c.find("class Colors")
print("== Colors fields ==")
print(c[i:i + 1600])
