package com.evrek.kitupp

import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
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
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.io.Serializable
import java.net.URLEncoder

/** Project Gutenberg kitabı (telif süresi dolmuş, serbest) */
data class GutenbergBook(
    val id: Int,
    val title: String,
    val author: String,
) : Serializable {
    val cover: String get() = "https://www.gutenberg.org/cache/epub/$id/pg$id.cover.medium.jpg"
    val epubUrl: String get() = "https://www.gutenberg.org/ebooks/$id.epub3.images"
    val pageUrl: String get() = "https://www.gutenberg.org/ebooks/$id"
}

object Gutenberg {
    val languages: List<Pair<String, String?>> = listOf(
        "En popüler" to null,
        "İngilizce" to "en",
        "Fransızca" to "fr",
        "Almanca" to "de",
        "İspanyolca" to "es",
        "İtalyanca" to "it",
        "Rusça" to "ru",
        "Arapça" to "ar",
    )

    fun search(query: String?, lang: String?, page: Int): List<GutenbergBook> {
        val sb = StringBuilder("https://gutendex.com/books/?page=$page")
        if (!query.isNullOrBlank()) sb.append("&search=").append(URLEncoder.encode(query.trim(), "UTF-8"))
        if (lang != null) sb.append("&languages=").append(lang)
        val req = Request.Builder().url(sb.toString()).header("User-Agent", "Kitupp/1.0 (Android e-kitap okuyucu)").build()
        val body = Net.client.newBuilder().readTimeout(90, java.util.concurrent.TimeUnit.SECONDS).build()
            .newCall(req).execute().use { r ->
                if (r.code == 404) return emptyList()
                if (!r.isSuccessful) throw IOException("Gutenberg hatası: ${r.code}")
                r.body?.string() ?: throw IOException("Boş yanıt")
            }
        val arr = JSONObject(body).optJSONArray("results") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val formats = o.optJSONObject("formats") ?: return@mapNotNull null
            if (!formats.has("application/epub+zip")) return@mapNotNull null
            val authors = o.optJSONArray("authors")
            val author = if (authors != null && authors.length() > 0) {
                // "Soyad, Ad" → "Ad Soyad"
                val n = authors.optJSONObject(0)?.optString("name").orEmpty()
                if (n.contains(", ")) n.substringAfter(", ") + " " + n.substringBefore(", ") else n
            } else ""
            GutenbergBook(o.optInt("id"), o.optString("title"), author)
        }
    }
}

/** Keşfet: kaynak sekmeleri (Internet Archive, Project Gutenberg) */
class DiscoverFragment : Fragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx = requireContext()
        val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val tabs = com.google.android.material.tabs.TabLayout(ctx).apply {
            tabMode = com.google.android.material.tabs.TabLayout.MODE_FIXED
            addTab(newTab().setText("Internet Archive"))
            addTab(newTab().setText("Project Gutenberg"))
        }
        val box = android.widget.FrameLayout(ctx).apply { id = R.id.discover_container }
        root.addView(tabs, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        tabs.addOnTabSelectedListener(object : com.google.android.material.tabs.TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: com.google.android.material.tabs.TabLayout.Tab) = show(tab.position)
            override fun onTabUnselected(tab: com.google.android.material.tabs.TabLayout.Tab) {}
            override fun onTabReselected(tab: com.google.android.material.tabs.TabLayout.Tab) {}
        })
        return root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        if (savedInstanceState == null) show(0)
    }

    private fun show(i: Int) {
        val fm = childFragmentManager
        val tx = fm.beginTransaction()
        listOf("ia", "gb").forEachIndexed { idx, tag ->
            val f = fm.findFragmentByTag(tag)
            if (idx == i) {
                if (f == null) tx.add(R.id.discover_container, if (tag == "ia") ArchiveFragment() else GutenbergFragment(), tag)
                else tx.show(f)
            } else if (f != null) tx.hide(f)
        }
        tx.commit()
    }
}

class GutenbergFragment : Fragment() {

    private lateinit var refresh: SwipeRefreshLayout
    private lateinit var status: View
    private lateinit var statusText: TextView
    private val adapter = ItemAdapter()
    private var lang: String? = null
    private var query: String? = null
    private var page = 1
    private var loading = false
    private var ended = false
    private var generation = 0

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_turuz, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val list = view.findViewById<RecyclerView>(R.id.list)
        refresh = view.findViewById(R.id.refresh)
        status = view.findViewById(R.id.status)
        statusText = view.findViewById(R.id.statusText)
        view.findViewById<TextInputLayout>(R.id.searchBox).hint = "Gutenberg'de kitap, yazar ara"
        view.findViewById<View>(R.id.relay).visibility = View.GONE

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

