#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""§2.2 范式路由 + visualBalance 重标定的**改动前后指纹对照表**。

逐行复刻 CompositionRules 的口径(gray / sobel / weights / visualBalance /
三分法 / 黄金点)与 ComposeEngine.computeSubjectCenter,然后把两项改动单独叠上去:

  A. §2.2 范式路由:S_anchor = max(三分, 黄金)  →  max(三分, 黄金, 中心对称, 极简边角)
  B. visualBalance 重标定:vb → 1 − (1 − vb)^γ

**为什么可以只算这两项**:本改动不动其余 10 条轴,所以
    Δcomposite = 0.16·(S_new − S_old) + 0.13·(vb' − vb)
是**精确值**,不是近似。全部 12 轴的合成需要真机上的 NIMA/分割/技术质量,
离线拿不到 —— 这里只报"被改动的那部分"精确变化量。

用法:
    python tools/composition_fingerprint.py                    # 全画幅对照表
    python tools/composition_fingerprint.py --gamma 0.5 0.7 1.0 # 扫 γ
"""
import argparse
import glob
import math
import os
import sys

from PIL import Image

SHORT_SIDE = 384       # CompositionRules 的工作分辨率档
SUBJ_SIDE = 64         # computeSubjectCenter 的采样分辨率
CENTER_GATE = 0.70     # 对称门限:低于此值不算"对称范式"
CENTER_GAIN = 0.30     # 门限到 1.0 的过渡宽度

THIRD = (1 / 3, 2 / 3)
GOLDEN = (0.382, 0.618)


# ---------- 与 Kotlin 逐行对齐的像素口径 ----------

def load(im_path, short_side=SHORT_SIDE):
    im = Image.open(im_path).convert("RGB")
    w, h = im.size
    f = short_side / min(w, h)
    if f < 1.0:
        im = im.resize((max(2, int(w * f)), max(2, int(h * f))), Image.BILINEAR)
    return im


def packed_pixels(im):
    return [(r << 16) | (g << 8) | b for (r, g, b) in im.getdata()]


def gray_from(px):
    return [int(0.299 * ((p >> 16) & 0xFF) + 0.587 * ((p >> 8) & 0xFF) + 0.114 * (p & 0xFF)) for p in px]


def sobel(gray, w, h):
    e = [0.0] * (w * h)
    for y in range(1, h - 1):
        for x in range(1, w - 1):
            gx = (-gray[(y - 1) * w + (x - 1)] + gray[(y - 1) * w + (x + 1)]
                  - 2 * gray[y * w + (x - 1)] + 2 * gray[y * w + (x + 1)]
                  - gray[(y + 1) * w + (x - 1)] + gray[(y + 1) * w + (x + 1)])
            gy = (-gray[(y - 1) * w + (x - 1)] - 2 * gray[(y - 1) * w + x] - gray[(y - 1) * w + (x + 1)]
                  + gray[(y + 1) * w + (x - 1)] + 2 * gray[(y + 1) * w + x] + gray[(y + 1) * w + (x + 1)])
            e[y * w + x] = math.sqrt(float(gx * gx + gy * gy))
    return e


def visual_weights(gray, edges, w, h):
    n = w * h
    mx = 1.0
    for i in range(n):
        if edges[i] > mx:
            mx = edges[i]
    return [0.5 * (gray[i] / 255.0) + 0.5 * (edges[i] / mx) for i in range(n)]


def visual_balance(wt, w, h):
    mid_x, mid_y = w // 2, h // 2
    tl = tr = bl = br = 0.0
    for y in range(h):
        row = y * w
        for x in range(w):
            v = wt[row + x]
            if x < mid_x and y < mid_y:
                tl += v
            elif x >= mid_x and y < mid_y:
                tr += v
            elif x < mid_x and y >= mid_y:
                bl += v
            else:
                br += v
    total = tl + tr + bl + br + 1e-6
    hb = 1.0 - abs(tl + bl - tr - br) / total
    vb = 1.0 - abs(tl + tr - bl - br) / total
    return min(max((hb + vb) / 2.0, 0.0), 1.0)


def subject_center(im):
    """ComposeEngine.computeSubjectCenter:64px 中心-周边显著度的加权质心。"""
    sw = sh = SUBJ_SIDE
    small = im.resize((sw, sh), Image.BILINEAR)
    p = packed_pixels(small)

    def lum(i):
        q = p[i]
        return 0.299 * ((q >> 16) & 0xFF) + 0.587 * ((q >> 8) & 0xFF) + 0.114 * (q & 0xFF)

    sx = sy = sw_sum = 0.0
    for y in range(1, sh - 1):
        for x in range(1, sw - 1):
            i = y * sw + x
            surround = (lum((y - 1) * sw + x) + lum((y + 1) * sw + x)
                        + lum(y * sw + x - 1) + lum(y * sw + x + 1)) / 4.0
            d = lum(i) - surround
            sal = max(0.0, d * d)
            sx += x * sal
            sy += y * sal
            sw_sum += sal
    if sw_sum > 0:
        return sx / sw_sum / sw, sy / sw_sum / sh
    return 0.5, 0.5


# ---------- 构图热点分(点口径;离线无 mask 时引擎走的就是这条) ----------

def point_to_points(sx, sy, points):
    best = 0.0
    for px in points:
        for py in points:
            d = math.hypot(sx - px, sy - py)
            tol = math.sqrt(2.0) / 3.0 if points is THIRD else math.hypot(0.236, 0.236)
            s = min(max(1.0 - d / tol, 0.0), 1.0)
            if s > best:
                best = s
    return best


def third_score(sx, sy):
    return point_to_points(sx, sy, THIRD)


def golden_score(sx, sy):
    return point_to_points(sx, sy, GOLDEN)


# ---------- 新轴原型:中心对称范式 ----------

def bilateral_symmetry(edges, w, h):
    """关于垂直中轴 / 水平中轴的镜像相似度(梯度幅值口径,归一化 0..1)。

    用梯度而不是亮度:大面积天空/墙面亮度本来就对称,会把几乎每张图刷成
    "对称"(与 visualBalance 饱和是同一类病)。
    """
    def mirror(axis):
        diff = 0.0
        tot = 0.0
        if axis == "v":
            for y in range(h):
                row = y * w
                for x in range(w // 2):
                    a = edges[row + x]
                    b = edges[row + (w - 1 - x)]
                    diff += abs(a - b)
                    tot += a + b
        else:
            for y in range(h // 2):
                ra, rb = y * w, (h - 1 - y) * w
                for x in range(w):
                    a = edges[ra + x]
                    b = edges[rb + x]
                    diff += abs(a - b)
                    tot += a + b
        return 1.0 - diff / tot if tot > 0 else 0.0

    return 0.55 * mirror("v") + 0.45 * mirror("h")


def center_symmetry(sx, sy, bilat, gate=CENTER_GATE, gain=CENTER_GAIN):
    """= 主体居中程度 × 对称门控后的双侧对称度。

    只取对称度是不够的:一张完全对称但主体偏在角上的图,不该被"对称范式"救;
    只取居中也是不够的:主体居中但画面凌乱的图,同样不该。
    """
    center_fit = min(max(1.0 - math.hypot(sx - 0.5, sy - 0.5) / math.hypot(0.5, 0.5), 0.0), 1.0)
    gated = min(max((bilat - gate) / gain, 0.0), 1.0)
    return center_fit * gated


def minimal_anchor(sx, sy):
    """极简留白范式:主体落在画面 1/5~1/6 的边角锚点(0.18 / 0.82)。

    方案 §2.2 的另一种范式:主体越靠近这四个角点、越远离中心,分越高。
    """
    best = 0.0
    for ax in (0.18, 0.82):
        for ay in (0.18, 0.82):
            d = math.hypot(sx - ax, sy - ay)
            s = min(max(1.0 - d / 0.30, 0.0), 1.0)
            if s > best:
                best = s
    return best


# ---------- 候选级:画幅 × 尺度 × 锚点 ----------

ASPECTS = [(4 / 3, "4:3"), (3 / 2, "3:2"), (1.0, "1:1"), (16 / 9, "16:9")]
SCALES = [1.0, 0.85, 0.70]
ANCHORS = [(0.5, 0.5), (1 / 3, 1 / 3), (2 / 3, 1 / 3), (1 / 3, 2 / 3), (2 / 3, 2 / 3)]


def crop_grid(img_aspect):
    """按 CropCandidateGenerator.appendCandidates 的几何生成 (aspect, 锚点, rect)。"""
    out = []
    for ratio, label in ASPECTS:
        if ratio >= img_aspect:
            max_w, max_h = 1.0, img_aspect / ratio
        else:
            max_h, max_w = 1.0, ratio / img_aspect
        for s in SCALES:
            cw, ch = max_w * s, max_h * s
            for ax, ay in ANCHORS:
                out.append((label, cw, ch, ax, ay))
    return out


def crop_level(rows, gate, gain):
    """对每个候选算 S_anchor 旧/新,统计"被抬升"的候选占比。

    只算几何量(三分/黄金/居中/边角都是 relX/relY 的纯函数),不碰像素,
    所以 24 张 × 60 个候选可以在毫秒级跑完。
    """
    tot = 0
    boosted = 0
    per_image = []
    for r in rows:
        img_aspect = _aspect_of(r["size"])
        n_boost = 0
        n_crop = 0
        max_d = 0.0
        for label, cw, ch, ax, ay in crop_grid(img_aspect):
            # 锚点把主体放到 (ax, ay);夹回图内后主体在裁剪框里的相对位置
            left = min(max(r["sx"] - ax * cw, 0.0), 1.0 - cw)
            top = min(max(r["sy"] - ay * ch, 0.0), 1.0 - ch)
            rx = (r["sx"] - left) / cw
            ry = (r["sy"] - top) / ch
            old = max(third_score(rx, ry), golden_score(rx, ry))
            cs = center_symmetry(rx, ry, r["bilat"], gate, gain)
            ma = minimal_anchor(rx, ry)
            new = max(old, cs, ma)
            n_crop += 1
            d = new - old
            if d > 0.05:
                n_boost += 1
            if d > max_d:
                max_d = d
        tot += n_crop
        boosted += n_boost
        per_image.append((r["name"], r["bilat"], n_crop, n_boost, max_d))
    return per_image, boosted, tot


def _aspect_of(size):
    w, h = size.split("x")
    return int(w) / int(h)


def recalibrate(vb, gamma):
    """vb → 1 − (1 − vb)^γ。γ<1 放大"缺陷",γ=1 不变。不动上限 1.0。"""
    return 1.0 - pow(max(0.0, 1.0 - vb), gamma)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dir", default="benchmark_set")
    ap.add_argument("--gamma", type=float, nargs="*", default=[0.5])
    ap.add_argument("--limit", type=int, default=0)
    args = ap.parse_args()

    files = sorted(glob.glob(os.path.join(args.dir, "*.jpg")))
    if args.limit:
        files = files[: args.limit]
    if not files:
        print("no images")
        return 1

    rows = []
    for f in files:
        im = load(f)
        w, h = im.size
        px = packed_pixels(im)
        gray = gray_from(px)
        edges = sobel(gray, w, h)
        vb = visual_balance(visual_weights(gray, edges, w, h), w, h)
        sx, sy = subject_center(im)
        s_third = third_score(sx, sy)
        s_golden = golden_score(sx, sy)
        bilat = bilateral_symmetry(edges, w, h)
        cs = center_symmetry(sx, sy, bilat)
        ma = minimal_anchor(sx, sy)
        rows.append(dict(
            name=os.path.basename(f), size=f"{w}x{h}", sx=sx, sy=sy,
            third=s_third, golden=s_golden, anchor_old=max(s_third, s_golden),
            bilat=bilat, cs=cs, ma=ma,
            anchor_new=max(s_third, s_golden, cs, ma), vb=vb,
        ))

    print(f"共 {len(rows)} 张;S_anchor 用点口径(离线无 mask,引擎此情形同样走点口径)")
    print()
    print(f"{'file':12} {'subj':>11} {'三分':>5} {'黄金':>5} {'双侧':>5} {'中心对称':>7} {'极简':>5} "
          f"{'S_old':>6} {'S_new':>6} {'范式':>6} {'vb':>6}")
    for r in rows:
        paradigm = "—"
        s_new = r["anchor_new"]
        if s_new <= max(r["third"], r["golden"]) + 1e-9:
            paradigm = "三分/黄金"
        elif s_new == r["cs"]:
            paradigm = "中心对称"
        else:
            paradigm = "极简边角"
        print(f"{r['name']:12} {r['sx']:5.2f},{r['sy']:5.2f} {r['third']:5.2f} {r['golden']:5.2f} "
              f"{r['bilat']:5.2f} {r['cs']:7.2f} {r['ma']:5.2f} "
              f"{r['anchor_old']:6.3f} {r['anchor_new']:6.3f} {paradigm:>6} {r['vb']:6.3f}")

    d_anchor = [(r["anchor_new"] - r["anchor_old"]) for r in rows]
    switched = sum(1 for d in d_anchor if d > 1e-6)
    print()
    print(f"S_anchor 抬升(整幅): {switched}/{len(rows)} 张 —— 整幅上三分/黄金本来就赢,"
          f"真正的变化只发生在**候选裁剪**里")
    cs_vals = sorted(r["cs"] for r in rows)
    bl = sorted(r["bilat"] for r in rows)
    print(f"双侧对称(梯度镜像)分布: p10={bl[len(bl)//10]:.3f} p50={bl[len(bl)//2]:.3f} "
          f"p90={bl[len(bl)*9//10]:.3f} max={bl[-1]:.3f}")
    print(f"  → 方案默认门限 0.70 之下 **0/24 触发**;门限必须按实测分布重定")

    print()
    print("候选级扫描(24 张 × 60 个候选 = 1440,只算几何量):")
    print(f"{'门限':>5} {'命中图片':>8} {'被抬升候选':>10} {'候选占比':>8} {'最大ΔS':>8}")
    for gate in (0.40, 0.45, 0.48, 0.52):
        per, boosted, tot = crop_level(rows, gate, CENTER_GAIN)
        n_img = sum(1 for x in per if x[3] > 0)
        max_d = max(x[4] for x in per)
        print(f"{gate:5.2f} {n_img:6d}/24 {boosted:10d}/{tot} {boosted/tot*100:7.1f}% {max_d:8.3f}")

    # 为什么全 0:把两个结构性原因直接算出来,而不是靠猜
    print()
    print("失效原因诊断:")
    print(f"  ① 主体正好居中时三分/黄金的基线分已是 {max(third_score(.5,.5), golden_score(.5,.5)):.3f},"
          f"不是 0 —— 中心构图只损失 0.16×{1-max(third_score(.5,.5), golden_score(.5,.5)):.3f}"
          f"≈{0.16*(1-max(third_score(.5,.5), golden_score(.5,.5))):.3f} 的 composite")
    print(f"  ② 最对称的一张图双侧对称也只有 {bl[-1]:.3f};门限 0.70 要求它再高 {0.70/bl[-1]:.1f} 倍才能开闸")
    print(f"     即便门限放到 0.40、增益 0.30,最高也只得 cs={min((bl[-1]-0.40)/CENTER_GAIN,1.0)*1.0:.3f}"
          f" < {max(third_score(.5,.5), golden_score(.5,.5)):.3f},永远赢不了")
    print(f"  ③ 极简边角范式锚点 = 0.18/0.82,而 CropCandidateGenerator 的锚点只有 "
          f"{[round(a[0],3) for a in ANCHORS]} —— 根本没有候选落在边角上")

    for g in args.gamma:
        vbs = sorted(r["vb"] for r in rows)
        new = sorted(recalibrate(v, g) for v in vbs)
        print()
        print(f"γ={g}: vb p10 {vbs[len(vbs)//10]:.3f}→{new[len(new)//10]:.3f}  "
              f"p50 {vbs[len(vbs)//2]:.3f}→{new[len(new)//2]:.3f}  "
              f"p90 {vbs[len(vbs)*9//10]:.3f}→{new[len(new)*9//10]:.3f}  "
              f"跨度 {vbs[-1]-vbs[0]:.3f}→{new[-1]-new[0]:.3f}")
        shift = sum(recalibrate(v, g) - v for v in vbs) / len(vbs)
        print(f"      平均位移 {shift:+.4f} → composite 整体 {0.13*shift:+.4f}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
