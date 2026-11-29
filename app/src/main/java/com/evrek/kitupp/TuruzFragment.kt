package com.evrek.kitupp

import android.content.Intent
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
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import coil.load
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class TuruzFragment : Fragment() {

    private lateinit var list: RecyclerView
    private lateinit var refresh: SwipeRefreshLayout
    private lateinit var status: View
    private lateinit var statusText: TextView
    private lateinit var search: TextInputEditText
    private val adapter = ItemAdapter()

    private var category: Int? = null
    private var searchQuery: String? = null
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

        val span = (resources.displayMetrics.widthPixels / resources.displayMetrics.density / 120).toInt().coerceIn(3, 8)
        val lm = GridLayoutManager(requireContext(), span)
        list.layoutManager = lm
        list.adapter = adapter
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (dy > 0 && !loading && !ended && lm.findLastVisibleItemPosition() >= adapter.itemCount - span * 2) {
                    load(false)
                }
            }
        })
        refresh.setOnRefreshListener { load(true) }
        view.findViewById<Button>(R.id.retry).setOnClickListener { load(adapter.items.isEmpty()) }
        view.findViewById<Button>(R.id.relay).setOnClickListener { RelayDialog.show(requireContext()) { load(true) } }

        val chips = view.findViewById<ChipGroup>(R.id.chips)
        Turuz.categories.forEachIndexed { i, (name, catId) ->
            val chip = Chip(requireContext()).apply {
                text = name
                isCheckable = true
                isCheckedIconVisible = false
                this.id = View.generateViewId()
                setOnClickListener {
                    isChecked = true
                    if (category != catId || searchQuery != null) {
                        category = catId
                        searchQuery = null
                        search.setText("")
                        load(true)
                    }
                }
            }
            chips.addView(chip)
            if (i == 0) chips.check(chip.id)
        }

        search.setOnEditorActionListener { v, actionId, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_SEARCH || enter) {
                val q = v.text?.toString()?.trim().orEmpty()
                if (q.isNotEmpty()) {
                    searchQuery = q
                    chips.clearCheck()
                    hideKeyboard(v)
                    load(true)
                }
                true
            } else false
        }

        // indirme durumunu kartlarda göster
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                Downloads.progress.collect { adapter.notifyDataSetChanged() }
            }
        }
        val libListener: () -> Unit = { adapter.notifyDataSetChanged() }
        Library.addListener(libListener)
        Saved.addListener(libListener)
        viewLifecycleOwner.lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) {
                Library.removeListener(libListener)
                Saved.removeListener(libListener)
            }
        })

        if (adapter.items.isEmpty()) load(true)
    }

    private fun hideKeyboard(v: View) {
        val imm = requireContext().getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(v.windowToken, 0)
        v.clearFocus()
    }

    private fun load(reset: Boolean) {
        if (reset) {
            generation++
            page = 1
            ended = false
            loading = false
        }
        if (loading) return
        loading = true
        val gen = generation
        val q = searchQuery
        val url = if (q != null) Turuz.searchUrl(q) else Turuz.listUrl(category, page)
        if (reset) {
            adapter.items = emptyList()
            adapter.notifyDataSetChanged()
            refresh.isRefreshing = true
        }
        status.visibility = View.GONE
        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { Turuz.parseList(Turuz.fetch(url)) } }
            if (gen != generation) return@launch
            loading = false
            refresh.isRefreshing = false
            result.onSuccess { found ->
                val known = adapter.items.map { it.url }.toHashSet()
                val fresh = found.filter { known.add(it.url) }
                if (fresh.isEmpty() || q != null) ended = true
                page++
                adapter.items = adapter.items + fresh
                adapter.notifyDataSetChanged()
                if (adapter.items.isEmpty()) showStatus(if (q != null) "\"$q\" için sonuç bulunamadı." else "Kitap bulunamadı.", false)
            }.onFailure { e ->
                if (adapter.items.isEmpty()) showStatus("Turuz'a bağlanılamadı.\n(${e.javaClass.simpleName}: ${e.message?.take(170)})\n[${Net.lastInfo} · ${TuruzHeaders.modeNames[TuruzHeaders.mode]}]", true)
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
        var items: List<TuruzItem> = emptyList()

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
            h.sub.visibility = View.GONE
            h.coverTitle.text = it.title
            h.coverTitle.visibility = if (it.cover == null) View.VISIBLE else View.GONE
            if (it.cover != null) {
                h.cover.load(it.cover) {
                    crossfade(true)
                    listener(onError = { _, _ -> h.coverTitle.visibility = View.VISIBLE })
                }
            } else h.cover.setImageDrawable(null)

            val pct = Downloads.progress.value[it.url]
            when {
                pct != null -> {
                    h.badge.visibility = View.VISIBLE
                    h.badge.text = if (pct >= 0) "%$pct" else "İniyor"
                    h.progress.visibility = View.VISIBLE
                    h.progress.progress = pct.coerceAtLeast(0)
                }
                Library.findBySource(it.url) != null -> {
                    h.badge.visibility = View.VISIBLE
                    h.badge.text = "✓ İndirildi"
                    h.progress.visibility = View.INVISIBLE
                }
                Saved.has("turuz:" + it.url) -> {
                    h.badge.visibility = View.VISIBLE
                    h.badge.text = "🔖"
                    h.progress.visibility = View.INVISIBLE
                }
                else -> {
                    h.badge.visibility = View.GONE
                    h.progress.visibility = View.INVISIBLE
                }
            }
            h.itemView.setOnClickListener { _ ->
                val existing = Library.findBySource(it.url)
                if (existing != null) requireContext().openBook(existing)
                else BookDetailSheet.newInstance(it).show(childFragmentManager, "detail")
            }
            h.itemView.setOnLongClickListener { v ->
                v.context.toggleSaved(SavedBook.of(it)); true
            }
        }
    }
}

