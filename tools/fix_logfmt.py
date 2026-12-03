p = "feature/composition/src/main/java/com/galleryai/composition/engine/ComposeEngine.kt"
d = open(p, encoding="utf-8").read()
old = '"scores: original=%.2f(nima=%.2f) top=" + topSuggestions.joinToString("; ") {'
new = '"scores: original=" + "%.2f".format(originalFinal) + "(nima=" + "%.2f".format(originalNima) + ") top=" + topSuggestions.joinToString("; ") {'
if old in d:
    d = d.replace(old, new)
    open(p, "w", encoding="utf-8").write(d)
    print("fixed")
else:
    print("not found")
