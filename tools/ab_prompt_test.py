#!/usr/bin/env python3
"""P0-2 验收 ③:prompt A/B 对照(#p2 旧 vs #p3 新),同图同模型各评一次。

对比口径(方案 §P0-2 验收):
  - lutPicks 的 id 变化率(预期 40%~70%;<10% 说明新信息没被用上)
  - why 字数与内容(人工判读是否从空泛形容词变为指涉具体依据)
  - AI 命中项与本地 Top3(replay candidates.json)的重合度

旧版 prompt(#p2)按 git 历史 VisionEnhancer.kt 复刻:3 列目录、无 stats、无因果要求。
新版(#p3)与 Kotlin describeTone/describeStats/lutCatalogBrief 逐行同口径。
Key 从用户级 ~/.gradle/gradle.properties 的 VISION_API_KEY 读取(与构建注入同源)。

用法:
    python tools/ab_prompt_test.py --n 8
"""

from __future__ import annotations

import argparse
import base64
import io
import json
import pathlib
import re
import sys
import time
import urllib.request

import numpy as np
from PIL import Image

ROOT = pathlib.Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "tools/lut"))
from replay_recommend import compute_color_stats, load_image  # noqa: E402

API = "https://open.bigmodel.cn/api/paas/v4/chat/completions"
MODEL = "glm-4v-flash"
KEY_LINE = re.compile(r"^VISION_API_KEY=(.+)$", re.M)


def api_key() -> str:
    text = pathlib.Path.home().joinpath(".gradle/gradle.properties").read_text(encoding="utf-8")
    m = KEY_LINE.search(text)
    if not m:
        sys.exit("~/.gradle/gradle.properties 无 VISION_API_KEY")
    return m.group(1).strip()


# ------------------------------------------------------------ prompt 复刻

def describe_tone(p: dict) -> str:
    """VisionEnhancer.describeTone 逐行复刻(lut_library.json 字段名不同注意映射)。"""
    if p["monoIndex"] < 0.2:
        safe = ",对肤色影响较大)" if p["skinSafe"] < 0.7 else ",肤色安全)"
        return f"黑白单色(肤色偏离 ΔE {p['skinDe']:.1f}{safe}"
    parts = []
    w = p["warmthShift"]
    parts.append("明显偏暖" if w > 0.05 else "略偏暖" if w > 0.02 else
                 "明显偏冷" if w < -0.05 else "略偏冷" if w < -0.02 else "色温中性")
    s = p["saturationGain"]
    parts.append("、大幅增艳" if s > 0.25 else "、增艳" if s > 0.10 else
                 "、大幅去饱和" if s < -0.25 else "、去饱和" if s < -0.10 else "、饱和度基本不变")
    if p["castGreen"] > 0.03:
        parts.append("、带绿调")
    if p["castGreen"] < -0.03:
        parts.append("、带品红调")
    c = p["contrastGain"]
    if c > 0.10:
        parts.append("、强反差")
    elif c < -0.10:
        parts.append("、柔和反差")
    if p["liftShadow"] > 0.05:
        parts.append("、抬暗部")
    if p["rollHighlight"] < -0.04:
        parts.append("、压高光")
    tail = ",对肤色影响较大)" if p["skinSafe"] < 0.7 else ",肤色安全)"
    parts.append(f"(肤色偏离 ΔE {p['skinDe']:.1f}{tail}")
    return "".join(parts)


def describe_stats(s: dict) -> str:
    """VisionEnhancer.describeStats 逐行复刻(消费 compute_color_stats 输出)。"""
    out = ["【这张照片的实测色彩】"]
    out.append("整体" + ("偏暖" if s["warmth"] > 0.05 else "偏冷" if s["warmth"] < -0.05 else "色温中性"))
    out.append(f"(暖偏 {s['warmth']:+.3f})")
    out.append(f";饱和度 P90 {s['satP90']:.2f}")
    out.append("(已偏高,慎选增艳)" if s["satP90"] > 0.75 else "(有余量)")
    out.append(f";肤色占比 {round(s['skinRatio'] * 100)}%")
    if s["skinRatio"] > 0.10:
        out.append("(肤色安全优先)")
    out.append(f";最暗处 {s['p05Lum']:.2f}")
    if s["p05Lum"] < 0.10:
        out.append("(暗部已塌,慎选压暗)")
    out.append(f";高光 {s['p95Lum']:.2f}")
    if s["clipHighlight"] > 0.15:
        out.append("(高光接近溢出,慎选增反差)")
    if s["isMonochrome"]:
        out.append(";画面已是单色")
    return "".join(out)


