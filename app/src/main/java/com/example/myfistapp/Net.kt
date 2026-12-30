package com.example.myfistapp

import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * Общий HTTP-клиент для запросов в интернет (TMDB, постеры).
 * Имена хостов разрешаются через DNS-over-HTTPS (Cloudflare, затем Google), чтобы обойти
 * подмену DNS (ответ 127.0.0.1) на стороне провайдера, роутера или блокировщика рекламы.
 * Если DoH недоступен — используется системный DNS.
 */
object Net {
    private val bootstrap = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    private fun doh(url: String, vararg ips: String) = DnsOverHttps.Builder()
        .client(bootstrap)
        .url(url.toHttpUrl())
        .bootstrapDnsHosts(ips.map { InetAddress.getByName(it) })
        .build()

    private val resolvers: List<Dns> by lazy {
        listOf(
            doh("https://cloudflare-dns.com/dns-query", "1.1.1.1", "1.0.0.1"),
            doh("https://dns.google/dns-query", "8.8.8.8", "8.8.4.4")
        )
    }

    private val smartDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            for (resolver in resolvers) {
                try {
                    val real = resolver.lookup(hostname)
                        .filterNot { it.isLoopbackAddress || it.isAnyLocalAddress }
                    if (real.isNotEmpty()) return real
                } catch (_: Exception) {
                    // пробуем следующий резолвер
                }
            }
            return Dns.SYSTEM.lookup(hostname)
        }
    }

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(smartDns)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    /** Клиент для долгих загрузок (APK обновления ~60 МБ): без общего таймаута на весь вызов. */
    val downloadClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(smartDns)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }
}
