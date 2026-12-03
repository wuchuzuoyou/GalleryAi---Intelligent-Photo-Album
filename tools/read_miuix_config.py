import zipfile

z = zipfile.ZipFile(r"D:/下载/miuix-0.9.3.zip")
for name in [
    "miuix-0.9.3/gradle/wrapper/gradle-wrapper.properties",
    "miuix-0.9.3/gradle.properties",
    "miuix-0.9.3/build.gradle.kts",
    "miuix-0.9.3/miuix-ui/build.gradle.kts",
]:
    print("==" * 3, name)
    print(z.read(name).decode()[:1800])
    print()
