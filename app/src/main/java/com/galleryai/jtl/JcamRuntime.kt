package com.galleryai.jtl

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.system.Os
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import org.json.JSONObject

/** Process boundary for the inspected JCam 0.14.0 Android renderer. */
internal object JcamRuntime {
    private const val ARCHIVE = "jtl-runtime.zip"
    private val inputTypes = setOf("dng", "jpg", "jpeg", "png", "nef", "nrw", "arw", "cr2", "cr3", "raf", "rw2", "orf", "pef", "srw", "iiq", "3fr", "erf")

    private fun nativeDir(context: Context) = File(context.applicationInfo.nativeLibraryDir)

    fun available(context: Context): Boolean = File(nativeDir(context), "libjtlrunner.so").canExecute()

    fun supports(displayName: String): Boolean = displayName.substringAfterLast('.', "").lowercase() in inputTypes

    private fun child(parent: File, name: String): File {
        val file = File(parent, name).canonicalFile
        require(file.path.startsWith(parent.canonicalPath + File.separator)) { "显影资源路径无效。" }
        return file
    }

    /**
     * Android 17(API 37) 的 libcodec2_vndk 需要 BufferAllocator::Alloc(string,uint64,uint32)
     * （_ZN15BufferAllocator5AllocERKNSt3__112basic_string…Emj）。APK 里随「徕卡一瞬」M3 打包的
     * libdmabufheap.so 只导出了 4 参数版本（…Emjm），缺这一个重载；而 cv2.so 通过 libmediandk
     * 拉起 libcodec2_vndk，一旦解析命中包内副本，import cv2 直接 ImportError，JTL 全线不可用。
     *
     * 包内那份是 M3 dlopen("libdmabufheap.so") 取 CreateDmabufHeap* 的唯一来源，不能删除。
     * 所以只在 JTL 进程里让系统库优先（见 lmPath）。系统版是超集（mj + mjm），且系统
     * libcodec2_vndk 与它同版本配套，替换后行为不变。
     *
     * 不在 links 里塞指向系统的软链：links 是第一搜索位，若命名空间拒绝该软链会变成
     * “命中即失败”，反而打断搜索顺序本身，把一个已知可解的失败换成不可控的失败。
     */
    private fun lmPath(runtime: File, native: File): String =
        "${runtime.path}/links:/system/lib64:/vendor/lib64:${native.path}"

