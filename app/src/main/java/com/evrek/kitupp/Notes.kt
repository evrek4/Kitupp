package com.evrek.kitupp

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

data class Note(
    val id: String = UUID.randomUUID().toString(),
    val bookId: String,
    val bookTitle: String,
    val text: String,
    /** PDF'de sayfa, EPUB/TXT'de bölüm sırası */
    val position: Int,
    val scroll: Float = 0f,
    val format: String,
    val createdAt: Long = System.currentTimeMillis(),
) {
    fun place(): String = if (format == "pdf") t(R.string.place_page, position + 1)
    else (if (format == "epub") t(R.string.place_chapter, position + 1) else t(R.string.place_part, position + 1)) +
        if (scroll > 0.01f) " · " + (scroll * 100).toInt() + "%" else ""

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("bookId", bookId); put("bookTitle", bookTitle); put("text", text)
        put("position", position); put("scroll", scroll.toDouble()); put("format", format); put("createdAt", createdAt)
    }

    companion object {
        fun fromJson(o: JSONObject) = Note(
            id = o.getString("id"),
            bookId = o.getString("bookId"),
            bookTitle = o.optString("bookTitle"),
            text = o.optString("text"),
            position = o.optInt("position"),
            scroll = o.optDouble("scroll", 0.0).toFloat(),
            format = o.optString("format", "pdf"),
            createdAt = o.optLong("createdAt"),
        )
    }
}

object Notes {
    private lateinit var file: File
    private val notes = mutableListOf<Note>()
    private val listeners = mutableSetOf<() -> Unit>()
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    fun init(ctx: Context) {
        file = File(ctx.filesDir, "notes.json")
        notes.clear()
        try {
            if (file.exists()) {
                val arr = JSONArray(file.readText())
                for (i in 0 until arr.length()) notes.add(Note.fromJson(arr.getJSONObject(i)))
            }
        } catch (_: Exception) {
        }
    }

    @Synchronized fun all(): List<Note> = notes.sortedByDescending { it.createdAt }
    @Synchronized fun forBook(bookId: String): List<Note> =
        notes.filter { it.bookId == bookId }.sortedWith(compareBy<Note> { it.position }.thenBy { it.scroll })
    @Synchronized fun count(bookId: String) = notes.count { it.bookId == bookId }

    fun add(note: Note) {
        synchronized(this) { notes.add(note) }
        changed()
    }

    fun remove(note: Note) {
        synchronized(this) { notes.removeAll { it.id == note.id } }
        changed()
    }

    fun removeBook(bookId: String) {
        synchronized(this) { notes.removeAll { it.bookId == bookId } }
        changed()
    }

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    private fun changed() {
        val json = synchronized(this) { JSONArray().apply { notes.forEach { put(it.toJson()) } }.toString() }
        io.execute {
            try {
                val tmp = File(file.parentFile, "notes.json.tmp")
                tmp.writeText(json)
                tmp.renameTo(file)
            } catch (_: Exception) {
            }
        }
        main.post { listeners.toList().forEach { it() } }
    }

    fun asText(list: List<Note>): String {
        val sb = StringBuilder()
        var lastBook = ""
        for (n in list.sortedWith(compareBy<Note> { it.bookTitle }.thenBy { it.position }.thenBy { it.scroll })) {
            if (n.bookTitle != lastBook) {
                if (sb.isNotEmpty()) sb.append("\n")
                sb.append("📖 ").append(n.bookTitle).append("\n\n")
                lastBook = n.bookTitle
            }
            sb.append("⭐ ").append(n.text).append("\n   — ").append(n.place()).append("\n\n")
        }
        return sb.toString().trim()
    }
}

fun Context.shareText(text: String, title: String = "Notlar") {
    try {
        startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), title
            )
        )
    } catch (_: Exception) {
    }
}

fun Context.copyText(text: String) {
    getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Not", text))
    toast(t(R.string.copied))
}

/** Not listesi: bookId verilirse tek kitabın, verilmezse bütün kitapların notları. */
class NotesFragment : Fragment() {

    companion object {
        fun newInstance(bookId: String?) = NotesFragment().apply {
            arguments = Bundle().apply { putString("bookId", bookId) }
        }
    }

