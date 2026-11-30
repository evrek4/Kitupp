package com.evrek.kitupp

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.File
import java.io.IOException
import java.io.Serializable
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class TuruzItem(val title: String, val url: String, val cover: String?) : Serializable

data class TuruzDetail(
    val title: String,
    val pdfUrl: String?,
    val readUrl: String?,
    val cover: String?,
    val info: List<Pair<String, String>>,
    val author: String,
)

object Turuz {
    const val BASE = "https://turuz.com"
    const val UA = "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

    val categories: List<Pair<String, Int?>> = listOf(
        "Yeni" to null,
        "Şiir" to 16,
        "Türkoloji" to 5,
        "Dil Dilçilik" to 8,
        "Sözlük" to 2,
        "Folklor" to 6,
        "Mitoloji" to 20,
        "Dede Korkut" to 21,
        "Şehriyar" to 9,
        "Felsefe" to 15,
        "El Yazıları" to 3,
        "Atalar Sözü" to 22,
        "Bayatılar" to 24,
        "Tapmaca" to 25,
        "Çocuklar" to 18,
        "Gülmece" to 23,
        "Müzik" to 7,
        "Novhe" to 26,
        "Her Konudan" to 17,
        "El Bilimi Dergisi" to 27,
    )

    val client: OkHttpClient get() = Net.client

    fun listUrl(category: Int?, page: Int): String = when {
        category == null && page <= 1 -> "$BASE/"
        category == null -> "$BASE/index/default/page/$page"
        page <= 1 -> "$BASE/book/list/category/$category"
        else -> "$BASE/book/list/category/$category/page/$page"
    }

    fun searchUrl(q: String) = "$BASE/search?q=" + URLEncoder.encode(q.trim(), "UTF-8")

    fun fetch(url: String): Document {
        val req = Request.Builder().url(url)
            .header("User-Agent", UA)
            .header("Accept-Language", "tr,az;q=0.9,en;q=0.5")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                val body = try { resp.body?.string().orEmpty() } catch (_: Exception) { "" }
                val title = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                    .find(body)?.groupValues?.get(1)?.trim()?.replace(Regex("\\s+"), " ")?.take(70).orEmpty()
                val cf = resp.header("cf-mitigated")?.let { " cf:$it" }.orEmpty()
                val ray = resp.header("cf-ray")?.substringAfter('-')?.let { " $it" }.orEmpty()
                val country = when {
                    body.contains("1009") -> " (ÜLKE ENGELİ)"
                    body.contains("1020") -> " (WAF kuralı)"
                    body.contains("challenge", true) || body.contains("Just a moment", true) -> " (bot doğrulaması)"
                    else -> ""
                }
                throw IOException("Sunucu ${resp.code}$cf$ray$country «$title»")
            }
            val html = resp.body?.string() ?: throw IOException("Boş yanıt")
            return Jsoup.parse(html, if (resp.request.url.host.endsWith("turuz.com")) resp.request.url.toString() else url)
        }
    }

    /** Google çeviri vekilinden gelen adresleri asıl turuz.com adresine çevirir */
    fun norm(u: String): String {
        val h = u.toHttpUrlOrNull() ?: return u
        if (!h.host.endsWith(".translate.goog")) return u
        val orig = h.host.removeSuffix(".translate.goog")
            .replace("--", "\u0000").replace('-', '.').replace("\u0000", "-")
        val b = h.newBuilder().host(orig)
        for (name in h.queryParameterNames) if (name.startsWith("_x_tr_")) b.removeAllQueryParameters(name)
        return b.build().toString()
    }

    fun parseList(doc: Document): List<TuruzItem> {
        val map = LinkedHashMap<String, TuruzItem>()
        for (a in doc.select("a[href*=/book/title/]")) {
            if (a.closest(".page-topmenu, .navbar, .bxslider, .slider-box") != null) continue
            val url = norm(a.absUrl("href")).substringBefore('#')
            if (url.isEmpty()) continue
            val img = a.selectFirst("img")
            val cover = img?.let { i ->
                norm(i.absUrl("data-src").ifEmpty { i.absUrl("src") }).ifEmpty { null }
            }
            val t = (img?.attr("alt")?.takeIf { it.isNotBlank() }
                ?: a.attr("title").takeIf { it.isNotBlank() }
                ?: a.text()).trim()
            val old = map[url]
            map[url] = if (old == null) {
                TuruzItem(t.ifEmpty { titleFromUrl(url) }, url, cover)
            } else {
                TuruzItem(
                    if (old.title == titleFromUrl(url) && t.isNotEmpty()) t else old.title,
                    url,
                    old.cover ?: cover,
                )
            }
        }
        return map.values.toList()
    }

    fun titleFromUrl(url: String): String {
        val slug = url.substringAfter("/book/title/").substringBefore('?')
        return try {
            URLDecoder.decode(slug, "UTF-8").replace("-", " - ").replace(Regex("\\s+"), " ").trim()
        } catch (_: Exception) {
            slug
        }
    }

    fun detail(item: TuruzItem): TuruzDetail {
        val doc = fetch(item.url)
        val links = doc.select("a[href]")
        val pdf = links.map { norm(it.absUrl("href")) }
            .firstOrNull { it.substringBefore('?').lowercase().endsWith(".pdf") }
        val read = links.firstOrNull { it.attr("href").contains("/index/view/") }?.absUrl("href")?.let { norm(it) }
        val cover = doc.select("img[src*=source-thumb]").firstOrNull()?.absUrl("src")?.let { norm(it) }
            ?: doc.selectFirst("meta[property=og:image]")?.attr("content")?.ifEmpty { null }
            ?: item.cover

        val info = ArrayList<Pair<String, String>>()
        for (tr in doc.select("tr")) {
            val cells = tr.select("th,td")
            if (cells.size < 2) continue
            val k = cells[0].text().trim().trimEnd(':', ' ')
            val v = cells[1].text().trim()
            if (k.isEmpty() || v.isEmpty() || k.length > 30 || v.length > 200) continue
            if (v.equals("İndir", true) || v.equals("Okuma", true) || k.equals("İndir", true)) continue
            if (info.none { it.first == k }) info.add(k to v)
        }
        val author = info.firstOrNull {
            val k = it.first.lowercase()
            k.contains("yazar") || k.contains("müəllif") || k.contains("author")
        }?.second.orEmpty()
        return TuruzDetail(item.title, pdf, read, cover, info.take(10), author)
    }
}

