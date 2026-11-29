package com.evrek.kitupp

/**
 * Kesintisiz okuyucunun sayfa içi betikleri:
 *  - konum takibi (hangi bölümdeyiz, bölümün yüzde kaçı, kitabın yüzde kaçı)
 *  - dipnotlar: (1), [2] veya dipnot bağlantısına dokununca not olduğu yerde küçük pencerede açılır
 */
object Footnotes {

    const val JS = """
(function(){
  if(window.ktInit) return; window.ktInit=1;

  // ---------- konum ----------
  window.ktPos=function(){
    var s=document.querySelectorAll('section.kt-ch'), y=8, idx=-1, f=0;
    for(var i=0;i<s.length;i++){
      var r=s[i].getBoundingClientRect();
      if(r.bottom>y){ idx=i; f=r.height>0?Math.max(0,Math.min(1,(y-r.top)/r.height)):0; break; }
    }
    var H=document.documentElement.scrollHeight-window.innerHeight;
    var all=H>0?Math.max(0,Math.min(1,window.scrollY/H)):0;
    var ch=idx>=0?(parseInt(s[idx].getAttribute('data-ch'))||0):0;
    return [ch,f,all];
  };
  window.ktGo=function(i,f){
    var el=document.getElementById('kt-ch-'+i);
    if(!el){ return; }
    var top=el.getBoundingClientRect().top+window.scrollY;
    window.scrollTo(0, Math.max(0, top + f*el.offsetHeight - 8));
  };
  var touched=false;
  window.addEventListener('touchstart',function(){touched=true;},{passive:true});
  window.ktGoStable=function(i,f){
    touched=false; ktGo(i,f);
    setTimeout(function(){ if(!touched) ktGo(i,f); },400);
    setTimeout(function(){ if(!touched) ktGo(i,f); },1500);
  };
  var tm=null;
  function report(){ var p=ktPos(); try{ KT.pos(p[0],p[1],p[2]); }catch(e){} }
  window.addEventListener('scroll',function(){
    closePop();
    if(tm) return;
    tm=setTimeout(function(){ tm=null; report(); },250);
  },{passive:true});

  // ---------- dipnot penceresi ----------
  function closePop(){ var p=document.getElementById('kt-pop'); if(p) p.parentNode.removeChild(p); }
  function showPop(content, anchor){
    closePop();
    var p=document.createElement('div'); p.id='kt-pop';
    if(typeof content==='string'){ p.textContent=content; }
    else {
      var c=content.cloneNode(true);
      c.removeAttribute('id');
      var ids=c.querySelectorAll('[id]'); for(var i=0;i<ids.length;i++) ids[i].removeAttribute('id');
      var as=c.querySelectorAll('a'); for(var j=0;j<as.length;j++){
        var a=as[j], t=(a.textContent||'').trim();
        if(t.length<=3) a.parentNode.removeChild(a);
        else { var sp=document.createElement('span'); sp.textContent=t; a.parentNode.replaceChild(sp,a); }
      }
      var em=c.querySelectorAll('sup,sub,span,b,i,em,strong,small');
      for(var q=em.length-1;q>=0;q--){ if(!(em[q].textContent||'').trim() && !em[q].querySelector('img')) em[q].parentNode.removeChild(em[q]); }
      c.normalize();
      var tw=document.createTreeWalker(c,NodeFilter.SHOW_TEXT,null), x, txs=[];
      while((x=tw.nextNode())) txs.push(x);
      txs.forEach(function(t){ t.nodeValue=t.nodeValue.replace(/[\[\(]\s*[\]\)]/g,''); });
      p.appendChild(c);
    }
    if(!(p.textContent||'').trim()) return false;
    document.body.appendChild(p);
    var r=anchor.getBoundingClientRect(), H=window.innerHeight;
    if(r.bottom > H*0.55){ p.style.bottom=(H-r.top+8)+'px'; } else { p.style.top=(r.bottom+8)+'px'; }
    return true;
  }
  function notFound(){ try{ KT.toast('Bu işaretin açıklaması bulunamadı'); }catch(e){} }
  function blockOf(el){
    var inl=/^(A|SPAN|SUP|SUB|B|I|EM|STRONG|SMALL|FONT)$/;
    while(el && el!==document.body && el.nodeName.toUpperCase()!=='SECTION' &&
          (inl.test(el.nodeName.toUpperCase()) || (el.textContent||'').trim().length<4)) el=el.parentNode;
    if(!el || el===document.body || el.nodeName.toUpperCase()==='SECTION') return null;
    return el;
  }
  function byNumber(n, anchor){
    var re=new RegExp('^\\s*[\\(\\[]?\\s*'+n+'\\s*[\\)\\]\\.]');
    var blocks=document.querySelectorAll('p,li,div,aside,dd,td,blockquote'), hit=null;
    for(var i=0;i<blocks.length;i++){
      var b=blocks[i]; if(b.contains(anchor)) continue;
      if(!re.test((b.textContent||'').trim())) continue;
      var inner=b.querySelector('p,li,div,aside,dd,td,blockquote');
      if(inner && re.test((inner.textContent||'').trim())) continue;
      hit=b;
    }
    if(hit) return hit;
    // düz metin (TXT): satır başında aynı numara
    var txt=document.querySelector('.kt-txt');
    if(txt){
      var lines=(txt.textContent||'').split('\n'), any=/^\s*[\(\[]?\s*\d{1,3}\s*[\)\]\.]/, at=-1;
      for(var k=0;k<lines.length;k++){ if(re.test(lines[k])) at=k; }
      if(at>=0){
        var out=lines[at].trim();
        for(var m=at+1;m<lines.length && lines[m].trim()!=='' && !any.test(lines[m]) && out.length<2500;m++) out+=' '+lines[m].trim();
        return out;
      }
    }
    return null;
  }

  document.addEventListener('click',function(e){
    var p=document.getElementById('kt-pop');
    if(p){ if(p.contains(e.target)) return; closePop(); }
    var fn=e.target.closest ? e.target.closest('.kt-fn') : null;
    if(fn){
      e.preventDefault(); e.stopPropagation();
      var res=byNumber(fn.getAttribute('data-n'), fn);
      if(!res || !showPop(res, fn)) notFound();
      return;
    }
    var a=e.target.closest ? e.target.closest('a[href]') : null;
    if(!a) return;
    var h=a.getAttribute('href')||'';
    if(h.charAt(0)!=='#') return;
    var t=(a.textContent||'').trim();
    var et=(a.getAttribute('epub:type')||'')+' '+(a.getAttribute('role')||'')+' '+(a.className||'');
    var isNote=/noteref|footnote|endnote/i.test(et) || !!a.closest('sup') ||
      /^[\(\[]?\*?\d{1,3}[\)\]]?$/.test(t) || /^\*+$/.test(t) || /^[¹²³⁴⁵⁶⁷⁸⁹⁰]+$/.test(t);
    if(!isNote) return;
    e.preventDefault(); e.stopPropagation();
    var id=decodeURIComponent(h.slice(1));
    var target=document.getElementById(id) || document.getElementsByName(id)[0];
    var b=target ? blockOf(target) : null;
    if(!b || !showPop(b, a)) notFound();
  }, true);

  // ---------- bağlantısız (1) / [1] işaretlerini dokunulabilir yap ----------
  var skip={A:1,SCRIPT:1,STYLE:1,MARK:1,TITLE:1};
  var re=/[\(\[](\d{1,3})[\)\]]/g;
  var walker=document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT,null), nodes=[], n;
  while((n=walker.nextNode())){
    var par=n.parentNode, bad=false;
    while(par&&par!==document.body){ if(skip[par.nodeName.toUpperCase()]){bad=true;break;} par=par.parentNode; }
    re.lastIndex=0;
    if(!bad && re.test(n.nodeValue)) nodes.push(n);
  }
  nodes.slice(0,4000).forEach(function(node){
    var s=node.nodeValue, out=document.createDocumentFragment(), last=0, m, any=false;
    re.lastIndex=0;
    while((m=re.exec(s))){
      var pre=s.slice(0,m.index), nl=pre.lastIndexOf('\n'), lineBefore=pre.slice(nl+1);
      var block=node.parentNode;
      while(block&&block!==document.body&&!/^(P|LI|DIV|H\d|BLOCKQUOTE|TD|DD|SECTION|ASIDE)$/i.test(block.nodeName)) block=block.parentNode;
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
            "#kt-pop *{background:transparent !important;color:$fg !important;font-size:1em !important;margin:0 !important;}" +
            ".kt-fn{color:#C0743E !important;font-weight:bold;}" +
            "section.kt-ch{display:block;}"
    }
}
