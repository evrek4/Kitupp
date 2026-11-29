package com.evrek.kitupp

import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okio.buffer
import okio.source
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import org.conscrypt.Conscrypt
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * VPN gerektirmeden erişim engellerini aşmaya çalışan ağ katmanı:
 *  1) DNS-over-HTTPS: Operatörün DNS'i yerine Cloudflare / Google üzerinden şifreli ad çözümleme.
 *  2) TLS ClientHello bölme: Site adının (SNI) geçtiği ilk paket parçalara bölünerek gönderilir
 *     (GoodbyeDPI'ın yaptığı gibi), böylece paket inceleme ile yapılan engeller çoğu zaman atlatılır.
 */
object Net {

    private val bootstrap: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    private fun doh(url: String, vararg ips: String): DnsOverHttps =
        DnsOverHttps.Builder()
            .client(bootstrap)
            .url(url.toHttpUrl())
            .bootstrapDnsHosts(ips.map { InetAddress.getByName(it) })
            .includeIPv6(false)
            .build()

    private val resolvers: List<Dns> by lazy {
        listOf(
            doh("https://1.1.1.1/dns-query", "1.1.1.1"),
            doh("https://8.8.8.8/dns-query", "8.8.8.8"),
            doh("https://cloudflare-dns.com/dns-query", "1.0.0.1"),
            doh("https://dns.google/dns-query", "8.8.4.4"),
        )
    }

    /** turuz.com Cloudflare arkasında; DNS tamamen engellenirse bu adresler kullanılır. */
    private val turuzFallback = listOf("172.67.182.131", "104.21.51.161")

    @Volatile var lastInfo: String = ""
    @Volatile var tlsMode: String = "platform"

    val dns: Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val isTuruz = hostname == "turuz.com" || hostname.endsWith(".turuz.com")
            for ((i, r) in resolvers.withIndex()) {
                try {
                    val found = r.lookup(hostname)
                    // Engel sayfası adresleri (BTK) özel/tuhaf olabilir; Cloudflare dışı sonucu turuz için kabul etme
                    val ok = if (isTuruz) found.filter { looksCloudflare(it) } else found
                    if (ok.isNotEmpty()) {
                        if (isTuruz) lastInfo = "DNS#${i + 1} ${ok.first().hostAddress}"
                        return ok
                    }
                } catch (_: Exception) {
                }
            }
            if (isTuruz) {
                lastInfo = "DNS yedek ${turuzFallback.first()}"
                return turuzFallback.map { InetAddress.getByName(it) }
            }
            return Dns.SYSTEM.lookup(hostname)
        }
    }

    private fun looksCloudflare(a: InetAddress): Boolean {
        val b = a.address
        if (b.size != 4) return false
        val x = b[0].toInt() and 0xff
        val y = b[1].toInt() and 0xff
        return (x == 104 && y in 16..31) || (x == 172 && y in 64..71) || x == 188 && y == 114 ||
            (x == 162 && y in 158..159) || (x == 173 && y == 245) || (x == 141 && y == 101) ||
            (x == 108 && y == 162) || (x == 190 && y == 93) || (x == 197 && y == 234) || (x == 198 && y == 41)
    }

    val client: OkHttpClient by lazy {
        val b = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .dns(dns)
            .addInterceptor(TuruzHeaders())
        try {
            val provider = Conscrypt.newProvider()
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            tmf.init(null as KeyStore?)
            val tm = tmf.trustManagers.first { it is X509TrustManager } as X509TrustManager
            val ctx = SSLContext.getInstance("TLS", provider)
            ctx.init(null, arrayOf(tm), null)
            val sf = ctx.socketFactory
            // Motor (engine) soketi, şifreli veriyi bizim soketimizin akışından geçirir; bölme bunun sayesinde çalışır.
            Conscrypt.setUseEngineSocket(sf, true)
            b.socketFactory(SplitSocketFactory()).sslSocketFactory(sf, tm)
            tlsMode = "bölmeli"
        } catch (_: Throwable) {
            // Olmazsa sadece DNS-over-HTTPS ile devam
        }
        b.build()
    }
}

