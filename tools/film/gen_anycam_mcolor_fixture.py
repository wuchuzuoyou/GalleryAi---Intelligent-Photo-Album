"""Generate M10-R and M9 sRGB reference samples from the Typ 240 linear RAW fixture."""

import argparse
import sys
from pathlib import Path

import numpy as np
import torch


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--anycam", type=Path, required=True)
    parser.add_argument("--dcp-dir", type=Path, required=True)
    parser.add_argument("--linear", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    sys.path.insert(0, str(args.anycam.resolve()))
    from anycam.core.dcp import DcpProfile
    from anycam.engines import m9, m10r
    from anycam.engines.m9_awb import Awb

    torch.set_num_threads(2)
    lenses = {"ultrawide": "Ultrawide", "wide": "Wide", "tele": "Telephoto", "supertele": "Super Telephoto"}
    rows = [row.split("\t") for row in args.linear.read_text(encoding="ascii").splitlines()[1:]]
    with args.out.open("w", encoding="ascii", newline="\n") as output:
        output.write("engine\tlens\twhite_balance\tcontrast\tsaturation\tmono\twbr\twbg\twbb\tin_r\tin_g\tin_b\tout_r\tout_g\tout_b\n")
        for name, look in (("m10r", m10r.decode_m10r_bin()), ("m9", m9.decode_m9_bin())):
            for lens, label in lenses.items():
                samples = [row for row in rows if row[0] == lens]
                wb = np.array(samples[0][1:4], float)
                neutral = wb[1] / wb
                source = DcpProfile(args.dcp_dir / f"Xiaomi 14 Ultra Rear {label} Camera Adobe Standard.dcp")
                rgb = np.array([row[5:8] for row in samples], dtype=np.float32).reshape(1, -1, 3)
                if name == "m9":
                    cases = (("camera", 0, 0, False), ("daylight", -2, 2, False), ("4800K", 2, -2, False))
                else:
                    cases = (("camera", 0, 0, False), ("4800K,-0.003", 1, -1, False), ("camera", -1, 0, True))
                for spec, contrast, sat, mono in cases:
                    if name == "m9":
                        gain = 2**0.5
                        state = m9.solve_wb(rgb, source, neutral, gain, 1500, spec, look, Awb(), device="cpu")
                        expected = m9.render(
                            rgb, source, look, state, gain, contrast=contrast, saturation=sat, device="cpu",
                        )
                    else:
                        state = m10r.solve_wb(source, neutral, spec, look)
                        expected = m10r.render(
                            rgb, source, look, state, 1, contrast=contrast, saturation=sat, mono=mono, device="cpu",
                        )
                    for linear, result in zip(rgb[0], expected[0]):
                        prefix = [name, lens, spec, str(contrast), str(sat), str(mono).lower()]
                        output.write("\t".join(prefix + [format(v, ".9g") for v in (*wb, *linear, *result)]) + "\n")


if __name__ == "__main__":
    main()
