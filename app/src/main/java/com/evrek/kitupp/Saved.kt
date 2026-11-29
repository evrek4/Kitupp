package com.evrek.kitupp

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** İndirilmeden kaydedilen (yer imli) uzak kitap: Turuz veya archive.org */
data class SavedBook(
    val key: String,
    val source: String,
    val title: String,
    val creator: String = "",
    val cover: String? = null,
    /** Turuz: kitap sayfası adresi; archive.org: kayıt kimliği */
    val ref: String,
    val year: String = "",
    val addedAt: Long = System.currentTimeMillis(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("key", key); put("source", source); put("title", title); put("creator", creator)
        put("cover", cover ?: ""); put("ref", ref); put("year", year); put("addedAt", addedAt)
    }

    fun turuzItem() = TuruzItem(title, ref, cover)
    fun archiveItem() = ArchiveItem(ref, title, creator, year)
    val sourceName: String get() = if (source == "turuz") "Turuz" else "archive.org"

    companion object {
        fun fromJson(o: JSONObject) = SavedBook(
            key = o.getString("key"),
            source = o.optString("source", "turuz"),
            title = o.optString("title"),
            creator = o.optString("creator"),
            cover = o.optString("cover").ifEmpty { null },
            ref = o.optString("ref"),
            year = o.optString("year"),
            addedAt = o.optLong("addedAt"),
        )

        fun of(item: TuruzItem) = SavedBook("turuz:" + item.url, "turuz", item.title, "", item.cover, item.url)
        fun of(item: ArchiveItem) = SavedBook("ia:" + item.id, "archive", item.title, item.creator, item.cover, item.id, item.year)
    }
}

object Saved {
    private lateinit var file: File
    private val items = mutableListOf<SavedBook>()
    private val listeners = mutableSetOf<() -> Unit>()
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    fun init(ctx: Context) {
        file = File(ctx.filesDir, "saved.json")
        items.clear()
        try {
            if (file.exists()) {
                val arr = JSONArray(file.readText())
                for (i in 0 until arr.length()) items.add(SavedBook.fromJson(arr.getJSONObject(i)))
            }
        } catch (_: Exception) {
        }
    }

    @Synchronized fun all(): List<SavedBook> = items.sortedByDescending { it.addedAt }
    @Synchronized fun has(key: String): Boolean = items.any { it.key == key }

    /** Ekliyse çıkarır, değilse ekler. Yeni durumu döndürür (true = kayıtlı). */
    fun toggle(b: SavedBook): Boolean {
        val now = synchronized(this) {
            if (items.any { it.key == b.key }) { items.removeAll { it.key == b.key }; false }
            else { items.add(b); true }
        }
        changed()
        return now
    }

    fun remove(key: String) {
        synchronized(this) { items.removeAll { it.key == key } }
        changed()
    }

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    private fun changed() {
        val json = synchronized(this) { JSONArray().apply { items.forEach { put(it.toJson()) } }.toString() }
        io.execute {
            try {
                val tmp = File(file.parentFile, "saved.json.tmp")
                tmp.writeText(json)
                tmp.renameTo(file)
            } catch (_: Exception) {
            }
        }
        main.post { listeners.toList().forEach { it() } }
    }
}

fun Context.toggleSaved(b: SavedBook) {
    val on = Saved.toggle(b)
    toast(if (on) "🔖 Kaydedilenlere eklendi" else "Kaydedilenlerden çıkarıldı")
}
