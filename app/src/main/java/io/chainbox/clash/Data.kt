package io.chainbox.clash

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder

data class ProxyNode(
    val name: String,
    val type: String,
    val server: String,
    val port: Int,
    val raw: String = "",
)

data class Subscription(
    val id: String,
    val name: String,
    val url: String, // stored only on this device, never logged
    val updatedAt: Long,
    val nodes: List<ProxyNode>,
)

/**
 * Local-only subscription store. URLs never leave the device and are
 * never written to logs. Parsing is local, zero-config.
 */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("angelaclash", Context.MODE_PRIVATE)
    private val dir = File(context.filesDir, "subs").apply { mkdirs() }

    var themeKey: String
        get() = prefs.getString("theme", DefaultTheme.key) ?: DefaultTheme.key
        set(v) = prefs.edit().putString("theme", v).apply()

    var mode: String
        get() = prefs.getString("mode", "rule") ?: "rule"
        set(v) = prefs.edit().putString("mode", v).apply()

    var selectedNode: String
        get() = prefs.getString("selectedNode", "") ?: ""
        set(v) = prefs.edit().putString("selectedNode", v).apply()

    var chainEnabled: Boolean
        get() = prefs.getBoolean("chain", true)
        set(v) = prefs.edit().putBoolean("chain", v).apply()

    var ruleMatchEnabled: Boolean
        get() = prefs.getBoolean("ruleMatch", true)
        set(v) = prefs.edit().putBoolean("ruleMatch", v).apply()

    fun loadSubscriptions(): List<Subscription> =
        dir.listFiles { f -> f.extension == "json" }?.sortedBy { it.name }?.mapNotNull { f ->
            runCatching {
                val o = JSONObject(f.readText())
                val nodes = mutableListOf<ProxyNode>()
                val arr = o.optJSONArray("nodes") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val n = arr.getJSONObject(i)
                    nodes += ProxyNode(
                        n.optString("name"), n.optString("type"),
                        n.optString("server"), n.optInt("port"), n.optString("raw"),
                    )
                }
                Subscription(o.optString("id"), o.optString("name"), o.optString("url"),
                    o.optLong("updatedAt"), nodes)
            }.getOrNull()
        } ?: emptyList()

    fun saveSubscription(sub: Subscription) {
        val arr = JSONArray()
        sub.nodes.forEach { n ->
            arr.put(JSONObject().apply {
                put("name", n.name); put("type", n.type); put("server", n.server)
                put("port", n.port); put("raw", n.raw)
            })
        }
        val o = JSONObject().apply {
            put("id", sub.id); put("name", sub.name); put("url", sub.url)
            put("updatedAt", sub.updatedAt); put("nodes", arr)
        }
        File(dir, "${sub.id}.json").writeText(o.toString())
    }
}

/** Fetch a subscription body. The URL is used as-is and never logged. */
fun fetchSubscription(url: String): String {
    val conn = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15000
        readTimeout = 20000
        setRequestProperty("User-Agent", "AngelaClash/0.1")
    }
    return conn.inputStream.bufferedReader().use { it.readText() }
}

/**
 * Parse a subscription body into nodes. Supports:
 * - Clash/mihomo YAML (proxies: list with name/type/server/port)
 * - Base64-wrapped or plain share-link lists (ss/vmess/vless/trojan/hysteria2)
 */