    private var bookId: String? = null
    private lateinit var empty: View
    private val adapter = NoteAdapter()
    private val listener: () -> Unit = { refresh() }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_notes, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        bookId = arguments?.getString("bookId")
        empty = view.findViewById(R.id.empty)
        val list = view.findViewById<RecyclerView>(R.id.list)
        list.layoutManager = LinearLayoutManager(requireContext())
        list.adapter = adapter

        val toolbar = view.findViewById<MaterialToolbar>(R.id.toolbar)
        val id = bookId
        if (id != null) {
            toolbar.title = t(R.string.nav_notes)
            toolbar.subtitle = Library.get(id)?.title
            toolbar.setNavigationIcon(R.drawable.ic_back)
            toolbar.setNavigationOnClickListener { activity?.finish() }
        }
        toolbar.inflateMenu(R.menu.notes)
        toolbar.setOnMenuItemClickListener {
            if (it.itemId == R.id.action_share_all) {
                if (adapter.items.isEmpty()) requireContext().toast(t(R.string.no_notes_to_share))
                else requireContext().shareText(Notes.asText(adapter.items), t(R.string.share_notes))
                true
            } else false
        }
        Notes.addListener(listener)
        refresh()
    }

    override fun onDestroyView() {
        Notes.removeListener(listener)
        super.onDestroyView()
    }

    private fun refresh() {
        if (view == null) return
        val id = bookId
        adapter.items = if (id != null) Notes.forBook(id) else {
            // kitaplara göre grupla, kitaplar en yeni nota göre sıralı
            val byBook = Notes.all().groupBy { it.bookId }
            byBook.values.sortedByDescending { l -> l.maxOf { it.createdAt } }
                .flatMap { l -> l.sortedWith(compareBy<Note> { it.position }.thenBy { it.scroll }) }
        }
        adapter.showHeaders = id == null
        adapter.notifyDataSetChanged()
        empty.visibility = if (adapter.items.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun open(n: Note) {
        val act = activity ?: return
        if (act is NotesActivity && act.callingActivity != null) {
            act.setResult(Activity.RESULT_OK, Intent().putExtra("pos", n.position).putExtra("scroll", n.scroll))
            act.finish()
            return
        }
        val book = Library.get(n.bookId)
        if (book == null) {
            requireContext().toast(t(R.string.book_gone))
            return
        }
        val cls = if (book.format == "pdf") PdfReaderActivity::class.java else TextReaderActivity::class.java
        startActivity(Intent(requireContext(), cls).putExtra("id", book.id).putExtra("jumpPos", n.position).putExtra("jumpScroll", n.scroll))
        if (act is NotesActivity) act.finish()
    }

    private fun options(n: Note) {
        val share = "⭐ ${n.text}\n— ${n.bookTitle}, ${n.place()}"
        MaterialAlertDialogBuilder(requireContext())
            .setItems(arrayOf(t(R.string.note_go), t(R.string.copy), t(R.string.share), t(R.string.delete))) { _, which ->
                when (which) {
                    0 -> open(n)
                    1 -> requireContext().copyText(n.text)
                    2 -> requireContext().shareText(share, t(R.string.share))
                    3 -> Notes.remove(n)
                }
            }.show()
    }

    inner class NoteAdapter : RecyclerView.Adapter<NoteAdapter.H>() {
        var items: List<Note> = emptyList()
        var showHeaders = true
        private val fmt = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM)

        inner class H(v: View) : RecyclerView.ViewHolder(v) {
            val header: TextView = v.findViewById(R.id.header)
            val body: View = v.findViewById(R.id.body)
            val text: TextView = v.findViewById(R.id.text)
            val meta: TextView = v.findViewById(R.id.meta)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            H(LayoutInflater.from(parent.context).inflate(R.layout.item_note, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: H, position: Int) {
            val n = items[position]
            val newBook = position == 0 || items[position - 1].bookId != n.bookId
            if (showHeaders && newBook) {
                h.header.visibility = View.VISIBLE
                h.header.text = "📖 " + (Library.get(n.bookId)?.title ?: n.bookTitle)
            } else h.header.visibility = View.GONE
            h.text.text = n.text
            h.meta.text = n.place() + " · " + fmt.format(Date(n.createdAt))
            h.body.setOnClickListener { open(n) }
            h.body.setOnLongClickListener { options(n); true }
        }
    }
}

class NotesActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_notes)
        fitSystemBars()
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .add(R.id.container, NotesFragment.newInstance(intent.getStringExtra("bookId")))
                .commit()
        }
    }
}
