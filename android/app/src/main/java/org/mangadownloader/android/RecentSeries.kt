package org.mangadownloader.android

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

internal data class RecentSeries(
    val url: String,
    val title: String,
    val lastChapter: String? = null,
    val lastNumber: Double? = null,
    val language: String = "",
    val group: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("url", url)
        .put("title", title)
        .put("chapter", lastChapter)
        .put("number", lastNumber)
        .put("language", language)
        .put("group", group)

    companion object {
        fun fromJson(json: JSONObject) = RecentSeries(
            url = json.getString("url"),
            title = json.getString("title"),
            lastChapter = json.optString("chapter").takeIf(String::isNotEmpty),
            lastNumber = json.optDouble("number").takeIf(Double::isFinite),
            language = json.optString("language"),
            group = json.optString("group"),
        )
    }
}

internal class RecentSeriesStore(private val preferences: SharedPreferences) {
    fun read(): List<RecentSeries> = runCatching {
        val entries = JSONArray(preferences.getString("recentSeries", "[]"))
        List(entries.length()) { RecentSeries.fromJson(entries.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    fun remember(entry: RecentSeries, aliases: Set<String> = emptySet()): List<RecentSeries> {
        val existing = read()
        val matchedUrls = aliases + entry.url
        val previous = existing.firstOrNull { it.url in matchedUrls && it.lastChapter != null }
        val updated = if (entry.lastChapter == null && previous != null) {
            previous.copy(url = entry.url, title = entry.title)
        } else entry
        val entries = (listOf(updated) + existing.filterNot { it.url in matchedUrls }).take(20)
        val json = JSONArray()
        entries.forEach { json.put(it.toJson()) }
        preferences.edit().putString("recentSeries", json.toString()).apply()
        return entries
    }
}
