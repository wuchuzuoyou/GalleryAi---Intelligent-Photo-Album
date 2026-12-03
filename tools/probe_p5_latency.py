#!/usr/bin/env python3
"""取证:p5 的延迟增量来自哪里——prompt 长度,还是输出长度?

同一张图,p4/p5 各跑 --runs 次,记录 usage(prompt_tokens / completion_tokens /
reasoning_tokens)与耗时。若 completion_tokens 两者相近而耗时差数倍,说明是
「清单让模型内部多想」;若 completion 明显更长,则是输出膨胀——两种病因的解法不同。

用法: AB_API_KEY=... python tools/probe_p5_latency.py --runs 2 --img img_03.jpg
"""
import argparse
import json
import os
import pathlib
import sys
import time
import urllib.request

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import ab_composition_prompt as ab  # noqa: E402


def call(api, model, key, system, user, b64):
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
    t0 = time.time()
    with urllib.request.urlopen(req, timeout=180) as r:
        d = json.loads(r.read())
    secs = time.time() - t0
    msg = d["choices"][0]["message"]
    u = d.get("usage") or {}
    return {
        "secs": round(secs, 1),
        "prompt_tokens": u.get("prompt_tokens"),
        "completion_tokens": u.get("completion_tokens"),
        "reasoning_tokens": (u.get("completion_tokens_details") or {}).get("reasoning_tokens"),
        "chars": len(msg.get("content") or ""),
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--runs", type=int, default=2)
    ap.add_argument("--img", default="img_03.jpg")
    ap.add_argument("--preset", default="mimo")
    ap.add_argument("--model", default=None)
    a = ap.parse_args()

    api, model = ab.PRESETS[a.preset]
    model = a.model or model
    key = os.environ.get("AB_API_KEY") or ab.read_key()
    p4, p5 = ab.build_prompts()
    user = ("请为这张照片写一段作品评议:从读图开始,谈光影与画面结构,"
            "最后落到一处具体的调整建议。按系统要求输出 JSON。")
    b64 = ab.encode(ab.ROOT / "benchmark_set" / a.img)

    print(f"model={model} img={a.img} runs={a.runs}", flush=True)
    rows = []
    for i in range(a.runs):
        for tag, sys_p in (("p4", p4), ("p5", p5)):
            try:
                r = call(api, model, key, sys_p, user, b64)
            except Exception as e:
                print(f"{tag} run{i} 失败: {e}", flush=True)
                continue
            r.update(tag=tag, run=i, sys_chars=len(sys_p))
            rows.append(r)
            print(f"{tag} run{i} {r['secs']}s prompt_tok={r['prompt_tokens']} "
                  f"compl_tok={r['completion_tokens']} reason_tok={r['reasoning_tokens']} "
                  f"chars={r['chars']}", flush=True)

    out = ab.ROOT / f"outputs/probe-p5-latency-{model}-{a.img.replace('.jpg','')}.json"
    out.write_text(json.dumps({"model": model, "img": a.img, "rows": rows},
                              ensure_ascii=False, indent=2), encoding="utf-8")
    print("saved", out)


if __name__ == "__main__":
    main()
