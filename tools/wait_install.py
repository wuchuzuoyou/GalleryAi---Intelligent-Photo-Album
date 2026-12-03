import subprocess, time

adb = r"<ANDROID_SDK>/platform-tools/adb.exe"
apk = r"app/build/outputs/apk/release/app-release.apk"
for i in range(60):
    r = subprocess.run([adb, "devices"], capture_output=True, text=True).stdout
    if [l for l in r.splitlines() if l.strip().endswith("device")]:
        r2 = subprocess.run([adb, "install", "-r", apk], capture_output=True, text=True)
        print("install:", r2.stdout.strip() or r2.stderr.strip(), flush=True)
        r3 = subprocess.run([adb, "shell", "dumpsys", "package", "com.galleryai"], capture_output=True, text=True).stdout
        for l in r3.splitlines():
            if "versionName" in l or "lastUpdateTime" in l:
                print(l.strip(), flush=True)
        break
    time.sleep(10)
else:
    print("NO DEVICE after 10min", flush=True)