class SplitSocketFactory : SocketFactory() {
    override fun createSocket(): Socket = SplitSocket()

    override fun createSocket(host: String, port: Int): Socket =
        SplitSocket().apply { connect(InetSocketAddress(host, port)) }

    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        SplitSocket().apply {
            bind(InetSocketAddress(localHost, localPort)); connect(InetSocketAddress(host, port))
        }

    override fun createSocket(host: InetAddress, port: Int): Socket =
        SplitSocket().apply { connect(InetSocketAddress(host, port)) }

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        SplitSocket().apply {
            bind(InetSocketAddress(localAddress, localPort)); connect(InetSocketAddress(address, port))
        }
}

class SplitSocket : Socket() {
    private var wrapped: OutputStream? = null

    @Synchronized
    override fun getOutputStream(): OutputStream =
        wrapped ?: SplitOutputStream(super.getOutputStream(), this).also { wrapped = it }
}

/**
 * İlk TLS el sıkışma paketini (ClientHello) hem iki ayrı TLS kaydına hem de birkaç TCP parçasına böler.
 * Sunucu bunu sorunsuz birleştirir; ama paketi tek parça arayan engelleme cihazı site adını göremez.
 */
class SplitOutputStream(private val base: OutputStream, private val socket: Socket) : OutputStream() {
    private var first = true

    override fun write(b: Int) {
        first = false
        base.write(b)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (!first || len < 32 || b[off] != 0x16.toByte()) {
            first = false
            base.write(b, off, len)
            return
        }
        first = false
        try { socket.tcpNoDelay = true } catch (_: Exception) {}

        val recLen = ((b[off + 3].toInt() and 0xff) shl 8) or (b[off + 4].toInt() and 0xff)
        val data: ByteArray
        var hostAt: Int
        if (recLen == len - 5) {
            // tek kayıt → iki kayda böl
            val payload = b.copyOfRange(off + 5, off + len)
            val h = indexOf(payload, "turuz".toByteArray())
            val k = if (h > 0) h + 2 else payload.size / 2
            val out = java.io.ByteArrayOutputStream(len + 5)
            out.write(0x16); out.write(b[off + 1].toInt()); out.write(b[off + 2].toInt())
            out.write(k shr 8); out.write(k and 0xff); out.write(payload, 0, k)
            out.write(0x16); out.write(b[off + 1].toInt()); out.write(b[off + 2].toInt())
            val r = payload.size - k
            out.write(r shr 8); out.write(r and 0xff); out.write(payload, k, r)
            data = out.toByteArray()
            hostAt = indexOf(data, "turuz".toByteArray())
        } else {
            data = b.copyOfRange(off, off + len)
            hostAt = indexOf(data, "turuz".toByteArray())
        }

        val cuts = sortedSetOf(1, 5 + 1)
        if (hostAt > 0) { cuts.add(hostAt + 1); cuts.add(hostAt + 3) } else cuts.add(data.size / 2)
        var pos = 0
        for (c in cuts) {
            if (c <= pos || c >= data.size) continue
            base.write(data, pos, c - pos)
            base.flush()
            try { Thread.sleep(8) } catch (_: InterruptedException) {}
            pos = c
        }
        base.write(data, pos, data.size - pos)
        base.flush()
    }

    override fun flush() = base.flush()
    override fun close() = base.close()

