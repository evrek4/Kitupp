package com.evrek.kitupp

import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import coil.load
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** archive.org'da ücretsiz kitap arama ve indirme */
class ArchiveFragment : Fragment() {

    private lateinit var list: RecyclerView
    private lateinit var refresh: SwipeRefreshLayout
    private lateinit var status: View
    private lateinit var statusText: TextView
    private lateinit var search: TextInputEditText
    private val adapter = ItemAdapter()

    private var lang: String? = Archive.languages[0].second
    private var query: String? = null
    private var page = 1
    private var loading = false
    private var ended = false
    private var generation = 0

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_turuz, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        list = view.findViewById(R.id.list)
        refresh = view.findViewById(R.id.refresh)
        status = view.findViewById(R.id.status)
        statusText = view.findViewById(R.id.statusText)
        search = view.findViewById(R.id.search)
        view.findViewById<TextInputLayout>(R.id.searchBox).hint = "archive.org'da kitap, yazar ara"

        val span = (resources.displayMetrics.widthPixels / resources.displayMetrics.density / 120).toInt().coerceIn(3, 8)
        val lm = GridLayoutManager(requireContext(), span)
        list.layoutManager = lm
        list.adapter = adapter
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (dy > 0 && !loading && !ended && lm.findLastVisibleItemPosition() >= adapter.itemCount - span * 2) load(false)
            }
        })
        refresh.setOnRefreshListener { load(true) }
        view.findViewById<Button>(R.id.retry).setOnClickListener { load(adapter.items.isEmpty()) }
        view.findViewById<Button>(R.id.relay).setOnClickListener { RelayDialog.show(requireContext()) { load(true) } }

        val chips = view.findViewById<ChipGroup>(R.id.chips)
        Archive.languages.forEachIndexed { i, (name, code) ->
            val chip = Chip(requireContext()).apply {
                text = name
                isCheckable = true
                isCheckedIconVisible = false
                this.id = View.generateViewId()
                setOnClickListener {
                    isChecked = true
                    if (lang != code) { lang = code; load(true) }
                }
            }
            chips.addView(chip)
            if (i == 0) chips.check(chip.id)
        }

        search.setOnEditorActionListener { v, actionId, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_SEARCH || enter) {
                query = v.text?.toString()?.trim()?.ifEmpty { null }
                requireContext().getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(v.windowToken, 0)
                v.clearFocus()
                load(true)
                true
            } else false
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                Downloads.progress.collect { adapter.notifyDataSetChanged() }
            }
        }
        val savedListener: () -> Unit = { adapter.notifyDataSetChanged() }
        Saved.addListener(savedListener)
        viewLifecycleOwner.lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) { Saved.removeListener(savedListener) }
        })
        if (adapter.items.isEmpty()) load(true)
    }

    private fun load(reset: Boolean) {
        if (reset) { generation++; page = 1; ended = false; loading = false }
        if (loading) return
        loading = true
        val gen = generation
        val q = query
        val l = lang
        val p = page
        if (reset) {
            adapter.items = emptyList(); adapter.notifyDataSetChanged()
            refresh.isRefreshing = true
        }
        status.visibility = View.GONE
        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { Archive.search(q, l, p) } }
            if (gen != generation) return@launch
            loading = false
            refresh.isRefreshing = false
            result.onSuccess { found ->
                val known = adapter.items.map { it.id }.toHashSet()
                val fresh = found.filter { known.add(it.id) }
                if (fresh.isEmpty()) ended = true
                page++
                adapter.items = adapter.items + fresh
                adapter.notifyDataSetChanged()
                if (adapter.items.isEmpty()) showStatus(if (q != null) "\"$q\" için sonuç bulunamadı." else "Kitap bulunamadı.", false)
            }.onFailure { e ->
                if (adapter.items.isEmpty()) showStatus("archive.org'a bağlanılamadı.\n(${e.javaClass.simpleName}: ${e.message?.take(120)})", true)
                else requireContext().toast("Daha fazla yüklenemedi")
            }
        }
    }

    private fun showStatus(msg: String, retry: Boolean) {
        status.visibility = View.VISIBLE
        statusText.text = msg
        view?.findViewById<View>(R.id.retry)?.visibility = if (retry) View.VISIBLE else View.GONE
        view?.findViewById<View>(R.id.relay)?.visibility = if (retry) View.VISIBLE else View.GONE
    }

    inner class ItemAdapter : RecyclerView.Adapter<ItemAdapter.H>() {
        var items: List<ArchiveItem> = emptyList()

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
            val it = items[position]
            h.title.text = it.title
            h.sub.text = listOf(it.creator, it.year).filter { s -> s.isNotEmpty() }.joinToString(" · ")
            h.sub.visibility = if (h.sub.text.isNullOrEmpty()) View.GONE else View.VISIBLE
            h.coverTitle.text = it.title
            h.coverTitle.visibility = View.GONE
            h.cover.load(it.cover) {
                crossfade(true)
                listener(onError = { _, _ -> h.coverTitle.visibility = View.VISIBLE })
            }
            val running = Downloads.progress.value.keys.firstOrNull { k -> k.contains("/download/${it.id}/") }
            val pct = running?.let { k -> Downloads.progress.value[k] }
            val have = Library.all().any { b -> b.sourceUrl?.contains("/download/${it.id}/") == true }
            when {
                pct != null -> {
                    h.badge.visibility = View.VISIBLE
                    h.badge.text = if (pct >= 0) "%$pct" else "İniyor"
                    h.progress.visibility = View.VISIBLE
                    h.progress.progress = pct.coerceAtLeast(0)
                }
                have -> {
                    h.badge.visibility = View.VISIBLE
                    h.badge.text = "✓"
                    h.progress.visibility = View.INVISIBLE
                }
                Saved.has("ia:" + it.id) -> {
                    h.badge.visibility = View.VISIBLE
                    h.badge.text = "🔖"
                    h.progress.visibility = View.INVISIBLE
                }
                else -> {
                    h.badge.visibility = View.GONE
                    h.progress.visibility = View.INVISIBLE
                }
            }
            h.itemView.setOnClickListener { _ -> ArchiveSheet.newInstance(it).show(childFragmentManager, "ia") }
            h.itemView.setOnLongClickListener { v -> v.context.toggleSaved(SavedBook.of(it)); true }
        }
    }
}

