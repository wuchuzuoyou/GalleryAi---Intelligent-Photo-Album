import imageio
import os
import numpy as np

SRC = r"<USER_HOME>\AppData\Local\Temp\rec2.mp4"
reader = imageio.get_reader(SRC, "ffmpeg")

prev = None
report = []
frames = {}
i = 0
for frame in reader:
    small = frame[::16, ::16].astype(np.int16)  # 降采样算差异
    if prev is not None:
        diff = np.abs(small - prev).mean()
        brightness = small.mean()
        report.append((i, round(float(diff), 1), round(float(brightness), 1)))
    prev = small
    i += 1

# 打印差异大的帧(转场发生处)和亮度(查看器接近全黑,网格较亮)
for idx, diff, bright in report:
    tag = ""
    if diff > 8:
        tag = "  <<< CHANGE"
    print(f"frame {idx:4d} diff={diff:6.1f} brightness={bright:6.1f}{tag}")
