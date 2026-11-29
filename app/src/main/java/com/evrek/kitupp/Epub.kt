package com.evrek.kitupp

import android.content.Context
import android.net.Uri
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.parser.Parser
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream

class EpubBook(
    val title: String,
    val author: String,
    val chapters: List<File>,
    val cover: File?,
    /** başlık -> bölüm sırası */
    val toc: List<Pair<String, Int>>,
)

object Epub {

    fun open(ctx: Context, book: Book): EpubBook {
        val dir = File(ctx.cacheDir, "epub/${book.id}")
        val marker = File(dir, ".kitupp_ok")
        if (!marker.exists()) {
            dir.deleteRecursively()
            dir.mkdirs()
            val input = ctx.openBookStream(book) ?: throw IOException("Dosya açılamadı")
            input.use { unzip(it, dir) }
            marker.createNewFile()
        }
        val container = File(dir, "META-INF/container.xml")
        val opfPath = if (container.exists()) {
            xml(container).getElementsByTag("rootfile").firstOrNull()?.attr("full-path")
        } else null
        val opf = opfPath?.let { File(dir, it) }?.takeIf { it.exists() }
            ?: dir.walkTopDown().firstOrNull { it.extension.equals("opf", true) }
            ?: throw IOException("EPUB içeriği okunamadı")
        val base = opf.parentFile ?: dir
        val doc = xml(opf)

        val title = doc.getElementsByTag("dc:title").firstOrNull()?.text().orEmpty()
        val author = doc.getElementsByTag("dc:creator").firstOrNull()?.text().orEmpty()

        data class Item(val href: String, val type: String, val props: String)
        val manifest = HashMap<String, Item>()
        for (it in doc.getElementsByTag("item")) {
            manifest[it.attr("id")] = Item(Uri.decode(it.attr("href")), it.attr("media-type"), it.attr("properties"))
        }
        val chapters = ArrayList<File>()
        for (ref in doc.getElementsByTag("itemref")) {
            val item = manifest[ref.attr("idref")] ?: continue
            val f = File(base, item.href)
            if (f.exists()) chapters.add(f)
        }
        if (chapters.isEmpty()) {
            manifest.values.filter { it.type.contains("html") }.forEach {
                val f = File(base, it.href); if (f.exists()) chapters.add(f)
            }
        }

        // kapak
        var cover: File? = null
        val coverId = doc.getElementsByTag("meta").firstOrNull { it.attr("name") == "cover" }?.attr("content")
        val coverItem = manifest[coverId ?: ""]
            ?: manifest.values.firstOrNull { it.props.contains("cover-image") }
            ?: manifest.values.firstOrNull { it.type.startsWith("image/") && it.href.contains("cover", true) }
        if (coverItem != null && coverItem.type.startsWith("image/")) {
            cover = File(base, coverItem.href).takeIf { it.exists() }
        }

        // içindekiler (NCX veya EPUB3 nav)
        val toc = ArrayList<Pair<String, Int>>()
        fun indexOf(href: String, from: File): Int {
            val clean = Uri.decode(href.substringBefore('#'))
            if (clean.isEmpty()) return -1
            val target = File(from.parentFile, clean).canonicalPath
            return chapters.indexOfFirst { it.canonicalPath == target }
        }
        try {
            val ncxItem = manifest.values.firstOrNull { it.type == "application/x-dtbncx+xml" }
            val navItem = manifest.values.firstOrNull { it.props.split(' ').contains("nav") }
            if (navItem != null) {
                val navFile = File(base, navItem.href)
                val nav = Jsoup.parse(navFile, "UTF-8")
                val tocNav = nav.select("nav").firstOrNull { it.attr("epub:type") == "toc" } ?: nav.selectFirst("nav")
                tocNav?.select("a[href]")?.forEach { a ->
                    val i = indexOf(a.attr("href"), navFile)
                    if (i >= 0 && a.text().isNotBlank()) toc.add(a.text().trim() to i)
                }
            }
            if (toc.isEmpty() && ncxItem != null) {
                val ncxFile = File(base, ncxItem.href)
                val ncx = xml(ncxFile)
                for (np in ncx.getElementsByTag("navPoint")) {
                    val label = np.getElementsByTag("text").firstOrNull()?.text()?.trim().orEmpty()
                    val src = np.getElementsByTag("content").firstOrNull()?.attr("src").orEmpty()
                    val i = indexOf(src, ncxFile)
                    if (i >= 0 && label.isNotEmpty()) toc.add(label to i)
                }
            }
        } catch (_: Exception) {
        }

        return EpubBook(title, author, chapters, cover, toc)
    }

