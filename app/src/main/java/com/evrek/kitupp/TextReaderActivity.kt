package com.evrek.kitupp

import android.annotation.SuppressLint
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.ActionMode
import android.view.Menu
import android.view.View
import android.view.WindowManager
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
import java.io.File
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** EPUB ve TXT okuyucu */
class TextReaderActivity : AppCompatActivity() {

    companion object {
        private const val STAR_ID = 0x5717
    }

    private lateinit var book: Book
    private lateinit var web: WebView
    private lateinit var chapterText: TextView

    private var epubChapters: List<File> = emptyList()
    private var txtParts: List<String> = emptyList()
    private var toc: List<Pair<String, Int>> = emptyList()
    private var chapter = 0
    private var pendingScroll = 0f

    private val notesLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val d = r.data
        if (r.resultCode == RESULT_OK && d != null) go(d.getIntExtra("pos", chapter), d.getFloatExtra("scroll", 0f))
    }

    private val count: Int get() = if (book.format == "epub") epubChapters.size else txtParts.size

    private val themes = listOf(
        Triple("Açık", "#FFFFFF", "#1E1E1E"),
        Triple("Sepya", "#F4ECD8", "#4A3B2A"),
        Triple("Koyu", "#121212", "#D8D2C8"),
    )

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val b = intent.getStringExtra("id")?.let { Library.get(it) }
        if (b == null) { finish(); return }
        book = b
        setContentView(R.layout.activity_text_reader)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        toolbar.title = book.title
        toolbar.setNavigationOnClickListener { finish() }
        toolbar.inflateMenu(R.menu.text_reader)
        toolbar.setOnMenuItemClickListener {
            when (it.itemId) {
                R.id.action_star -> { saveSelection(); true }
                R.id.action_notes -> {
                    notesLauncher.launch(android.content.Intent(this, NotesActivity::class.java).putExtra("bookId", book.id)); true
                }
                R.id.action_toc -> { showToc(); true }
                R.id.action_size -> { chooseSize(); true }
                R.id.action_theme -> { chooseTheme(); true }
                else -> false
            }
        }
        chapterText = findViewById(R.id.chapterText)
        findViewById<ImageButton>(R.id.prev).setOnClickListener { go(chapter - 1, 0f) }
        findViewById<ImageButton>(R.id.next).setOnClickListener { go(chapter + 1, 0f) }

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
        web.addJavascriptInterface(NoteBridge(), "KT")
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) {
                applyStyle(restore = true)
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                if (url.scheme == "file") {
                    val path = url.path ?: return true
                    val target = File(path).canonicalPath
                    val i = epubChapters.indexOfFirst { it.canonicalPath == target }
                    if (i >= 0) {
                        if (i != chapter) { saveScroll(); chapter = i; pendingScroll = 0f; updateBar() }
                        return false
                    }
                    return true
                }
                // dış bağlantılar tarayıcıda açılsın
                try {
                    startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, url))
                } catch (_: Exception) {
                }
                return true
            }
        }

        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    if (book.format == "epub") {
                        val e = Epub.open(this@TextReaderActivity, book)
                        epubChapters = e.chapters
                        toc = e.toc
                    } else {
                        txtParts = loadTxt()
                    }
                    true
                } catch (e: Exception) {
                    false
                }
            }
            findViewById<ProgressBar>(R.id.loading).visibility = View.GONE
            if (!ok || count == 0) {
                toast("Kitap açılamadı. Dosya taşınmış veya bozuk olabilir.")
                finish()
                return@launch
            }
            val jp = intent.getIntExtra("jumpPos", -1)
            if (jp >= 0) go(jp.coerceIn(0, count - 1), intent.getFloatExtra("jumpScroll", 0f))
            else go(book.position.coerceIn(0, count - 1), book.scroll)
        }
    }

    /** Sayfadaki betik dipnot metnini buradan ister. */
    inner class NoteBridge {
        @android.webkit.JavascriptInterface
        fun find(kind: String, key: String, req: Int) {
            val res = try {
                if (book.format == "epub") {
                    val cur = epubChapters.getOrNull(chapter)
                    if (kind == "href" && cur != null) Footnotes.byHref(cur, key)
                    else Footnotes.byNumberEpub(epubChapters, chapter, key)
                } else Footnotes.byNumberText(txtFull, key)
            } catch (_: Throwable) {
                null
            }
            val json = org.json.JSONObject().apply {
                put("h", res?.first ?: ""); put("t", res?.second ?: "")
            }.toString()
            runOnUiThread {
                if (res == null) toast("Bu işaretin açıklaması bulunamadı")
                if (::web.isInitialized) web.evaluateJavascript("window.ktNote($req,$json)", null)
            }
        }
    }

    @Volatile private var txtFull: String = ""

    private fun loadTxt(): List<String> {
        val bytes = openBookStream(book)?.use { it.readBytes() } ?: return emptyList()
        val text = decode(bytes)
        txtFull = text
        // Büyük dosyaları paragraf sınırında yaklaşık 60 bin karakterlik parçalara böl
        val parts = ArrayList<String>()
        var start = 0
        val size = 60_000
        while (start < text.length) {
            var end = (start + size).coerceAtMost(text.length)
            if (end < text.length) {
                val nl = text.lastIndexOf('\n', end)
                if (nl > start + size / 2) end = nl + 1
            }
            parts.add(text.substring(start, end))
            start = end
        }
        return parts
    }

    private fun decode(bytes: ByteArray): String {
        // Önce UTF-8 dene; olmazsa Türkçe Windows kodlaması
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        } catch (_: Exception) {
            String(bytes, Charset.forName("windows-1254"))
        }.removePrefix("﻿")
    }

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun go(index: Int, scroll: Float) {
        if (index < 0 || index >= count) return
        if (index != chapter) saveScroll()
        chapter = index
        pendingScroll = scroll
        if (book.format == "epub") {
            web.loadUrl(Uri.fromFile(epubChapters[index]).toString())
        } else {
            val html = "<html><head><meta name='viewport' content='width=device-width, initial-scale=1'>" +
                "</head><body><div class='kt-txt'>${escape(txtParts[index])}</div></body></html>"
            web.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
        }
        updateBar()
        save(scroll)
    }

    private fun updateBar() {
        chapterText.text = if (book.format == "epub") "Bölüm ${chapter + 1} / $count" else "Kısım ${chapter + 1} / $count"
        findViewById<ImageButton>(R.id.prev).alpha = if (chapter > 0) 1f else 0.3f
        findViewById<ImageButton>(R.id.next).alpha = if (chapter < count - 1) 1f else 0.3f
    }

    private fun themeIndex() = Prefs.int(this, "text_theme", 1).coerceIn(0, themes.size - 1)
    private fun fontSize() = Prefs.int(this, "text_size", 110)

    private fun applyStyle(restore: Boolean) {
        val (_, bg, fg) = themes[themeIndex()]
        web.setBackgroundColor(Color.parseColor(bg))
        val css = "html,body{background:$bg !important;color:$fg !important;}" +
            "body{font-size:${fontSize()}% !important;line-height:1.65 !important;padding:12px 18px 40px !important;" +
            "margin:0 !important;word-wrap:break-word;font-family:Georgia,'Noto Serif',serif;}" +
            "p,div,span,li,td,h1,h2,h3,h4,h5,h6{color:$fg !important;background:transparent !important;}" +
            "a{color:#C0743E !important;}img,svg,video{max-width:100% !important;height:auto !important;}" +
            ".kt-txt{white-space:pre-wrap;}" + Footnotes.css(bg, fg)
        val scroll = if (restore) pendingScroll else -1f
        val marks = org.json.JSONArray(
            if (restore) Notes.forBook(book.id).filter { it.position == chapter }
                .map { it.text.take(40).trim() }.filter { it.length >= 3 } else emptyList()
        ).toString()
        val js = """
            (function(){
              var s=document.getElementById('kt-style');
              if(!s){s=document.createElement('style');s.id='kt-style';(document.head||document.documentElement).appendChild(s);}
              s.textContent=${org.json.JSONObject.quote(css)};
              var hs=$marks;
              if(hs.length&&!window.ktHl){window.ktHl=1;hs.forEach(function(t){
                var w=document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT,null),n;
                while((n=w.nextNode())){var i=n.nodeValue.indexOf(t);if(i>=0){
                  var r=document.createRange();r.setStart(n,i);r.setEnd(n,Math.min(n.nodeValue.length,i+t.length));
                  var m=document.createElement('mark');m.style.background='rgba(255,193,7,.45)';m.style.color='inherit';
                  try{r.surroundContents(m);}catch(e){}break;}}
              });}
              var f=$scroll;
              if(f>0){setTimeout(function(){var h=document.documentElement.scrollHeight-window.innerHeight;window.scrollTo(0,f*h);},60);}
            })();
        """.trimIndent()
        web.evaluateJavascript(js, null)
        web.evaluateJavascript(Footnotes.JS, null)
        if (restore) pendingScroll = 0f
    }

    private fun currentScroll(): Float {
        val content = web.contentHeight * resources.displayMetrics.density - web.height
        return if (content <= 0) 0f else (web.scrollY / content).coerceIn(0f, 1f)
    }

    private fun saveScroll() = save(currentScroll())

    private fun save(scroll: Float) {
        book.position = chapter
        book.scroll = scroll
        book.total = count
        book.lastOpened = System.currentTimeMillis()
        Library.update(book)
    }

    override fun onPause() {
        super.onPause()
        if (::web.isInitialized && count > 0) saveScroll()
    }

    override fun onDestroy() {
        if (::web.isInitialized) web.destroy()
        super.onDestroy()
    }

    /** Metin seçilince açılan menüye "⭐ Nota ekle" ekle */
    override fun onActionModeStarted(mode: ActionMode) {
        super.onActionModeStarted(mode)
        if (!::web.isInitialized) return
        val menu = mode.menu
        if (menu.findItem(STAR_ID) == null) {
            menu.add(Menu.NONE, STAR_ID, 0, "⭐ Nota ekle").setOnMenuItemClickListener {
                saveSelection { mode.finish() }
                true
            }
            try { mode.invalidate() } catch (_: Exception) {}
        }
    }

    private fun saveSelection(after: (() -> Unit)? = null) {
        val js = "(function(){var s=window.getSelection();var t=s?s.toString():'';" +
            "if(t&&s.rangeCount){try{var m=document.createElement('mark');m.style.background='rgba(255,193,7,.45)';m.style.color='inherit';" +
            "s.getRangeAt(0).surroundContents(m);}catch(e){}}return t;})()"
        web.evaluateJavascript(js) { raw ->
            val text = try {
                org.json.JSONArray("[$raw]").optString(0)
            } catch (_: Exception) {
                ""
            }.replace(Regex("\\s+"), " ").trim()
            if (text.isEmpty() || text == "null") {
                toast("Önce bir metin seç (basılı tut ve sürükle)")
            } else {
                Notes.add(Note(bookId = book.id, bookTitle = book.title, text = text, position = chapter, scroll = currentScroll(), format = book.format))
                toast("⭐ Notlara eklendi")
            }
            after?.invoke()
        }
    }

    private fun showToc() {
        if (count == 0) return
        val entries: List<Pair<String, Int>> = if (toc.isNotEmpty()) toc
        else (0 until count).map { (if (book.format == "epub") "Bölüm ${it + 1}" else "Kısım ${it + 1}") to it }
        MaterialAlertDialogBuilder(this)
            .setTitle("İçindekiler")
            .setItems(entries.map { it.first }.toTypedArray()) { _, which -> go(entries[which].second, 0f) }
            .show()
    }

    private fun chooseSize() {
        val sizes = intArrayOf(80, 90, 100, 110, 125, 140, 160, 185)
        val labels = sizes.map { "%$it" }.toTypedArray()
        val cur = sizes.indexOfFirst { it == fontSize() }.coerceAtLeast(0)
        MaterialAlertDialogBuilder(this)
            .setTitle("Yazı boyutu")
            .setSingleChoiceItems(labels, cur) { d, which ->
                Prefs.setInt(this, "text_size", sizes[which]); applyStyle(false); d.dismiss()
            }.show()
    }

    private fun chooseTheme() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Tema")
            .setSingleChoiceItems(themes.map { it.first }.toTypedArray(), themeIndex()) { d, which ->
                Prefs.setInt(this, "text_theme", which); applyStyle(false); d.dismiss()
            }.show()
    }
}