fun parseSubscription(body: String): List<ProxyNode> {
    val text = body.trim()
    // WireGuard .conf single node
    if (text.contains("[Interface]") && text.contains("[Peer]")) {
        val endpoint = Regex("Endpoint\\s*=\\s*(\\S+)").find(text)?.groupValues?.get(1) ?: ""
        val host = endpoint.substringBeforeLast(":").trim('[', ']')
        val port = endpoint.substringAfterLast(":").toIntOrNull() ?: 51820
        return listOf(ProxyNode("WireGuard 节点", "wireguard", host, port, text))
    }
    if (text.contains("proxies:")) return parseClashYaml(text)
    // Single-node YAML (name/type/server/port at top level)
    if (text.contains("server:") && text.contains("type:")) {
        val wrapped = "proxies:\n" + text.lines().joinToString("\n") { "  $it" }
            .replaceFirst("  ", "- ")
        val single = parseClashYaml(wrapped)
        if (single.isNotEmpty()) return single
    }
    val decoded = runCatching {
        String(Base64.decode(text.replace("\\s".toRegex(), ""), Base64.DEFAULT))
    }.getOrDefault(text)
    if (decoded.contains("proxies:")) return parseClashYaml(decoded)
    return decoded.lines().mapNotNull { parseShareLink(it.trim()) }
}

private fun parseClashYaml(text: String): List<ProxyNode> {
    val nodes = mutableListOf<ProxyNode>()
    var inProxies = false
    var cur = mutableMapOf<String, String>()
    fun flush() {
        val name = cur["name"]
        if (!name.isNullOrBlank()) {
            nodes += ProxyNode(
                name = name,
                type = cur["type"] ?: "",
                server = cur["server"] ?: "",
                port = cur["port"]?.toIntOrNull() ?: 0,
            )
        }
        cur = mutableMapOf()
    }
    for (rawLine in text.lines()) {
        val line = rawLine.trimEnd()
        if (line.matches(Regex("^proxies:\\s*$"))) { inProxies = true; continue }
        if (inProxies && line.matches(Regex("^[A-Za-z][^:]*:.*")) &&
            !line.startsWith(" ") && !line.startsWith("-")) {
            flush(); break
        }
        if (!inProxies) continue
        val t = line.trim()
        if (t.startsWith("- ")) {
            flush()
            val rest = t.removePrefix("- ").trim()
            if (rest.startsWith("{")) {
                // flow style: - {name: X, type: ss, server: a, port: 443}
                rest.trim('{', '}').split(",").forEach { part ->
                    val kv = part.split(":", limit = 2)
                    if (kv.size == 2) cur[kv[0].trim()] = unquote(kv[1].trim())
                }
                flush()
            } else if (rest.isNotEmpty()) {
                val kv = rest.split(":", limit = 2)
                if (kv.size == 2) cur[kv[0].trim()] = unquote(kv[1].trim())
            }
        } else if (t.isNotEmpty() && !t.startsWith("#")) {
            val kv = t.split(":", limit = 2)
            if (kv.size == 2 && kv[0].trim() in setOf("name", "type", "server", "port")) {
                cur[kv[0].trim()] = unquote(kv[1].trim())
            }
        }
    }
    flush()
    return nodes
}

private fun unquote(s: String): String =
    s.trim().removeSurrounding("\"").removeSurrounding("'")

private fun parseShareLink(line: String): ProxyNode? {
    val schemes = listOf("ss://", "vmess://", "vless://", "trojan://", "hysteria2://", "hy2://")
    val scheme = schemes.firstOrNull { line.startsWith(it) } ?: return null
    val type = scheme.removeSuffix("://")
    return try {
        when (type) {
            "vmess" -> {
                val json = JSONObject(String(Base64.decode(line.removePrefix(scheme), Base64.DEFAULT)))
                ProxyNode(json.optString("ps", "未命名节点"), type,
                    json.optString("add"), json.optString("port").toIntOrNull() ?: 0, line)
            }
            else -> {
                val namePart = line.substringAfter("#", "")
                val name = if (namePart.isNotEmpty())
                    URLDecoder.decode(namePart, "UTF-8") else "未命名节点"
                val hostPort = line.removePrefix(scheme).substringBefore("#")
                    .substringAfter("@").substringBefore("?").substringBefore("/")
                val host = hostPort.substringBeforeLast(":").trim('[', ']')
                val port = hostPort.substringAfterLast(":").toIntOrNull() ?: 0
                ProxyNode(name, type, host, port, line)
            }
        }
    } catch (e: Exception) {
        null
    }
}

