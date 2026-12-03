import os
import time
import urllib.request

dst_dir = r"<USER_HOME>\.gradle\wrapper\dists\gradle-9.6.1-bin\4ticwg1pgcbps2hj28r8so764"
dst = os.path.join(dst_dir, "gradle-9.6.1-bin.zip")
os.makedirs(dst_dir, exist_ok=True)

urls = [
    "https://mirrors.cloud.tencent.com/gradle/gradle-9.6.1-bin.zip",
    "https://mirrors.aliyun.com/macports/distfiles/gradle/gradle-9.6.1-bin.zip",
    "https://services.gradle.org/distributions/gradle-9.6.1-bin.zip",
]

expected = 132_000_000  # 粗略下限,用于完整性判断

for attempt in range(12):
    have = os.path.getsize(dst) if os.path.exists(dst) else 0
    for url in urls:
        try:
            req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0", "Range": f"bytes={have}-"})
            resp = urllib.request.urlopen(req, timeout=120)
            total = have + int(resp.headers.get("Content-Length", 0) or 0)
            mode = "ab" if resp.status == 206 and have > 0 else "wb"
            if mode == "wb":
                have = 0
            with open(dst, mode) as f, resp:
                while True:
                    chunk = resp.read(1024 * 256)
                    if not chunk:
                        break
                    f.write(chunk)
                    have += len(chunk)
            print(f"attempt {attempt}: done, size={have}", flush=True)
            if have > expected:
                print("COMPLETE")
                raise SystemExit(0)
        except Exception as e:
            print(f"attempt {attempt} via {url.split('/')[2]}: {e}, have={os.path.getsize(dst) if os.path.exists(dst) else 0}", flush=True)
            time.sleep(2)

print("FAILED after retries")
raise SystemExit(1)
