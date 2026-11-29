export default {
  async fetch(request) {
    const url = new URL(request.url);
    const u = url.searchParams.get("u");
    if (!u) return new Response("Kitupp aktarıcı çalışıyor");
    let t;
    try { t = new URL(u); } catch (e) { return new Response("Geçersiz adres", { status: 400 }); }
    const h0 = t.hostname;
    const ok = h0 === "turuz.com" || h0.endsWith(".turuz.com") || h0 === "archive.org" || h0.endsWith(".archive.org");
    if (!ok) return new Response("Sadece turuz.com ve archive.org", { status: 403 });
    const r = await fetch(t.toString(), {
      headers: {
        "User-Agent": request.headers.get("User-Agent") || "Mozilla/5.0",
        "Accept": request.headers.get("Accept") || "*/*",
        "Accept-Language": "tr,az;q=0.9",
        "Referer": t.origin + "/"
      },
      redirect: "follow"
    });
    const h = new Headers(r.headers);
    h.delete("set-cookie");
    return new Response(r.body, { status: r.status, headers: h });
  }
};
