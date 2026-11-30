package com.evrek.kitupp

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.ActionMode
import android.view.KeyEvent
import android.view.Menu
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * EPUB ve TXT okuyucu. Kitap baştan sona tek, kesintisiz bir sayfa olarak gösterilir.
 * Konum "bölüm parçası + parçanın yüzde kaçı" olarak saklanır; yazı boyutu değişse de doğru yere döner.
 */
class TextReaderActivity : AppCompatActivity() {

    companion object {
        private const val STAR_ID = 0x5717
    }

    private lateinit var book: Book
    private lateinit var web: WebView
    private lateinit var progressText: TextView

    private var toc: List<Pair<String, Int>> = emptyList()
    private var sections = 1
    private var curSection = 0
    private var curFrac = 0f
    private var overall = 0f
    private var loaded = false
    private var lastSave = 0L
    private var startTarget: Pair<Int, Float> = 0 to 0f
    private var loadedPath: String? = null

    private val notesLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val d = r.data
        if (r.resultCode == RESULT_OK && d != null) goTo(d.getIntExtra("pos", 0), d.getFloatExtra("scroll", 0f))
    }

    private val themes = listOf(
        Triple(t(R.string.theme_light), "#FFFFFF", "#1E1E1E"),
        Triple(t(R.string.theme_sepia), "#F4ECD8", "#4A3B2A"),
        Triple(t(R.string.theme_dark), "#121212", "#D8D2C8"),
    )

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val b = intent.getStringExtra("id")?.let { Library.get(it) }
        if (b == null) { finish(); return }
        book = b
        setContentView(R.layout.activity_text_reader)
        fitSystemBars()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        toolbar.title = book.title
        toolbar.setNavigationOnClickListener { finish() }
        toolbar.inflateMenu(R.menu.text_reader)
        toolbar.setOnMenuItemClickListener {
            when (it.itemId) {
                R.id.action_star -> { saveSelection(); true }
                R.id.action_notes -> {
                    notesLauncher.launch(Intent(this, NotesActivity::class.java).putExtra("bookId", book.id)); true
                }
                R.id.action_toc -> { showToc(); true }
                R.id.action_size -> { chooseSize(); true }
                R.id.action_theme -> { chooseTheme(); true }
                else -> false
            }
        }
        progressText = findViewById(R.id.chapterText)
        progressText.setOnClickListener { showToc() }
        findViewById<ImageButton>(R.id.prev).apply {
            contentDescription = t(R.string.prev_page)
            setOnClickListener { page(-1) }
        }
        findViewById<ImageButton>(R.id.next).apply {
            contentDescription = t(R.string.next_page)
            setOnClickListener { page(1) }
        }

        web = findViewById(R.id.web)
        web.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = true
            builtInZoomControls = false
            loadWithOverviewMode = false
            useWideViewPort = false
            defaultTextEncodingName = "utf-8"
        }
        web.setBackgroundColor(Color.parseColor(themes[themeIndex()].second))
        web.addJavascriptInterface(Bridge(), "KT")
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) {
                applyStyle()
                web.evaluateJavascript(Footnotes.JS, null)
                highlightNotes()
                val (s, f) = startTarget
                web.evaluateJavascript("ktGoStable($s,$f)", null)
                loaded = true
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                // aynı sayfa içindeki bağlantılar (içindekiler vb.) çalışsın, başka dosyalara gitmesin
                if (url.scheme == "file") return url.path != loadedPath
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, url))
                } catch (_: Exception) {
                }
                return true
            }
        }

        val jp = intent.getIntExtra("jumpPos", -1)
        startTarget = if (jp >= 0) jp to intent.getFloatExtra("jumpScroll", 0f) else book.position to book.scroll
        curSection = startTarget.first
        curFrac = startTarget.second

        lifecycleScope.launch {
            val file = withContext(Dispatchers.IO) {
                try {
                    if (book.format == "epub") {
                        val e = Epub.open(this@TextReaderActivity, book)
                        toc = e.toc
                        sections = e.chapters.size.coerceAtLeast(1)
                        Epub.combined(this@TextReaderActivity, book, e)
                    } else {
                        sections = 1
                        buildTxt()
                    }
                } catch (e: Exception) {
                    null
                }
            }
            findViewById<ProgressBar>(R.id.loading).visibility = View.GONE
            if (file == null) {
                toast(t(R.string.book_open_failed))
                finish()
                return@launch
            }
            if (book.format == "txt" && startTarget.first > 0) startTarget = 0 to 0f
            startTarget = startTarget.first.coerceIn(0, sections - 1) to startTarget.second
            updateBar()
            val u = Uri.fromFile(file)
            loadedPath = u.path
            web.loadUrl(u.toString())
        }
    }

    // ---------- içerik ----------

    private fun buildTxt(): File {
        val dir = File(cacheDir, "txt").apply { mkdirs() }
        val out = File(dir, book.id + "_v1.html")
        if (out.exists() && out.length() > 0) return out
        val bytes = openBookStream(book)?.use { it.readBytes() } ?: throw java.io.IOException("okunamadı")
        val text = decode(bytes)
        val esc = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        out.writeText(
            "<!DOCTYPE html><html><head><meta charset=\"utf-8\">" +
                "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"></head><body>" +
                "<section class=\"kt-ch\" id=\"kt-ch-0\" data-ch=\"0\"><div class=\"kt-txt\">$esc</div></section>" +
                "</body></html>"
        )
        return out
    }

    private fun decode(bytes: ByteArray): String {
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        } catch (_: Exception) {
            String(bytes, Charset.forName("windows-1254"))
        }.removePrefix("﻿")
    }

    // ---------- sayfa içi köprü ----------

    inner class Bridge {
        @JavascriptInterface
        fun pos(section: Int, frac: Float, all: Float) {
            runOnUiThread {
                curSection = section
                curFrac = frac
                overall = all
                updateBar()
                val now = System.currentTimeMillis()
                if (now - lastSave > 3000) { lastSave = now; save() }
            }
        }

        @JavascriptInterface
        fun toast(msg: String) {
            runOnUiThread { this@TextReaderActivity.toast(t(R.string.footnote_missing)) }
        }
    }

    private fun updateBar() {
        val pct = (overall * 100).toInt()
        val label = toc.lastOrNull { it.second <= curSection }?.first
        progressText.text = if (label != null) "$pct% · ${label.take(28)}" else "$pct%"
    }

    private fun save() {
        if (!loaded) return
        book.position = curSection
        book.scroll = curFrac
        book.total = sections
        book.lastOpened = System.currentTimeMillis()
        Library.update(book)
    }

    private fun goTo(section: Int, frac: Float) {
        val s = section.coerceIn(0, sections - 1)
        web.evaluateJavascript("ktGoStable($s,$frac)", null)
    }

    private fun page(dir: Int) {
        web.evaluateJavascript("window.scrollBy({top:${dir}*(window.innerHeight*0.9),behavior:'smooth'})", null)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (loaded && Prefs.bool(this, "volume_paging", true)) {
            if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) { page(1); return true }
            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) { page(-1); return true }
        }
        return super.onKeyDown(keyCode, event)
    }

    // ---------- görünüm ----------

    private fun themeIndex() = Prefs.int(this, "text_theme", 1).coerceIn(0, themes.size - 1)
    private fun fontSize() = Prefs.int(this, "text_size", 110)

    private fun applyStyle() {
        val (_, bg, fg) = themes[themeIndex()]
        web.setBackgroundColor(Color.parseColor(bg))
        val css = "html,body{background:$bg !important;color:$fg !important;}" +
            "body{font-size:${fontSize()}% !important;line-height:1.65 !important;padding:12px 18px 40px !important;" +
            "margin:0 !important;word-wrap:break-word;font-family:Georgia,'Noto Serif',serif;}" +
            "p,div,span,li,td,h1,h2,h3,h4,h5,h6,section{color:$fg !important;background:transparent !important;}" +
            "a{color:#C0743E !important;}img,svg,video{max-width:100% !important;height:auto !important;}" +
            ".kt-txt{white-space:pre-wrap;}" + Footnotes.css(bg, fg)
        val js = "(function(){var s=document.getElementById('kt-style');" +
            "if(!s){s=document.createElement('style');s.id='kt-style';(document.head||document.documentElement).appendChild(s);}" +
            "s.textContent=" + JSONObject.quote(css) + ";})()"
        web.evaluateJavascript(js, null)
    }

    /** Stil değişince okunan yer kaymasın */
    private fun restyleKeepingPlace() {
        val s = curSection
        val f = curFrac
        applyStyle()
        web.postDelayed({ goTo(s, f) }, 120)
    }

    private fun highlightNotes() {
        val marks = JSONArray(
            Notes.forBook(book.id).map { it.text.take(40).trim() }.filter { it.length >= 3 }
        ).toString()
        val js = "(function(){var hs=$marks;hs.forEach(function(t){" +
            "var w=document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT,null),n;" +
            "while((n=w.nextNode())){var i=n.nodeValue.indexOf(t);if(i>=0){" +
            "var r=document.createRange();r.setStart(n,i);r.setEnd(n,Math.min(n.nodeValue.length,i+t.length));" +
            "var m=document.createElement('mark');m.style.background='rgba(255,193,7,.45)';m.style.color='inherit';" +
            "try{r.surroundContents(m);}catch(e){}break;}}});})()"
        web.evaluateJavascript(js, null)
    }

    // ---------- notlar ----------

    override fun onActionModeStarted(mode: ActionMode) {
        super.onActionModeStarted(mode)
        if (!::web.isInitialized) return
        val menu = mode.menu
        if (menu.findItem(STAR_ID) == null) {
            menu.add(Menu.NONE, STAR_ID, 0, t(R.string.add_note)).setOnMenuItemClickListener {
                saveSelection { mode.finish() }
                true
            }
            try { mode.invalidate() } catch (_: Exception) {}
        }
    }

    private fun saveSelection(after: (() -> Unit)? = null) {
        val js = "(function(){var s=window.getSelection();var t=s?s.toString():'';var i=0,f=0;" +
            "if(t&&s.rangeCount){var rg=s.getRangeAt(0);var n=rg.startContainer;var el=n.nodeType==1?n:n.parentNode;" +
            "var sec=el&&el.closest?el.closest('section.kt-ch'):null;" +
            "if(sec){i=parseInt(sec.getAttribute('data-ch'))||0;var rr=rg.getBoundingClientRect(),sr=sec.getBoundingClientRect();" +
            "f=sr.height>0?Math.max(0,Math.min(1,(rr.top-sr.top)/sr.height)):0;}" +
            "try{var m=document.createElement('mark');m.style.background='rgba(255,193,7,.45)';m.style.color='inherit';rg.surroundContents(m);}catch(e){}}" +
            "return JSON.stringify({t:t,i:i,f:f});})()"
        web.evaluateJavascript(js) { raw ->
            val o = try {
                JSONObject(JSONArray("[$raw]").getString(0))
            } catch (_: Exception) {
                null
            }
            val text = o?.optString("t").orEmpty().replace(Regex("\\s+"), " ").trim()
            if (o == null || text.isEmpty()) {
                toast(t(R.string.select_text_first))
            } else {
                Notes.add(
                    Note(
                        bookId = book.id, bookTitle = book.title, text = text,
                        position = o.optInt("i"), scroll = o.optDouble("f", 0.0).toFloat(), format = book.format,
                    )
                )
                toast(t(R.string.note_added))
            }
            after?.invoke()
        }
    }

    // ---------- yaşam döngüsü ----------

    override fun onPause() {
        super.onPause()
        if (::web.isInitialized) save()
    }

    override fun onDestroy() {
        if (::web.isInitialized) web.destroy()
        super.onDestroy()
    }

    // ---------- menüler ----------

    private fun showToc() {
        if (!loaded) return
        val entries: List<Pair<String, Int>> = toc.ifEmpty {
            if (sections <= 1) emptyList() else (0 until sections).map { t(R.string.place_part, it + 1) to it }
        }
        val items = (listOf(t(R.string.back_to_start) to -1) + entries)
        MaterialAlertDialogBuilder(this)
            .setTitle(t(R.string.toc))
            .setItems(items.map { it.first }.toTypedArray()) { _, which ->
                val (_, sec) = items[which]
                if (sec < 0) web.evaluateJavascript("window.scrollTo(0,0)", null) else goTo(sec, 0f)
            }
            .show()
    }

    private fun chooseSize() {
        val sizes = intArrayOf(80, 90, 100, 110, 125, 140, 160, 185)
        val labels = sizes.map { "$it%" }.toTypedArray()
        val cur = sizes.indexOfFirst { it == fontSize() }.coerceAtLeast(0)
        MaterialAlertDialogBuilder(this)
            .setTitle(t(R.string.text_size))
            .setSingleChoiceItems(labels, cur) { d, which ->
                Prefs.setInt(this, "text_size", sizes[which]); restyleKeepingPlace(); d.dismiss()
            }.show()
    }

    private fun chooseTheme() {
        MaterialAlertDialogBuilder(this)
            .setTitle(t(R.string.theme))
            .setSingleChoiceItems(themes.map { it.first }.toTypedArray(), themeIndex()) { d, which ->
                Prefs.setInt(this, "text_theme", which); restyleKeepingPlace(); d.dismiss()
            }.show()
    }
}