/** Bir archive.org kaydının bilgileri ve içindeki kitap dosyaları */
class ArchiveSheet : BottomSheetDialogFragment() {

    companion object {
        fun newInstance(item: ArchiveItem) = ArchiveSheet().apply {
            arguments = Bundle().apply { putSerializable("item", item) }
        }
    }

    private lateinit var item: ArchiveItem
    private var detail: ArchiveDetail? = null
    private lateinit var filesBox: LinearLayout
    private lateinit var progress: LinearProgressIndicator
    private lateinit var info: TextView

    @Suppress("DEPRECATION")
    private fun readItem(): ArchiveItem? {
        val a = arguments ?: return null
        return if (Build.VERSION.SDK_INT >= 33) a.getSerializable("item", ArchiveItem::class.java)
        else a.getSerializable("item") as? ArchiveItem
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx = requireContext()
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(24))
        }
        val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val cover = ImageView(ctx).apply {
            id = View.generateViewId()
            tag = "cover"
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundResource(R.color.cover_placeholder)
            layoutParams = LinearLayout.LayoutParams(dp(96), dp(132))
        }
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(16) }
        }
        val title = TextView(ctx).apply {
            tag = "title"
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
        }
        info = TextView(ctx).apply {
            textSize = 13f
            alpha = 0.75f
            setPadding(0, dp(6), 0, 0)
            setLineSpacing(dp(2).toFloat(), 1f)
        }
        col.addView(title); col.addView(info)
        head.addView(cover); head.addView(col)
        root.addView(head)
        progress = LinearProgressIndicator(ctx).apply {
            isIndeterminate = true
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) }
        }
        root.addView(progress)
        filesBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
        }
        root.addView(filesBox)
        val web = MaterialButton(ctx, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
            text = "archive.org'da aç"
            setOnClickListener {
                try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(item.pageUrl))) } catch (_: Exception) {}
            }
        }
        val save = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            tag = "save"
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
        }
        root.addView(save, 1)
        root.addView(web)
        return NestedScrollView(ctx).apply { addView(root) }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        item = readItem() ?: run { dismiss(); return }
        view.findViewWithTag<TextView>("title").text = item.title
        view.findViewWithTag<ImageView>("cover").load(item.cover)
        info.text = listOf(item.creator, item.year).filter { it.isNotEmpty() }.joinToString(" · ")
        val save = view.findViewWithTag<MaterialButton>("save")
        fun saveLabel() { save.text = if (Saved.has("ia:" + item.id)) "🔖 Kaydedildi (kaldır)" else "🔖 İndirmeden kaydet" }
        saveLabel()
        save.setOnClickListener { requireContext().toggleSaved(SavedBook.of(item)); saveLabel() }

        viewLifecycleOwner.lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { Archive.detail(item) } }
            progress.visibility = View.GONE
            r.onSuccess { d ->
                detail = d
                view.findViewWithTag<TextView>("title").text = d.title
                info.text = d.info.joinToString("\n") { (k, v) -> "$k: $v" }
                render()
            }.onFailure {
                info.text = "Bilgiler yüklenemedi. Bağlantını kontrol et."
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                Downloads.progress.collect { if (detail != null) render() }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                Downloads.done.collect { (key, book) ->
                    val d = detail ?: return@collect
                    if (book != null && d.files.any { it.key == key } && groups(d).size == 1) {
                        requireContext().openBook(book); dismiss()
                    } else render()
                }
            }
        }
    }

    private fun groups(d: ArchiveDetail): List<Pair<String, List<ArchiveFile>>> =
        d.files.groupBy { it.base }.map { (k, v) -> k to v.sortedBy { if (it.format == "epub") 0 else 1 } }
            .sortedBy { it.first.lowercase() }

    private fun render() {
        val d = detail ?: return
        val ctx = context ?: return
        filesBox.removeAllViews()
        val gs = groups(d)
        if (gs.isEmpty()) {
            filesBox.addView(TextView(ctx).apply {
                text = "Bu kayıtta indirilebilir PDF veya EPUB yok."
                alpha = 0.75f
                setPadding(0, dp(8), 0, 0)
            })
            return
        }
        if (gs.size > 1) {
            filesBox.addView(TextView(ctx).apply {
                text = "Bu kayıtta ${gs.size} kitap var. İstediğini seç:"
                textSize = 13f
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, dp(8), 0, dp(4))
            })
        }
        val creator = d.creator
        for ((name, files) in gs.take(300)) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(8), 0, dp(8))
            }
            if (gs.size > 1) {
                row.addView(TextView(ctx).apply { text = name; textSize = 14f })
            }
            val buttons = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.START }
            for (f in files) {
                val have = Library.findBySource(f.key)
                val pct = Downloads.progress.value[f.key]
                val label = when {
                    have != null -> "Oku (${f.format.uppercase()})"
                    pct != null -> if (pct >= 0) "İniyor %$pct" else "İniyor…"
                    else -> "${f.format.uppercase()} ${f.sizeText}".trim()
                }
                val b = if (gs.size == 1) MaterialButton(ctx) else
                    MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
                b.text = label
                b.isEnabled = pct == null
                b.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) }
                b.setOnClickListener {
                    if (have != null) { requireContext().openBook(have); dismiss() }
                    else {
                        val t = if (gs.size == 1) d.title else name
                        Downloads.start(requireContext(), f.key, t, creator, f.url, f.format, item.pageUrl)
                        render()
                    }
                }
                buttons.addView(b)
            }
            row.addView(buttons)
            filesBox.addView(row)
        }
        if (gs.size > 300) filesBox.addView(TextView(ctx).apply { text = "…ve ${gs.size - 300} kitap daha (archive.org'da aç)" })
    }
}
