package com.evrek.kitupp

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.widget.Toast
import coil.ImageLoader
import coil.ImageLoaderFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.Executors

class App : Application(), ImageLoaderFactory {
    companion object {
        lateinit var instance: App
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        Library.init(this)
        Notes.init(this)
        Saved.init(this)
        TuruzHeaders.workerUrl = Prefs.str(this, "worker_url") ?: Prefs.str(this, "worker_default")
        Prefs.setStr(this, "gas_default", null)
        TuruzHeaders.gasUrl = if (Prefs.bool(this, "turuz_on")) Prefs.str(this, "gas_url") else null
        // Ortak aktarıcı adresi repodan okunur; kullanıcı kendi adresini girmediyse o kullanılır
        val app = this
        Thread {
            try {
                val req = okhttp3.Request.Builder()
                    .url("https://raw.githubusercontent.com/evrek4/Kitupp/main/worker/url.txt").build()
                Net.client.newCall(req).execute().use { r ->
                    val u = r.body?.string()?.trim().orEmpty()
                    if (r.isSuccessful && u.startsWith("https://") && u.endsWith(".workers.dev")) {
                        Prefs.setStr(app, "worker_default", u)
                        if (Prefs.str(app, "worker_url") == null) TuruzHeaders.workerUrl = u
                    }
                }
            } catch (_: Exception) {
            }
        }.start()
    }

    // Kapak resimleri de aynı engel aşan bağlantıdan insin
    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this).okHttpClient { Net.client }.build()
}

data class Book(
    val id: String,
    var title: String,
    var author: String = "",
    val uri: String,
    val format: String,
    var cover: String? = null,
    var position: Int = 0,
    var scroll: Float = 0f,
    var total: Int = 0,
    val addedAt: Long = System.currentTimeMillis(),
    var lastOpened: Long = 0L,
    var sourceUrl: String? = null,
) {
    /** 0..100 */
    val progress: Int
        get() {
            if (lastOpened == 0L || total <= 0) return 0
            val p = if (format == "pdf") (position + 1f) / total else (position + scroll) / total
            return (p * 100).toInt().coerceIn(0, 100)
        }

    val isLocalCopy: Boolean get() = uri.startsWith("/")

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("title", title); put("author", author); put("uri", uri)
        put("format", format); put("cover", cover ?: ""); put("position", position)
        put("scroll", scroll.toDouble()); put("total", total); put("addedAt", addedAt)
        put("lastOpened", lastOpened); put("sourceUrl", sourceUrl ?: "")
    }

    companion object {
        fun fromJson(o: JSONObject) = Book(
            id = o.getString("id"),
            title = o.optString("title"),
            author = o.optString("author"),
            uri = o.getString("uri"),
            format = o.optString("format", "pdf"),
            cover = o.optString("cover").ifEmpty { null },
            position = o.optInt("position"),
            scroll = o.optDouble("scroll", 0.0).toFloat(),
            total = o.optInt("total"),
            addedAt = o.optLong("addedAt", System.currentTimeMillis()),
            lastOpened = o.optLong("lastOpened"),
            sourceUrl = o.optString("sourceUrl").ifEmpty { null },
        )
    }
}

object Library {
    private lateinit var file: File
    private val books = mutableListOf<Book>()
    private val listeners = mutableSetOf<() -> Unit>()
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    fun init(ctx: Context) {
        file = File(ctx.filesDir, "library.json")
        books.clear()
        try {
            if (file.exists()) {
                val arr = JSONArray(file.readText())
                for (i in 0 until arr.length()) books.add(Book.fromJson(arr.getJSONObject(i)))
            }
        } catch (_: Exception) {
        }
    }

    @Synchronized fun all(): List<Book> = books.toList()
    @Synchronized fun get(id: String): Book? = books.firstOrNull { it.id == id }
    @Synchronized fun findBySource(url: String): Book? = books.firstOrNull { it.sourceUrl == url }

    /** Varsa mevcut kaydı döndürür. */
    fun add(book: Book): Book {
        val existing = synchronized(this) {
            val e = books.firstOrNull { it.id == book.id }
            if (e == null) books.add(book)
            e
        }
        if (existing != null) return existing
        changed()
        return book
    }

    fun addAll(list: List<Book>): Int {
        var n = 0
        synchronized(this) {
            for (b in list) if (books.none { it.id == b.id }) { books.add(b); n++ }
        }
        if (n > 0) changed()
        return n
    }

    fun update(book: Book) {
        synchronized(this) {
            val i = books.indexOfFirst { it.id == book.id }
            if (i >= 0) books[i] = book else return
        }
        changed()
    }

