package com.spaceq.player.api

import android.content.Context
import com.spaceq.player.core.AppLog
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.net.InetAddress
import java.net.UnknownHostException

/**
 * Name lookup that keeps working on networks with broken or censoring DNS (e.g. ISPs that
 * block *.vercel.app, or Wi-Fi whose DNS server is down):
 *   1. the network's own DNS (normal case),
 *   2. for *.vercel.app (our CMS): Vercel's long-standing edge addresses, built in. Vercel picks
 *      the site from the name sent inside the secure connection, so no lookup is needed at all,
 *   3. DNS-over-HTTPS to Google, Cloudflare, then Quad9, reached by IP address,
 *   4. the last addresses that worked for this host, kept on disk.
 * Every successful answer is remembered for step 3.
 */
class SmartDns(context: Context, bootstrap: OkHttpClient) : Dns {
    private val prefs = context.getSharedPreferences("player_dns", Context.MODE_PRIVATE)

    private val doh: List<Pair<String, Dns>> = listOf(
        "Google" to DnsOverHttps.Builder().client(bootstrap)
            .url("https://dns.google/dns-query".toHttpUrl())
            .bootstrapDnsHosts(ip("8.8.8.8"), ip("8.8.4.4"))
            .includeIPv6(false)
            .build(),
        "Cloudflare" to DnsOverHttps.Builder().client(bootstrap)
            .url("https://cloudflare-dns.com/dns-query".toHttpUrl())
            .bootstrapDnsHosts(ip("1.1.1.1"), ip("1.0.0.1"))
            .includeIPv6(false)
            .build(),
        "Quad9" to DnsOverHttps.Builder().client(bootstrap)
            .url("https://dns.quad9.net/dns-query".toHttpUrl())
            .bootstrapDnsHosts(ip("9.9.9.9"), ip("149.112.112.112"))
            .includeIPv6(false)
            .build(),
    )

    /** Vercel's legacy anycast edge, which serves every *.vercel.app site (cname.vercel-dns.com). */
    private val vercelEdge = listOf("76.76.21.21", "76.76.21.93", "66.33.60.130", "76.76.21.164")

    @Volatile private var lastNote = ""

    override fun lookup(hostname: String): List<InetAddress> {
        // 1. Normal DNS.
        try {
            val r = Dns.SYSTEM.lookup(hostname)
            if (r.isNotEmpty()) return remember(hostname, r)
        } catch (_: UnknownHostException) {
        } catch (_: Throwable) {
        }
        // 2. Our CMS on Vercel: connect to Vercel's edge by address.
        if (hostname.endsWith(".vercel.app")) {
            note("Network DNS failed for $hostname; connecting to Vercel's edge directly")
            return vercelEdge.map(::ip)
        }
        // 3. Secure DNS directly to Google / Cloudflare / Quad9.
        for ((name, resolver) in doh) {
            try {
                val r = resolver.lookup(hostname)
                if (r.isNotEmpty()) {
                    note("Network DNS failed for $hostname; using $name secure DNS")
                    return remember(hostname, r)
                }
            } catch (_: Throwable) {
            }
        }
        // 4. Last addresses that worked.
        val saved = prefs.getString(hostname, null)?.split(',')?.mapNotNull { s ->
            try { InetAddress.getByName(s.trim()) } catch (_: Throwable) { null } // IP literals: no lookup
        }.orEmpty()
        if (saved.isNotEmpty()) {
            note("All DNS failed for $hostname; using its last known address")
            return saved
        }
        throw UnknownHostException("Could not resolve $hostname (network DNS, secure DNS and saved address all failed)")
    }

    private fun remember(host: String, addrs: List<InetAddress>): List<InetAddress> {
        val ips = addrs.mapNotNull { it.hostAddress }.filter { it.isNotBlank() }.joinToString(",")
        if (ips.isNotBlank() && prefs.getString(host, null) != ips) prefs.edit().putString(host, ips).apply()
        return addrs
    }

    /** Logs a fallback once per kind, not on every request. */
    private fun note(msg: String) {
        if (msg != lastNote) { lastNote = msg; AppLog.w(msg) }
    }

    private fun ip(literal: String): InetAddress = InetAddress.getByName(literal)
}
