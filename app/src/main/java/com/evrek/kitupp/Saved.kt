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
    fun gutenbergBook() = GutenbergBook(ref.toIntOrNull() ?: 0, title, creator)
    val sourceName: String
        get() = when (source) {
            "turuz" -> "Turuz"
            "gutenberg" -> "Project Gutenberg"
            else -> "Internet Archive"
        }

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
        fun of(b: GutenbergBook) = SavedBook("gb:" + b.id, "gutenberg", b.title, b.author, b.cover, b.id.toString())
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

/**
 * Hakkında penceresi: kaynaklar ve sürüm. Sürüm satırına basılı tutunca kişisel kaynak
 * (Turuz) için aktarıcı adresi girilebilir; adres girilmezse Turuz tamamen gizli kalır.
 */
object AboutDialog {
    fun show(ctx: Context, onChanged: () -> Unit) {
        val version = try {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
        } catch (_: Exception) { "" }
        val pad = (20 * ctx.resources.displayMetrics.density).toInt()
        val box = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        box.addView(android.widget.TextView(ctx).apply {
            text = "Basit ve kullanışlı e-kitap okuyucu.\n\n" +
                "Telefondaki PDF, EPUB ve TXT dosyalarını okur.\n\n" +
                "Keşfet bölümündeki ücretsiz kitaplar şu kaynaklardan gelir:\n" +
                "• Internet Archive (archive.org)\n" +
                "• Project Gutenberg (gutenberg.org)\n\n" +
                "Kitapların hakları sahiplerine aittir; uygulama yalnızca bu kaynakların herkese açık arama ve indirme hizmetlerini kullanır."
            textSize = 14f
        })
        val ver = android.widget.TextView(ctx).apply {
            text = "Sürüm $version"
            alpha = 0.6f
            setPadding(0, pad, 0, 0)
        }
        box.addView(ver)
        val dialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
            .setTitle("Kitupp")
            .setView(box)
            .setPositiveButton("Tamam", null)
            .create()
        ver.setOnLongClickListener {
            dialog.dismiss()
            personal(ctx, onChanged)
            true
        }
        dialog.show()
    }

    private fun personal(ctx: Context, onChanged: () -> Unit) {
        val pad = (20 * ctx.resources.displayMetrics.density).toInt()
        val input = android.widget.EditText(ctx).apply {
            hint = "Kişisel aktarıcı adresi"
            setText(if (Prefs.bool(ctx, "turuz_on")) Prefs.str(ctx, "gas_url") ?: "" else "")
            isSingleLine = true
        }
        val box = android.widget.FrameLayout(ctx).apply { setPadding(pad, pad / 2, pad, 0); addView(input) }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
            .setTitle("Kişisel kaynak")
            .setView(box)
            .setPositiveButton("Kaydet") { _, _ ->
                val u = input.text.toString().trim()
                if (u.startsWith("https://script.google.com/")) {
                    Prefs.setStr(ctx, "gas_url", u)
                    Prefs.setBool(ctx, "turuz_on", true)
                    TuruzHeaders.gasUrl = u
                    ctx.toast("Kişisel kaynak açıldı")
                } else {
                    Prefs.setBool(ctx, "turuz_on", false)
                    TuruzHeaders.gasUrl = null
                    ctx.toast(if (u.isEmpty()) "Kişisel kaynak kapatıldı" else "Geçersiz adres")
                }
                onChanged()
            }
            .setNegativeButton("Vazgeç", null)
            .show()
    }
}
