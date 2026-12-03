import os
import subprocess
import imageio_ffmpeg

SRC = r"<USER_HOME>\AppData\Local\Temp\rec2.mp4"
OUT = r"<USER_HOME>\AppData\Local\Temp\frames2"
os.makedirs(OUT, exist_ok=True)

ff = imageio_ffmpeg.get_ffmpeg_exe()
# 清空旧帧
for f in os.listdir(OUT):
    os.remove(os.path.join(OUT, f))

cmd = [
    ff, "-i", SRC,
    "-vsync", "0",
    os.path.join(OUT, "f%04d.png"),
]
r = subprocess.run(cmd, capture_output=True, text=True, errors="ignore")
frames = [f for f in os.listdir(OUT) if f.endswith(".png")]
print("rc:", r.returncode, "frames:", len(frames))
print(r.stderr[-500:] if r.returncode != 0 else "ok")
