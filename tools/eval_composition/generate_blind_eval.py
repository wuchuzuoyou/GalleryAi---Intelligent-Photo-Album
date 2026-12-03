#!/usr/bin/env python3
"""
GalleryAI 智能构图 v2.0 —— 离线单页 HTML 盲测评审台生成器（零第三方依赖，仅用 Python 标准库）。

用法:
  python tools/eval_composition/generate_blind_eval.py ^
      --images "../04-参考资料/benchmark_set" ^
      --predictions path/to/predictions.json ^
      --out "tools/eval_composition/blind_eval.html"

predictions.json 可选格式:
{
  "img_00.jpg": {
    "category": "A. 杂乱街头",
    "candidates": [
      {"source": "legacy_v4", "label": "旧版 Top1", "rect": [0.05, 0.05, 0.92, 0.90], "rot": 0.0},
      {"source": "v2_offline", "label": "v2 离线", "rect": [0.02, 0.12, 0.96, 0.85], "rot": -1.2},
      {"source": "v2_cloud", "label": "v2 云端", "rect": [0.00, 0.15, 0.95, 0.85], "rot": -1.2}
    ]
  }
}
若未提供 --predictions，会自动为每张图生成对照基准候选（原图 + 居中微调 / 宽幅 16:9 / 紧凑 4:5）用于构建标注样本或先期盲测校准。
"""

from __future__ import annotations

import argparse
import hashlib
import html
import json
import os
import random
from pathlib import Path
from typing import Any

IMAGE_EXTS = {".jpg", ".jpeg", ".png", ".webp"}


def default_candidates_for_image(seed_key: str) -> list[dict[str, Any]]:
    return [
        {"source": "baseline_refine", "label": "克制微调", "rect": [0.05, 0.05, 0.95, 0.95], "rot": 0.0},
        {"source": "baseline_cinematic", "label": "宽幅重构", "rect": [0.0, 0.18, 1.0, 0.82], "rot": 0.0},
        {"source": "baseline_tight", "label": "紧凑聚焦", "rect": [0.14, 0.12, 0.86, 0.88], "rot": 0.0},
    ]


def collect_samples(images_dir: Path, html_dir: Path, predictions: dict[str, Any], seed: int) -> list[dict[str, Any]]:
    rng = random.Random(seed)
    files = sorted(
        p for p in images_dir.iterdir()
        if p.is_file() and p.suffix.lower() in IMAGE_EXTS
    )
    samples: list[dict[str, Any]] = []
    for f in files:
        pred = predictions.get(f.name) or predictions.get(f.stem) or {}
        cands = pred.get("candidates") or default_candidates_for_image(f.name)
        shuffled = list(cands)
        rng.shuffle(shuffled)
        rel_src = os.path.relpath(f.resolve(), html_dir.resolve()).replace("\\", "/")
        samples.append({
            "id": f.name,
            "src": rel_src,
            "category": pred.get("category", "待分类"),
            "blinded": [
                {
                    "slot": chr(ord("A") + idx),
                    "source": c.get("source", f"engine_{idx}"),
                    "label": c.get("label", ""),
                    "rect": c.get("rect", [0.0, 0.0, 1.0, 1.0]),
                    "rot": float(c.get("rot", 0.0)),
                }
                for idx, c in enumerate(shuffled)
            ],
        })
    return samples


