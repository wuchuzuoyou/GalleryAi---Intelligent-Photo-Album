# 智能构图功能优化方案报告

> **✅ 状态更新(2026-09-05)**:M1~M4 已全部落地并装机(v2.4.0, versionCode 12),
> 问题清单 Q1~Q11 全部闭环,详见 WORKLOG 第三十~三十三(补)章。
> 两处与报告假设不符的更正:Q2 前提被推翻(线上模型为 MobileNet V1 全浮点算子,
> 非量化锁死);ML Kit Subject Segmentation 为受限 beta 不可用,P1 改用自托管
> U²-Net-lite(u2netp.onnx 4.4MB)。遗留:NNAPI 不可用真实原因待实验;
> 批量/专辑级分析未排期。规划正文保留如下,供追溯。

> 生成日期:2026-09-04 · 基线:v2.0.0(versionCode 7)+ 09-04 照片页界面迭代
> 范围:`feature/composition` 模块 + `:app` 集成层
> 依据:引擎源码逐文件走读(ComposeEngine / NimaScorer / CompositionRules / CropCandidateGenerator / CompositionAdvisor / 模型资产),非猜测

---

## 一、现状架构

### 1.1 管线总览

```
输入照片
  → ① 主体定位   边缘加权质心(64×64 center-surround)+ ML Kit 人脸(最大脸 0.7 权重)
  → ② NIMA 美学  MobileNet 量化 ONNX,224×224,输出 10 类 softmax 均值(1~10 分)
  → ③ 六维规则   三分/黄金/平衡/隔离/色彩/边界,composite 加权
  → ④ 候选裁剪   多比例×多尺度×多锚点生成候选,逐个"裁剪→NIMA+规则"评分
  → ⑤ 排序筛选   超过原图(+0.01 两级门槛)→ 多样化 Top3
  → ⑥ 输出       校准综合分 + 雷达六轴 + 犀利点评 + 裁剪建议卡
```

### 1.2 各环节实现细节

**① 主体定位**(`ComposeEngine.computeSubjectCenter`)
- 64×64 降采样,center-surround 灰度差平方作为显著性权重,加权求质心
- 有脸时:`0.7×最大脸中心 + 0.3×质心`(固定权重,不支持多人合影主次区分)
- 异常防护到位:位图异常退回画面中心

**② NIMA 美学评分**(`NimaScorer`)
- 模型:`feature/composition/src/main/assets/models/nima_mobilenetv2.onnx`
- 输入 224×224 NHWC,预处理 `pixel/127.5-1`(MobileNet 口径),输出 10 类 softmax → `Σ(i·p_i)` 得 1~10 分
- **仅 CPU EP**:量化产生 ConvInteger 算子,NNAPI 不支持,加载即 `ORT_NOT_IMPLEMENTED`;intra-op 4 线程
- 全路径防护:任一环失败返回 null,调用方降级为 **5 分**
- ⚠️ `convert_nima.py` 显示实际架构是 **MobileNet V1**(titu1994 v0.3 权重,alpha=1.0),而代码注释写"MobileNetV2"——需核实(见 Q11)

**③ 六维规则**(`CompositionRules.scoreWithCrop`)
- 裁剪后短边压到 ≤384 评分;Sobel 边缘 + 灰度视觉权重
- 三分法/黄金比例:主体**点**到 1/3(0.382/0.618)交点的最近距离归一
- 视觉平衡:四象限权重对称度;主体隔离:主体邻域 vs 外围边缘密度;边界简洁:边缘图统计;色彩和谐:图内色彩统计
- **composite = 0.25·max(三分,黄金) + 0.20·平衡 + 0.15·隔离 + 0.15·色彩 + 0.15·边界 = 权重和 0.90**(见 Q9)

**④ 候选生成与评分**(`CropCandidateGenerator` + `ComposeEngine`)
- 优先比例 4:3 / 3:2:4 尺度(1.0/0.9/0.8/0.7)× 9 锚点(中心+四三分+四黄金)
- 其他比例(3:4/2:3/16:9/9:16/1:1):3 尺度 × 5 锚点;0.02 阈值去重
- 每候选:从 1024 评分源裁剪 → `downsampleForScoring(512)` → NIMA 内部再缩 224(**冗余**,Q3)
- 候选分批(chunked 10)**逐个 async 推理**(无 batch,Q4)
- `finalScore = 0.5·NIMA/10 + 0.5·composite`;原图走同一评分路径(口径一致,设计正确)

**⑤ 排序筛选**(`ComposeEngine.analyze` Step 6)
- 主门槛:finalScore > 原图 final;二级:>+0.01;无候选过线回退"任一提升"
- 排名加成:优先比例 +0.03;多样性去重阈值 0.05,取 Top3

