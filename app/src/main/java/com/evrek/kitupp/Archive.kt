package com.evrek.kitupp

import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.Serializable
import java.net.URLEncoder

data class ArchiveItem(
    val id: String,
    val title: String,
    val creator: String,
    val year: String,
) : Serializable {
    val cover: String get() = "https://archive.org/services/img/$id"
    val pageUrl: String get() = "https://archive.org/details/$id"
}

data class ArchiveFile(
    val name: String,
    val format: String,
    val size: Long,
    val url: String,
) {
    /** Uzantısız ad: aynı kitabın EPUB ve PDF'ini gruplamak için */
    val base: String get() = name.substringAfterLast('/').substringBeforeLast('.')
    val key: String get() = url
    val sizeText: String
        get() = when {
            size <= 0 -> ""
            size < 1024 * 1024 -> "${size / 1024} KB"
            else -> String.format(java.util.Locale("tr"), "%.1f MB", size / 1048576.0)
        }
}

data class ArchiveDetail(
    val title: String,
    val creator: String,
    val info: List<Pair<String, String>>,
    val files: List<ArchiveFile>,
)

/** archive.org (Internet Archive) üzerinden ücretsiz, indirilebilir kitaplar */
object Archive {

    val languages: List<Pair<String, String?>> = listOf(
        "Türkçe" to "tur OR Turkish OR Türkçe",
        "Kürtçe" to "kur OR kmr OR ckb OR Kurdish OR Kurmanji OR Kurdî OR Kurdi",
        "Osmanlıca" to "ota OR \"Ottoman Turkish\" OR Osmanlıca",
        "Azerice" to "aze OR azb OR Azerbaijani",
        "Arapça" to "ara OR Arabic",
        "Farsça" to "per OR fas OR Persian",
        "İngilizce" to "eng OR English",
        "Tüm diller" to null,
    )

    fun searchUrl(query: String?, lang: String?, page: Int): String {
        val parts = ArrayList<String>()
        if (!query.isNullOrBlank()) parts.add("(" + query.trim().replace(Regex("[\"():]"), " ") + ")")
        parts.add("mediatype:texts")
        parts.add("format:(EPUB OR \"Text PDF\" OR PDF)")
        if (lang != null) parts.add("language:($lang)")
        parts.add("NOT access-restricted-item:true")
        val q = parts.joinToString(" AND ")
        return "https://archive.org/advancedsearch.php?q=" + URLEncoder.encode(q, "UTF-8") +
            "&fl%5B%5D=identifier&fl%5B%5D=title&fl%5B%5D=creator&fl%5B%5D=year" +
            "&sort%5B%5D=downloads+desc&rows=60&page=$page&output=json"
    }

    private fun get(url: String): String {
        val req = Request.Builder().url(url)
            .header("User-Agent", "Kitupp/1.0 (Android e-kitap okuyucu)")
            .build()
        Net.client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("archive.org hatası: ${resp.code}")
            return resp.body?.string() ?: throw IOException("Boş yanıt")
        }
    }

    private fun str(o: JSONObject, key: String): String {
        val v = o.opt(key) ?: return ""
        return when (v) {
            is JSONArray -> (0 until v.length()).joinToString(", ") { v.optString(it) }.take(200)
            else -> v.toString()
        }.trim()
    }

    fun search(query: String?, lang: String?, page: Int): List<ArchiveItem> {
        val json = JSONObject(get(searchUrl(query, lang, page)))
        val docs = json.optJSONObject("response")?.optJSONArray("docs") ?: return emptyList()
        return (0 until docs.length()).mapNotNull { i ->
            val d = docs.optJSONObject(i) ?: return@mapNotNull null
            val id = str(d, "identifier")
            if (id.isEmpty()) null else ArchiveItem(id, str(d, "title").ifEmpty { id }, str(d, "creator"), str(d, "year"))
        }
    }

    fun detail(item: ArchiveItem): ArchiveDetail {
        val json = JSONObject(get("https://archive.org/metadata/" + URLEncoder.encode(item.id, "UTF-8")))
        val md = json.optJSONObject("metadata") ?: JSONObject()
        val files = ArrayList<ArchiveFile>()
        val arr = json.optJSONArray("files") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val f = arr.optJSONObject(i) ?: continue
            if (f.optString("private") == "true") continue
            val name = f.optString("name")
            val fmt = f.optString("format")
            val lower = name.lowercase()
            val kind = when {
                lower.endsWith(".epub") && !fmt.contains("Encrypted", true) && !lower.contains("_lcp") -> "epub"
                lower.endsWith(".pdf") && !fmt.contains("Encrypted", true) -> "pdf"
                else -> null
            } ?: continue
            val url = "https://archive.org/download/" + enc(item.id) + "/" + name.split('/').joinToString("/") { enc(it) }
            files.add(ArchiveFile(name, kind, f.optString("size").toLongOrNull() ?: 0L, url))
        }
        val info = ArrayList<Pair<String, String>>()
        str(md, "creator").takeIf { it.isNotEmpty() }?.let { info.add("Yazar" to it) }
        str(md, "date").ifEmpty { str(md, "year") }.takeIf { it.isNotEmpty() }?.let { info.add("Tarih" to it) }
        str(md, "language").takeIf { it.isNotEmpty() }?.let { info.add("Dil" to it) }
        str(md, "publisher").takeIf { it.isNotEmpty() }?.let { info.add("Yayınevi" to it) }
        val desc = str(md, "description").replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
        if (desc.isNotEmpty() && desc != str(md, "title")) info.add("Açıklama" to desc.take(300))
        return ArchiveDetail(str(md, "title").ifEmpty { item.title }, str(md, "creator"), info, files)
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}
