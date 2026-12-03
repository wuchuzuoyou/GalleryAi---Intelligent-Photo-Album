p = "app/src/main/java/com/galleryai/ui/photos/PhotosScreen.kt"
d = open(p, encoding="utf-8").read()

# 1) 补回 gridState 声明
anchor = """                // 快滚条可见性:滚动中出现,停止 700ms 后隐藏(拖动中组件内部自保持)
                var scrollerVisible by remember { mutableStateOf(false) }"""
if "rememberLazyGridState()" not in d:
    d = d.replace(
        anchor,
        """                val gridState = rememberLazyGridState()
""" + anchor,
    )

# 2) onPinch 换成阶梯逻辑
old_pinch = """                    fun onPinch(zoom: Float) {
                        val next = when (layoutMode) {
                            PhotoGridLayout.GRID4 -> if (zoom > 1f) PhotoGridLayout.GRID5 else if (zoom < 1f) PhotoGridLayout.MOSAIC else null
                            PhotoGridLayout.GRID5 -> if (zoom < 1f) PhotoGridLayout.GRID4 else null
                            PhotoGridLayout.MOSAIC -> if (zoom > 1f) PhotoGridLayout.GRID4 else null
                        }
                        if (next != null) layoutMode = next
                    }"""
new_pinch = """                    fun onPinch(zoom: Float) {
                        // 张开 → 阶梯左移(每行更少更大);捏合 → 右移(每行更多更小)
                        ladderIdx = (ladderIdx + if (zoom > 1f) -1 else 1)
                            .coerceIn(0, PHOTO_LAYOUT_LADDER.lastIndex)
                    }"""
assert old_pinch in d, "pinch block not found"
d = d.replace(old_pinch, new_pinch)

# 3) 列数选择
d = d.replace(
    """                        columns = GridCells.Fixed(
                            if (layoutMode == PhotoGridLayout.GRID5) 5 else 4
                        ),""",
    """                        columns = GridCells.Fixed(gridColumns),""",
)

# 4) 拼贴跨度判断
d = d.replace(
    """                                val span = if (layoutMode == PhotoGridLayout.MOSAIC) {""",
    """                                val span = if (mosaicMode) {""",
)

open(p, "w", encoding="utf-8").write(d)
print("patched. leftover refs:", d.count("PhotoGridLayout"), d.count("layoutMode"), d.count("listState"))
