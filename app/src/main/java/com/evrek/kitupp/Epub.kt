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