        val chips = view.findViewById<ChipGroup>(R.id.chips)
        Gutenberg.languages.forEachIndexed { i, (name, code) ->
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
        val search = view.findViewById<TextInputEditText>(R.id.search)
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
        val l: () -> Unit = { adapter.notifyDataSetChanged() }
        Saved.addListener(l); Library.addListener(l)
        viewLifecycleOwner.lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) { Saved.removeListener(l); Library.removeListener(l) }
        })
        if (adapter.items.isEmpty()) load(true)
    }

    private fun load(reset: Boolean) {
        if (reset) { generation++; page = 1; ended = false; loading = false }
        if (loading) return
        loading = true
        val gen = generation
        val q = query; val l = lang; val p = page
        if (reset) { adapter.items = emptyList(); adapter.notifyDataSetChanged(); refresh.isRefreshing = true }
        status.visibility = View.GONE
        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { Gutenberg.search(q, l, p) } }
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
                if (adapter.items.isEmpty()) showStatus("Project Gutenberg'e bağlanılamadı.\n(${e.javaClass.simpleName}: ${e.message?.take(120)})", true)
                else requireContext().toast("Daha fazla yüklenemedi")
            }
        }
    }

    private fun showStatus(msg: String, retry: Boolean) {
        status.visibility = View.VISIBLE
        statusText.text = msg
        view?.findViewById<View>(R.id.retry)?.visibility = if (retry) View.VISIBLE else View.GONE
    }

    inner class ItemAdapter : RecyclerView.Adapter<ItemAdapter.H>() {
        var items: List<GutenbergBook> = emptyList()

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
            h.sub.text = b.author
            h.sub.visibility = if (b.author.isEmpty()) View.GONE else View.VISIBLE
            h.coverTitle.text = b.title
            h.coverTitle.visibility = View.GONE
            h.cover.load(b.cover) { crossfade(true); listener(onError = { _, _ -> h.coverTitle.visibility = View.VISIBLE }) }
            val pct = Downloads.progress.value[b.epubUrl]
            when {
                pct != null -> { h.badge.visibility = View.VISIBLE; h.badge.text = if (pct >= 0) "%$pct" else "İniyor" }
                Library.findBySource(b.epubUrl) != null -> { h.badge.visibility = View.VISIBLE; h.badge.text = "✓" }
                Saved.has("gb:" + b.id) -> { h.badge.visibility = View.VISIBLE; h.badge.text = "🔖" }
                else -> h.badge.visibility = View.GONE
            }
            h.progress.visibility = View.INVISIBLE
            h.itemView.setOnClickListener {
                val have = Library.findBySource(b.epubUrl)
                if (have != null) it.context.openBook(have)
                else GutenbergSheet.newInstance(b).show(childFragmentManager, "gb")
            }
            h.itemView.setOnLongClickListener { v -> v.context.toggleSaved(SavedBook.of(b)); true }
        }
    }
}

class GutenbergSheet : BottomSheetDialogFragment() {
    companion object {
        fun newInstance(b: GutenbergBook) = GutenbergSheet().apply { arguments = Bundle().apply { putSerializable("b", b) } }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    @Suppress("DEPRECATION")
    private fun book(): GutenbergBook? {
        val a = arguments ?: return null
        return if (Build.VERSION.SDK_INT >= 33) a.getSerializable("b", GutenbergBook::class.java) else a.getSerializable("b") as? GutenbergBook
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx = requireContext()
        val b = book() ?: return View(ctx)
        val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(20), dp(20), dp(24)) }
        val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val cover = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundResource(R.color.cover_placeholder)
            layoutParams = LinearLayout.LayoutParams(dp(96), dp(132))
            load(b.cover)
        }
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(16) }
        }
        col.addView(TextView(ctx).apply { text = b.title; textSize = 17f; setTypeface(typeface, Typeface.BOLD) })
        col.addView(TextView(ctx).apply { text = b.author; alpha = 0.75f; setPadding(0, dp(6), 0, 0) })
        col.addView(TextView(ctx).apply {
            text = "Project Gutenberg · telif süresi dolmuş, serbest kitap"
            textSize = 12f; alpha = 0.6f; setPadding(0, dp(6), 0, 0)
        })
        head.addView(cover); head.addView(col)
        root.addView(head)
        val action = MaterialButton(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)).apply { topMargin = dp(16) }
        }
        val save = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) }
        }
        val web = MaterialButton(ctx, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
            text = "gutenberg.org'da aç"
            setOnClickListener { try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(b.pageUrl))) } catch (_: Exception) {} }
        }
        root.addView(action); root.addView(save); root.addView(web)

        fun render() {
            val have = Library.findBySource(b.epubUrl)
            val pct = Downloads.progress.value[b.epubUrl]
            when {
                have != null -> { action.isEnabled = true; action.text = "Oku"; action.setOnClickListener { requireContext().openBook(have); dismiss() } }
                pct != null -> { action.isEnabled = false; action.text = if (pct >= 0) "İndiriliyor… %$pct" else "İndiriliyor…" }
                else -> {
                    action.isEnabled = true; action.text = "EPUB indir ve oku"
                    action.setOnClickListener {
                        Downloads.start(requireContext(), b.epubUrl, b.title, b.author, b.epubUrl, "epub", b.pageUrl); render()
                    }
                }
            }
            save.text = if (Saved.has("gb:" + b.id)) "🔖 Kaydedildi (kaldır)" else "🔖 İndirmeden kaydet"
        }
        save.setOnClickListener { requireContext().toggleSaved(SavedBook.of(b)); render() }
        render()
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) { Downloads.progress.collect { render() } }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                Downloads.done.collect { (key, bk) -> if (key == b.epubUrl && bk != null) { requireContext().openBook(bk); dismiss() } else render() }
            }
        }
        return NestedScrollView(ctx).apply { addView(root) }
    }
}
