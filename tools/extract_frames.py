import imageio
import os

SRC = r"<USER_HOME>\AppData\Local\Temp\rec2.mp4"
OUT = r"<USER_HOME>\AppData\Local\Temp\frames"
os.makedirs(OUT, exist_ok=True)

reader = imageio.get_reader(SRC, "ffmpeg")
meta = reader.get_meta_data()
print("fps:", meta.get("fps"), "duration:", meta.get("duration"))

saved = 0
i = 0
for frame in reader:
    if i % 2 == 0:
        imageio.imwrite(os.path.join(OUT, "f%04d.png" % i), frame)
        saved += 1
    i += 1
print("total frames:", i, "saved:", saved)