    @Synchronized
    private fun prepare(context: Context): File {
        val native = nativeDir(context)
        val data = File(context.cacheDir, "jcam-014-export-${native.path.hashCode().toUInt()}")
        val entryFile = File(data, "jtl/gallery_entry.py")
        if (entryFile.isFile) {
            val expected = context.assets.open("jcam_gallery_entry.py").use { it.readBytes() }
            if (!entryFile.readBytes().contentEquals(expected)) {
                entryFile.writeBytes(expected)
            }
            return data
        }
        val stage = Files.createTempDirectory(context.cacheDir.toPath(), "jcam-init-").toFile()
        try {
            ZipInputStream(context.assets.open(ARCHIVE).buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val target = child(stage, entry.name)
                    if (entry.isDirectory) target.mkdirs() else {
                        target.parentFile?.mkdirs()
                        target.outputStream().buffered().use { zip.copyTo(it) }
                    }
                    zip.closeEntry()
                }
            }
            val links = JSONObject(File(stage, "native-links.json").readText())
            for (name in links.keys()) {
                val destination = child(stage, name)
                destination.parentFile?.mkdirs()
                val binary = child(native, links.getString(name))
                check(binary.isFile) { "显影组件缺失 ${binary.name}" }
                Os.symlink(binary.path, destination.path)
            }
            check(File(stage, "jtl/mobile.py").isFile)
            context.assets.open("jcam_gallery_entry.py").use { input ->
                File(stage, "jtl/gallery_entry.py").outputStream().use { input.copyTo(it) }
            }
            Files.move(stage.toPath(), data.toPath(), StandardCopyOption.ATOMIC_MOVE)
            return data
        } finally {
            if (stage.exists()) stage.deleteRecursively()
        }
    }

    fun open(context: Context, uri: Uri, suffix: String, profile: String = "vivid"): Session {
        val input = checkNotNull(context.contentResolver.openInputStream(uri)) { "无法读取原片。" }
        return input.use { open(context, it, suffix, profile) }
    }

    fun open(context: Context, input: InputStream, suffix: String, profile: String = "vivid", originalEntry: Boolean = false): Session {
        require(suffix in inputTypes)
        val runtime = prepare(context)
        val native = nativeDir(context)
        val job = Files.createTempDirectory(context.cacheDir.toPath(), "jcam-job-").toFile()
        try {
            val original = File(job, "source.$suffix")
            val digest = MessageDigest.getInstance("SHA-256")
            val hashing = DigestInputStream(input, digest)
            original.outputStream().buffered().use { hashing.copyTo(it) }
            val isRaster = suffix in setOf("jpg", "jpeg", "png")
            val source = if (isRaster) standardSrgb(original, job) else original
            val fingerprint = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            val previews = File(context.cacheDir, "jcam-preview-014").apply { mkdirs() }
            val stderr = File(job, "engine.log")
            val entry = if (originalEntry) "jtl/mobile.py" else "jtl/gallery_entry.py"
            val builder = ProcessBuilder(
                File(native, "libjtlrunner.so").absolutePath, "-BusS",
                File(runtime, entry).absolutePath, source.absolutePath,
            ).directory(job).redirectError(stderr)
            builder.environment().apply {
                put("LD_LIBRARY_PATH", lmPath(runtime, native))
                put("JTL_LIB", native.path)
                put("JTL_INITIAL_PROFILE", profile)
                put("PYTHONHOME", runtime.path)
                put("PYTHONPATH", "${runtime.path}/stdlib.zip:${runtime.path}/python:${runtime.path}/jtl")
                put("HOME", job.path)
                put("TMPDIR", job.path)
                put("OPENBLAS_NUM_THREADS", "1")
                put("JTL_PREVIEW_CACHE", File(previews, "$fingerprint.npz").path)
                if (isRaster) put("JTL_GALLERY_SRGB", "1")
                if (source != original) {
                    val iso = runCatching { ExifInterface(original).getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0) }.getOrDefault(0)
                    if (iso > 0) put("JTL_GALLERY_ISO", iso.toString())
                }
            }
            return Session(job, stderr, builder.start())
        } catch (error: Throwable) {
            job.deleteRecursively()
            throw error
        }
    }

    private fun standardSrgb(original: File, job: File): File {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(original.path, bounds)
        val color = bounds.outColorSpace
        if (color == null || color.isSrgb) return original
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(original)) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        }
        val normalized = File(job, "normalized.png")
        try {
            normalized.outputStream().buffered().use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) { "无法准备 sRGB 原片。" }
            }
        } finally {
            bitmap.recycle()
        }
        return normalized
    }

    class CommandCancelledException : CancellationException("已取消显影")

    class Session internal constructor(private val job: File, private val stderr: File, private val process: Process) : AutoCloseable {
        private val input = process.inputStream.bufferedReader()
        private val output = process.outputStream.bufferedWriter()
        private var serial = 0

        fun file(event: JSONObject, key: String): File = child(job, event.getString(key)).also {
            check(it.isFile) { "显影输出缺失 ${it.name}" }
        }

        fun requestCancel() {
            runCatching {
                if (job.isDirectory) File(job, "cancel").writeText("1")
            }
        }

        @Synchronized
        fun run(
            op: String, profile: String, edge: Int, grade: JSONObject = JSONObject(),
            options: JSONObject = JSONObject(), onEvent: (JSONObject) -> Unit = {},
        ): JSONObject {
            val id = ++serial
            val command = JSONObject().put("id", id).put("op", op).put("profile", profile).put("edge", edge).put("grade", grade)
            for (key in options.keys()) command.put(key, options.get(key))
            output.write(command.toString())
            output.newLine()
            output.flush()
            while (true) {
                val line = input.readLine() ?: error("显影进程已退出。${stderr.takeIf(File::isFile)?.readText()?.takeLast(1600).orEmpty()}")
                if (!line.startsWith('{')) continue
                val event = JSONObject(line)
                val kind = event.optString("event")
                val matching = event.optInt("id", -1)
                if (matching != id && matching != 0 && matching != -1) continue
                when (kind) {
                    "error" -> error(event.optString("text"))
                    "cancelled" -> throw CommandCancelledException()
                    "view", "exported", "layer", "motion" -> if (matching == id) return event
                    else -> onEvent(event)
                }
            }
        }

        fun interrupt() = process.destroy()

        override fun close() {
            process.destroy()
            if (!process.waitFor(2, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                process.waitFor(2, TimeUnit.SECONDS)
            }
            runCatching { input.close() }
            runCatching { output.close() }
            job.deleteRecursively()
        }
    }
}