    /**
     * Bütün parçaları tek bir kesintisiz HTML sayfasında birleştirir. Her parça
     * <section class="kt-ch" id="kt-ch-N"> içine konur; iç bağlantılar ve id'ler buna göre yeniden yazılır.
     */
    fun combined(ctx: Context, book: Book, e: EpubBook): File {
        val dir = File(ctx.cacheDir, "epub/${book.id}")
        val out = File(dir, "kitupp_tek_v1.html")
        if (out.exists() && out.length() > 0) return out
        val index = HashMap<String, Int>()
        e.chapters.forEachIndexed { i, f -> index[f.canonicalPath] = i }
        val styleLinks = LinkedHashSet<String>()
        val inlineStyles = LinkedHashSet<String>()
        val body = StringBuilder()
        for ((i, f) in e.chapters.withIndex()) {
            val doc = try { Jsoup.parse(f, "UTF-8", Uri.fromFile(f).toString()) } catch (_: Exception) { continue }
            doc.select("link[href]").forEach { l ->
                if (l.attr("rel").contains("stylesheet", true)) styleLinks.add(l.absUrl("href"))
            }
            doc.select("style").forEach { st -> inlineStyles.add(st.data()) }
            val b = doc.body()
            b.select("script").remove()
            b.select("[id]").forEach { el -> el.attr("id", "c$i-" + el.id()) }
            b.select("a[name]").forEach { el -> el.attr("name", "c$i-" + el.attr("name")) }
            b.select("img[src]").forEach { el -> el.attr("src", el.absUrl("src")) }
            b.select("image").forEach { el ->
                val key = if (el.hasAttr("xlink:href")) "xlink:href" else "href"
                val h = el.attr(key)
                if (h.isNotEmpty()) {
                    try { el.attr(key, java.net.URI(Uri.fromFile(f).toString()).resolve(h).toString()) } catch (_: Exception) {}
                }
            }
            b.select("a[href]").forEach { a ->
                val h = a.attr("href")
                if (h.contains("://") || h.startsWith("mailto:")) return@forEach
                val path = Uri.decode(h.substringBefore('#'))
                val frag = Uri.decode(h.substringAfter('#', ""))
                val target = if (path.isEmpty()) i else index[File(f.parentFile, path).canonicalPath] ?: -1
                if (target >= 0) a.attr("href", if (frag.isEmpty()) "#kt-ch-$target" else "#c$target-$frag")
            }
            body.append("<section class=\"kt-ch\" id=\"kt-ch-").append(i).append("\" data-ch=\"").append(i).append("\">")
                .append(b.html()).append("</section>\n")
        }
        val html = StringBuilder()
        html.append("<!DOCTYPE html><html><head><meta charset=\"utf-8\">")
        html.append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
        for (l in styleLinks) html.append("<link rel=\"stylesheet\" href=\"").append(l.replace("\"", "%22")).append("\">")
        for (st in inlineStyles) html.append("<style>").append(st).append("</style>")
        html.append("</head><body>").append(body).append("</body></html>")
        out.writeText(html.toString())
        return out
    }

    private fun xml(f: File): Document = Jsoup.parse(f.readText(), "", Parser.xmlParser())

    private fun unzip(input: InputStream, dir: File) {
        val root = dir.canonicalPath + File.separator
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val out = File(dir, e.name)
                if (!out.canonicalPath.startsWith(root)) continue
                if (e.isDirectory) out.mkdirs()
                else {
                    out.parentFile?.mkdirs()
                    out.outputStream().use { zip.copyTo(it) }
                }
            }
        }
    }
}