**⑥ 输出层**(`CompositionAdvisor`)
- NIMA 校准:分段线性映射 0-100(5→60, 6→72, 7→82, 8→92)
- 雷达轴:sCurve 拉开区分度;**第 1 轴 = max(三分,黄金) 与第 2 轴 = 黄金 口径重叠**(小问题)
- 综合分 = 0.55·校准NIMA + 0.45·六轴均值;点评全部由实测数值生成(位置百分比/亮度/人脸数/贴边)

### 1.3 模型资产

| 文件 | 说明 |
|---|---|
| `feature/composition/src/main/assets/models/nima_mobilenetv2.onnx` | 线上模型(打包进 APK) |
| `scripts/convert_nima.py` | 转换脚本:MobileNet **V1** + Dense(10) → ONNX,目标路径还指向旧项目 ComposeAI |
| `scripts/_nima_build/` | mobilenet_weights.h5、nima_mobilenet.onnx、saved_model |

---

## 二、问题清单(编号供方案引用)

| # | 问题 | 证据位置 | 影响 |
|---|---|---|---|
| Q1 | 主体定位靠 64² 边缘质心,纹理背景/多主体/低对比失效,人脸权重固定 0.7 | ComposeEngine.computeSubjectCenter | 下游六维分、裁剪候选全部失真——**质量天花板** |
| Q2 | NIMA 量化算子(ConvInteger)锁死 CPU,NNAPI/NPU 不可用 | NimaScorer.ensureLoaded | 推理慢、耗电,实时交互无从谈起 |
| Q3 | 候选评分 512 降采样后再被 NIMA 缩到 224,中间层纯浪费 | ComposeEngine.downsampleForScoring | 无谓耗时 + 位图分配 |
| Q4 | 候选逐个 async 推理,无 batch | ComposeEngine.analyze chunked(10) | 候选是大头,吞吐低 |
| Q5 | 三分/黄金只算主体**点**距交点距离,不知道主体大小 | CompositionRules.scoreRuleOfThirds | 大主体贴交点也算"不好",小主体偏一点也算"好" |
| Q6 | 无技术质量维度:锐度/噪点缺失,曝光仅 32² 亮度均值 | ComposeEngine.averageBrightness | 点评说不出"糊了/噪点/过曝" |
| Q7 | 缺水平线水平度、对称性维度 | CompositionRules | 维度覆盖不全 |
| Q8 | 裁剪页拖动无实时分数反馈 | CropScreen(交互层) | 工具感弱,用户不知道往哪裁更好 |
| Q9 | **composite 权重和 = 0.90 未归一化**,构图分系统性被压 10% | CompositionScore.composite | 所有候选与原图的构图分整体偏低,影响门槛判断 |
| Q10 | NIMA 失败静默降级 5 分,UI 无感知 | NimaScorer.score ?: 5f | 模型异常时用户拿到"假分数" |
| Q11 | 代码注释 MobileNetV2 vs 转换脚本 MobileNetV1,线上模型实际架构未核实 | NimaScorer 注释 / convert_nima.py | 文档可信度;影响 P2 重导出方案 |

---

## 三、优化方案

### P1 主体感知升级 —— 收益最大(解决 Q1、Q5)

- **做法**:引入前景分割,候选二选一:
  - ML Kit **Subject Segmentation**(Google 官方,无需自带模型,API 处于 beta);
  - U²-Net-lite / MobileNet-SAL 自转 ONNX(约 4~5MB,可控性强)
- **产出**:前景 mask → 主体质心、**外接框**、面积占比
- **改造点**:
  - `ComposeEngine`:subjectCenter → SubjectInfo(center + bbox + mask),脸权重策略保留(mask 与脸融合)
  - `CompositionRules`:三分/黄金改算**主体框与交点 3×3 区域的重叠度**(Q5);隔离/边界直接用 mask 统计;视觉平衡用 mask 权重替代表面权重
  - `CropCandidateGenerator`:锚点候选 → 保证主体框完整的候选生成(围绕框外扩/收拢)
- **验收**:纹理背景样张质心不漂移;多人样张主体框覆盖主要人物;裁剪建议 0 主体截断
- **工作量**:2~3 人日 · **风险**:分割模型耗时需压到 ~100ms 级(可降到 160² 输入)

### P2 推理提速 —— 工作量最小,建议先做(解决 Q2、Q3、Q4、Q11)

- **做法**:
  1. 核实线上模型架构(Q11)后,重跑 `convert_nima.py` 导出 **QDQ 量化或 FP16** 模型(避开 ConvInteger),解锁 NNAPI EP;保留 CPU 回退
  2. `downsampleForScoring(512)` 直接删掉,候选裁剪后直接喂 224(Q3)
  3. 候选评分改 **batch 推理**:chunked(10) 改为拼 [10,224,224,3] 张量一次 run(Q4)
