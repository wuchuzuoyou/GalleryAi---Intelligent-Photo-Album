# -*- coding: utf-8 -*-
"""用 imageio 抽帧 zoom_test3.mp4(screenrecord 非常规时基)。"""
import imageio
import pathlib

SRC = r"<home>/AndroidStudioProjects/GalleryAI/.workbuddy/zoom_test3.mp4"
OUT = pathlib.Path(r"<home>/AndroidStudioProjects/GalleryAI/.workbuddy/zoom3_frames")
OUT.mkdir(parents=True, exist_ok=True)

reader = imageio.get_reader(SRC, "ffmpeg")
meta = reader.get_meta_data()
print("fps:", meta.get("fps"), "duration:", meta.get("duration"))
saved = 0
for i, frame in enumerate(reader):
    if i % 2 == 0:
        imageio.imwrite(str(OUT / f"f{i:04d}.png"), frame)
        saved += 1
print("total:", i, "saved:", saved)
