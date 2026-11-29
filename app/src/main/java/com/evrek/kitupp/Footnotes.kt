package com.evrek.kitupp

import android.net.Uri
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Entities
import org.jsoup.safety.Safelist
import java.io.File

/**
 * Dipnotlar: metindeki (1), [2], ¹ gibi işaretlere veya EPUB dipnot bağlantılarına dokununca
 * not, olduğu yerde küçük bir pencerede açılır; sayfa başka yere gitmez.
 */
object Footnotes {

    /** Sayfaya bir kez eklenen betik. KT köprüsü üzerinden Kotlin'den not metnini ister. */
    const val JS = """
(function(){
  if(window.ktInit) return; window.ktInit=1;
  window.ktReq={}; var reqId=0;
  function closePop(){var p=document.getElementById('kt-pop'); if(p) p.parentNode.removeChild(p);}
  window.addEventListener('scroll', closePop, {passive:true});
  function ask(kind,key,el){
    reqId++; window.ktReq[reqId]=el;
    try{ KT.find(kind,String(key),reqId); }catch(e){}
  }
  window.ktNote=function(id,res){
    var el=window.ktReq[id]; delete window.ktReq[id];
    if(!el||!res||(!res.h&&!res.t)){ return; }
    closePop();
    var p=document.createElement('div'); p.id='kt-pop';
    try{ p.innerHTML=res.h; }catch(e){ p.textContent=res.t; }
    if(!p.textContent.trim()) p.textContent=res.t;
    document.body.appendChild(p);
    var r=el.getBoundingClientRect(), H=window.innerHeight;
    if(r.bottom > H*0.55){ p.style.bottom=(H-r.top+8)+'px'; }
    else { p.style.top=(r.bottom+8)+'px'; }
  };
  document.addEventListener('click',function(e){
    var p=document.getElementById('kt-pop');
    if(p){ if(p.contains(e.target)){ return; } closePop(); }
    var fn=e.target.closest ? e.target.closest('.kt-fn') : null;
    if(fn){ e.preventDefault(); e.stopPropagation(); ask('num', fn.getAttribute('data-n'), fn); return; }
    var a=e.target.closest ? e.target.closest('a[href]') : null;
    if(!a) return;
    var h=a.getAttribute('href')||'';
    if(h.indexOf('#')<0) return;
    var t=(a.textContent||'').trim();
    var et=(a.getAttribute('epub:type')||'')+' '+(a.getAttribute('role')||'')+' '+(a.className||'');
    var isNote=/noteref|footnote|endnote/i.test(et) || !!a.closest('sup') ||
      /^[\(\[]?\*?\d{1,3}[\)\]]?$/.test(t) || /^\*+$/.test(t) || /^[¹²³⁴⁵⁶⁷⁸⁹⁰]+$/.test(t);
    if(isNote){ e.preventDefault(); e.stopPropagation(); ask('href', h, a); }
  }, true);

  // Bağlantısız (1) / [1] işaretlerini dokunulabilir yap
  var skip={A:1,SCRIPT:1,STYLE:1,MARK:1,TITLE:1};
  var re=/[\(\[](\d{1,3})[\)\]]/g;
  var walker=document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT,null), nodes=[], n;
  while((n=walker.nextNode())){
    var par=n.parentNode, bad=false;
    while(par&&par!==document.body){ if(skip[par.nodeName.toUpperCase()]){bad=true;break;} par=par.parentNode; }
    if(!bad && re.test(n.nodeValue)) nodes.push(n);
    re.lastIndex=0;
  }
  nodes.slice(0,2000).forEach(function(node){
    var s=node.nodeValue, out=document.createDocumentFragment(), last=0, m, any=false;
    re.lastIndex=0;
    while((m=re.exec(s))){
      var pre=s.slice(0,m.index), nl=pre.lastIndexOf('\n'), lineBefore=pre.slice(nl+1);
      var block=node.parentNode; while(block&&block!==document.body&&!/^(P|LI|DIV|H\d|BLOCKQUOTE|TD|DD|SECTION|ASIDE)$/i.test(block.nodeName)) block=block.parentNode;
      var atStart = lineBefore.trim()==='' && (nl>=0 || (block && (block.textContent||'').trim().indexOf(m[0])===0));
      if(atStart) continue;
      out.appendChild(document.createTextNode(s.slice(last,m.index)));
      var sp=document.createElement('span'); sp.className='kt-fn'; sp.setAttribute('data-n',m[1]); sp.textContent=m[0];
      out.appendChild(sp); last=m.index+m[0].length; any=true;
    }
    if(!any) return;
    out.appendChild(document.createTextNode(s.slice(last)));
    node.parentNode.replaceChild(out,node);
  });
})();
"""

