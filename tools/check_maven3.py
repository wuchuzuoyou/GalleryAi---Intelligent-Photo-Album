import urllib.request, json

url = "https://repo1.maven.org/maven2/top/yukonga/miuix/kmp/miuix-android/0.8.8/miuix-android-0.8.8.module"
d = urllib.request.urlopen(url, timeout=30).read().decode()
m = json.loads(d)
var = m.get("variants", [])
for v in var:
    if "api" in v["name"].lower() or "runtime" in v["name"].lower():
        print("variant:", v["name"])
        for dep in v.get("dependencies", []):
            g = dep.get("group", "")
            a = dep.get("module", "")
            ver = dep.get("version", {})
            vs = ver.get("requires", ver.get("prefers", ""))
            print("  ", g, ":", a, ":", vs)
        break

# kotlin stdlib 版本单独看
import re
for match in re.findall(r"org.jetbrains.kotlin:kotlin-stdlib:[0-9.]+", d):
    print("stdlib:", match)
    break
