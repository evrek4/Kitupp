package com.evrek.kitupp

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.text.InputType
import android.util.LruCache
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class PdfReaderActivity : AppCompatActivity() {

    private lateinit var book: Book
    private lateinit var pager: ViewPager2
    private lateinit var toolbar: MaterialToolbar
    private lateinit var bottomBar: View
    private lateinit var pageText: TextView
    private lateinit var pageChip: TextView
    private lateinit var seek: SeekBar

    private var fd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private var pageCount = 0
    private val renderLock = Any()
    private lateinit var executor: ExecutorService
    private val cache = object : LruCache<Int, Bitmap>((Runtime.getRuntime().maxMemory() / 5).toInt()) {
        override fun sizeOf(key: Int, value: Bitmap) = value.byteCount
    }
    private var night = false
    private var uiVisible = true
    private val adapter = PageAdapter()

    private val notesLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val d = r.data
        if (r.resultCode == RESULT_OK && d != null && pageCount > 0) {
            pager.setCurrentItem(d.getIntExtra("pos", 0).coerceIn(0, pageCount - 1), false)
        }
    }

    private val invert = ColorMatrixColorFilter(
        ColorMatrix(
            floatArrayOf(
                -0.87f, 0f, 0f, 0f, 235f,
                0f, -0.87f, 0f, 0f, 228f,
                0f, 0f, -0.87f, 0f, 220f,
                0f, 0f, 0f, 1f, 0f,
            )
        )
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val b = intent.getStringExtra("id")?.let { Library.get(it) }
        if (b == null) { finish(); return }
        book = b
        setContentView(R.layout.activity_pdf_reader)
        fitSystemBars()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        executor = Executors.newSingleThreadExecutor()

        pager = findViewById(R.id.pager)
        toolbar = findViewById(R.id.toolbar)
        bottomBar = findViewById(R.id.bottomBar)
        pageText = findViewById(R.id.pageText)
        pageChip = findViewById(R.id.pageChip)
        seek = findViewById(R.id.seek)

        toolbar.title = book.title
        toolbar.setNavigationOnClickListener { finish() }
        toolbar.inflateMenu(R.menu.pdf_reader)
        toolbar.setOnMenuItemClickListener {
            when (it.itemId) {
                R.id.action_goto -> { askPage(); true }
                R.id.action_star -> { addPageNote(); true }
                R.id.action_notes -> {
                    notesLauncher.launch(android.content.Intent(this, NotesActivity::class.java).putExtra("bookId", book.id)); true
                }
                R.id.action_night -> {
                    night = !night
                    Prefs.setBool(this, "pdf_night", night)
                    adapter.notifyDataSetChanged(); true
                }
                R.id.action_orientation -> {
                    val vertical = pager.orientation != ViewPager2.ORIENTATION_VERTICAL
                    Prefs.setBool(this, "pdf_vertical", vertical)
                    pager.orientation = if (vertical) ViewPager2.ORIENTATION_VERTICAL else ViewPager2.ORIENTATION_HORIZONTAL
                    toast(if (vertical) t(R.string.scroll_vertical) else t(R.string.scroll_horizontal))
                    true
                }
                else -> false
            }
        }
        night = Prefs.bool(this, "pdf_night")
        pager.orientation = if (Prefs.bool(this, "pdf_vertical")) ViewPager2.ORIENTATION_VERTICAL else ViewPager2.ORIENTATION_HORIZONTAL
        pager.offscreenPageLimit = 1

        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser) pageText.text = "${p + 1} / $pageCount"
            }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) { pager.setCurrentItem(s.progress, false) }
        })

        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    val f = openBookFd(book) ?: return@withContext false
                    fd = f
                    renderer = PdfRenderer(f)
                    pageCount = renderer!!.pageCount
                    true
                } catch (e: Exception) {
                    false
                }
            }
            findViewById<ProgressBar>(R.id.loading).visibility = View.GONE
            if (!ok || pageCount == 0) {
                toast(t(R.string.pdf_open_failed))
                finish()
                return@launch
            }
            book.total = pageCount
            seek.max = (pageCount - 1).coerceAtLeast(0)
            pager.adapter = adapter
            pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) = onPage(position)
            })
            val jp = intent.getIntExtra("jumpPos", -1)
            val start = (if (jp >= 0) jp else book.position).coerceIn(0, pageCount - 1)
            pager.setCurrentItem(start, false)
            onPage(start)
        }
    }

    private fun onPage(position: Int) {
        pageText.text = "${position + 1} / $pageCount"
        pageChip.text = "${position + 1} / $pageCount"
        seek.progress = position
        book.position = position
        book.total = pageCount
        book.lastOpened = System.currentTimeMillis()
        Library.update(book)
    }

    private fun toggleUi() {
        uiVisible = !uiVisible
        val v = if (uiVisible) View.VISIBLE else View.GONE
        toolbar.visibility = v
        bottomBar.visibility = v
        pageChip.visibility = if (uiVisible) View.GONE else View.VISIBLE
    }

    private fun onTap(x: Float) {
        val cur = pager.currentItem
        when {
            x < 0.25f && cur > 0 -> pager.setCurrentItem(cur - 1, true)
            x > 0.75f && cur < pageCount - 1 -> pager.setCurrentItem(cur + 1, true)
            else -> toggleUi()
        }
    }

    private fun addPageNote() {
        if (pageCount == 0) return
        val page = pager.currentItem
        val input = EditText(this).apply {
            hint = t(R.string.page_note_hint)
            minLines = 3
            gravity = android.view.Gravity.TOP
        }
        val box = FrameLayout(this).apply {
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(t(R.string.page_note_title, page + 1))
            .setView(box)
            .setPositiveButton(t(R.string.save)) { _, _ ->
                val txt = input.text.toString().trim().ifEmpty { t(R.string.page_marked, page + 1) }
                Notes.add(Note(bookId = book.id, bookTitle = book.title, text = txt, position = page, format = "pdf"))
                toast(t(R.string.note_added))
            }
            .setNegativeButton(t(R.string.cancel), null)
            .show()
    }

    private fun askPage() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "1 - $pageCount"
        }
        val box = FrameLayout(this).apply {
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(t(R.string.goto_page))
            .setView(box)
            .setPositiveButton(t(R.string.go)) { _, _ ->
                val n = input.text.toString().toIntOrNull() ?: return@setPositiveButton
                pager.setCurrentItem((n - 1).coerceIn(0, pageCount - 1), false)
            }
            .setNegativeButton(t(R.string.cancel), null)
            .show()
    }

    private fun render(index: Int, targetWidth: Int): Bitmap? = synchronized(renderLock) {
        val r = renderer ?: return null
        try {
            r.openPage(index).use { page ->
                val w = targetWidth.coerceIn(400, 2000)
                val h = (w.toFloat() * page.height / page.width).toInt().coerceIn(100, 4000)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bmp
            }
        } catch (e: Throwable) {
            null
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::executor.isInitialized) executor.shutdownNow()
        synchronized(renderLock) {
            try { renderer?.close() } catch (_: Exception) {}
            try { fd?.close() } catch (_: Exception) {}
            renderer = null
        }
        cache.evictAll()
    }

    inner class PageAdapter : RecyclerView.Adapter<PageAdapter.H>() {
        inner class H(val img: ZoomImageView) : RecyclerView.ViewHolder(img) {
            @Volatile var bound = -1
        }

        override fun getItemCount() = pageCount

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): H {
            val v = ZoomImageView(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                onTap = { x -> this@PdfReaderActivity.onTap(x) }
            }
            return H(v)
        }

        override fun onBindViewHolder(h: H, position: Int) {
            h.bound = position
            h.img.colorFilter = if (night) invert else null
            h.img.setBackgroundColor(if (night) Color.rgb(20, 18, 16) else Color.rgb(42, 38, 34))
            val cached = cache.get(position)
            h.img.setImageBitmap(cached)
            if (cached != null) return
            val width = (pager.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) * 3 / 2
            if (executor.isShutdown) return
            executor.execute {
                if (h.bound != position) return@execute
                val bmp = cache.get(position) ?: render(position, width)?.also { cache.put(position, it) }
                if (bmp != null) {
                    h.img.post { if (h.bound == position) h.img.setImageBitmap(bmp) }
                }
            }
        }
    }
}