def catalog(pools: list[dict], wide: bool) -> str:
    if wide:
        head = "\n【可选影调目录】(只能从下表选择 id,不得自创 id)\n"
        head += "id | 名称 | 实测色彩走向 | 强度(默认/上限) | 适用画面\n"
        for p in pools:
            head += (f"{p['id']} | {p['displayName']} | {describe_tone(p)} "
                     f"| 默认{round(p['defaultStrength'] * 100)}%,上限{round(p['maxStrength'] * 100)}% "
                     f"| 通用 · {p['note'].split(';来源')[0].split('；来源')[0].strip()}\n")
        return head
    head = "\n【可选影调目录】(只能从下表选择 id,不得自创 id)\n"
    head += "id | 名称 | 风格意图\n"
    for p in pools:
        head += f"{p['id']} | {p['displayName']} | {p['intent']}\n"
    return head


def system_prompt(pools: list[dict], wide: bool) -> str:
    """systemPrompt 复刻:评议主干两版一致,差异只在影调段与目录。"""
    base = (
        "你是一位摄影评论人,为摄影杂志撰写作品评议(photo critique)。"
        "评议从读图起步:先说清画面里有什么、光线条件如何、视线会先落在哪里,再谈摄影语言的运用与表达是否成立。"
        "措辞必须具体、克制、准确;必须只输出一个 JSON 对象,不要 markdown 代码块,不要任何多余文字。"
        "JSON 格式:{\"score\":0到100的整数总分,\"badge\":\"四字以内评语标签\",\"summary\":\"评议导语 2~3 句\","
        "\"strength\":\"最成立之处\",\"improvement\":\"最值得的调整\",\"scene\":\"题材\","
        "\"dimensions\":[{\"name\":\"视觉冲击\",\"score\":0到100,\"comment\":\"\"},"
        "{\"name\":\"原创性与作者表达\",\"score\":0到100,\"comment\":\"\"},"
        "{\"name\":\"叙事与意义\",\"score\":0到100,\"comment\":\"\"},"
        "{\"name\":\"意图与一致性\",\"score\":0到100,\"comment\":\"\"},"
        "{\"name\":\"审美与技术完成度\",\"score\":0到100,\"comment\":\"\"}],"
        "\"crops\":[{\"left\":0到1,\"top\":0到1,\"right\":0到1,\"bottom\":0到1,\"reason\":\"\"}],"
        "其中 crops 最多 2 个;"
    )
    pick = (
        "另外,从下方【可选影调目录】中挑出 1~3 个相对最契合这张照片的影调,写入 "
        "\"lutPicks\":[{\"id\":\"目录中的 id\",\"boost\":0到1的契合度,"
        "\"why\":\"一句话指出画面中的具体依据(光线/色彩/题材),不超过20字\","
        "\"strength\":0到1的建议强度}];"
        "boost 是契合度不是影调品质,多条之间要拉出区分(第一条 0.7~0.95,第二条 0.4~0.7,"
        "第三条 0.2~0.5),必须基于这张照片的实际画面选择,不要套用通用偏好;"
        "绝大多数照片都能找到相对契合的影调,应尽量给出;"
        "只有当画面完全没有任何色彩倾向时才给空数组;"
        "why 必须指涉照片里的具体内容,不要写空泛形容词;"
        "同时给 \"mood\":\"用 6 到 16 字描述这张照片的光线与色调氛围\",不要只写一两个字的评价词。"
    )
    causal = (
        "用户消息里附有这张照片的**实测色彩数据**,下方目录里每个影调也标注了"
        "**实测色彩走向与强度上限**:选择时必须说明它补上了这张照片缺的什么,"
        "或强化了它已有的什么;若某个影调会与画面的既有色彩冲突"
        "(例如画面已偏暖而该影调也大幅偏暖,或照片饱和度已偏高而该影调大幅增艳),"
        "不要选它。"
    ) if wide else ""
    return base + pick + causal + catalog(pools, wide)


def encode_image(path: pathlib.Path) -> str:
    img = Image.open(path).convert("RGB")
    w, h = img.size
    scale = 768 / max(w, h)
    if scale < 1.0:
        img = img.resize((int(w * scale), int(h * scale)), Image.BILINEAR)
    buf = io.BytesIO()
    img.save(buf, "JPEG", quality=80)
    return base64.b64encode(buf.getvalue()).decode()


def call(prompt_system: str, user_text: str, img_b64: str, key: str) -> str:
    body = {
        "model": MODEL,
        "messages": [
            {"role": "system", "content": prompt_system},
            {"role": "user", "content": [
                {"type": "image_url", "image_url": {"url": f"data:image/jpeg;base64,{img_b64}"}},
                {"type": "text", "text": user_text},
            ]},
        ],
        "temperature": 0.4,
        "max_tokens": 1024,
    }
    for attempt in range(3):
        req = urllib.request.Request(
            API, data=json.dumps(body).encode(),
            headers={"Content-Type": "application/json", "Authorization": f"Bearer {key}"})
        try:
            with urllib.request.urlopen(req, timeout=60) as r:
                return json.loads(r.read())["choices"][0]["message"]["content"]
        except Exception as e:
            if attempt == 2:
                return f"__ERROR__{e}"
            time.sleep(3 * (attempt + 1))
    return "__ERROR__"


