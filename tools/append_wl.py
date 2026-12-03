entry = """

---

## 三十、构图优化 M1:推理提速落地(v2.1.0, 2026-09-05)

按 COMPOSITION_OPTIMIZATION.md 实施路径从 M1(P2 推理提速)开工。

**Q11 核实结论(重要,推翻报告假设)**:tools/inspect_onnx.py 实测线上模型——
tf2onnx 1.17 导出,**全浮点算子(Conv×27/Clip/Mul/Add/Pad),无 ConvInteger**;
结构确认 MobileNet **V1**(27 Conv = V1 的 13 depthwise + 13 pointwise + 首层)。
⇒ "量化算子锁死 NNAPI"(Q2)前提不成立;NNAPI 不可用的真实原因待单独实验。
⇒ M1 的模型重导出/FP16 方案取消——浮点模型本身已是 NNAPI 可消费形态。

**落地项**:
1. **Q3**:删除 downsampleForScoring(512) 中间层——候选裁剪图直接缩 224;
2. **Q4**:NimaScorer 新增 `scoreBatch(List<Bitmap>)`——拼 [N,224,224,3] 一次 run;
   引擎改三阶段管线:并行裁剪(A)→ 批量 NIMA(B)→ 并行规则+组装(C);
3. **Q10**:`AnalysisResult.nimaAvailable` 透传 UI,NIMA 不可用时副标题明示
   "NIMA 未评分(模型不可用,排序仅用构图分)";
4. **耗时埋点**:ComposeEngine I 级日志输出全流程毫秒/候选数/评分数/NIMA 状态。

**真机验收(Xiaomi 14 Ultra)**:两次完整分析 1035ms / 1152ms,120 候选全部评分,
nimaOK=true,零错误。ONNX run 次数从逐候选单发(120 次)降为批量(10 批)。

**范围调整**:NNAPI 实验移出 M1(前提被推翻);Q9 composite 归一化留在 M3。

**版本**:2.1.0(versionCode 9),2026-09-05 09:49 装机。下一里程碑 M2(P1 主体感知)。
"""
with open(r"WORKLOG.md", "a", encoding="utf-8") as f:
    f.write(entry)
print("appended")
