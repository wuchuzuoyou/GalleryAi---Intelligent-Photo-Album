# -*- coding: utf-8 -*-
"""抽帧 zoom_test3.mp4 每 2 帧存一张。"""
import cv2
import pathlib

src = r"<home>/AndroidStudioProjects/GalleryAI/.workbuddy/zoom_test3.mp4"
out = pathlib.Path(r"<home>/AndroidStudioProjects/GalleryAI/.workbuddy/zoom3_frames")
out.mkdir(parents=True, exist_ok=True)
cap = cv2.VideoCapture(src)
total = int(cap.get(cv2.CAP_PROP_FRAME_COUNT))
fps = cap.get(cv2.CAP_PROP_FPS)
print("frames:", total, "fps:", fps)
i = kept = 0
while True:
    ok, f = cap.read()
    if not ok:
        break
    if i % 2 == 0:
        cv2.imwrite(str(out / f"f{i:03d}.png"), f)
        kept += 1
    i += 1
cap.release()
print("kept:", kept)
