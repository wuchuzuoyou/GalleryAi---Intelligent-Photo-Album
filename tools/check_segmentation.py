import urllib.request

urls = [
    "https://dl.google.com/android/maven2/com/google/mlkit/subject-segmentation/maven-metadata.xml",
    "https://dl.google.com/android/maven2/com/google/android/gms/subject-segmentation/maven-metadata.xml",
]
for u in urls:
    try:
        d = urllib.request.urlopen(u, timeout=30).read().decode()
        print("==", u)
        print(d[-600:])
    except Exception as e:
        print("==", u, "ERROR:", e)
    print()
