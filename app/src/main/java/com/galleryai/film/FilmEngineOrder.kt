package com.galleryai.film

import android.content.Context

internal class FilmEngineOrder(context: Context) {
    private val prefs = context.getSharedPreferences("film_prefs", Context.MODE_PRIVATE)

    fun choices(includeNative: Boolean = true, includeJtl: Boolean): List<FilmEngines.Choice> =
        orderedChoices(prefs.getString(ORDER_KEY, null), includeNative, includeJtl)

    fun saveVisibleOrder(ids: List<String>) {
        val current = choices(includeJtl = true).map { it.id }
        val updated = mergeVisibleOrder(current, ids)
        if (updated != current) prefs.edit().putString(ORDER_KEY, updated.joinToString(",")).apply()
    }

    companion object {
        private const val ORDER_KEY = "render_engine_order"

        internal fun orderedChoices(
            saved: String?,
            includeNative: Boolean,
            includeJtl: Boolean,
        ): List<FilmEngines.Choice> {
            val registered: List<FilmEngines.Choice> = FilmEngines.ALL + FilmEngines.JTL
            val byId = registered.associateBy { it.id }
            val ids = saved.orEmpty().split(',') + registered.map { it.id }
            return ids.distinct().mapNotNull(byId::get).filter {
                if (it == FilmEngines.JTL) includeJtl else includeNative
            }
        }

        internal fun mergeVisibleOrder(current: List<String>, visible: List<String>): List<String> {
            val supported = visible.distinct().filter { it in current }
            val reordered = supported.iterator()
            return current.map { if (it in supported) reordered.next() else it }
        }
    }
}