object Downloads {
    /** sayfa adresi -> yüzde (0..100) */
    val progress = MutableStateFlow<Map<String, Int>>(emptyMap())
    /** sayfa adresi, kitap (başarısızsa null) */
    val done = MutableSharedFlow<Pair<String, Book?>>(extraBufferCapacity = 16)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun isRunning(key: String) = progress.value.containsKey(key)

    private fun set(key: String, v: Int?) {
        val m = progress.value.toMutableMap()
        if (v == null) m.remove(key) else m[key] = v
        progress.value = m
    }

    fun start(context: Context, item: TuruzItem, detail: TuruzDetail) {
        val pdfUrl = detail.pdfUrl ?: return
        start(context, item.url, item.title, detail.author, pdfUrl, "pdf", item.url)
    }

    /**
     * Genel indirme. [key] indirmeyi ve kitaplıktaki kaydı tanımlar (Book.sourceUrl).
     */
    fun start(context: Context, key: String, title: String, author: String, fileUrl: String, format: String, referer: String?) {
        val ctx = context.applicationContext
        if (isRunning(key)) return
        set(key, 0)
        scope.launch {
            val book = try {
                download(ctx, key, title, author, fileUrl, format, referer)
            } catch (e: Exception) {
                null
            }
            set(key, null)
            done.tryEmit(key to book)
            launch(Dispatchers.Main) {
                ctx.toast(if (book != null) t(R.string.downloaded, book.title) else t(R.string.download_failed, title))
            }
            if (book != null) Covers.ensure(ctx, book)
        }
    }

    private fun download(ctx: Context, key: String, title: String, author: String, fileUrl: String, format: String, referer: String?): Book {
        val rb = Request.Builder().url(fileUrl).header("User-Agent", Turuz.UA)
        if (referer != null) rb.header("Referer", referer)
        val req = rb.build()
        val dir = File(ctx.filesDir, "books").apply { mkdirs() }
        val base = safeFileName(title)
        var out = File(dir, "$base.$format")
        var n = 2
        while (out.exists()) out = File(dir, "$base ($n).$format").also { n++ }
        val tmp = File(dir, out.name + ".part")
        Net.client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val body = resp.body ?: throw IOException("Boş yanıt")
            val total = body.contentLength()
            var read = 0L
            var last = -1
            body.byteStream().use { input ->
                tmp.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val r = input.read(buf)
                        if (r < 0) break
                        output.write(buf, 0, r)
                        read += r
                        val pct = if (total > 0) (read * 100 / total).toInt() else -1
                        if (pct != last) { last = pct; set(key, pct) }
                    }
                }
            }
        }
        val head = ByteArray(5)
        tmp.inputStream().use { it.read(head) }
        val sig = String(head, Charsets.ISO_8859_1)
        val ok = when (format) {
            "pdf" -> sig.startsWith("%PDF")
            "epub" -> sig.startsWith("PK")
            else -> true
        }
        if (!ok) {
            tmp.delete()
            throw IOException("İnen dosya beklenen biçimde değil")
        }
        if (!tmp.renameTo(out)) throw IOException("Dosya kaydedilemedi")
        val book = Book(
            id = idFor(out.absolutePath),
            title = title,
            author = author,
            uri = out.absolutePath,
            format = format,
            sourceUrl = key,
        )
        return Library.add(book)
    }
}