HTML_TEMPLATE = r"""<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width, initial-scale=1" />
<title>GalleryAI 智能构图 v2.0 盲测评审台</title>
<style>
  :root { color-scheme: dark; --bg: #0f1115; --card: #181b22; --border: #2a2f3a; --accent: #5b9dff; --ok: #46c98b; --warn: #f0a44b; --bad: #ef6363; }
  body { margin: 0; font-family: system-ui, -apple-system, "Segoe UI", sans-serif; background: var(--bg); color: #edf0f5; }
  header { padding: 14px 20px; border-bottom: 1px solid var(--border); display: flex; flex-wrap: wrap; gap: 12px; align-items: center; justify-content: space-between; background: #14171d; position: sticky; top: 0; z-index: 10; }
  .title { font-weight: 700; font-size: 16px; }
  .stats { display: flex; gap: 12px; flex-wrap: wrap; font-size: 13px; color: #a7b0c0; }
  .pill { background: var(--card); border: 1px solid var(--border); padding: 4px 10px; border-radius: 999px; }
  main { max-width: 1440px; margin: 0 auto; padding: 16px 20px 40px; }
  .toolbar { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; margin-bottom: 14px; }
  button { background: var(--card); color: #edf0f5; border: 1px solid var(--border); border-radius: 8px; padding: 7px 12px; cursor: pointer; font-size: 13px; }
  button:hover { border-color: var(--accent); }
  button.active { background: var(--accent); color: #08101c; border-color: var(--accent); font-weight: 700; }
  button.flag-active { background: rgba(239,99,99,0.2); border-color: var(--bad); color: #ffb3b3; }
  .grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(260px, 1fr)); gap: 14px; }
  .panel { background: var(--card); border: 2px solid var(--border); border-radius: 12px; padding: 10px; display: flex; flex-direction: column; gap: 8px; transition: border-color .15s; }
  .panel.selected { border-color: var(--ok); box-shadow: 0 0 0 2px rgba(70,201,139,0.2); }
  .panel-head { display: flex; justify-content: space-between; align-items: center; font-size: 13px; font-weight: 600; }
  canvas { width: 100%; height: 280px; object-fit: contain; background: #0a0c10; border-radius: 8px; }
  .kbd { font-family: ui-monospace, monospace; background: #262b36; padding: 1px 6px; border-radius: 4px; font-size: 11px; color: #c7d0e0; }
  .footer-notes { margin-top: 14px; background: var(--card); border: 1px solid var(--border); border-radius: 10px; padding: 12px; font-size: 13px; color: #a7b0c0; display: flex; flex-wrap: wrap; gap: 14px; align-items: center; justify-content: space-between; }
  table { width: 100%; border-collapse: collapse; margin-top: 16px; font-size: 13px; }
  th, td { border: 1px solid var(--border); padding: 8px 10px; text-align: left; }
  th { background: #14171d; }
</style>
</head>
<body>
<header>
  <div>
    <div class="title">GalleryAI 智能构图 v2.0 盲测评审台 <span id="sampleTitle" style="color:#8da2c7;font-weight:500;"></span></div>
    <div style="font-size:12px;color:#8a94a6;margin-top:2px;">快捷键: <span class="kbd">0</span> 原图最佳(弃权) · <span class="kbd">1/2/3</span> 选对应槽位 · <span class="kbd">A</span> 关节误切 · <span class="kbd">E</span> 边缘脏物 · <span class="kbd">←/→</span> 翻页 · <span class="kbd">R</span> 揭晓来源</div>
  </div>
  <div class="stats" id="statsBar"></div>
</header>
<main>
  <div class="toolbar">
    <button onclick="prev()">← 上一张</button>
    <button onclick="next()">下一张 →</button>
    <span style="width:12px"></span>
    <button id="btnOrig" onclick="vote('ORIGINAL')">0 · 保留原图最佳 (弃权正确)</button>
    <button id="btnFlagAnatomy" onclick="toggleFlag('anatomy_violation')">A · 存在关节/头颈误切</button>
    <button id="btnFlagEdge" onclick="toggleFlag('edge_clutter')">E · 边缘残留路人/杂物</button>
    <button id="btnFlagHorizon" onclick="toggleFlag('bad_horizon')">H · 地平线歪斜</button>
    <span style="flex:1"></span>
    <button id="btnReveal" onclick="toggleReveal()">R · 盲测遮罩中</button>
    <button onclick="exportJson()">导出 JSON 战报</button>
    <button onclick="exportCsv()">导出 CSV</button>
  </div>
  <div class="grid" id="grid"></div>
  <div class="footer-notes">
    <div id="voteStatus">尚未投票</div>
    <div>样本分类: <strong id="categoryText"></strong></div>
  </div>
  <div id="summaryBox"></div>
</main>
<script>
const SAMPLES = __SAMPLES_JSON__;
const STORAGE_KEY = "galleryai_comp_blind_eval_v1";
let votes = JSON.parse(localStorage.getItem(STORAGE_KEY) || "{}");
let idx = 0;
let revealed = false;

function saveVotes() { localStorage.setItem(STORAGE_KEY, JSON.stringify(votes)); }
function cur() { return SAMPLES[idx]; }
function getVote(id) {
  if (!votes[id]) votes[id] = { winnerSlot: null, winnerSource: null, flags: [] };
  return votes[id];
}

function renderCropToCanvas(img, canvas, rect, rotDeg) {
  const ctx = canvas.getContext("2d");
  const W = canvas.width = 640, H = canvas.height = 480;
  ctx.fillStyle = "#0a0c10";
  ctx.fillRect(0, 0, W, H);
  if (!img.complete || img.naturalWidth === 0) return;

  const iw = img.naturalWidth, ih = img.naturalHeight;
  const off = document.createElement("canvas");
  off.width = iw; off.height = ih;
  const octx = off.getContext("2d");
  if (Math.abs(rotDeg) >= 0.05) {
    const rad = rotDeg * Math.PI / 180;
    const c = Math.abs(Math.cos(rad)), s = Math.abs(Math.sin(rad));
    const scale = Math.max((iw * c + ih * s) / iw, (iw * s + ih * c) / ih);
    octx.translate(iw / 2, ih / 2);
    octx.rotate(rad);
    octx.scale(scale, scale);
    octx.drawImage(img, -iw / 2, -ih / 2);
  } else {
    octx.drawImage(img, 0, 0);
  }

  const [l, t, r, b] = rect;
  const sx = Math.max(0, l * iw), sy = Math.max(0, t * ih);
  const sw = Math.max(1, (r - l) * iw), sh = Math.max(1, (b - t) * ih);
  const scale = Math.min((W - 16) / sw, (H - 16) / sh);
  const dw = sw * scale, dh = sh * scale;
  ctx.drawImage(off, sx, sy, sw, sh, (W - dw) / 2, (H - dh) / 2, dw, dh);
}

function render() {
  if (!SAMPLES.length) {
    document.getElementById("grid").innerHTML = "<p>未在目录中发现图片样本。</p>";
    return;
  }
  const s = cur();
  const v = getVote(s.id);
  document.getElementById("sampleTitle").textContent = `[${idx + 1}/${SAMPLES.length}] ${s.id}`;
  document.getElementById("categoryText").textContent = s.category;
  document.getElementById("btnOrig").className = v.winnerSlot === "ORIGINAL" ? "active" : "";
  document.getElementById("btnFlagAnatomy").className = v.flags.includes("anatomy_violation") ? "flag-active" : "";
  document.getElementById("btnFlagEdge").className = v.flags.includes("edge_clutter") ? "flag-active" : "";
  document.getElementById("btnFlagHorizon").className = v.flags.includes("bad_horizon") ? "flag-active" : "";
  document.getElementById("btnReveal").textContent = revealed ? "R · 已揭晓真实来源" : "R · 盲测遮罩中";
  document.getElementById("voteStatus").textContent = v.winnerSlot ? `当前选择: ${v.winnerSlot}${revealed && v.winnerSource ? " (" + v.winnerSource + ")" : ""}` : "尚未投票";

  const grid = document.getElementById("grid");
  grid.innerHTML = "";

  const img = new Image();
  img.onload = () => {
    document.querySelectorAll("canvas[data-rect]").forEach(cv => {
      const rect = JSON.parse(cv.dataset.rect);
      const rot = parseFloat(cv.dataset.rot || "0");
      renderCropToCanvas(img, cv, rect, rot);
    });
  };
  img.src = s.src;

  // 原图面板
  grid.appendChild(makePanel("ORIGINAL", "0 · 原图基准", [0, 0, 1, 1], 0, v.winnerSlot === "ORIGINAL", () => vote("ORIGINAL")));
  s.blinded.forEach((b, i) => {
    const title = revealed ? `${i + 1} · 槽位 ${b.slot} [${b.source} ${b.label}]` : `${i + 1} · 候选方案 ${b.slot}`;
    grid.appendChild(makePanel(b.slot, title, b.rect, b.rot, v.winnerSlot === b.slot, () => vote(b.slot, b.source)));
  });
  renderSummary();
}

function makePanel(slotId, title, rect, rot, selected, onClick) {
  const div = document.createElement("div");
  div.className = "panel" + (selected ? " selected" : "");
  const head = document.createElement("div");
  head.className = "panel-head";
  head.innerHTML = `<span>${title}</span><button>${selected ? "✓ 已选" : "选此方案"}</button>`;
  head.querySelector("button").onclick = onClick;
  const cv = document.createElement("canvas");
  cv.dataset.rect = JSON.stringify(rect);
  cv.dataset.rot = String(rot);
  cv.onclick = onClick;
  div.appendChild(head);
  div.appendChild(cv);
  return div;
}

function vote(slot, source = "ORIGINAL") {
  const v = getVote(cur().id);
  v.winnerSlot = slot;
  v.winnerSource = source;
  saveVotes();
  render();
}

function toggleFlag(flag) {
  const v = getVote(cur().id);
  const i = v.flags.indexOf(flag);
  if (i >= 0) v.flags.splice(i, 1); else v.flags.push(flag);
  saveVotes();
  render();
}

function toggleReveal() { revealed = !revealed; render(); }
function prev() { idx = (idx - 1 + SAMPLES.length) % SAMPLES.length; render(); }
function next() { idx = (idx + 1) % SAMPLES.length; render(); }

function computeStats() {
  let voted = 0, vsOrigWins = 0, anatomy = 0;
  const bySource = {};
  for (const s of SAMPLES) {
    const v = votes[s.id];
    if (!v || !v.winnerSlot) continue;
    voted++;
    if (v.winnerSlot !== "ORIGINAL") vsOrigWins++;
    if (v.flags.includes("anatomy_violation")) anatomy++;
    const src = v.winnerSource || "ORIGINAL";
    bySource[src] = (bySource[src] || 0) + 1;
  }
  return { voted, vsOrigWins, anatomy, bySource };
}

function renderSummary() {
  const st = computeStats();
  const winRate = st.voted ? ((st.vsOrigWins / st.voted) * 100).toFixed(1) : "0.0";
  const anatRate = st.voted ? ((st.anatomy / st.voted) * 100).toFixed(1) : "0.0";
  document.getElementById("statsBar").innerHTML = `
    <span class="pill">进度 ${st.voted}/${SAMPLES.length}</span>
    <span class="pill">胜过原图率 ${winRate}%</span>
    <span class="pill">关节误切率 ${anatRate}%</span>
  `;
  const rows = Object.entries(st.bySource).map(([k, n]) => `<tr><td>${k}</td><td>${n}</td><td>${st.voted ? ((n / st.voted) * 100).toFixed(1) : 0}%</td></tr>`).join("");
  document.getElementById("summaryBox").innerHTML = rows ? `<table><thead><tr><th>来源</th><th>胜出场次</th><th>占比</th></tr></thead><tbody>${rows}</tbody></table>` : "";
}

function download(name, text, mime) {
  const a = document.createElement("a");
  a.href = URL.createObjectURL(new Blob([text], { type: mime }));
  a.download = name;
  a.click();
}

function exportJson() {
  download("blind_eval_results.json", JSON.stringify({ stats: computeStats(), votes }, null, 2), "application/json");
}

function exportCsv() {
  const lines = ["image,category,winner_slot,winner_source,flags"];
  for (const s of SAMPLES) {
    const v = votes[s.id] || { winnerSlot: "", winnerSource: "", flags: [] };
    lines.push([s.id, s.category, v.winnerSlot || "", v.winnerSource || "", (v.flags || []).join("|")].join(","));
  }
  download("blind_eval_results.csv", lines.join("\n"), "text/csv;charset=utf-8");
}

document.addEventListener("keydown", e => {
  if (e.key === "ArrowLeft") prev();
  else if (e.key === "ArrowRight") next();
  else if (e.key === "0") vote("ORIGINAL");
  else if (e.key === "1" || e.key === "2" || e.key === "3") {
    const b = cur().blinded[parseInt(e.key, 10) - 1];
    if (b) vote(b.slot, b.source);
  } else if (e.key.toLowerCase() === "a") toggleFlag("anatomy_violation");
  else if (e.key.toLowerCase() === "e") toggleFlag("edge_clutter");
  else if (e.key.toLowerCase() === "h") toggleFlag("bad_horizon");
  else if (e.key.toLowerCase() === "r") toggleReveal();
});

render();
</script>
</body>
</html>
"""


def main() -> None:
    parser = argparse.ArgumentParser(description="Generate offline blind composition eval HTML")
    parser.add_argument("--images", type=Path, required=True, help="Directory of benchmark images")
    parser.add_argument("--predictions", type=Path, default=None, help="Optional JSON predictions file")
    parser.add_argument("--out", type=Path, default=Path("tools/eval_composition/blind_eval.html"))
    parser.add_argument("--seed", type=int, default=2026)
    args = parser.parse_args()

    preds: dict[str, Any] = {}
    if args.predictions and args.predictions.exists():
        preds = json.loads(args.predictions.read_text(encoding="utf-8"))

    args.out.parent.mkdir(parents=True, exist_ok=True)
    samples = collect_samples(args.images, args.out.parent, preds, args.seed)
    rendered = HTML_TEMPLATE.replace("__SAMPLES_JSON__", json.dumps(samples, ensure_ascii=False))
    args.out.write_text(rendered, encoding="utf-8")
    print(f"Generated blind eval HTML: {args.out} ({len(samples)} images)")


if __name__ == "__main__":
    main()
