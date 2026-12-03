import zipfile

z = zipfile.ZipFile(r"D:/下载/miuix-0.9.3.zip")
base = "miuix-0.9.3/miuix-ui/src/commonMain/kotlin/top/yukonga/miuix/kmp/"

d = z.read(base + "basic/NavigationBar.kt").decode()
i = d.find("fun NavigationBarItem")
print("== NavigationBarItem ==")
print(d[max(0, i - 150):i + 900])

c = z.read(base + "theme/Colors.kt").decode()
i2 = c.find("val background")
print("== Colors background/surface 部分 ==")
print(c[i2:i2 + 900])

p = "miuix-0.9.3/miuix-preference/src/commonMain/kotlin/top/yukonga/miuix/kmp/preference/ArrowPreference.kt"
pd = z.read(p).decode()
j = pd.find("fun ArrowPreference")
print("== ArrowPreference ==")
print(pd[max(0, j - 100):j + 700])

s = "miuix-0.9.3/miuix-preference/src/commonMain/kotlin/top/yukonga/miuix/kmp/preference/SwitchPreference.kt"
sd = z.read(s).decode()
j2 = sd.find("fun SwitchPreference")
print("== SwitchPreference ==")
print(sd[max(0, j2 - 100):j2 + 800])
