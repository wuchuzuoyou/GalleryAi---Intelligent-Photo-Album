#!/usr/bin/env python3
"""构图清单 A/B:p4(无清单) vs p5(注入六步读图清单),同图同模型各评一次。

对照口径:JSON 可解析率 / improvement 是否落到四段之一 / 书里的术语命中数 / 禁词数。
prompt 从 Kotlin 源码抽取,保证与被测代码同源;p4 = 去掉清单 + 还原旧措辞。

用法:
  python tools/ab_composition_prompt.py --n 3                     # 智谱 glm-4v-flash(读 gradle.properties)
  python tools/ab_composition_prompt.py --n 3 --preset mimo       # 小米 MiMo(读 env AB_API_KEY)
  python tools/ab_composition_prompt.py --n 3 --api ... --model ... --key ...

--key 只在本进程内使用,不落盘;--preset 见 PRESETS。
"""
import argparse
import base64
import io
import json
import os
import pathlib
import re
import time
import urllib.request

from PIL import Image

ROOT = pathlib.Path(__file__).resolve().parents[1]
SRC = ROOT / "feature/composition/src/main/java/com/galleryai/composition/ai/VisionEnhancer.kt"
LANG = ROOT / "feature/composition/src/main/java/com/galleryai/composition/engine/CompositionLanguage.kt"

# name -> (chat/completions 全路径, 默认模型)
PRESETS = {
    "zhipu": ("https://open.bigmodel.cn/api/paas/v4/chat/completions", "glm-4v-flash"),
    "mimo": ("https://api.xiaomimimo.com/v1/chat/completions", "mimo-v2.6-flash"),
    "deepseek": ("https://api.deepseek.com/chat/completions", "deepseek-v4-flash-vision-exp"),
}

TERMS = ["景别", "纵深", "影调", "留白", "视觉中心", "开放式构图", "虚实"]
BANNED = ["画面简洁", "构图不错", "色彩丰富", "很有意境", "非常好看", "富有层次感"]
SEGMENTS = ["取景", "构图", "虚实", "曝光"]
NEW_IMP = "并且落在取景(范围与机位)/构图(元素位置)/虚实(焦点与景深)/曝光(明暗与时机)"
OLD_IMP = "给出可操作的做法与预期效果"


def read_key():
    p = pathlib.Path.home() / ".gradle/gradle.properties"
    for line in p.read_text(encoding="utf-8").splitlines():
        if line.startswith("VISION_API_KEY="):
            return line.split("=", 1)[1].strip()
    raise SystemExit("VISION_API_KEY 未配置")


def literals(path, func_marker):
    """逐行扫描 systemPrompt 里的 Kotlin 字符串字面量(每行一个 "..." + )。"""
    src = path.read_text(encoding="utf-8")
    body = src[src.index(func_marker):]
    out = []
    for raw in body.splitlines()[1:]:
        line = raw.strip()
        if line.startswith("fun ") or line.startswith("internal fun"):
            break
        if not line.startswith('"'):
            continue
        end_mark = line.endswith('" +') or line.endswith('"')
        if not end_mark:
            continue
        lit = line[1:]
        lit = lit[: lit.rfind('"')]
        lit = lit.replace(chr(92) + 'n', chr(10)).replace(chr(92) + '"', '"')
        lit = lit.replace(chr(92) + chr(92), chr(92))
        out.append(lit)
    return "".join(out)


def checklist():
    src = LANG.read_text(encoding="utf-8")
    body = src[src.index("val AI_CHECKLIST"):src.index("system prompt 里禁止出现的套话")]
    parts = []
    for seg in body.split('append("')[1:]:
        lit = seg.split('")', 1)[0]
        lit = lit.replace(chr(92) + 'n', chr(10)).replace(chr(92) + '"', '"')
        parts.append(lit)
    return "".join(parts)


def build_prompts():
    # 源码是 p5 状态:字面量里已是新措辞、清单是函数调用(不在字面量里)。
    # p4 = 还原成旧措辞(去掉四段要求),p5 = 原样 + 注入清单。
    base = literals(SRC, "fun systemPrompt(pool")
    p4 = base.replace(NEW_IMP + "四段之一,末尾用一句话说清预期效果", OLD_IMP, 1)
    p5 = base.replace("必须只输出一个 JSON 对象", checklist() + "必须只输出一个 JSON 对象", 1)
    return p4, p5


