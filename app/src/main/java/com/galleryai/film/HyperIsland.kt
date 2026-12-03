package com.galleryai.film

import android.content.Context
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import com.galleryai.R
import org.json.JSONObject

/** Xiaomi's local focus notification. Android Live Updates use a separate standard API. */
internal object HyperIsland {
    private const val PIC = "miui.focus.pic_film"
    private const val ACCENT = "#2E7D5B"

    fun supportedVersion(context: Context): Int = runCatching {
        val version = Settings.System.getInt(context.contentResolver, "notification_focus_protocol", 0)
        if (version < 2) return 0
        val args = Bundle().apply { putString("package", context.packageName) }
        val allowed = runCatching {
            context.contentResolver.call(
                Uri.parse("content://miui.statusbar.notification.public"),
                "canShowFocus", null, args,
            )?.takeIf { it.containsKey("canShowFocus") }?.getBoolean("canShowFocus")
        }.getOrNull()
        if (allowed == false) 0 else version
    }.getOrDefault(0)

    fun attach(extras: Bundle, context: Context, version: Int, title: String, progress: FilmExportProgress) {
        if (version < 2) return
        val icon = Icon.createWithResource(context, R.mipmap.ic_launcher)
        extras.putBundle("miui.focus.pics", Bundle().apply { putParcelable(PIC, icon) })
        extras.putString("miui.focus.param", buildParam(version, title, progress))
    }

    // The OS capability setting returns 2 or 3. The shared OS2/OS3 payload
    // uses protocol 1, as in Xiaomi's documented local-notification template.
    internal fun buildParam(version: Int, title: String, progress: FilmExportProgress): String {
        val focus = JSONObject()
            .put("protocol", 1)
            .put("business", "galleryai_film")
            .put("updatable", true)
            .put("enableFloat", false)
            .put("ticker", progress.text)
            .put("tickerPic", PIC)
            .put("aodTitle", progress.text)
            .put("baseInfo", JSONObject().put("type", 1).put("title", title).put("content", progress.text))
            .put("progressInfo", JSONObject().put("progress", progress.percent).put("colorProgress", ACCENT))
        if (version >= 3) {
            val pic = JSONObject().put("type", 1).put("pic", PIC)
            val text = JSONObject()
                .put("frontTitle", "胶片显影")
                .put("title", progress.compactText)
                .put("content", title)
            val big = JSONObject().put(
                "imageTextInfoLeft",
                JSONObject().put("type", 1).put("picInfo", pic).put("textInfo", text),
            )
            focus.put(
                "param_island",
                JSONObject()
                    .put("islandProperty", 1)
                    .put("bigIslandArea", big)
                    .put("smallIslandArea", JSONObject().put("picInfo", pic)),
            )
        }
        return JSONObject().put("param_v2", focus).toString()
    }
}
