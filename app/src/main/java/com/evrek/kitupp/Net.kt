package com.evrek.kitupp

import okhttp3.Dns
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
            doh("https://cloudflare-dns.com/dns-query", "1.1.1.1", "1.0.0.1"),
            doh("https://dns.google/dns-query", "8.8.8.8", "8.8.4.4"),
        )
    }

    val dns: Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            for (r in resolvers) {
                try {
                    val found = r.lookup(hostname)
                    if (found.isNotEmpty()) return found
                } catch (_: Exception) {
                }
            }
            return Dns.SYSTEM.lookup(hostname)
        }
    }

    val client: OkHttpClient by lazy {
        val b = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .dns(dns)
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

/** İlk TLS el sıkışma paketini (ClientHello) birkaç TCP parçasına böler. */
class SplitOutputStream(private val base: OutputStream, private val socket: Socket) : OutputStream() {
    private var first = true

    override fun write(b: Int) {
        first = false
        base.write(b)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (!first || len < 16 || b[off] != 0x16.toByte()) {
            first = false
            base.write(b, off, len)
            return
        }
        first = false
        try { socket.tcpNoDelay = true } catch (_: Exception) {}
        val host = indexOf(b, off, len, "turuz".toByteArray())
        val cuts = ArrayList<Int>()
        cuts.add(1)
        if (host > 2) cuts.add(host + 2) else cuts.add(len / 2)
        var pos = 0
        for (c in cuts.distinct().sorted()) {
            if (c <= pos || c >= len) continue
            base.write(b, off + pos, c - pos)
            base.flush()
            try { Thread.sleep(12) } catch (_: InterruptedException) {}
            pos = c
        }
        base.write(b, off + pos, len - pos)
    }

    override fun flush() = base.flush()
    override fun close() = base.close()

    private fun indexOf(b: ByteArray, off: Int, len: Int, needle: ByteArray): Int {
        outer@ for (i in 0..len - needle.size) {
            for (j in needle.indices) if (b[off + i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }
}
