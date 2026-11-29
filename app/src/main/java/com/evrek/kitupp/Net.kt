package com.evrek.kitupp

import okhttp3.Dns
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
 * Turuz istekleri için tarayıcı başlıkları. Sunucu 403/503 verirse sıradaki kimlikle tekrar dener
 * ve çalışanı hatırlar.
 */
class TuruzHeaders : Interceptor {
    companion object {
        @Volatile var index = 0
        val profiles: List<Map<String, String>> = listOf(
            mapOf(
                "User-Agent" to "Mozilla/5.0 (Linux; Android 14; SM-S918B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
                "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
                "Accept-Language" to "tr-TR,tr;q=0.9,az;q=0.8,en;q=0.7",
                "Upgrade-Insecure-Requests" to "1",
                "sec-ch-ua" to "\"Google Chrome\";v=\"131\", \"Chromium\";v=\"131\", \"Not_A Brand\";v=\"24\"",
                "sec-ch-ua-mobile" to "?1",
                "sec-ch-ua-platform" to "\"Android\"",
                "Sec-Fetch-Dest" to "document",
                "Sec-Fetch-Mode" to "navigate",
                "Sec-Fetch-Site" to "none",
            ),
            mapOf(
                "User-Agent" to "Kitupp/1.0 (Android; e-kitap okuyucu)",
                "Accept" to "*/*",
            ),
            mapOf(
                "User-Agent" to "Mozilla/5.0 (Android 14; Mobile; rv:133.0) Gecko/133.0 Firefox/133.0",
                "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                "Accept-Language" to "tr-TR,tr;q=0.8,en-US;q=0.5,en;q=0.3",
            ),
            mapOf(
                "User-Agent" to "Mozilla/5.0 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)",
            ),
        )
    }

    private fun build(req: Request, i: Int): Request {
        val b = req.newBuilder()
        for ((k, v) in profiles[i]) b.header(k, v)
        if (req.header("Referer") == null && req.url.encodedPath != "/") b.header("Referer", "https://turuz.com/")
        return b.build()
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val host = req.url.host
        if (host != "turuz.com" && !host.endsWith(".turuz.com")) return chain.proceed(req)
        val start = index
        var last: Response? = null
        for (k in profiles.indices) {
            val i = (start + k) % profiles.size
            last?.close()
            val r = chain.proceed(build(req, i))
            if (r.code != 403 && r.code != 503 && r.code != 429) {
                index = i
                return r
            }
            last = r
        }
        return last!!
    }
}
