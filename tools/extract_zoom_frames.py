# -*- coding: utf-8 -*-
"""抽帧:zoom_test.mp4 每帧存 png,检查缩放动画期间的画面一致性。"""
import cv2
import pathlib

src = r"<home>/AndroidStudioProjects/GalleryAI/.workbuddy/zoom_test.mp4"
out = pathlib.Path(r"<home>/AndroidStudioProjects/GalleryAI/.workbuddy/zoom_frames")
out.mkdir(parents=True, exist_ok=True)
cap = cv2.VideoCapture(src)
total = int(cap.get(cv2.CAP_PROP_FRAME_COUNT))
fps = cap.get(cv2.CAP_PROP_FPS)
print("frames:", total, "fps:", fps)
i = 0
kept = 0
while True:
    ok, frame = cap.read()
    if not ok:
        break
    if i % 3 == 0:   # 每 3 帧存一张
        cv2.imwrite(str(out / f"f{i:03d}.png"), frame)
        kept += 1
    i += 1
cap.release()
print("kept:", kept)
