files = [
    "app/src/main/java/com/galleryai/ui/photos/PhotosScreen.kt",
    "app/src/main/java/com/galleryai/ui/search/SearchScreen.kt",
    "app/src/main/java/com/galleryai/ui/components/SelectionBars.kt",
]
imp = "import androidx.compose.foundation.layout.statusBarsPadding\n"
for p in files:
    d = open(p, encoding="utf-8").read()
    if imp in d and "statusBarsPadding()" not in d.replace(imp, ""):
        d = d.replace(imp, "")
        open(p, "w", encoding="utf-8").write(d)
        print("cleaned:", p)
    else:
        print("skip:", p, "imp" if imp in d else "no-imp",
              "usage" if "statusBarsPadding()" in d else "no-usage")