    fun css(bg: String, fg: String): String {
        val pop = when (bg.uppercase()) {
            "#FFFFFF" -> "#F7F2EA"
            "#F4ECD8" -> "#FFF9EC"
            else -> "#2A2622"
        }
        return "#kt-pop{position:fixed !important;left:10px !important;right:10px !important;z-index:2147483647 !important;" +
            "background:$pop !important;color:$fg !important;border:1px solid rgba(160,110,60,.45) !important;" +
            "border-radius:14px !important;padding:12px 16px !important;box-shadow:0 8px 28px rgba(0,0,0,.35) !important;" +
            "max-height:45vh !important;overflow:auto !important;font-size:.92em !important;line-height:1.5 !important;" +
            "text-indent:0 !important;margin:0 !important;}" +
            "#kt-pop *{background:transparent !important;color:$fg !important;font-size:1em !important;}" +
            ".kt-fn{color:#C0743E !important;font-weight:bold;}"
    }

    private val out = Document.OutputSettings()
        .syntax(Document.OutputSettings.Syntax.xml)
        .escapeMode(Entities.EscapeMode.xhtml)
        .prettyPrint(false)

    private fun result(el: Element): Pair<String, String>? {
        el.select("a[href]").forEach { a ->
            val t = a.text().trim()
            if (t.isEmpty() || t == "↩" || t == "↩︎" || t.length <= 3) a.remove() else a.unwrap()
        }
        val text = el.text().trim()
        if (text.isEmpty()) return null
        val html = Jsoup.clean(el.html(), "", Safelist.basic().removeTags("a"), out)
        return html.take(6000) to text.take(3000)
    }

    /** EPUB bağlantısı: href'in gösterdiği öğe (gerekirse onu içeren paragraf). */
    fun byHref(current: File, href: String): Pair<String, String>? {
        val path = Uri.decode(href.substringBefore('#'))
        val id = Uri.decode(href.substringAfter('#', ""))
        if (id.isEmpty()) return null
        val file = if (path.isEmpty()) current else File(current.parentFile, path)
        if (!file.exists()) return null
        val doc = Jsoup.parse(file, "UTF-8")
        var el: Element = doc.getElementById(id) ?: doc.selectFirst("[name=$id]") ?: return null
        val inline = setOf("a", "span", "sup", "sub", "b", "i", "em", "strong", "small")
        while (el.parent() != null && el.tagName() != "body" && (el.tagName() in inline || el.text().trim().length < 4)) {
            el = el.parent()!!
        }
        if (el.tagName() == "body") return null
        return result(el)
    }

    private fun markerRegex(n: String) = Regex("^\\s*[(\\[]?\\s*" + Regex.escape(n) + "\\s*[)\\].]")

    /** (n) / [n] işaretinin açıklaması: satır başında aynı numarayla başlayan son blok. */
    fun byNumberEpub(chapters: List<File>, current: Int, n: String): Pair<String, String>? {
        val re = markerRegex(n)
        val order = ArrayList<Int>()
        if (current in chapters.indices) order.add(current)
        for (i in current + 1 until chapters.size) order.add(i)
        for (i in current - 1 downTo 0) order.add(i)
        for (i in order) {
            val doc = try { Jsoup.parse(chapters[i], "UTF-8") } catch (_: Exception) { continue }
            val hits = doc.select("p, li, div, aside, dd, td, blockquote").filter { e ->
                re.containsMatchIn(e.text()) && e.children().none { c -> re.containsMatchIn(c.text()) && c.tagName() in setOf("p", "li", "div", "aside", "dd", "td", "blockquote") }
            }
            val hit = hits.lastOrNull() ?: continue
            return result(hit.clone())
        }
        return null
    }

    fun byNumberText(fullText: String, n: String): Pair<String, String>? {
        val re = markerRegex(n)
        val lines = fullText.split('\n')
        val idx = lines.indices.lastOrNull { re.containsMatchIn(lines[it]) } ?: return null
        val sb = StringBuilder(lines[idx].trim())
        val any = Regex("^\\s*[(\\[]?\\s*\\d{1,3}\\s*[)\\].]")
        var i = idx + 1
        while (i < lines.size && lines[i].isNotBlank() && !any.containsMatchIn(lines[i]) && sb.length < 2500) {
            sb.append(' ').append(lines[i].trim()); i++
        }
        val t = sb.toString()
        val esc = t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        return esc to t
    }
}
