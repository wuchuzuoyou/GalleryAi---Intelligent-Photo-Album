import glob

n = 0
for p in glob.glob("app/src/main/java/**/*.kt", recursive=True) + glob.glob(
    "feature/composition/src/main/java/**/*.kt", recursive=True
):
    d = open(p, encoding="utf-8").read()
    if "androidx.hilt.navigation.compose.hiltViewModel" in d:
        open(p, "w", encoding="utf-8").write(
            d.replace(
                "androidx.hilt.navigation.compose.hiltViewModel",
                "androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel",
            )
        )
        n += 1
print("updated:", n)
