package com.galleryai.film

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.AtomicFile
import com.galleryai.dcp.DcpCatalog
import com.galleryai.dcp.DcpLens
import com.galleryai.dcp.DcpParser
import com.galleryai.dcp.DcpProfile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal object FilmDcpStore {
    private const val MAX_BYTES = 8 * 1024 * 1024
    private val changes = MutableStateFlow(0L)
    val revision = changes.asStateFlow()

    data class Imported(
        val id: String,
        val label: String,
        val camera: String,
        val lens: DcpLens,
        val ucm: String,
        val fileName: String,
        val filePath: String,
        val importedAt: Long,
        val preferred: Boolean = false,
        /** 落盘文件体积（字节），列表展示用。 */
        val bytes: Long = 0,
    )

    data class Selected(val item: Imported, val profile: DcpProfile)

    enum class ImportResult { ADDED, DUPLICATE }

    private fun dir(context: Context) = File(context.filesDir, "film_dcp").apply { mkdirs() }
    private fun index(context: Context) = AtomicFile(File(dir(context), "index.json"))

    @Synchronized
    fun list(context: Context): List<Imported> {
        val dir = dir(context)
        val bytes = try {
            index(context).readFully()
        } catch (_: java.io.FileNotFoundException) {
            return emptyList()
        }
        val rows = JSONArray(bytes.toString(Charsets.UTF_8))
        return (0 until rows.length()).mapNotNull { i ->
            val row = rows.optJSONObject(i) ?: return@mapNotNull null
            val id = row.optString("id")
            if (!id.matches(Regex("[A-Za-z0-9_]+"))) return@mapNotNull null
            // Older versions used the same id-based filename and stored an absolute path.
            val file = File(dir, "$id.dcp")
            if (!file.isFile) return@mapNotNull null
            val ucm = row.optString("ucm")
            Imported(
                id = id,
                label = row.optString("label", "DCP"),
                camera = row.optString("camera", cameraLabel(ucm)),
                lens = runCatching { DcpLens.valueOf(row.optString("lens")) }.getOrDefault(DcpLens.UNKNOWN),
                ucm = ucm,
                fileName = row.optString("filename"),
                filePath = file.absolutePath,
                importedAt = row.optLong("at"),
                preferred = row.optBoolean("preferred"),
                bytes = file.length(),
            )
        }
    }

    private fun write(context: Context, items: List<Imported>) {
        val rows = JSONArray()
        for (item in items) {
            rows.put(JSONObject().apply {
                put("id", item.id)
                put("label", item.label)
                put("camera", item.camera)
                put("lens", item.lens.name)
                put("ucm", item.ucm)
                put("filename", item.fileName)
                put("at", item.importedAt)
                put("preferred", item.preferred)
            })
        }
        val index = index(context)
        val output = index.startWrite()
        try {
            output.write(rows.toString().toByteArray(Charsets.UTF_8))
            index.finishWrite(output)
            changes.value++
        } catch (e: Exception) {
            index.failWrite(output)
            throw e
        }
    }

    fun displayName(context: Context, uri: Uri): String = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/').orEmpty().ifBlank { "DCP" }

    fun import(context: Context, uri: Uri, fileName: String): ImportResult {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readNBytes(MAX_BYTES + 1) }
            ?: error("无法读取文件")
        require(bytes.isNotEmpty()) { "文件为空" }
        require(bytes.size <= MAX_BYTES) { "文件超过 8 MB" }
        return importBytes(context, bytes, fileName)
    }

    @Synchronized
    fun importBytes(context: Context, bytes: ByteArray, fileName: String): ImportResult {
        val id = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val items = list(context)
        if (items.any { it.id == id || (it.id.startsWith("import_") && runCatching {
                File(it.filePath).readBytes().contentEquals(bytes)
            }.getOrDefault(false)) }
        ) return ImportResult.DUPLICATE

        val profile = try {
            DcpParser.parse(bytes, id)
        } catch (e: Exception) {
            throw IllegalArgumentException("结构无法解析（不是有效的 .dcp）", e)
        }
        require(profile.colorMatrix1?.size == 9) { "缺少可用于 RAW 显影的三通道 ColorMatrix" }
        require(isCalibrated(profile)) { "相机矩阵或颜色映射表无效" }

        val file = File(dir(context), "$id.dcp")
        val item = Imported(
            id = id,
            label = profile.name,
            camera = cameraLabel(profile.uniqueCameraModel),
            lens = if (profile.lens != DcpLens.UNKNOWN) profile.lens else DcpParser.lensOf(fileName),
            ucm = profile.uniqueCameraModel,
            fileName = fileName,
            filePath = file.absolutePath,
            importedAt = System.currentTimeMillis(),
        )
        try {
            file.writeBytes(bytes)
            write(context, items + item)
        } catch (e: Exception) {
            file.delete()
            throw e
        }
        return ImportResult.ADDED
    }

    @Synchronized
    fun assign(context: Context, id: String, camera: String, lens: DcpLens) {
        val items = list(context)
        val item = items.firstOrNull { it.id == id } ?: return
        val label = cameraLabel(camera)
        if (item.camera == label && item.lens == lens) return
        write(context, items.map {
            if (it.id == id) it.copy(camera = label, lens = lens, preferred = false) else it
        })
    }

    @Synchronized
    fun prefer(context: Context, id: String) {
        val items = list(context)
        val chosen = items.firstOrNull { it.id == id && it.camera.isNotBlank() } ?: return
        write(context, items.map {
            if (sameBinding(it, chosen)) it.copy(preferred = it.id == id) else it
        })
    }

    @Synchronized
    fun delete(context: Context, id: String) {
        val items = list(context)
        val item = items.firstOrNull { it.id == id } ?: return
        write(context, items.filter { it.id != id })
        File(item.filePath).delete()
    }

    @Synchronized
    fun find(context: Context, guess: DcpCatalog.LensGuess): Selected? {
        val items = rankedCandidates(list(context), guess)
        for (item in items) {
            val profile = runCatching { DcpParser.parse(File(item.filePath).readBytes(), item.id) }.getOrNull()
            if (profile != null && isCalibrated(profile)) return Selected(item, profile)
        }
        return null
    }

    internal fun rankedCandidates(items: List<Imported>, guess: DcpCatalog.LensGuess): List<Imported> {
        val keys = listOfNotNull(guess.bodyLabel, guess.camera, guess.uniqueCameraModel)
            .map(::cameraKey).filter { it.isNotEmpty() }.toSet()
        // 物理焦距的通用倍率只用于内置兜底，不能据此套用用户的镜头矩阵。
        val lens = if (guess.focal35 != null) guess.lens else DcpLens.UNKNOWN
        // 17 Ultra 为三摄（无独立超长焦模组），长焦连续光学/裁剪超过 100mm 时优先复用 TELE 配置。
        val allowTeleFallback = lens == DcpLens.SUPER_TELE && guess.bodyLabel == "Xiaomi 17 Ultra"
        return items.asSequence()
            .filter {
                cameraKey(it.camera) in keys &&
                    (it.lens == lens || (allowTeleFallback && it.lens == DcpLens.TELE) || it.lens == DcpLens.UNKNOWN)
            }
            .sortedWith(compareByDescending<Imported> { it.lens == lens }
                .thenByDescending { it.lens != DcpLens.UNKNOWN }
                .thenByDescending { it.preferred }
                .thenByDescending { it.importedAt }
                .thenBy { it.id })
            .toList()
    }

    internal fun sameBinding(a: Imported, b: Imported): Boolean =
        a.lens == b.lens && cameraKey(a.camera) == cameraKey(b.camera)

    private val lensSuffix = Regex(
        "\\s+(?:(?:rear|back)\\s+)?(?:ultra[- ]?wide|super[- ]?tele(?:photo)?|wide|tele(?:photo)?)(?:\\s+camera)?$",
        RegexOption.IGNORE_CASE,
    )

    private fun cameraLabel(value: String): String {
        val name = value.trim().replace(lensSuffix, "").trim()
        val known = DcpCatalog.bodyInfo("", name).first
        return known ?: name
    }

    private fun cameraKey(value: String): String =
        cameraLabel(value).lowercase().filter { it.isLetterOrDigit() }

    private fun isCalibrated(profile: DcpProfile): Boolean {
        val matrix = profile.colorMatrix1 ?: return false
        val matrices = listOfNotNull(matrix, profile.colorMatrix2, profile.forwardMatrix1, profile.forwardMatrix2)
        if (matrices.any { it.size != 9 || !it.all(Float::isFinite) }) return false
        if (!profile.baselineExposureOffset.isFinite()) return false
        val table = profile.hueSat1
        if (table != null) {
            val dims = profile.hueSatDims
            if (dims.size != 3 || dims.any { it !in 1..4096 }) return false
            val expected = dims[0].toLong() * dims[1] * dims[2] * 3
            if (expected != table.size.toLong() || profile.hueSat2?.size != table.size) return false
            if (!table.all(Float::isFinite) || !profile.hueSat2.all(Float::isFinite)) return false
        }
        return runCatching {
            val calibration = DcpCalibration.build(profile, floatArrayOf(1f, 1f, 1f))
            calibration.cct.isFinite() && calibration.camToPp.all(Float::isFinite)
        }.getOrDefault(false)
    }
}