- **验收**:单图全流程耗时对比(前/后);分数回归:抽样 30 张,新旧分差 |Δ| ≤ 0.05
- **工作量**:0.5~1 人日 · **风险**:量化路径变化引起分数小幅漂移(回归标准兜底);NNAPI 在部分机型回退 CPU,需逐机型 log 验证

### P3 规则引擎深化(解决 Q6、Q7、Q9)

- **做法**:
  1. **修复 Q9**:composite 权重归一(0.90 → 1.0,推荐 0.28/0.22/0.17/0.17/0.16 或重新标定);一次性全局抬分需同步校准 advisor 阈值
  2. 新增**技术质量轴**:拉普拉斯方差(锐度)、局部方差比(噪点)、直方图分析(过曝/欠曝占比)——纯 CV,无模型成本;点评语料(CritiquePhrases)同步扩展"糊了/噪点明显/高光死白"
  3. 新增**水平线水平度**(直线检测/Hough 简化版)与**对称性**维度;雷达图 6 → 8 轴,ResultScreen 图表适配
- **验收**:模糊/过曝样张能被正确点评;雷达轴与体感一致性抽查
- **工作量**:2~3 人日 · **风险**:Q9 归一化会让所有照片构图分上涨 ~10%,需在 CHANGELOG 说明

### P4 实时重构画布 —— 差异化最强,依赖 P2(解决 Q8)

- **做法**:
  1. CropScreen 拖动取景框时,**实时**(节流 ~100ms)对当前框跑规则六维 + NIMA,顶部显示综合分随动条
  2. **最佳裁剪热力图**:16×16 滑窗粗粒度预评分(仅规则分,不吃 NIMA)渲染叠加层,颜色=分数,"往哪裁分高"可视化
- **前置**:P2 完成后单次推理足够快才有实时手感
- **验收**:中端机拖动跟手无可感卡顿;热力图与最终建议 Top1 方向一致
- **工作量**:3~5 人日 · **风险**:实时推理的线程/生命周期管理;低端机需自动降级为"松手后计算"

### 后续可选(本期不排期)

- **批量/专辑级分析**:照片页批量跑构图分,同场景挑最佳、低分池筛选,与搜索/收藏打通——依赖 P2 提速
- **Q10 处置**:NIMA 失败时 UI 明示"未评分"而非静默 5 分(小改动,可搭车任意一期)

---

## 四、实施路径

```
M1  P2 推理提速      0.5~1 人日   —— 性能地基,先跑通"快"
M2  P1 主体感知      2~3 人日     —— 质量跃升,评分与建议全面受益
M3  P3 规则深化      2~3 人日     —— 维度补全 + Q9 归一化
M4  P4 实时重构      3~5 人日     —— 交互差异化,吃 M1 提速红利
```

**回归策略(每期通用)**:
- 单元测试:`CompositionScoreTest` 必须保持通过;P1/P3 前先给 packRules 等纯函数补测试
- 分数回归:P2/P1/P3 各自落地后,固定 30 张样张集跑分对比,综合分漂移 > 5 分需人工审视
- 真机:分析耗时埋点(现有 logStage 通道可复用),对比优化前后

## 五、关键参数速查表

| 参数 | 值 | 位置 |
|---|---|---|
| NIMA 输入尺寸 | 224(NHWC,/127.5-1) | NimaScorer.INPUT_SIZE |
| 评分源降采样 | 1024 | ComposeEngine.analyze |
| 候选中间降采样 | 512(Q3 待删) | downsampleForScoring |
| 规则评分短边上限 | 384 | CompositionRules.scoreWithCrop |
| composite 权重 | .25/.20/.15/.15/.15(和 0.90,Q9) | CompositionScore |
| finalScore 公式 | 0.5·NIMA/10 + 0.5·composite | CropSuggestion |
| 排序门槛 | >原图;>原图+0.01;优先比例 +0.03 | ComposeEngine Step6 |
| 多样性去重 | 0.05,Top3 | selectDiverseSuggestions |
| 候选去重 | 0.02 | CropCandidateGenerator |
| 人脸融合权重 | 0.7 脸 / 0.3 质心 | ComposeEngine |
| 贴边脸阈值 | x<0.15 或 >0.85;y<0.12 或 >0.88 | ComposeEngine |
| NIMA 校准锚点 | 5→60, 6→72, 7→82, 8→92 | Advisor.nimaTo100 |
| 综合分权重 | 0.55·NIMA + 0.45·六轴均值 | Advisor.overallScore |
