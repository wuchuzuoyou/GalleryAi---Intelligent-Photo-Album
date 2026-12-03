# -*- coding: utf-8 -*-
"""ffmpeg(imageio 自带二进制)全量抽帧。"""
import subprocess

import imageio_ffmpeg

ff = imageio_ffmpeg.get_ffmpeg_exe()
r = subprocess.run(
    [ff, "-y", "-r", "30", "-i",
     r"<home>/AndroidStudioProjects/GalleryAI/.workbuddy/zoom_test3.mp4",
     r"<home>/AndroidStudioProjects/GalleryAI/.workbuddy/zoom3_frames/f%04d.png"],
    capture_output=True, text=True)
print("rc:", r.returncode)
print(r.stderr[-300:])
