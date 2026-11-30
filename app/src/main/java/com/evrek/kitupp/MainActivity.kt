package com.evrek.kitupp

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomnavigation.BottomNavigationView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var nav: BottomNavigationView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        fitSystemBars()
        nav = findViewById(R.id.bottomNav)
        nav.setOnItemSelectedListener { item ->
            show(
                when (item.itemId) {
                    R.id.nav_turuz -> "turuz"
                    R.id.nav_notes -> "notes"
                    R.id.nav_archive -> "archive"
                    else -> "library"
                }
            )
            true
        }
        if (savedInstanceState == null) {
            show("library")
            handleView(intent)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleView(intent)
    }

    fun goTuruz() {
        nav.selectedItemId = R.id.nav_archive
    }

    /** Turuz sekmesi yalnızca kişisel aktarıcı tanımlıysa görünür */
    fun updateTabs() {
        val on = Prefs.bool(this, "turuz_on") && Prefs.str(this, "gas_url") != null
        nav.menu.findItem(R.id.nav_turuz).isVisible = on
        if (!on && nav.selectedItemId == R.id.nav_turuz) nav.selectedItemId = R.id.nav_library
    }

    override fun onResume() {
        super.onResume()
        updateTabs()
    }

    private fun show(tag: String) {
        val fm = supportFragmentManager
        val tx = fm.beginTransaction()
        for (t in listOf("library", "turuz", "archive", "notes")) {
            val f = fm.findFragmentByTag(t)
            if (t == tag) {
                if (f == null) {
                    val nf: Fragment = when (t) {
                        "turuz" -> TuruzFragment()
                        "notes" -> NotesFragment.newInstance(null)
                        "archive" -> DiscoverFragment()
                        else -> LibraryFragment()
                    }
                    tx.add(R.id.container, nf, t)
                } else tx.show(f)
            } else if (f != null) tx.hide(f)
        }
        tx.commit()
    }

    /** Dosya yöneticisinden "Kitupp ile aç" denince dosyanın bir kopyası kitaplığa alınır. */
    private fun handleView(incoming: Intent?) {
        val intent = incoming ?: return
        if (intent.action != Intent.ACTION_VIEW) return
        val uri: Uri = intent.data ?: return
        val mime = intent.type
        intent.action = null
        lifecycleScope.launch {
            val book = withContext(Dispatchers.IO) {
                try {
                    val name = displayName(uri) ?: "kitap"
                    val fmt = formatOf(name, mime ?: contentResolver.getType(uri)) ?: return@withContext null
                    val dir = File(filesDir, "books").apply { mkdirs() }
                    var fileName = safeFileName(name)
                    if (!fileName.lowercase().endsWith(".$fmt")) fileName += ".$fmt"
                    val out = File(dir, fileName)
                    if (!out.exists()) {
                        contentResolver.openInputStream(uri)?.use { input ->
                            out.outputStream().use { input.copyTo(it) }
                        } ?: return@withContext null
                    }
                    Library.add(Book(idFor(out.absolutePath), cleanTitle(name), uri = out.absolutePath, format = fmt))
                } catch (_: Exception) {
                    null
                }
            }
            if (book != null) openBook(book) else toast(t(R.string.open_failed))
        }
    }
}
