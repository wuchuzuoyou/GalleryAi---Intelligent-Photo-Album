package com.galleryai.composition.engine

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton

/**
 * 文件指纹来源。
 *
 * 抽成接口有两个原因:①[AnalysisCache] 的复用判断要能在 JVM 单测里构造
 * (进程内直接 new Context 是拿不到的);②指纹口径是"敢不敢复用旧结果"的
 * 唯一依据,值得单独一个可替换点,而不是埋在缓存实现里。
 */
fun interface FileStamps {
    /** 返回 null 表示读不到指纹——此时调用方必须放弃缓存。 */
    fun stampOf(uri: Uri): Long?
}

/**
 * 生产实现:大小 × 31 + 修改时间(秒)。
 *
 * 优先查 MediaStore/OpenableColumns(带 DATE_MODIFIED,最强);查不到退回
 * 文件描述符长度(只有大小)。两者都拿不到返回 null——宁可不缓存,也不能拿
 * 旧结果糊弄用户。
 */
class ContentResolverFileStamps(private val context: Context) : FileStamps {

    override fun stampOf(uri: Uri): Long? {
        try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED),
                null, null, null,
            )?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) {
                    val size = c.getLong(0)
                    val modified = if (!c.isNull(1)) c.getLong(1) else 0L
                    return size * 31L + modified
                }
            }
        } catch (_: Exception) {
            // 落到 fd 兜底
        }
        return try {
            if (uri.scheme == "file") {
                val f = File(uri.path ?: return null)
                if (f.exists()) f.length() * 31L + f.lastModified() / 1000 else null
            } else {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { fd ->
                    if (fd.length < 0) null else fd.length * 31L
                }
            }
        } catch (_: Exception) {
            null
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
object AnalysisCacheModule {

    @Provides
    @Singleton
    fun provideFileStamps(@ApplicationContext context: Context): FileStamps =
        ContentResolverFileStamps(context)
}
