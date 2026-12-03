import urllib.request

for url in [
    "https://repo1.maven.org/maven2/top/yukonga/miuix/kmp/miuix-android/0.8.8/miuix-android-0.8.8.module",
    "https://repo1.maven.org/maven2/top/yukonga/miuix/kmp/miuix-android/0.8.8/miuix-android-0.8.8.pom",
]:
    try:
        d = urllib.request.urlopen(url, timeout=30).read().decode()
        print("==", url)
        # 只打印依赖与工具链相关信息
        import re
        for line in d.splitlines():
            low = line.lower()
            if any(k in low for k in ["compose", "kotlin-stdlib", "org.jetbrains.kotlin", "compileSdk", "minSdk", "createdby", "implements", "api(", "runtime"]):
                print(line.strip()[:160])
    except Exception as e:
        print("==", url, "ERROR:", e)
    print()
