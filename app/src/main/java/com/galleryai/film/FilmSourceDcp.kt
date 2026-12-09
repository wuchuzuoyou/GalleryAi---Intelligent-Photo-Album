package com.galleryai.film

import android.content.Context
import com.galleryai.dcp.DcpCatalog
import com.galleryai.dcp.DcpLens
import com.galleryai.dcp.DcpParser
import com.galleryai.dcp.DcpProfile
import java.io.File

/**
 * 胶片显影的源端配置：只认这台机这支镜头自己的 Adobe Standard 标定。
 *
 * 双 DCP 桥的两端（以及单 DCP 引擎的前端）都是 Adobe 标定；源端换成 DNG 内嵌的厂商矩阵、
 * 或别的机型的 DCP，线性部分就不再对消，颜色没有界。所以这里只有两条路：
 *  1. 配置库里绑定到这台机 / 这支镜头的导入项；
 *  2. 内置资产里与机身、镜头都对得上的那一支。
 * 都没有就报 [Missing]，由页面引导用户导入，不做任何兜底。
 */
internal object FilmSourceDcp {

    class Missing(message: String) : IllegalStateException(message)

    sealed interface Resolved {
        val profile: DcpProfile
        /** 导出服务用的来源串：`file:` 或 `asset:`。 */
        val source: String
    }

    data class Imported(val selected: FilmDcpStore.Selected) : Resolved {
        override val profile get() = selected.profile
        override val source get() = "file:${selected.item.filePath}"
    }

    data class Builtin(val assetPath: String, override val profile: DcpProfile) : Resolved {
        override val source get() = "asset:$assetPath"
    }

    /** 内置资产：机身 → (镜头 → 资产)。 */
    private val BUILTIN: List<Pair<Regex, Map<DcpLens, String>>> = listOf(
        Regex("(?i)14 ?ultra|24031pn0d|2405cpx3d") to mapOf(
            DcpLens.ULTRAWIDE to "dcp/xiaomi14u_ultrawide.dcp",
            DcpLens.WIDE to "dcp/xiaomi14u_wide.dcp",
            DcpLens.TELE to "dcp/xiaomi14u_tele.dcp",
            DcpLens.SUPER_TELE to "dcp/xiaomi14u_supertele.dcp",
        ),
        Regex("(?i)find x9 ultra|pma110") to mapOf(
            DcpLens.ULTRAWIDE to "dcp/oppo_x9u_ultrawide.dcp",
            DcpLens.WIDE to "dcp/oppo_x9u_wide.dcp",
            DcpLens.TELE to "dcp/oppo_x9u_tele.dcp",
            DcpLens.SUPER_TELE to "dcp/oppo_x9u_supertele.dcp",
        ),
        Regex("(?i)find x9(?! ?(ultra|pro|s\\b))") to mapOf(
            DcpLens.ULTRAWIDE to "dcp/oppo_x9_ultrawide.dcp",
        ),
    )

    /** 内置资产里对应这台机这支镜头的路径；对不上返回 null。 */
    internal fun builtinAsset(guess: DcpCatalog.LensGuess): String? {
        if (guess.lens == DcpLens.UNKNOWN) return null
        val text = listOf(guess.camera, guess.uniqueCameraModel, guess.bodyLabel.orEmpty()).joinToString(" ")
        val body = BUILTIN.firstOrNull { it.first.containsMatchIn(text) } ?: return null
        return body.second[guess.lens]
    }

    fun resolve(context: Context, guess: DcpCatalog.LensGuess, cache: MutableMap<String, DcpProfile>? = null): Resolved {
        runCatching { FilmDcpStore.find(context, guess) }
            .onFailure { android.util.Log.w("Film", "Cannot read DCP library", it) }
            .getOrNull()?.let { return Imported(it) }
        val asset = builtinAsset(guess)
            ?: throw Missing(missingMessage(guess))
        val profile = cache?.getOrPut(asset) { DcpParser.parseAsset(context, asset, asset) }
            ?: DcpParser.parseAsset(context, asset, asset)
        return Builtin(asset, profile)
    }

    /** 导出服务：按来源串重新读出配置。 */
    fun load(context: Context, source: String, engineId: String): DcpProfile = when {
        source.startsWith("file:") -> {
            val f = File(source.removePrefix("file:"))
            DcpParser.parse(f.readBytes(), "user_${f.nameWithoutExtension}")
        }
        source.startsWith("asset:") -> DcpParser.parseAsset(context, source.removePrefix("asset:"), engineId)
        else -> throw Missing("无效的配置来源：$source")
    }

    private fun missingMessage(guess: DcpCatalog.LensGuess): String {
        val body = guess.bodyLabel ?: guess.camera.ifBlank { guess.uniqueCameraModel }.ifBlank { "这台机" }
        val lens = if (guess.lens == DcpLens.UNKNOWN) "（镜头未识别）" else " ${guess.lens.label}"
        return "没有 $body$lens 的 Adobe Standard 配置；请在配置库导入后重试"
    }
}
