"""Generate Kotlin Typ 240 kernel fixture with the original AnyCam implementation."""

import argparse
import sys
from itertools import product
from pathlib import Path

import numpy as np
import torch


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--anycam", type=Path, required=True)
    parser.add_argument("--raw-dir", type=Path, required=True)
    parser.add_argument("--dcp-dir", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--bridge-out", type=Path)
    args = parser.parse_args()
    sys.path.insert(0, str(args.anycam.resolve()))
    from anycam.core.bridge import DualDcpBridge
    from anycam.core.dcp import DcpProfile
    from anycam.core.raw import load_raw
    from anycam.engines import m240p

    torch.set_num_threads(2)
    cpu = torch.device("cpu")
    look = m240p.decode_m240p_bin()
    samples = [
        (0, 0, 0), (0.5, 0.5, 0.5), (3750, 3750, 3750), (4095, 4095, 4095),
        (6000, 6000, 6000), (0, 0, 6000), (6000, 0, 0), (0, 6000, 0),
        (620, 340, 810), (125.75, 664.5, 1487.94), (4094.75, 0.5, 1900),
    ]
    scenes = {
        "120704": ("Ultrawide", "ultrawide"),
        "120713": ("Wide", "wide"),
        "120719": ("Telephoto", "tele"),
        "120726": ("Super Telephoto", "supertele"),
    }
    bridge_rows = []
    grid = tuple(product((0.08, 0.34, 0.63, 0.91), (0.06, 0.32, 0.67, 0.94)))
    for scene, (lens, label) in scenes.items():
        raw = load_raw(args.raw_dir / f"IMG_20261127_{scene}.dng")
        profile = DcpProfile(args.dcp_dir / f"Xiaomi 14 Ultra Rear {lens} Camera Adobe Standard.dcp")
        wb = m240p.solve_wb(profile, raw.neutral, "camera", look)
        bridge = DualDcpBridge(profile, look["adobe_profile"], wb["white_scene"],
                               m240p.exposure(raw, profile, 0), True, cpu)
        height, width, _ = raw.cam_rgb.shape
        camera = np.array([raw.cam_rgb[int(y * height), int(x * width)] for y, x in grid], dtype=np.float32)
        camera12 = bridge(torch.from_numpy(camera)).clamp_min(0) * torch.as_tensor(wb["gain"], dtype=torch.float32)
        codes = (camera12 * m240p.M240_WHITE_LEVEL).tolist()
        samples.extend(codes)
        for rgb, expected in zip(camera.tolist(), codes):
            bridge_rows.append([label, *raw.wb.tolist(), wb["cct_scene"], *rgb, *expected])

    if args.bridge_out:
        args.bridge_out.parent.mkdir(parents=True, exist_ok=True)
        with args.bridge_out.open("w", encoding="ascii", newline="\n") as output:
            output.write("lens\twb_r\twb_g\twb_b\tkelvin\tr\tg\tb\tr12\tg12\tb12\n")
            for label, *values in bridge_rows:
                output.write("\t".join([label, *(format(v, ".9g") for v in values)]) + "\n")

    rgb = torch.tensor(samples, dtype=torch.float32)
    color = torch.as_tensor(look["colorcomp"], dtype=torch.float32)
    gamma = torch.from_numpy(look["gamma"])
    cases = [("standard", c, s, False) for c, s in product(range(-2, 3), repeat=2)]
    cases += [(mode, 0, 0, mono) for mode, mono in product(m240p.MODES, (False, True))
              if mode != "standard" or mono]
    args.out.parent.mkdir(parents=True, exist_ok=True)
    with args.out.open("w", encoding="ascii", newline="\n") as output:
        output.write("mode\tcontrast\tsaturation\tmonochrome\tr12\tg12\tb12\tr\tg\tb\n")
        for mode, contrast, saturation, mono in cases:
            t, s = m240p.look_indices(mode, contrast, saturation)
            result = m240p.m240_kernel_t(
                rgb, color, torch.from_numpy(look["tone_gain"][t]), gamma,
                None if mono else torch.from_numpy(look["lumisat"][s]),
            )
            for input_rgb, rendered in zip(rgb.tolist(), result.tolist()):
                prefix = [mode, str(contrast), str(saturation), str(mono).lower()]
                output.write("\t".join(prefix + [format(x, ".9g") for x in (*input_rgb, *rendered)]) + "\n")


if __name__ == "__main__":
    main()