/**
 * Generate the mihomo config the core will run. Dual-stack baseline:
 * DNS answers v4+v6, fake-ip has both ranges, nameservers include v6,
 * TUN side (VpnService) hands out v4+v6 gateway/routes/DNS.
 * China direct, everything else via proxy, MATCH -> proxy.
 */
fun generateConfig(nodes: List<ProxyNode>, selected: String, mode: String): String {
    val names = nodes.map { it.name }.ifEmpty { listOf("DIRECT") }
    val sel = if (selected in names) selected else names.first()
    return buildString {
        appendLine("# Generated by AngelaClash concept client. Local only.")
        appendLine("mode: ${if (mode == "global") "global" else if (mode == "direct") "direct" else "rule"}")
        appendLine("ipv6: true")
        appendLine("allow-lan: false")
        appendLine("log-level: warning")
        appendLine("dns:")
        appendLine("  enable: true")
        appendLine("  ipv6: true")
        appendLine("  enhanced-mode: fake-ip")
        appendLine("  fake-ip-range: 198.18.0.1/16")
        appendLine("  fake-ip-range6: fdfe:dcba:9876::1/64")
        appendLine("  default-nameserver: [223.5.5.5, 2400:3200::1, 1.1.1.1, 2606:4700:4700::1111]")
        appendLine("  nameserver: [https://dns.alidns.com/dns-query, https://doh.pub/dns-query]")
        appendLine("  fallback: [https://1.1.1.1/dns-query, https://[2606:4700:4700::1111]/dns-query]")
        appendLine("proxies:")
        nodes.forEach { n ->
            appendLine("  - name: ${yamlQuote(n.name)}")
            appendLine("    type: ${n.type.ifBlank { "ss" }}")
            appendLine("    server: ${yamlQuote(n.server)}")
            appendLine("    port: ${n.port}")
            appendLine("    udp: true")
        }
        // True-chain exits: copies whose dialer-proxy is the entry group.
        // Traffic runs entry -> exit end to end; no fallback around the exit.
        nodes.forEach { n ->
            appendLine("  - name: ${yamlQuote(n.name + " ·链式")}")
            appendLine("    type: ${n.type.ifBlank { "ss" }}")
            appendLine("    server: ${yamlQuote(n.server)}")
            appendLine("    port: ${n.port}")
            appendLine("    udp: true")
            appendLine("    dialer-proxy: 链式入口")
        }
        val chainNames = nodes.map { it.name + " ·链式" }
        appendLine("proxy-groups:")
        // Group order matches the in-app converter baseline:
        // 默认代理 -> 链式落地 -> 链式入口 -> 自动优选
        appendLine("  - name: 默认代理")
        appendLine("    type: select")
        appendLine("    proxies: [链式落地, 自动优选, ${names.joinToString(", ") { yamlQuote(it) }}]")
        appendLine("  - name: 链式落地")
        appendLine("    type: select")
        appendLine("    proxies: [${chainNames.joinToString(", ") { yamlQuote(it) }}]")
        appendLine("  - name: 链式入口")
        appendLine("    type: select")
        appendLine("    proxies: [${names.joinToString(", ") { yamlQuote(it) }}]")
        appendLine("  - name: 自动优选")
        appendLine("    type: url-test")
        appendLine("    url: https://www.gstatic.com/generate_204")
        appendLine("    interval: 300")
        appendLine("    proxies: [${names.joinToString(", ") { yamlQuote(it) }}]")
        appendLine("rules:")
        appendLine("  - GEOSITE,cn,DIRECT")
        appendLine("  - GEOIP,CN,DIRECT,no-resolve")
        appendLine("  - MATCH,默认代理")
        appendLine("# selected: ${yamlQuote(sel)}")
    }
}

private fun yamlQuote(s: String): String = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
