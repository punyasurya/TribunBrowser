package com.surya.videodownloader

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Link folder atau video yang disimpan supaya bisa dibuka lagi tanpa menyalin link. */
data class Bookmark(
    val url: String,
    val title: String,
    val isFolder: Boolean,
    val thumb: String? = null,
    val added: Long = System.currentTimeMillis(),
)

/** Bookmark disimpan sebagai JSON di SharedPreferences (hanya di HP ini). */
class BookmarkStore(context: Context) {
    private val prefs = context.getSharedPreferences("bookmarks", Context.MODE_PRIVATE)

    fun load(): List<Bookmark> = runCatching {
        val arr = JSONArray(prefs.getString(KEY, "[]"))
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Bookmark(
                url = o.getString("url"),
                title = o.optString("title", o.getString("url")),
                isFolder = o.optBoolean("folder", false),
                thumb = o.optString("thumb").takeIf { it.isNotBlank() },
                added = o.optLong("added", 0L),
            )
        }
    }.getOrDefault(emptyList())

    fun save(list: List<Bookmark>) {
        val arr = JSONArray()
        list.forEach { b ->
            arr.put(
                JSONObject()
                    .put("url", b.url)
                    .put("title", b.title)
                    .put("folder", b.isFolder)
                    .put("thumb", b.thumb ?: "")
                    .put("added", b.added),
            )
        }
        prefs.edit().putString(KEY, arr.toString()).apply()
    }

    private companion object {
        const val KEY = "items"
    }
}
