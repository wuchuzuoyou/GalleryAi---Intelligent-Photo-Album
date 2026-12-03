import zipfile

z = zipfile.ZipFile(r"D:/下载/miuix-0.9.3.zip")
base = "miuix-0.9.3/miuix-ui/src/commonMain/kotlin/top/yukonga/miuix/kmp/"
ui = [n for n in z.namelist() if n.startswith(base) and n.endswith(".kt")]
print("== basic/ ==")
for n in ui:
    if "/basic/" in n:
        print(" ", n.split("/")[-1])
print("== theme/ ==")
for n in ui:
    if "/theme/" in n:
        print(" ", n.split("/")[-1])
print("== component/ (miuix-preference) ==")
pref = [n for n in z.namelist() if "/miuix-preference/src/commonMain/" in n and n.endswith(".kt")]
for n in pref:
    print(" ", n.split("/")[-1])

print()
print("== MiuixTheme.kt (head) ==")
print(z.read(base + "theme/MiuixTheme.kt").decode()[:1500])
