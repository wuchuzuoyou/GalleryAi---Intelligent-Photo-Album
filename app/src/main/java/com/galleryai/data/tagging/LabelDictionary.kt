package com.galleryai.data.tagging

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * ML Kit 英文标签 → 中文对照表(assets/label_zh.json)。
 * 不在表内的标签回退显示英文,搜索仍可用英文匹配。
 */
@Singleton
class LabelDictionary @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val map: Map<String, String> = runCatching {
        val text = context.assets.open("label_zh.json").bufferedReader().use { it.readText() }
        val obj = JSONObject(text)
        buildMap {
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                put(key, obj.getString(key))
            }
        }
    }.getOrDefault(emptyMap())

    fun zh(label: String): String = map[label] ?: label
}
