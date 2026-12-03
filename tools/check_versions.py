import urllib.request
import re

def fetch(url):
    return urllib.request.urlopen(url, timeout=60).read().decode()

def latest_versions(xml, n=8):
    vers = re.findall(r"<version>([^<]+)</version>", xml)
    return vers[-n:]

targets = {
    "KSP(gradle-plugin)": "https://repo1.maven.org/maven2/com/google/devtools/ksp/symbol-processing-gradle-plugin/maven-metadata.xml",
    "Hilt": "https://repo1.maven.org/maven2/com/google/dagger/hilt-android/maven-metadata.xml",
    "Kotlin": "https://repo1.maven.org/maven2/org/jetbrains/kotlin/kotlin-stdlib/maven-metadata.xml",
    "compose-bom": "https://dl.google.com/android/maven2/androidx/compose/compose-bom/maven-metadata.xml",
    "room": "https://dl.google.com/android/maven2/androidx/room/room-runtime/maven-metadata.xml",
    "navigation-compose": "https://dl.google.com/android/maven2/androidx/navigation/navigation-compose/maven-metadata.xml",
    "androidx.hilt-nav-compose": "https://dl.google.com/android/maven2/androidx/hilt/hilt-navigation-compose/maven-metadata.xml",
    "activity-compose": "https://dl.google.com/android/maven2/androidx/activity/activity-compose/maven-metadata.xml",
    "AGP": "https://dl.google.com/android/maven2/com/android/tools/build/gradle/maven-metadata.xml",
    "androidx.hilt-work": "https://dl.google.com/android/maven2/androidx/hilt/hilt-work/maven-metadata.xml",
    "work-runtime": "https://dl.google.com/android/maven2/androidx/work/work-runtime-ktx/maven-metadata.xml",
    "media3-exoplayer": "https://dl.google.com/android/maven2/androidx/media3/media3-exoplayer/maven-metadata.xml",
    "lifecycle-viewmodel-compose": "https://dl.google.com/android/maven2/androidx/lifecycle/lifecycle-viewmodel-compose/maven-metadata.xml",
    "coil": "https://repo1.maven.org/maven2/io/coil-kt/coil-compose/maven-metadata.xml",
}

for name, url in targets.items():
    try:
        vs = latest_versions(fetch(url))
        print(f"{name:28s} latest={vs[-1]:16s} recent={vs}")
    except Exception as e:
        print(f"{name:28s} ERROR {e}")