    fun remove(ctx: Context, book: Book) {
        synchronized(this) { books.removeAll { it.id == book.id } }
        if (book.isLocalCopy && book.uri.startsWith(ctx.filesDir.absolutePath)) File(book.uri).delete()
        book.cover?.let { File(it).delete() }
        File(ctx.cacheDir, "epub/${book.id}").deleteRecursively()
        Notes.removeBook(book.id)
        if (!book.isLocalCopy) {
            try {
                ctx.contentResolver.releasePersistableUriPermission(
                    Uri.parse(book.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {
            }
        }
        changed()
    }

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    private fun changed() {
        val json = synchronized(this) { JSONArray().apply { books.forEach { put(it.toJson()) } }.toString() }
        io.execute {
            try {
                val tmp = File(file.parentFile, "library.json.tmp")
                tmp.writeText(json)
                tmp.renameTo(file)
            } catch (_: Exception) {
            }
        }
        main.post { listeners.toList().forEach { it() } }
    }
}

// ---------- yardımcılar ----------

fun idFor(s: String): String {
    val d = MessageDigest.getInstance("MD5").digest(s.toByteArray())
    return d.joinToString("") { "%02x".format(it) }.take(16)
}

fun formatOf(name: String?, mime: String? = null): String? {
    val n = name?.lowercase() ?: ""
    return when {
        n.endsWith(".pdf") -> "pdf"
        n.endsWith(".epub") -> "epub"
        n.endsWith(".txt") -> "txt"
        mime == "application/pdf" -> "pdf"
        mime == "application/epub+zip" -> "epub"
        mime == "text/plain" -> "txt"
        else -> null
    }
}

fun Context.displayName(uri: Uri): String? {
    if (uri.scheme == "file") return uri.lastPathSegment
    return try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (_: Exception) {
        null
    } ?: uri.lastPathSegment?.substringAfterLast('/')
}

fun Context.openBookFd(book: Book): ParcelFileDescriptor? =
    if (book.isLocalCopy) ParcelFileDescriptor.open(File(book.uri), ParcelFileDescriptor.MODE_READ_ONLY)
    else contentResolver.openFileDescriptor(Uri.parse(book.uri), "r")

fun Context.openBookStream(book: Book): InputStream? =
    if (book.isLocalCopy) File(book.uri).inputStream()
    else contentResolver.openInputStream(Uri.parse(book.uri))

fun cleanTitle(fileName: String): String =
    fileName.substringBeforeLast('.').replace('_', ' ').trim()

fun safeFileName(s: String): String =
    s.replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), "_").trim().take(120).ifEmpty { "kitap" }

fun Context.openBook(book: Book) {
    val cls = if (book.format == "pdf") PdfReaderActivity::class.java else TextReaderActivity::class.java
    startActivity(Intent(this, cls).putExtra("id", book.id))
}

/** Çeviri metni (telefonun diline göre) */
fun t(id: Int, vararg args: Any): String = App.instance.getString(id, *args)

fun Context.toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

object Prefs {
    private fun p(ctx: Context) = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE)
    fun bool(ctx: Context, key: String, def: Boolean = false) = p(ctx).getBoolean(key, def)
    fun setBool(ctx: Context, key: String, v: Boolean) = p(ctx).edit().putBoolean(key, v).apply()
    fun int(ctx: Context, key: String, def: Int) = p(ctx).getInt(key, def)
    fun setInt(ctx: Context, key: String, v: Int) = p(ctx).edit().putInt(key, v).apply()
    fun str(ctx: Context, key: String): String? = p(ctx).getString(key, null)?.ifBlank { null }
    fun setStr(ctx: Context, key: String, v: String?) = p(ctx).edit().putString(key, v).apply()
}

/**
 * Android 15+ (targetSdk 35/36) uygulamayı kenardan kenara çizer; içerik durum çubuğunun
 * ve gezinme çubuğunun altına kaymasın diye kök görünüme sistem çubuğu + çentik + klavye
 * boşluğu kadar dolgu verir. Eski Android'lerde de aynı görünür.
 */
fun androidx.appcompat.app.AppCompatActivity.fitSystemBars() {
    androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
    val root = findViewById<android.view.View>(android.R.id.content)
    androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
        val bars = insets.getInsets(
            androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                androidx.core.view.WindowInsetsCompat.Type.displayCutout()
        )
        val ime = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime())
        v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
        androidx.core.view.WindowInsetsCompat.CONSUMED
    }
    androidx.core.view.ViewCompat.requestApplyInsets(root)
}
