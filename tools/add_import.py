p = "app/src/main/java/com/galleryai/ui/photos/PhotosScreen.kt"
d = open(p, encoding="utf-8").read()
if "import androidx.compose.runtime.mutableIntStateOf" not in d:
    d = d.replace(
        "import androidx.compose.runtime.mutableStateOf",
        "import androidx.compose.runtime.mutableIntStateOf\nimport androidx.compose.runtime.mutableStateOf",
    )
    open(p, "w", encoding="utf-8").write(d)
    print("added import")
else:
    print("already present")
