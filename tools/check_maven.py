import urllib.request

for url in [
    "https://repo1.maven.org/maven2/top/yukonga/miuix/kmp/",
    "https://repo1.maven.org/maven2/top/yukonga/miuix/kmp/miuix-android/maven-metadata.xml",
    "https://repo1.maven.org/maven2/top/yukonga/miuix/kmp/miuix-ui-android/maven-metadata.xml",
]:
    try:
        d = urllib.request.urlopen(url, timeout=30).read().decode()
        print("==", url)
        print(d[:1200])
    except Exception as e:
        print("==", url, "ERROR:", e)
    print()