    private fun indexOf(b: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..b.size - needle.size) {
            for (j in needle.indices) if (b[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }
}

/**
 * Turuz istekleri: önce doğrudan (tarayıcı başlıklarıyla), Turuz Türkiye'yi reddederse
 * yurt dışı aktarıcılar üzerinden. Çalışan yol hatırlanır.
 */
class TuruzHeaders : Interceptor {
    companion object {
        /** 0 doğrudan, 1 kendi Worker'ın, 2 allorigins, 3 codetabs */
        @Volatile var mode = 0
        @Volatile var workerUrl: String? = null
        @Volatile var archiveViaRelay = false
        /** Google Apps Script aktarıcısı (PDF ve resimler için; yanıt base64) */
        @Volatile var gasUrl: String? = null
        val modeNames = listOf("doğrudan", "Cloudflare aktarıcı", "aktarıcı A", "aktarıcı B", "Google çeviri", "Google aktarıcı")

        val browser: Map<String, String> = mapOf(
            "User-Agent" to "Mozilla/5.0 (Linux; Android 14; SM-S918B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
            "Accept-Language" to "tr-TR,tr;q=0.9,az;q=0.8,en;q=0.7",
        )

        private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

        /** Google çeviri vekil adresi: sayfa Google sunucularından çekilir */
        fun translateUrl(target: String): String? {
            val u = target.toHttpUrlOrNull() ?: return null
            if (u.host != "turuz.com" && !u.host.endsWith(".turuz.com")) return null
            val host = u.host.replace("-", "--").replace('.', '-') + ".translate.goog"
            return u.newBuilder().scheme("https").host(host)
                .setQueryParameter("_x_tr_sl", "auto")
                .setQueryParameter("_x_tr_tl", "tr")
                .setQueryParameter("_x_tr_hl", "tr")
                .build().toString()
        }

        private val binaryExt = setOf("pdf", "jpg", "jpeg", "png", "gif", "webp", "epub", "djvu", "zip")
        fun isBinary(path: String) = path.substringAfterLast('.', "").lowercase() in binaryExt

        fun relayUrl(mode: Int, target: String): String? = when (mode) {
            1 -> workerUrl?.trimEnd('/')?.let { "$it/?u=" + enc(target) }
            2 -> "https://api.allorigins.win/raw?url=" + enc(target)
            3 -> "https://api.codetabs.com/v1/proxy?quest=" + enc(target)
            4 -> translateUrl(target)
            5 -> gasUrl?.let { "$it?u=" + enc(target) }
            else -> null
        }
    }

    private fun direct(chain: Interceptor.Chain, req: Request): Response {
        val b = req.newBuilder()
        for ((k, v) in browser) b.header(k, v)
        if (req.header("Referer") == null && req.url.encodedPath != "/") b.header("Referer", "https://turuz.com/")
        return chain.proceed(b.build())
    }

    private fun relay(chain: Interceptor.Chain, req: Request, m: Int): Response? {
        val url = relayUrl(m, req.url.toString()) ?: return null
        val b = Request.Builder().url(url).get()
        for ((k, v) in browser) b.header(k, v)
        return chain.proceed(b.build())
    }

    /** Apps Script yanıtı base64 metindir; burada asıl dosyaya çevrilir. */
    private fun gas(chain: Interceptor.Chain, req: Request): Response? {
        val url = relayUrl(5, req.url.toString()) ?: return null
        val r = chain.proceed(Request.Builder().url(url).header("User-Agent", browser["User-Agent"]!!).get().build())
        val body = r.body ?: return r
        if (!r.isSuccessful) return r
        val raw = java.io.BufferedInputStream(body.byteStream(), 64 * 1024)
        raw.mark(16)
        val head = ByteArray(4)
        val n = raw.read(head)
        raw.reset()
        val h = if (n > 0) String(head, 0, n, Charsets.ISO_8859_1) else ""
        if (n <= 0 || h.startsWith("ERR") || h.startsWith("<")) {
            raw.close()
            return r.newBuilder().code(502).message("Aktarıcı hatası")
                .body(ByteArray(0).toResponseBody(null)).build()
        }
        val ext = req.url.encodedPath.substringAfterLast('.', "").lowercase()
        val ct = when (ext) {
            "pdf" -> "application/pdf"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "epub" -> "application/epub+zip"
            else -> "application/octet-stream"
        }
        val decoded = java.util.Base64.getMimeDecoder().wrap(raw)
        return r.newBuilder()
            .removeHeader("Content-Length").header("Content-Type", ct)
            .body(decoded.source().buffer().asResponseBody(ct.toMediaTypeOrNull(), -1L))
            .build()
    }

    /** archive.org: önce doğrudan; engellenirse (bağlantı hatası / 403 / 451) kendi aktarıcın üzerinden */
    private fun archive(chain: Interceptor.Chain, req: Request): Response {
        val w = workerUrl
        if (archiveViaRelay && w != null) relay(chain, req, 1)?.let { return it }
        try {
            val r = chain.proceed(req)
            if ((r.code == 403 || r.code == 451) && w != null) {
                r.close()
                archiveViaRelay = true
                return relay(chain, req, 1) ?: throw java.io.IOException("archive.org'a ulaşılamadı")
            }
            return r
        } catch (e: java.io.IOException) {
            if (w == null) throw e
            archiveViaRelay = true
            return relay(chain, req, 1) ?: throw e
        }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val host = req.url.host
        if (host == "archive.org" || host.endsWith(".archive.org")) return archive(chain, req)
        if (host != "turuz.com" && !host.endsWith(".turuz.com")) return chain.proceed(req)

        val binary = isBinary(req.url.encodedPath)
        val order = ArrayList<Int>()
        if (binary) {
            // PDF ve resimler: Google aktarıcı en güvenilir yol
            if (gasUrl != null) order.add(5)
            order.add(0)
            if (workerUrl != null) order.add(1)
        } else {
            order.add(mode)
            order.add(4)
            order.add(0)
            if (workerUrl != null) order.add(1)
            if (gasUrl != null) order.add(5)
            order.addAll(listOf(2, 3))
        }
        var last: Response? = null
        var lastError: java.io.IOException? = null
        for (m in order.distinct()) {
            if (m == 1 && workerUrl == null) continue
            if (m == 5 && gasUrl == null) continue
            if (binary && m == 4) continue
            val r = try {
                when (m) {
                    0 -> direct(chain, req)
                    5 -> gas(chain, req)
                    else -> relay(chain, req, m)
                }
            } catch (e: java.io.IOException) {
                lastError = e; null
            } ?: continue
            if (r.isSuccessful || r.code == 404) {
                last?.close()
                if (!binary) mode = m
                return r
            }
            last?.close()
            last = r
        }
        return last ?: throw (lastError ?: java.io.IOException("Turuz'a ulaşılamadı"))
    }
}

/** Kullanıcının kendi Cloudflare Worker'ına yapıştıracağı aktarıcı kodu. */
const val WORKER_CODE = """export default {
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
"""

/** Kullanıcının Google Apps Script'e yapıştıracağı aktarıcı kodu */
const val GAS_CODE = """// Kitupp Google aktarıcısı: turuz.com ve archive.org dosyalarını Google sunucularından çeker.
// Yanıt base64 metindir; uygulama bunu asıl dosyaya çevirir.
function doGet(e) {
  var u = (e && e.parameter && e.parameter.u) || '';
  if (!u) return ContentService.createTextOutput('Kitupp aktarici calisiyor');
  if (!/^https?:\/\/([a-z0-9-]+\.)*(turuz\.com|archive\.org)\//i.test(u)) {
    return ContentService.createTextOutput('ERR 403 izin verilmeyen adres');
  }
  try {
    var r = UrlFetchApp.fetch(u, {
      muteHttpExceptions: true,
      followRedirects: true,
      headers: {
        'User-Agent': 'Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36',
        'Referer': 'https://turuz.com/'
      }
    });
    var code = r.getResponseCode();
    if (code >= 400) return ContentService.createTextOutput('ERR ' + code);
    return ContentService.createTextOutput(Utilities.base64Encode(r.getContent()));
  } catch (err) {
    return ContentService.createTextOutput('ERR ' + err);
  }
}
"""
