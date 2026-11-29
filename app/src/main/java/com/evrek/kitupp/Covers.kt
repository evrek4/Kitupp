package com.evrek.kitupp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Collections

object Covers {
    private val tried = Collections.synchronizedSet(HashSet<String>())

    fun needs(book: Book): Boolean =
        (book.cover == null || !File(book.cover!!).exists()) && book.format != "txt" && !tried.contains(book.id)

    suspend fun ensure(ctx: Context, book: Book) = withContext(Dispatchers.IO) {
        if (!needs(book)) return@withContext
        tried.add(book.id)
        val dir = File(ctx.filesDir, "covers").apply { mkdirs() }
        val out = File(dir, book.id + ".jpg")
        val ok = try {
            when (book.format) {
                "pdf" -> pdfCover(ctx, book, out)
                "epub" -> epubCover(ctx, book, out)
                else -> false
            }
        } catch (_: Throwable) {
            false
        }
        val fresh = Library.get(book.id) ?: return@withContext
        if (ok) fresh.cover = out.absolutePath
        if (book.total > 0 && fresh.total == 0) fresh.total = book.total
        if (book.author.isNotEmpty() && fresh.author.isEmpty()) fresh.author = book.author
        Library.update(fresh)
    }

    private fun pdfCover(ctx: Context, book: Book, out: File): Boolean {
        val fd = ctx.openBookFd(book) ?: return false
        fd.use {
            PdfRenderer(it).use { r ->
                book.total = r.pageCount
                if (r.pageCount == 0) return false
                r.openPage(0).use { page ->
                    val w = 360
                    val h = (w.toFloat() * page.height / page.width).toInt().coerceIn(200, 900)
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    out.outputStream().use { o -> bmp.compress(Bitmap.CompressFormat.JPEG, 85, o) }
                    bmp.recycle()
                }
            }
        }
        return true
    }

    private fun epubCover(ctx: Context, book: Book, out: File): Boolean {
        val epub = Epub.open(ctx, book)
        book.total = epub.chapters.size
        if (epub.author.isNotEmpty()) book.author = epub.author
        val f = epub.cover ?: return false
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, opts)
        var sample = 1
        while (opts.outWidth / (sample * 2) >= 360) sample *= 2
        val bmp = BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return false
        out.outputStream().use { o -> bmp.compress(Bitmap.CompressFormat.JPEG, 85, o) }
        bmp.recycle()
        return true
    }
}
