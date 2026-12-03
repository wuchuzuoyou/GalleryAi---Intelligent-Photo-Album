# 智能构图 v2.0 离线盲测与回归工具

本目录提供不依赖真机联网环境的纯离线盲测评审工作台生成脚本，配合 `benchmark_set` 追踪：
- **vs 原图盲测胜率（Win-Rate vs Original）**
- **vs v4.9 旧版胜率 / 云端 vs 离线胜率**
- **人体关节误切率（Anatomy Violation Rate）**
- **边缘杂物 / 地平线畸变红线统计**

## 使用方式

```powershell
python tools/eval_composition/generate_blind_eval.py `
  --images "<repo>\04-参考资料\benchmark_set" `
  --out "tools/eval_composition/blind_eval.html"
```

在浏览器打开 `tools/eval_composition/blind_eval.html`，使用快捷键完成人工盲测打标并导出 `blind_eval_results.json` / `blind_eval_results.csv`。