def extract_json(text: str):
    s = text.strip()
    if s.startswith("```"):
        s = re.sub(r"^```(json|JSON)?", "", s).strip()
        s = re.sub(r"```$", "", s).strip()
    i, j = s.find("{"), s.rfind("}")
    if i < 0 or j <= i:
        return None
    try:
        return json.loads(s[i:j + 1])
    except Exception:
        return None


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--n", type=int, default=8)
    ap.add_argument("--out", default="outputs/lut-quality/ab_prompt.md")
    args = ap.parse_args()

    key = api_key()
    lib = json.loads((ROOT / "outputs/lut-analysis/lut_library.json").read_text(encoding="utf-8"))
    pools = lib["luts"]
    cands = {im["imageId"]: im for im in json.loads(
        (ROOT / "outputs/lut-quality/candidates.json").read_text(encoding="utf-8"))["images"]}

    images = sorted((ROOT / "benchmark_set").glob("*.jpg"))[:args.n]
    rows = []
    id_changed = 0
    why_len_old = why_len_new = 0
    picks_old_n = picks_new_n = 0
    overlap_new = overlap_old = 0
    for i, path in enumerate(images):
        img_id = f"img_{i:02d}"
        px, w, h = load_image(path)
        stats = compute_color_stats(px.reshape(-1, 3), w, h)
        b64 = encode_image(path)
        user_old = "请为这张照片写一段作品评议:从读图开始,谈光影与画面结构,最后落到一处具体的调整建议。同时认真检查画面,给出 1~2 个最值得的裁切(边缘干扰、主体位置、留白、地平线等),按系统要求输出 JSON。"
        user_new = user_old + "\n" + describe_stats(stats)

        j_old = extract_json(call(system_prompt(pools, False), user_old, b64, key))
        time.sleep(2)
        j_new = extract_json(call(system_prompt(pools, True), user_new, b64, key))
        time.sleep(2)

        old = [(x.get("id"), round(x.get("boost", 0), 2), (x.get("why") or "")) for x in (j_old or {}).get("lutPicks", [])]
        new = [(x.get("id"), round(x.get("boost", 0), 2), (x.get("why") or "")) for x in (j_new or {}).get("lutPicks", [])]
        local_top3 = [c["lutId"] for c in sorted(
            (c for c in cands[img_id]["candidates"] if c["hardFilterPass"]),
            key=lambda c: -c["matchScore"])[:3]]
        ids_old, ids_new = [x[0] for x in old], [x[0] for x in new]
        if set(ids_old) != set(ids_new):
            id_changed += 1
        why_len_old += sum(len(x[2]) for x in old)
        why_len_new += sum(len(x[2]) for x in new)
        picks_old_n += len(old)
        picks_new_n += len(new)
        overlap_old += len(set(ids_old) & set(local_top3))
        overlap_new += len(set(ids_new) & set(local_top3))
        rows.append((img_id, path.name, local_top3, old, new))
        print(f"{img_id}: old={ids_old} new={ids_new} local={local_top3}")

    total = len(images)
    with open(ROOT / args.out, "w", encoding="utf-8") as f:
        f.write(f"# P0-2 Prompt A/B(#p2 vs #p3,{total} 图 × glm-4v-flash)\n\n")
        f.write(f"- id 集合变化率:{id_changed}/{total} = {id_changed / total * 100:.0f}%(预期 40~70%;<10% 说明新信息没被用上)\n")
        f.write(f"- why 平均字数:旧 {why_len_old / max(picks_old_n, 1):.1f} → 新 {why_len_new / max(picks_new_n, 1):.1f}\n")
        f.write(f"- picks 条数:旧 {picks_old_n} → 新 {picks_new_n}\n")
        f.write(f"- 与本地 Top3 重合度:旧 {overlap_old} 条 → 新 {overlap_new} 条(高重合=AI 收敛为同一套事实的确认,需人工确认非退化)\n\n")
        for img_id, name, local, old, new in rows:
            f.write(f"## {img_id}({name})\n- 本地 Top3:{', '.join(local)}\n")
            f.write(f"- 旧 picks:{json.dumps(old, ensure_ascii=False)}\n")
            f.write(f"- 新 picks:{json.dumps(new, ensure_ascii=False)}\n\n")
    print(f"已写 {args.out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
