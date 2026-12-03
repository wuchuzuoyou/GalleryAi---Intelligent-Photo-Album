entry = """

---

## 三十三、推荐方案评分异常根因修复:NIMA 模型 batch 维写死(v2.4.0 补丁, 2026-09-05)

**用户报**:推荐构图方案效果很差,评分只有 1 分。

**诊断闭环**(logcat 埋点 → R8 反混淆 → onnx 离线复现):
1. 阶段日志抓到 Top 候选 `nima=5.00` 完全一致 = **scoreBatch 整批失败走 5 分兜底**;
2. scoreBatch 加 E 级日志后复现,真凶:
   `OrtException: ORT_INVALID_ARGUMENT — index 0 Got: 7 Expected: 1`
   —— **tf2onnx 导出时把输入 batch 维写死为 1**,模型图直接拒绝 batch>1;
3. 佐证:inspect_onnx.py 早已显示输入 shape 为字面量 [1,224,224,3](非 dim_param)。

**修复**:tools/patch_batch.py + deploy_batch_model.py——
输入 batch 维 dim_value=1 → dim_param='N';输出声明同步;本地 onnxruntime
验证 batch=3/4 输出 (N,10)、确定性、批量内与单张一致性(atol 1e-4)后,
**原地替换资产**(同名,文件名不变)。真机复现:nima=6.14/6.14/5.97
(真实差异化评分,不再有 5.00 兜底),candidates=7(该照片前景占满全幅,
bbox 过大导致小尺度候选按 M2 规则正确跳过,行为符合设计)。

**连带改进**:推荐卡片评分环改显**校准综合分(0-100,与原图同口径)**
+ 相对原图提升徽章(%+n,绿/红)——彻底替代 finalScore×10 的裸口径
(NIMA 低分照片会显示无意义的 1 分)。分数排序逻辑不变,纯展示口径修复。

**教训**:tf2onnx 导出的模型 batch 维是字面量 1;凡要做批量推理的模型,
导出后必须用 onnx 改动态维并跑一次 batch=N 验证。scoreBatch 的静默兜底
(全 null)曾让故障不可见——catch 里必须留痕。
"""
with open(r"WORKLOG.md", "a", encoding="utf-8") as f:
    f.write(entry)
print("appended")
