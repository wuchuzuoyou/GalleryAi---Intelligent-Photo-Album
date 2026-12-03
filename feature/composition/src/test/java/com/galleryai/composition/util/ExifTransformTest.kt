package com.galleryai.composition.util

import androidx.exifinterface.media.ExifInterface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * EXIF 方向 → 归一化变换。
 *
 * 旧实现只处理 90/180/270,自拍镜像(FLIP_HORIZONTAL / TRANSPOSE / TRANSVERSE)
 * 会原样透出:预览、云端输入、裁剪与保存四个环节全部反着。这里把 8 个方向
 * 逐一钉死,后续改动不能悄悄退化。
 */
class ExifTransformTest {

    @Test
    fun normalAndUndefined_needNoTransform() {
        assertNull(ImageUtils.exifTransform(ExifInterface.ORIENTATION_NORMAL))
        assertNull(ImageUtils.exifTransform(ExifInterface.ORIENTATION_UNDEFINED))
        assertNull(ImageUtils.exifTransform(99))   // 未知值按不处理降级
    }

    @Test
    fun pureRotations_haveNoMirror() {
        val r90 = ImageUtils.exifTransform(ExifInterface.ORIENTATION_ROTATE_90)!!
        assertEquals(90f, r90.rotateDegrees, 1e-4f)
        assertFalse(r90.mirrorX)

        val r180 = ImageUtils.exifTransform(ExifInterface.ORIENTATION_ROTATE_180)!!
        assertEquals(180f, r180.rotateDegrees, 1e-4f)
        assertFalse(r180.mirrorX)

        val r270 = ImageUtils.exifTransform(ExifInterface.ORIENTATION_ROTATE_270)!!
        assertEquals(-90f, r270.rotateDegrees, 1e-4f)
        assertFalse(r270.mirrorX)
    }

    @Test
    fun mirroredOrientations_areHandled() {
        val flipH = ImageUtils.exifTransform(ExifInterface.ORIENTATION_FLIP_HORIZONTAL)!!
        assertEquals(0f, flipH.rotateDegrees, 1e-4f)
        assertTrue(flipH.mirrorX)

        val flipV = ImageUtils.exifTransform(ExifInterface.ORIENTATION_FLIP_VERTICAL)!!
        assertEquals(180f, flipV.rotateDegrees, 1e-4f)
        assertTrue(flipV.mirrorX)

        val transpose = ImageUtils.exifTransform(ExifInterface.ORIENTATION_TRANSPOSE)!!
        assertEquals(90f, transpose.rotateDegrees, 1e-4f)
        assertTrue(transpose.mirrorX)

        val transverse = ImageUtils.exifTransform(ExifInterface.ORIENTATION_TRANSVERSE)!!
        assertEquals(-90f, transverse.rotateDegrees, 1e-4f)
        assertTrue(transverse.mirrorX)
    }

    @Test
    fun allEightOrientationsAreDistinguishable() {
        val seen = (0..8).map { ImageUtils.exifTransform(it)?.toString() }
        // 0(UNDEFINED)与 1(NORMAL)返回 null,其余 6 个方向必须互不相同——
        // 两个方向映射到同一变换说明表里有重复项,方向就会串。
        assertEquals(2, seen.count { it == null })
        val nonNull = seen.filterNotNull()
        assertEquals(nonNull.size, nonNull.toSet().size)
    }
}
