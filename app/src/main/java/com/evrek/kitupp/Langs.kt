package com.evrek.kitupp

import android.content.Context
import android.view.View
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Locale

/** Dil filtresi: "Tüm diller", telefonun dili, İngilizce ve dünyadaki bütün diller. */
object Langs {

    fun device(): String = Locale.getDefault().language.ifEmpty { "en" }

    fun name(code: String): String {
        val n = Locale(code).getDisplayLanguage(Locale.getDefault())
        return n.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }
    }

    /** Bütün ISO dilleri, telefonun dilinde alfabetik */
    val all: List<String> by lazy {
        Locale.getISOLanguages().filter { c ->
            val n = Locale(c).getDisplayLanguage(Locale.getDefault())
            n.isNotBlank() && !n.equals(c, true)
        }.sortedBy { name(it).lowercase(Locale.getDefault()) }
    }

    // archive.org bazı kayıtlarda ISO 639-2/B kodlarını kullanıyor
    private val bibliographic = mapOf(
        "de" to "ger", "fa" to "per", "zh" to "chi", "fr" to "fre", "nl" to "dut", "cs" to "cze",
        "el" to "gre", "hy" to "arm", "ka" to "geo", "ms" to "may", "ro" to "rum", "sk" to "slo",
        "sq" to "alb", "eu" to "baq", "is" to "ice", "mk" to "mac", "my" to "bur", "cy" to "wel", "bo" to "tib",
    )

    /** archive.org "language" alanı için sorgu: kod, 3 harfli kodlar ve İngilizce adı */
    fun archiveQuery(code: String): String {
        val l = Locale(code)
        val iso3 = try { l.isO3Language } catch (_: Exception) { "" }
        val en = l.getDisplayLanguage(Locale.ENGLISH)
        val native = l.getDisplayLanguage(l)
        return listOf(iso3, bibliographic[code] ?: "", "\"$en\"", if (native.isNotBlank() && native != en) "\"$native\"" else "", code)
            .filter { it.isNotBlank() && it != "\"\"" }
            .distinct()
            .joinToString(" OR ")
    }

    /**
     * Dil çiplerini kurar. [initial] null ise "Tüm diller" seçilir.
     * Seçim değişince [onPick] çağrılır (null = tüm diller).
     */
    fun setupChips(ctx: Context, group: ChipGroup, initial: String?, onPick: (String?) -> Unit) {
        group.removeAllViews()
        val shown = LinkedHashSet<String?>()
        shown.add(null)
        if (device() != "en") shown.add(device())
        shown.add("en")
        if (initial != null) shown.add(initial)

        fun chipFor(code: String?): Chip = Chip(ctx).apply {
            text = if (code == null) t(R.string.lang_all) else name(code)
            tag = code ?: "*"
            isCheckable = true
            isCheckedIconVisible = false
            id = View.generateViewId()
            setOnClickListener {
                isChecked = true
                onPick(code)
            }
        }

        val more = Chip(ctx).apply {
            text = t(R.string.lang_more)
            isCheckable = false
            id = View.generateViewId()
        }
        for (c in shown) {
            val chip = chipFor(c)
            group.addView(chip)
            if (c == initial) group.check(chip.id)
        }
        group.addView(more)
        more.setOnClickListener {
            val names = all.map { name(it) }.toTypedArray()
            MaterialAlertDialogBuilder(ctx)
                .setTitle(t(R.string.lang_pick))
                .setItems(names) { _, which ->
                    val code = all[which]
                    var chip: Chip? = null
                    for (i in 0 until group.childCount) {
                        val v = group.getChildAt(i)
                        if (v is Chip && v.tag == code) chip = v
                    }
                    if (chip == null) {
                        chip = chipFor(code)
                        group.addView(chip, group.indexOfChild(more))
                    }
                    group.check(chip.id)
                    onPick(code)
                }
                .setNegativeButton(t(R.string.cancel), null)
                .show()
        }
    }
}
