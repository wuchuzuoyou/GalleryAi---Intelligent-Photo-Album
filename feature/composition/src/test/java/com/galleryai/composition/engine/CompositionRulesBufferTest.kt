package com.galleryai.composition.engine

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 复用缓冲区的契约测试。
 *
 * [CompositionRules] 现在按线程复用 gray/edges/weights 数组(消除每候选 ~3.5MB
 * 分配),代价是数组长度可能**大于** w×h。只要有任何读取方写了
 * `array.size` / `array.indices` / `array.max()` / `for (x in array)`,
 * 就会把上一次候选的残留当成本次数据——这类 bug 不会崩,只会让分数悄悄变错,
 * 所以必须用测试钉死:有效区间与精确长度结果逐位相同,且不得越界改写。
 */
class CompositionRulesBufferTest {

    private val rules = CompositionRules()

    private val w = 32
    private val h = 24
    private val n = w * h

    /** 有纹理的灰度图:平坦图会让 sobel 全 0,测不出残留污染。 */
    private fun texturedGray() = IntArray(n) { (it * 37 + (it / w) * 11) % 256 }

    @Test
    fun sobelValidRangeMatchesExactSizeBuffer() {
        val gray = texturedGray()
        val exact = FloatArray(n)
        rules.fillSobel(gray, w, h, exact)

        val dirty = FloatArray(n * 4) { 999f }
        rules.fillSobel(gray, w, h, dirty)

        for (i in 0 until n) assertEquals("下标 $i 被残留污染", exact[i], dirty[i], 0f)
        for (i in n until dirty.size) assertEquals("越界改写了下标 $i", 999f, dirty[i], 0f)
    }

    @Test
    fun visualWeightsIgnoreStaleTailPeak() {
        val gray = texturedGray()
        val edgesExact = FloatArray(n)
        rules.fillSobel(gray, w, h, edgesExact)
        val weightsExact = FloatArray(n)
        rules.fillVisualWeights(gray, edgesExact, w, h, weightsExact)

        // 尾段塞一个远超真实峰值的残留:旧实现用 edges.max() 会被它带偏,
        // 使全部权重被系统性压小
        val edgesDirty = FloatArray(n * 3)
        System.arraycopy(edgesExact, 0, edgesDirty, 0, n)
        for (i in n until edgesDirty.size) edgesDirty[i] = 1e6f
        val weightsDirty = FloatArray(n * 3) { -1f }
        rules.fillVisualWeights(gray, edgesDirty, w, h, weightsDirty)

        for (i in 0 until n) assertEquals(weightsExact[i], weightsDirty[i], 0f)
        for (i in n until weightsDirty.size) assertEquals(-1f, weightsDirty[i], 0f)
    }

    @Test
    fun brightSpotIgnoresStaleTail() {
        val gray = texturedGray()
        val exact = rules.brightSpotFraction(gray, w, h)

        // 尾段全 255:会让中位数与亮斑占比同时偏大(旧实现遍历整数组)
        val dirty = IntArray(n * 3) { 255 }
        System.arraycopy(gray, 0, dirty, 0, n)
        assertEquals(exact, rules.brightSpotFraction(dirty, w, h), 0f)
    }

    @Test
    fun leadingLinesUsesProvidedEdges() {
        // 生产路径直接复用已算好的 edges;结果必须与"内部自算 Sobel"完全一致,
        // 否则删掉那次重复 Sobel 就等于改了分数
        val gray = texturedGray()
        val edges = FloatArray(n)
        rules.fillSobel(gray, w, h, edges)
        val reused = rules.scoreLeadingLines(gray, edges, w, h, 0.4f, 0.6f)
        val recomputed = rules.leadingLinesFromGray(gray, w, h, 0.4f, 0.6f)
        assertEquals(recomputed, reused, 0f)
    }
}
