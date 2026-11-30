package com.evrek.kitupp

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.SearchView
import androidx.documentfile.provider.DocumentFile
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class LibraryFragment : Fragment() {

    private lateinit var list: RecyclerView
    private lateinit var empty: View
    private val adapter = BookAdapter()
    private val savedAdapter = SavedAdapter()
    private var showSaved = false
    private var query = ""
    private val listener: () -> Unit = { refresh() }

    private val pickFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) importUris(uris)
    }

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scanFolder(uri)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_library, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        list = view.findViewById(R.id.list)
        empty = view.findViewById(R.id.empty)
        val span = (resources.displayMetrics.widthPixels / resources.displayMetrics.density / 120).toInt().coerceIn(3, 8)
        list.layoutManager = GridLayoutManager(requireContext(), span)
        list.adapter = adapter

        view.findViewById<ExtendedFloatingActionButton>(R.id.fab).setOnClickListener { openPicker() }
        view.findViewById<View>(R.id.emptyAdd).setOnClickListener { openPicker() }
        view.findViewById<View>(R.id.emptyTuruz).setOnClickListener { (activity as? MainActivity)?.goTuruz() }

        val toolbar = view.findViewById<MaterialToolbar>(R.id.toolbar)
        toolbar.inflateMenu(R.menu.library)
        val search = toolbar.menu.findItem(R.id.action_search).actionView as SearchView
        search.queryHint = t(R.string.search_library)
        search.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(q: String?): Boolean = true
            override fun onQueryTextChange(q: String?): Boolean {
                query = q.orEmpty(); refresh(); return true
            }
        })
        toolbar.setOnMenuItemClickListener {
            when (it.itemId) {
                R.id.action_sort -> { chooseSort(); true }
                R.id.action_folder -> { pickFolder.launch(null); true }
                R.id.action_relay -> { AboutDialog.show(requireContext()) { (activity as? MainActivity)?.updateTabs() }; true }
                else -> false
            }
        }
        val tabs = view.findViewById<com.google.android.material.tabs.TabLayout>(R.id.tabs)
        tabs.addTab(tabs.newTab().setText(t(R.string.tab_books)))
        tabs.addTab(tabs.newTab().setText(t(R.string.tab_saved)))
        tabs.addOnTabSelectedListener(object : com.google.android.material.tabs.TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: com.google.android.material.tabs.TabLayout.Tab) {
                showSaved = tab.position == 1
                list.adapter = if (showSaved) savedAdapter else adapter
                view.findViewById<View>(R.id.fab).visibility = if (showSaved) View.GONE else View.VISIBLE
                refresh()
            }
            override fun onTabUnselected(tab: com.google.android.material.tabs.TabLayout.Tab) {}
            override fun onTabReselected(tab: com.google.android.material.tabs.TabLayout.Tab) {}
        })
        Library.addListener(listener)
        Saved.addListener(listener)
        refresh()
    }

    override fun onDestroyView() {
        Library.removeListener(listener)
        Saved.removeListener(listener)
        super.onDestroyView()
    }

    private fun openPicker() {
        pickFiles.launch(arrayOf("application/pdf", "application/epub+zip", "text/plain", "application/octet-stream"))
    }

    private fun chooseSort() {
        val names = arrayOf(t(R.string.sort_recent), t(R.string.sort_name), t(R.string.sort_added))
        val cur = Prefs.int(requireContext(), "sort", 0)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(t(R.string.sort))
            .setSingleChoiceItems(names, cur) { d, which ->
                Prefs.setInt(requireContext(), "sort", which); d.dismiss(); refresh()
            }.show()
    }

    private fun refresh() {
        if (view == null) return
        var books = Library.all()
        if (query.isNotBlank()) {
            val q = query.trim().lowercase()
            books = books.filter { it.title.lowercase().contains(q) || it.author.lowercase().contains(q) }
        }
        books = when (Prefs.int(requireContext(), "sort", 0)) {
            1 -> books.sortedBy { it.title.lowercase() }
            2 -> books.sortedByDescending { it.addedAt }
            else -> books.sortedWith(compareByDescending<Book> { it.lastOpened }.thenByDescending { it.addedAt })
        }
        adapter.items = books
        adapter.notifyDataSetChanged()
        var saved = Saved.all()
        if (query.isNotBlank()) {
            val q = query.trim().lowercase()
            saved = saved.filter { it.title.lowercase().contains(q) || it.creator.lowercase().contains(q) }
        }
        savedAdapter.items = saved
        savedAdapter.notifyDataSetChanged()
        val v = view ?: return
        val isEmpty = if (showSaved) Saved.all().isEmpty() else Library.all().isEmpty()
        empty.visibility = if (isEmpty) View.VISIBLE else View.GONE
        v.findViewById<TextView>(R.id.emptyTitle).text = if (showSaved) t(R.string.empty_saved_title) else t(R.string.empty_books_title)
        v.findViewById<TextView>(R.id.emptyText).text = if (showSaved)
            t(R.string.empty_saved_text)
        else t(R.string.empty_books_text)
        v.findViewById<View>(R.id.emptyAdd).visibility = if (showSaved) View.GONE else View.VISIBLE
    }

    /** Kaydedilen (indirilmemiş) uzak kitaplar */
    inner class SavedAdapter : RecyclerView.Adapter<SavedAdapter.H>() {
        var items: List<SavedBook> = emptyList()

        inner class H(v: View) : RecyclerView.ViewHolder(v) {
            val cover: ImageView = v.findViewById(R.id.cover)
            val coverTitle: TextView = v.findViewById(R.id.coverTitle)
            val badge: TextView = v.findViewById(R.id.badge)
            val progress: LinearProgressIndicator = v.findViewById(R.id.progress)
            val title: TextView = v.findViewById(R.id.title)
            val sub: TextView = v.findViewById(R.id.sub)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            H(LayoutInflater.from(parent.context).inflate(R.layout.item_book, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: H, position: Int) {
            val b = items[position]
            h.title.text = b.title
            h.sub.text = b.sourceName + if (b.creator.isNotEmpty()) " · " + b.creator else ""
            h.badge.text = when (b.source) { "turuz" -> "TURUZ"; "gutenberg" -> "GUTENBERG"; else -> "ARCHIVE" }
            h.badge.visibility = View.VISIBLE
            h.progress.visibility = View.INVISIBLE
            h.coverTitle.text = b.title
            if (b.cover != null) {
                h.coverTitle.visibility = View.GONE
                h.cover.load(b.cover) { crossfade(true); listener(onError = { _, _ -> h.coverTitle.visibility = View.VISIBLE }) }
            } else {
                h.cover.setImageDrawable(null)
                h.coverTitle.visibility = View.VISIBLE
            }
            h.itemView.setOnClickListener {
                if (b.source == "turuz") {
                    val existing = Library.findBySource(b.ref)
                    if (existing != null) it.context.openBook(existing)
                    else BookDetailSheet.newInstance(b.turuzItem()).show(childFragmentManager, "detail")
                } else if (b.source == "gutenberg") {
                    val gb = b.gutenbergBook()
                    val have = Library.findBySource(gb.epubUrl)
                    if (have != null) it.context.openBook(have)
                    else GutenbergSheet.newInstance(gb).show(childFragmentManager, "gb")
                } else ArchiveSheet.newInstance(b.archiveItem()).show(childFragmentManager, "ia")
            }
            h.itemView.setOnLongClickListener {
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(b.title)
                    .setItems(arrayOf(t(R.string.open), t(R.string.saved_remove))) { _, which ->
                        if (which == 0) h.itemView.performClick() else Saved.remove(b.key)
                    }.show()
                true
            }
        }
    }

    private fun importUris(uris: List<Uri>) {
        val ctx = requireContext().applicationContext
        lifecycleScope.launch {
            val added = withContext(Dispatchers.IO) {
                val books = uris.mapNotNull { uri ->
                    val name = ctx.displayName(uri) ?: return@mapNotNull null
                    val fmt = formatOf(name, ctx.contentResolver.getType(uri)) ?: return@mapNotNull null
                    try {
                        ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } catch (_: Exception) {
                    }
                    Book(idFor(uri.toString()), cleanTitle(name), uri = uri.toString(), format = fmt)
                }
                Library.addAll(books) to books
            }
            val (n, books) = added
            when {
                books.isEmpty() -> ctx.toast(t(R.string.no_supported_files))
                books.size == 1 -> Library.get(books[0].id)?.let { requireContext().openBook(it) }
                else -> ctx.toast(t(R.string.books_added, n))
            }
        }
    }

    private fun scanFolder(tree: Uri) {
        val ctx = requireContext().applicationContext
        try {
            ctx.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {
        }
        ctx.toast(t(R.string.scanning_folder))
        lifecycleScope.launch {
            val n = withContext(Dispatchers.IO) {
                val found = ArrayList<Book>()
                fun walk(dir: DocumentFile, depth: Int) {
                    if (depth > 6) return
                    for (f in dir.listFiles()) {
                        if (f.isDirectory) walk(f, depth + 1)
                        else {
                            val fmt = formatOf(f.name, f.type) ?: continue
                            found.add(Book(idFor(f.uri.toString()), cleanTitle(f.name ?: "kitap"), uri = f.uri.toString(), format = fmt))
                        }
                    }
                }
                try {
                    DocumentFile.fromTreeUri(ctx, tree)?.let { walk(it, 0) }
                } catch (_: Exception) {
                }
                Library.addAll(found)
            }
            ctx.toast(if (n > 0) t(R.string.books_added, n) else t(R.string.no_new_books))
        }
    }

    private fun bookOptions(book: Book) {
        val n = Notes.count(book.id)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(book.title)
            .setItems(arrayOf(t(R.string.book_read), t(R.string.book_share), t(R.string.book_notes, n), t(R.string.book_remove))) { _, which ->
                when (which) {
                    0 -> requireContext().openBook(book)
                    1 -> shareBook(book)
                    2 -> startActivity(Intent(requireContext(), NotesActivity::class.java).putExtra("bookId", book.id))
                    3 -> confirmRemove(book)
                }
            }.show()
    }

    /** Kitap dosyasını güzel bir adla kopyalayıp paylaşım menüsünü açar. */
    private fun shareBook(book: Book) {
        val ctx = requireContext().applicationContext
        lifecycleScope.launch {
            val uri = withContext(Dispatchers.IO) {
                try {
                    val dir = File(ctx.cacheDir, "share")
                    dir.deleteRecursively(); dir.mkdirs()
                    val out = File(dir, safeFileName(book.title) + "." + book.format)
                    val input = ctx.openBookStream(book) ?: return@withContext null
                    input.use { i -> out.outputStream().use { o -> i.copyTo(o) } }
                    androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", out)
                } catch (_: Exception) {
                    null
                }
            }
            if (uri == null) {
                ctx.toast(t(R.string.book_file_unreadable))
                return@launch
            }
            val mime = when (book.format) {
                "pdf" -> "application/pdf"
                "epub" -> "application/epub+zip"
                else -> "text/plain"
            }
            val send = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, book.title)
                clipData = android.content.ClipData.newRawUri(book.title, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try {
                startActivity(Intent.createChooser(send, t(R.string.share_book)))
            } catch (_: Exception) {
                ctx.toast(t(R.string.share_no_app))
            }
        }
    }

    private fun confirmRemove(book: Book) {
        val notes = Notes.count(book.id)
        val extra = if (notes > 0) "\n\n" + t(R.string.remove_notes_extra, notes) else ""
        val msg = (if (book.isLocalCopy) t(R.string.remove_downloaded_q) else t(R.string.remove_linked_q)) + extra
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(book.title)
            .setMessage(msg)
            .setPositiveButton(t(R.string.remove)) { _, _ -> Library.remove(requireContext(), book) }
            .setNegativeButton(t(R.string.cancel), null)
            .show()
    }

    inner class BookAdapter : RecyclerView.Adapter<BookAdapter.H>() {
        var items: List<Book> = emptyList()

        inner class H(v: View) : RecyclerView.ViewHolder(v) {
            val cover: ImageView = v.findViewById(R.id.cover)
            val coverTitle: TextView = v.findViewById(R.id.coverTitle)
            val badge: TextView = v.findViewById(R.id.badge)
            val progress: LinearProgressIndicator = v.findViewById(R.id.progress)
            val title: TextView = v.findViewById(R.id.title)
            val sub: TextView = v.findViewById(R.id.sub)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            H(LayoutInflater.from(parent.context).inflate(R.layout.item_book, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: H, position: Int) {
            val b = items[position]
            h.title.text = b.title
            h.badge.text = b.format.uppercase()
            val p = b.progress
            h.progress.progress = p
            h.progress.visibility = if (b.lastOpened > 0) View.VISIBLE else View.INVISIBLE
            h.sub.text = when {
                b.lastOpened == 0L -> if (b.author.isNotEmpty()) b.author else t(R.string.badge_new)
                p >= 99 -> t(R.string.badge_done)
                else -> "%$p"
            }
            val coverPath = b.cover
            if (coverPath != null && File(coverPath).exists()) {
                h.coverTitle.visibility = View.GONE
                h.cover.load(File(coverPath)) { crossfade(true) }
            } else {
                h.cover.setImageDrawable(null)
                h.coverTitle.visibility = View.VISIBLE
                h.coverTitle.text = b.title
                if (Covers.needs(b)) {
                    val ctx = h.itemView.context.applicationContext
                    viewLifecycleOwner.lifecycleScope.launch { Covers.ensure(ctx, b) }
                }
            }
            h.itemView.setOnClickListener { it.context.openBook(b) }
            h.itemView.setOnLongClickListener { bookOptions(b); true }
        }
    }
}
