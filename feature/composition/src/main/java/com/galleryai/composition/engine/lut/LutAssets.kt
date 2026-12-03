package com.galleryai.composition.engine.lut

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * LUT 拼图资产加载器：assets/luts/{id}.png → [Lut3D]，按 id 懒加载并常驻。
 *
 * 12 张 33³ 拼图解压后约 1.7 MB，全量常驻可接受；加载失败返回 null 由推荐器
 * 把该候选降级（rescorer 拿不到 LUT 只影响 delta，不影响 match 排序）。
 *
 * 契约（与 tools/lut/lut_pack.py 一致）：拼图宽 = size²，高 = size，行 = b，列 = g·size + r。
 * 若拼图与 [LutCatalog] 不是同一批产物（换了 tiles 忘了 gen_kotlin），这里只会表现为
 * 采样结果整体不对而不会报错——所以 debug 构建应校验 assetSha1（TODO S2 验收项）。
 */
@Singleton
class LutAssets @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    private val cache = ConcurrentHashMap<String, Lut3D>()

    fun get(profile: LutProfile): Lut3D? = cache.getOrPut(profile.id) { load(profile) }

    /** 用户删除导入 LUT 后调用:同 id 重新导入时保证重新加载。 */
    fun evict(id: String) {
        cache.remove(id)
    }

    private fun load(profile: LutProfile): Lut3D? = try {
        // 用户导入的 LUT:拼图在私有目录(sourcePath);内置走 assets/
        if (profile.sourcePath != null) {
            val bmp = BitmapFactory.decodeFile(profile.sourcePath)
            val lut = bmp?.let { decodeTile(it) }
            bmp?.recycle()
            lut
        } else {
            context.assets.open("${LutCatalog.ASSET_DIR}/${profile.asset}").use { ins ->
                val bmp = BitmapFactory.decodeStream(ins)
                val lut = bmp?.let { decodeTile(it) }
                bmp?.recycle()
                lut
            }
        }
    } catch (t: Throwable) {
        android.util.Log.w("LutAssets", "load ${profile.asset} failed: ${t.message}")
        null
    }

    private fun decodeTile(bmp: Bitmap): Lut3D? {
        val size = bmp.height
        if (size <= 1 || bmp.width != Lut3D.tileWidth(size)) {
            android.util.Log.w("LutAssets", "tile 尺寸不符：${bmp.width}x${bmp.height}")
            return null
        }
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        return try {
            Lut3D.fromTile(size, px)
        } catch (t: IllegalArgumentException) {
            android.util.Log.w("LutAssets", "tile 还原失败：${t.message}")
            null
        }
    }
}
