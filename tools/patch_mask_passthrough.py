p = "feature/composition/src/main/java/com/galleryai/composition/engine/ComposeEngine.kt"
d = open(p, encoding="utf-8").read()
changes = 0

# 1) 会话透传 mask
old1 = """        session.lastSubjectBBox = subjectBBox
        session.lastSubjectCenter = adjustedCenter"""
new1 = """        session.lastSubjectBBox = subjectBBox
        session.lastSubjectCenter = adjustedCenter
        session.lastMask = subject.mask
        session.lastMaskSize = subject.maskSize"""
if old1 in d and "session.lastMask" not in d:
    d = d.replace(old1, new1); changes += 1

# 2) 原图评分透传 mask
old2 = """                scoringSource, RectF(0f, 0f, 1f, 1f), adjustedCenter.first, adjustedCenter.second,
                subjectBBox
            )"""
new2 = """                scoringSource, RectF(0f, 0f, 1f, 1f), adjustedCenter.first, adjustedCenter.second,
                subjectBBox, subject.mask, subject.maskSize
            )"""
if old2 in d:
    d = d.replace(old2, new2); changes += 1

# 3) 候选评分透传 mask
old3 = """                            scoringSource, cropData.rect, adjustedCenter.first, adjustedCenter.second,
                            subjectBBox
                        )"""
new3 = """                            scoringSource, cropData.rect, adjustedCenter.first, adjustedCenter.second,
                            subjectBBox, subject.mask, subject.maskSize
                        )"""
if old3 in d:
    d = d.replace(old3, new3); changes += 1

open(p, "w", encoding="utf-8").write(d)
print("changes:", changes)