def encode(path):
    im = Image.open(path).convert("RGB")
    im.thumbnail((768, 768))
    buf = io.BytesIO()
    im.save(buf, "JPEG", quality=80)
    return base64.b64encode(buf.getvalue()).decode()


def call(api, model, key, system, user, b64, retries=2):
    body = {
        "model": model,
        "messages": [
            {"role": "system", "content": system},
            {"role": "user", "content": [
                {"type": "image_url", "image_url": {"url": "data:image/jpeg;base64," + b64}},
                {"type": "text", "text": user},
            ]},
        ],
        "temperature": 0.4,
        "max_tokens": 1024,
        "thinking": {"type": "disabled"},
    }
    req = urllib.request.Request(api, data=json.dumps(body).encode(), headers={
        "Content-Type": "application/json",
        "Authorization": "Bearer " + key,
    })
    last = None
    for attempt in range(retries + 1):
        try:
            with urllib.request.urlopen(req, timeout=90) as r:
                return json.loads(r.read())["choices"][0]["message"].get("content") or ""
        except Exception as e:  # 限流/网络抖动重试
            last = e
            if attempt < retries:
                time.sleep(3 * (attempt + 1))
    raise last


def judge(text):
    try:
        s = text[text.index("{"): text.rindex("}") + 1]
        obj = json.loads(s)
        ok = bool(obj.get("summary"))
    except Exception:
        obj, ok = {}, False
    imp = obj.get("improvement", "") if obj else ""
    return {
        "json": ok,
        "terms": [t for t in TERMS if t in text],
        "banned": [b for b in BANNED if b in text],
        "segment": next((s for s in SEGMENTS if s in imp), None),
        "improvement": imp,
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--n", type=int, default=3)
    ap.add_argument("--preset", choices=sorted(PRESETS), default="zhipu")
    ap.add_argument("--api", default=None, help="覆盖 preset 的 chat/completions 全路径")
    ap.add_argument("--model", default=None, help="覆盖 preset 的模型名")
    ap.add_argument("--key", default=None, help="仅本进程使用,不落盘;缺省读 gradle.properties 或 env AB_API_KEY")
    ap.add_argument("--sleep", type=float, default=1.0)
    a = ap.parse_args()

    api, model = PRESETS[a.preset]
    api = a.api or api
    model = a.model or model
    key = a.key or os.environ.get("AB_API_KEY") or read_key()

    p4, p5 = build_prompts()
    print(f"api={api}\nmodel={model}\np4 system 长度 {len(p4)} | p5 {len(p5)}", flush=True)
    user = ("请为这张照片写一段作品评议:从读图开始,谈光影与画面结构,"
            "最后落到一处具体的调整建议。按系统要求输出 JSON。")
    imgs = sorted((ROOT / "benchmark_set").glob("img_*.jpg"))[: a.n]
    rows = []
    for img in imgs:
        b64 = encode(img)
        for tag, sys_p in (("p4", p4), ("p5", p5)):
            t0 = time.time()
            try:
                txt = call(api, model, key, sys_p, user, b64)
            except Exception as e:
                print(img.name, tag, "请求失败:", e, flush=True)
                continue
            j = judge(txt)
            j["secs"] = round(time.time() - t0, 1)
            rows.append((img.name, tag, j))
            print(img.name, tag, "json=", j["json"], "terms=", len(j["terms"]),
                  "banned=", len(j["banned"]), "seg=", j["segment"],
                  "%.1fs" % j["secs"], flush=True)
            time.sleep(a.sleep)

    def agg(tag):
        rs = [r[2] for r in rows if r[1] == tag]
        if not rs:
            return {}
        return {
            "json_ok": sum(r["json"] for r in rs),
            "avg_terms": round(sum(len(r["terms"]) for r in rs) / len(rs), 2),
            "avg_banned": round(sum(len(r["banned"]) for r in rs) / len(rs), 2),
            "seg_hit": sum(1 for r in rs if r["segment"]),
            "n": len(rs),
        }

    out = {"api": api, "model": model, "p4": agg("p4"), "p5": agg("p5"),
           "samples": [{"img": i, "tag": t, **j} for i, t, j in rows]}
    tag_slug = re.sub(r"[^a-zA-Z0-9._-]", "_", model)
    dest = ROOT / f"outputs/ab-composition-prompt-2026-11-07-{tag_slug}.json"
    dest.write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({"p4": out["p4"], "p5": out["p5"]}, ensure_ascii=False, indent=2))
    print("saved", dest)


if __name__ == "__main__":
    main()