class BookDetailSheet : BottomSheetDialogFragment() {

    companion object {
        fun newInstance(item: TuruzItem) = BookDetailSheet().apply {
            arguments = Bundle().apply { putSerializable("item", item) }
        }
    }

    private lateinit var item: TuruzItem
    private var detail: TuruzDetail? = null

    @Suppress("DEPRECATION")
    private fun readItem(): TuruzItem? {
        val args = arguments ?: return null
        return if (Build.VERSION.SDK_INT >= 33) args.getSerializable("item", TuruzItem::class.java)
        else args.getSerializable("item") as? TuruzItem
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.sheet_book_detail, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        item = readItem() ?: run { dismiss(); return }
        val cover = view.findViewById<ImageView>(R.id.cover)
        val title = view.findViewById<TextView>(R.id.title)
        val info = view.findViewById<TextView>(R.id.info)
        val progress = view.findViewById<LinearProgressIndicator>(R.id.progress)
        val action = view.findViewById<Button>(R.id.action)
        val web = view.findViewById<Button>(R.id.web)

        title.text = item.title
        item.cover?.let { cover.load(it) }
        web.setOnClickListener {
            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(item.url))) } catch (_: Exception) {}
        }
        val save = view.findViewById<Button>(R.id.save)
        fun saveLabel() { save.text = if (Saved.has("turuz:" + item.url)) "🔖 Kaydedildi (kaldır)" else "🔖 İndirmeden kaydet" }
        saveLabel()
        save.setOnClickListener { requireContext().toggleSaved(SavedBook.of(item)); saveLabel() }

        fun render() {
            val d = detail
            val pct = Downloads.progress.value[item.url]
            val book = Library.findBySource(item.url)
            when {
                book != null -> {
                    progress.visibility = View.GONE
                    action.isEnabled = true
                    action.text = "Oku"
                    action.setOnClickListener { requireContext().openBook(book); dismiss() }
                }
                pct != null -> {
                    progress.visibility = View.VISIBLE
                    progress.isIndeterminate = pct < 0
                    if (pct >= 0) progress.setProgressCompat(pct, true)
                    action.isEnabled = false
                    action.text = if (pct >= 0) "İndiriliyor… %$pct" else "İndiriliyor…"
                }
                d == null -> {
                    progress.visibility = View.VISIBLE
                    progress.isIndeterminate = true
                    action.isEnabled = false
                    action.text = "Yükleniyor…"
                }
                d.pdfUrl == null -> {
                    progress.visibility = View.GONE
                    action.isEnabled = false
                    action.text = "İndirme bağlantısı bulunamadı"
                }
                else -> {
                    progress.visibility = View.GONE
                    action.isEnabled = true
                    action.text = "İndir ve oku"
                    action.setOnClickListener { Downloads.start(requireContext(), item, d); render() }
                }
            }
        }
        render()

        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { Turuz.detail(item) } }
            result.onSuccess { d ->
                detail = d
                if (d.cover != null && item.cover == null) cover.load(d.cover)
                info.text = d.info.joinToString("\n") { (k, v) -> "$k: $v" }
            }.onFailure {
                info.text = "Bilgiler yüklenemedi. Bağlantını kontrol et."
                detail = TuruzDetail(item.title, null, null, item.cover, emptyList(), "")
            }
            render()
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                Downloads.progress.collect { render() }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                Downloads.done.collect { (url, book) ->
                    if (url == item.url && book != null) {
                        requireContext().openBook(book)
                        dismiss()
                    } else render()
                }
            }
        }
    }
}

object RelayDialog {
    fun show(ctx: android.content.Context, onSaved: () -> Unit) {
        val pad = (20 * ctx.resources.displayMetrics.density).toInt()
        val box = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val help = TextView(ctx).apply {
            text = "Turuz, Türkiye'den ve Cloudflare'den gelen bağlantıları reddediyor ama Google'ı engellemiyor. " +
                "PDF'leri indirmek için kendi ücretsiz Google aktarıcını kurabilirsin:\n\n" +
                "1) Bilgisayarda script.google.com → Yeni proje.\n" +
                "2) İçindekini sil, aşağıdaki \"Kodu kopyala\" ile aldığın kodu yapıştır, kaydet.\n" +
                "3) Dağıt → Yeni dağıtım → Tür: Web uygulaması; Erişim: Herkes → Dağıt → izin ver.\n" +
                "4) Verilen …/exec adresini buraya yapıştır."
            textSize = 14f
        }
        val input = android.widget.EditText(ctx).apply {
            hint = "https://script.google.com/macros/s/…/exec"
            setText(Prefs.str(ctx, "worker_url") ?: "")
            inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
        }
        box.addView(help)
        box.addView(input)
        com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
            .setTitle("Turuz aktarıcısı")
            .setView(box)
            .setPositiveButton("Kaydet") { _, _ ->
                var u = input.text.toString().trim()
                if (u.isNotEmpty() && !u.startsWith("http")) u = "https://$u"
                if (u.contains("script.google.com")) {
                    Prefs.setStr(ctx, "gas_url", u)
                    TuruzHeaders.gasUrl = u
                } else {
                    Prefs.setStr(ctx, "worker_url", u.ifEmpty { null })
                    TuruzHeaders.workerUrl = u.ifEmpty { null } ?: Prefs.str(ctx, "worker_default")
                }
                onSaved()
            }
            .setNeutralButton("Kodu kopyala") { _, _ ->
                val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("Kitupp aktarıcı", GAS_CODE))
                ctx.toast("Kod kopyalandı. Apps Script'e yapıştır.")
            }
            .setNegativeButton("Vazgeç", null)
            .show()
    }
}
