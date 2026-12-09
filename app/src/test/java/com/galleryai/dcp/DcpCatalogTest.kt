package com.galleryai.dcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 镜头推断的**机型无关**逻辑（v4.11.2 起；v4.12.0 扩到 14 Ultra 四摄）。
 *
 * 背景：v4.11.0 的兜底是 `物理焦距 × 6.5`（17 Ultra 超广小底的量级），套到 14 Ultra 的
 * 8.7mm 主摄会算成 56mm → 判成长焦，主摄照片默认被套上长焦 profile。
 *
 * 这里钉住四条：
 *  1. 有 35mm 等效焦距时按阈值选镜头（14 Ultra 的 12/23/75/120 各自落档，
 *     17 Ultra 的 14/23/75 不能误落到超长焦）；
 *  2. 只有物理焦距时用保守倍率换算，**不能把主摄判成长焦**；
 *  3. 机身只影响文案，认不出（小米常见：EXIF 写内部代号）就返回 null，不猜、不拦；
 *  4. profile 来源机身是 **14 Ultra**：它认得出，且 `profileSourceBody = true`。
 */
class DcpCatalogTest {

    @Test
    fun picksLensByEquivalentFocal() {
        // 14 Ultra：超广 12 / 主摄 23 / 3.2x 75 / 5x 120；17 Ultra：14 / 23 / 75
        assertEquals(DcpLens.ULTRAWIDE, DcpCatalog.lensForEquivalent(12f))
        assertEquals(DcpLens.ULTRAWIDE, DcpCatalog.lensForEquivalent(14f))
        assertEquals(DcpLens.WIDE, DcpCatalog.lensForEquivalent(23f))
        assertEquals(DcpLens.WIDE, DcpCatalog.lensForEquivalent(50f))
        assertEquals(DcpLens.TELE, DcpCatalog.lensForEquivalent(75f))
        assertEquals("100mm 仍是长焦档下沿", DcpLens.TELE, DcpCatalog.lensForEquivalent(100f))
        assertEquals("120mm 是 14U 的 5x 潜望", DcpLens.SUPER_TELE, DcpCatalog.lensForEquivalent(120f))
        assertEquals("读不到焦距时默认主摄", DcpLens.WIDE, DcpCatalog.lensForEquivalent(null))
    }

    @Test
    fun physicalFallbackDoesNotMistakeMainForTele() {
        // 14 Ultra 主摄物理 8.7mm：保守倍率 2.6 → 22.6mm，必须仍是主摄
        val equiv = DcpCatalog.equivalentFocal(null, 8.7f)
        assertEquals(22.62f, equiv!!, 0.01f)
        assertEquals(DcpLens.WIDE, DcpCatalog.lensForEquivalent(equiv))

        // 超广物理 2.0mm → 5.2mm，仍是超广
        val uw = DcpCatalog.equivalentFocal(null, 2.0f)
        assertEquals(5.2f, uw!!, 0.01f)
        assertEquals(DcpLens.ULTRAWIDE, DcpCatalog.lensForEquivalent(uw))

        // 有等效焦距时优先用它，物理焦距不参与
        assertEquals(75f, DcpCatalog.equivalentFocal(75f, 8.7f)!!, 0.001f)
        // 0 视作"没读到"
        assertEquals(22.62f, DcpCatalog.equivalentFocal(0f, 8.7f)!!, 0.01f)
        assertNull(DcpCatalog.equivalentFocal(null, null))
    }

    @Test
    fun fourteenUltraResolvesAllFourPhysicalLensesWithMissingEquivalentFocalLength() {
        assertEquals(DcpLens.ULTRAWIDE to 12f, DcpCatalog.resolveLens(true, null, 2.03f))
        assertEquals(DcpLens.WIDE to 23f, DcpCatalog.resolveLens(true, null, 8.72f))
        assertEquals(DcpLens.TELE to 75f, DcpCatalog.resolveLens(true, null, 12.28f))
        assertEquals(DcpLens.SUPER_TELE to 120f, DcpCatalog.resolveLens(true, null, 19.40f))
        assertEquals(DcpLens.WIDE to 69f, DcpCatalog.resolveLens(true, 69f, 8.72f))
        assertEquals(DcpLens.UNKNOWN to null, DcpCatalog.resolveLens(true, 0f, null))
    }

    @Test
    fun bodyOnlyAffectsCopyNotAvailability() {
        // 14 Ultra 是 profile 来源机身（四支 14U 标定），必须认出来
        val (label14, src14) = DcpCatalog.bodyInfo("Xiaomi", "Xiaomi 14 Ultra")
        assertEquals("Xiaomi 14 Ultra", label14)
        assertTrue("14 Ultra 是 profile 来源机身", src14)

        // 型号代码族也要认得出（部分 HyperOS 版本 EXIF Model 写代码而非市场名）
        val (labelCode, srcCode) = DcpCatalog.bodyInfo("Xiaomi", "2405CPX3DC")
        assertEquals("Xiaomi 14 Ultra", labelCode)
        assertTrue(srcCode)

        // 17 Ultra 不再是被支持的目标机身，只是"认得出但不原配"
        val (label17, src17) = DcpCatalog.bodyInfo("Xiaomi", "Xiaomi 17 Ultra")
        assertEquals("Xiaomi 17 Ultra", label17)
        assertFalse("17 Ultra 不是 profile 来源机身", src17)

        val (label17Code, src17Code) = DcpCatalog.bodyInfo("Xiaomi", "25128PNA1C-Xiaomi-Xiaomi")
        assertEquals("Xiaomi 17 Ultra", label17Code)
        assertFalse("17 Ultra 内部型号代码同样识别为 Xiaomi 17 Ultra", src17Code)

        // 13 Ultra（基准图里的 2304FPN6DC 就是它的内部代号）：代号不猜 → 认不出但不阻断
        val (label13Code, _) = DcpCatalog.bodyInfo("Xiaomi", "2304FPN6DC")
        assertNull("其它机型的内部代号不做猜测", label13Code)

        val (labelNone, srcNone) = DcpCatalog.bodyInfo("", "")
        assertNull(labelNone)
        assertFalse(srcNone)

        // 市场名写法命中（大小写无关）
        assertEquals("Xiaomi 13 Ultra", DcpCatalog.bodyInfo("xiaomi", "xiaomi 13 ultra").first)
    }

    @Test
    fun catalogCoversAllFourFourteenUltraLenses() {
        // 14U 四摄各一支，且每支都指向真实存在的资产路径
        assertEquals(4, DcpCatalog.ENTRIES.size)
        assertEquals(
            listOf(DcpLens.ULTRAWIDE, DcpLens.WIDE, DcpLens.TELE, DcpLens.SUPER_TELE),
            DcpCatalog.ENTRIES.map { it.lens },
        )
        assertTrue(
            "不应再出现 17U 资产",
            DcpCatalog.ENTRIES.none { it.assetPath.contains("17u") },
        )
        // 每支镜头都能取到对应条目，未知/缺失回落主摄
        DcpCatalog.ENTRIES.forEach { e ->
            assertEquals(e.id, DcpCatalog.entryFor(e.lens).id)
        }
        assertEquals("xm14u_wide", DcpCatalog.entryFor(DcpLens.UNKNOWN).id)
    }
}
