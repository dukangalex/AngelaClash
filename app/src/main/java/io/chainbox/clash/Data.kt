package io.chainbox.clash

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.net.URLDecoder

/**
 * One proxy node. [raw] keeps the source form so generation can pass fields
 * through untouched:
 * - YAML node: the original YAML block (keys at column 0, nested lines kept),
 *   so unknown/nested fields (uuid, password, tls, ws-opts, reality-opts,
 *   plugin-opts, ...) survive conversion verbatim.
 * - Share link / WireGuard .conf / MASQUE JSON: the original text; known
 *   fields are re-emitted explicitly by [generateConfig].
 */
/**
 * Subscription info entries (remaining traffic / expiry / official site /
 * announcements) are not nodes: providers ship them as fake proxies, often
 * pointing at 0.0.0.0 or a placeholder host. They must never be selectable,
 * counted, or chosen by default. Filtered at parse time, on load (older
 * stored subscriptions), and again at config generation.
 */
fun isInfoNode(node: ProxyNode): Boolean {
    val name = node.name.trim()
    val lower = name.lowercase()
    // Strong info markers, aligned with the converter's strongExcludeFilter
    // (mihomoScript.js): these exclude even if a region word also matches.
    // Weak words （备用/支持/更新...) can appear in real node names, not used.
    val markers = listOf(
        "剩余", "已用", "距离下次", "下次重置", "套餐", "到期", "过期",
        "官网", "官址", "客服", "订阅", "工单", "邮箱", "网址", "公告",
        "通知", "账户", "余额", "流量:", "流量：", "traffic:", "traffic：",
        // Domain-publish / anti-loss entries ("域名发布页：xxx" leaked into
        // the selectable list on a real device, 2026-12-16).
        "域名", "发布页", "发布地址", "最新地址", "防失联", "失联", "防封",
        "导航页", "永久地址", "备用地址", "更新地址", "请收藏", "收藏本站",
        "expire", "announcement", "remaining", "http://", "https://", "t.me/",
    )
    if (markers.any { lower.contains(it) }) return true
    // Placeholder endpoints used by info entries.
    val server = node.server.trim().lowercase()
    if (server.isEmpty() || server in setOf(
            "0.0.0.0", "127.0.0.1", "::", "example.com", "example.org",
            "localhost",
        )
    ) return true
    if (node.port !in 1..65535) return true
    return false
}

fun List<ProxyNode>.realNodes(): List<ProxyNode> = filterNot { isInfoNode(it) }

data class ProxyNode(
    val name: String,
    val type: String,
    val server: String,
    val port: Int,
    val raw: String = "",
)

/** A rule-provider kept verbatim (classical / domain / ipcidr payloads). */
data class RuleProvider(
    val name: String,
    val behavior: String, // classical | domain | ipcidr
    val raw: String,      // original YAML block, keys at column 0
)

data class Subscription(
    val id: String,
    val name: String,
    val url: String, // stored only on this device, never logged
    val updatedAt: Long,
    val nodes: List<ProxyNode>,
    val providers: List<RuleProvider> = emptyList(),
    val autoUpdate: Boolean = true,
    // subscription-userinfo header (bytes / epoch seconds), 0 = unknown
    val upload: Long = 0,
    val download: Long = 0,
    val total: Long = 0,
    val expire: Long = 0,
) {
    val remaining: Long get() = if (total > 0) (total - upload - download).coerceAtLeast(0) else 0
}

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

    /** True only when the user picked a node by hand. Grouping default:
     *  no chain + no manual pick -> 默认代理 defaults to 自动优选, never
     *  pinned to the first subscription node (which may be dead). */
    var selectedExplicit: Boolean
        get() = prefs.getBoolean("selectedExplicit", false)
        set(v) = prefs.edit().putBoolean("selectedExplicit", v).apply()

    var chainEnabled: Boolean
        get() = prefs.getBoolean("chain", true)
        set(v) = prefs.edit().putBoolean("chain", v).apply()

    var ruleMatchEnabled: Boolean
        get() = prefs.getBoolean("ruleMatch", true)
        set(v) = prefs.edit().putBoolean("ruleMatch", v).apply()

    /** Chain entry node name; "" = automatic (first node that is not the exit). */
    var chainEntryNode: String
        get() = prefs.getString("chainEntry", "") ?: ""
        set(v) = prefs.edit().putString("chainEntry", v).apply()

    var converterEnabled: Boolean
        get() = prefs.getBoolean("converter", true)
        set(v) = prefs.edit().putBoolean("converter", v).apply()

    var ipv6Enabled: Boolean
        get() = prefs.getBoolean("ipv6", true)
        set(v) = prefs.edit().putBoolean("ipv6", v).apply()

    var snifferEnabled: Boolean
        get() = prefs.getBoolean("sniffer", false)
        set(v) = prefs.edit().putBoolean("sniffer", v).apply()

    /** Local mixed (http+socks) port; 0 = off. */
    var mixedPort: Int
        get() = prefs.getInt("mixedPort", 0)
        set(v) = prefs.edit().putInt("mixedPort", v).apply()

    var dnsMode: String // fake-ip | redir-host
        get() = prefs.getString("dnsMode", "fake-ip") ?: "fake-ip"
        set(v) = prefs.edit().putString("dnsMode", v).apply()

    var dnsPreset: String // aliyun | tencent | cloudflare | google
        get() = prefs.getString("dnsPreset", "aliyun") ?: "aliyun"
        set(v) = prefs.edit().putString("dnsPreset", v).apply()

    var logLevel: String // silent|error|warning|info|debug
        get() = prefs.getString("logLevel", "warning") ?: "warning"
        set(v) = prefs.edit().putString("logLevel", v).apply()

    var delayUrl: String
        get() = prefs.getString("delayUrl", DelaySettings.DEFAULT_URL) ?: DelaySettings.DEFAULT_URL
        set(v) = prefs.edit().putString("delayUrl", v).apply()

    var delayTimeoutSec: Int
        get() = prefs.getInt("delayTimeout", 8)
        set(v) = prefs.edit().putInt("delayTimeout", v).apply()

    var autoUpdateGlobal: Boolean
        get() = prefs.getBoolean("autoUpdateGlobal", true)
        set(v) = prefs.edit().putBoolean("autoUpdateGlobal", v).apply()

    var autoUpdateHours: Int
        get() = prefs.getInt("autoUpdateHours", 24)
        set(v) = prefs.edit().putInt("autoUpdateHours", v).apply()

    var perAppMode: String // all | only | except
        get() = prefs.getString("perAppMode", "all") ?: "all"
        set(v) = prefs.edit().putString("perAppMode", v).apply()

    var perAppList: Set<String>
        get() = prefs.getStringSet("perAppList", emptySet()) ?: emptySet()
        set(v) = prefs.edit().putStringSet("perAppList", v).apply()

    fun convertOptions(): ConvertOptions = ConvertOptions(
        chainEnabled = chainEnabled,
        chainEntryNode = chainEntryNode,
        converterEnabled = converterEnabled,
        ipv6 = ipv6Enabled,
        sniffer = snifferEnabled,
        mixedPort = mixedPort,
        dnsMode = dnsMode,
        dnsPreset = dnsPreset,
        logLevel = logLevel,
        selectedExplicit = selectedExplicit,
    )

    /** Apply delay-test settings to the process-wide holder. */
    fun applyDelaySettings() {
        DelaySettings.url = delayUrl
        DelaySettings.timeoutMs = delayTimeoutSec * 1000
    }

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
                val providers = mutableListOf<RuleProvider>()
                val parr = o.optJSONArray("providers") ?: JSONArray()
                for (i in 0 until parr.length()) {
                    val p = parr.getJSONObject(i)
                    providers += RuleProvider(
                        p.optString("name"), p.optString("behavior", "classical"),
                        p.optString("raw"),
                    )
                }
                Subscription(
                    o.optString("id"), o.optString("name"), o.optString("url"),
                    o.optLong("updatedAt"), nodes.realNodes(), providers,
                    o.optBoolean("autoUpdate", true),
                    o.optLong("upload"), o.optLong("download"),
                    o.optLong("total"), o.optLong("expire"),
                )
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
        val parr = JSONArray()
        sub.providers.forEach { p ->
            parr.put(JSONObject().apply {
                put("name", p.name); put("behavior", p.behavior); put("raw", p.raw)
            })
        }
        val o = JSONObject().apply {
            put("id", sub.id); put("name", sub.name); put("url", sub.url)
            put("updatedAt", sub.updatedAt); put("nodes", arr); put("providers", parr)
            put("autoUpdate", sub.autoUpdate)
            put("upload", sub.upload); put("download", sub.download)
            put("total", sub.total); put("expire", sub.expire)
        }
        File(dir, "${sub.id}.json").writeText(o.toString())
    }

    fun deleteSubscription(id: String) {
        runCatching { File(dir, "$id.json").delete() }
    }
}

data class FetchResult(
    val body: String,
    val upload: Long = 0,
    val download: Long = 0,
    val total: Long = 0,
    val expire: Long = 0,
    /** Provider-supplied profile name (profile-title / filename), "" if none. */
    val title: String = "",
)

/** Decode a `profile-title` header value (plain, or `base64:...`). */
fun decodeProfileTitle(header: String?): String {
    val v = header?.trim().orEmpty()
    if (v.isEmpty()) return ""
    val decoded = if (v.startsWith("base64:", ignoreCase = true)) {
        runCatching {
            String(Base64.decode(v.substring(7).trim(), Base64.DEFAULT), Charsets.UTF_8)
        }.getOrDefault("")
    } else v
    return decoded.trim().take(60)
}

/** Filename from a Content-Disposition header, minus extension, or "". */
fun dispositionTitle(header: String?): String {
    val m = Regex("""filename\*?=(?:UTF-8''|")?([^";]+)""", RegexOption.IGNORE_CASE)
        .find(header.orEmpty()) ?: return ""
    val name = runCatching {
        URLDecoder.decode(m.groupValues[1].trim().trim('"'), "UTF-8")
    }.getOrDefault(m.groupValues[1].trim().trim('"'))
    return name.substringBeforeLast('.').trim().take(60)
}

/** Parse `subscription-userinfo: upload=..; download=..; total=..; expire=..`. */
fun parseSubscriptionUserInfo(header: String?): FetchResult {
    if (header.isNullOrBlank()) return FetchResult("")
    val m = header.split(';').mapNotNull {
        val kv = it.split('=', limit = 2)
        if (kv.size == 2) kv[0].trim().lowercase() to kv[1].trim().toLongOrNull() else null
    }.toMap()
    return FetchResult(
        "",
        m["upload"] ?: 0, m["download"] ?: 0, m["total"] ?: 0, m["expire"] ?: 0,
    )
}

/** Human-readable fetch failure; message is safe to show the user as-is. */
class FetchException(message: String) : Exception(message)

/**
 * Clean a pasted subscription link: trims ends and removes whitespace /
 * line breaks that chat apps inject when wrapping a long URL. Only apply
 * to single-link input, never to pasted subscription content.
 */
fun cleanPastedLink(text: String): String =
    text.trim().replace(Regex("\\s+"), "")

/**
 * Fetch a subscription body + userinfo. The URL is used as-is, never logged.
 *
 * Provider-proofing, matching mature Clash clients:
 * - User-Agent starts with `clash.meta` (many providers gate on it and
 *   answer 403/404 to unknown agents);
 * - redirects followed manually (up to 5), including http<->https hops
 *   HttpURLConnection refuses on its own;
 * - connect/read timeouts, up to 2 retries on timeout / 5xx / IO errors;
 * - status codes read from responseCode (HttpURLConnection throws
 *   FileNotFoundException on 404 if you just open the input stream) and
 *   turned into plain-language errors. Exception class names never
 *   reach the user.
 */
fun fetchSubscriptionWithInfo(
    url: String,
    connectTimeoutMs: Int = 10000,
    readTimeoutMs: Int = 20000,
    maxRetries: Int = 2,
): FetchResult {
    var lastError: FetchException? = null
    for (attempt in 0..maxRetries) {
        if (attempt > 0) Thread.sleep(800L * attempt)
        try {
            return fetchOnce(url, connectTimeoutMs, readTimeoutMs)
        } catch (e: FetchException) {
            lastError = e
            if (!e.retryable) throw e
        }
    }
    throw lastError ?: FetchException("导入失败：网络不通，请检查网络后重试")
}

private val FetchException.retryable: Boolean
    get() = message?.startsWith("RETRY:") == true

private fun retryableError(human: String) = FetchException("RETRY:$human")

/** Strip the internal retry marker before showing to the user. */
fun humanFetchError(e: Throwable): String = when (e) {
    is FetchException -> e.message?.removePrefix("RETRY:")
        ?: "导入失败：网络不通，请检查网络后重试"
    is SocketTimeoutException -> "导入失败：连接超时，网络不通或服务商响应太慢，请稍后重试"
    is UnknownHostException -> "导入失败：找不到订阅服务器，请检查链接域名或网络"
    else -> "导入失败：网络不通，请检查网络与链接后重试"
}

private fun fetchOnce(url: String, connectTimeoutMs: Int, readTimeoutMs: Int): FetchResult {
    var current = url
    var redirects = 0
    while (true) {
        val conn = try {
            (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                instanceFollowRedirects = false // manual: cross-protocol hops
                setRequestProperty("User-Agent", "clash.meta/1.19.0")
                setRequestProperty("Accept", "*/*")
            }
        } catch (e: Exception) {
            throw FetchException("导入失败：链接格式不对，请确认粘贴的是完整订阅链接")
        }
        try {
            val code = conn.responseCode
            when {
                code in 300..399 -> {
                    val location = conn.getHeaderField("Location")
                    if (location.isNullOrBlank() || redirects >= 5) {
                        throw FetchException("导入失败：订阅链接跳转异常，请向服务商确认链接")
                    }
                    current = URL(URL(current), location).toString()
                    redirects++
                    continue
                }
                code == 404 || code == 410 -> throw FetchException(
                    "导入失败：链接不存在或已失效（404），请向服务商重新获取订阅链接"
                )
                code == 401 || code == 403 -> throw FetchException(
                    "导入失败：被服务商拒绝（$code），链接可能已过期或被限流，请重新获取链接后重试"
                )
                code in 500..599 -> throw retryableError(
                    "导入失败：服务商服务器出错（$code），请稍后重试"
                )
                code !in 200..299 -> throw FetchException(
                    "导入失败：服务商返回 $code，请确认链接完整后重试"
                )
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val info = parseSubscriptionUserInfo(
                conn.getHeaderField("subscription-userinfo")
            )
            val title = decodeProfileTitle(conn.getHeaderField("profile-title"))
                .ifBlank { dispositionTitle(conn.getHeaderField("Content-Disposition")) }
            return info.copy(body = body, title = title)
        } catch (e: FetchException) {
            throw e
        } catch (e: SocketTimeoutException) {
            throw retryableError(
                "导入失败：连接超时，网络不通或服务商响应太慢，请稍后重试"
            )
        } catch (e: UnknownHostException) {
            throw FetchException("导入失败：找不到订阅服务器，请检查链接域名或网络")
        } catch (e: IOException) {
            // Includes the FileNotFoundException HttpURLConnection raises
            // for error statuses when the error stream is not read.
            throw retryableError("导入失败：网络不通，请检查网络后重试")
        } finally {
            conn.disconnect()
        }
    }
}

/** Fetch a subscription body. The URL is used as-is and never logged. */
fun fetchSubscription(url: String): String = fetchSubscriptionWithInfo(url).body

/**
 * Parse a subscription body into nodes. Supports:
 * - Clash/mihomo YAML (proxies: list; full field passthrough via raw block)
 * - Single-node YAML, YAML list of nodes, single-node JSON
 * - MASQUE account JSON (WARP/usque style; see [parseMasqueJson])
 * - WireGuard .conf
 * - Base64-wrapped or plain share-link lists (ss/vmess/vless/trojan/hysteria2)
 */
fun parseSubscription(body: String): List<ProxyNode> =
    parseSubscriptionRaw(body).realNodes()

private fun parseSubscriptionRaw(body: String): List<ProxyNode> {
    val text = body.trim()
    if (text.isEmpty()) return emptyList()
    // WireGuard .conf single node
    if (text.contains("[Interface]") && text.contains("[Peer]")) {
        return listOf(parseWireGuardConf(text))
    }
    // JSON: MASQUE account or single node (object, or array of objects)
    if (text.startsWith("{") || text.startsWith("[")) {
        parseJsonNodes(text)?.let { if (it.isNotEmpty()) return it }
    }
    if (text.contains("proxies:")) return parseClashYaml(text)
    // YAML list of nodes: "- name: ...\n  type: ..."
    if (text.startsWith("- ") && text.contains("type:")) {
        val nodes = parseClashYaml("proxies:\n" + text.lines().joinToString("\n") { "  $it" })
        if (nodes.isNotEmpty()) return nodes
    }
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
    if (decoded.trim().startsWith("{")) {
        parseJsonNodes(decoded.trim())?.let { if (it.isNotEmpty()) return it }
    }
    return decoded.lines().mapNotNull { parseShareLink(it.trim()) }
}

/** Rule-providers from a Clash YAML body; empty for other inputs. */
fun parseRuleProviders(body: String): List<RuleProvider> {
    val text = body.trim()
    val decoded = if (text.contains("rule-providers:")) text else runCatching {
        String(Base64.decode(text.replace("\\s".toRegex(), ""), Base64.DEFAULT))
    }.getOrDefault(text)
    if (!decoded.contains("rule-providers:")) return emptyList()
    return parseRuleProvidersYaml(decoded)
}

private fun parseWireGuardConf(text: String): ProxyNode {
    val endpoint = Regex("Endpoint\\s*=\\s*(\\S+)").find(text)?.groupValues?.get(1) ?: ""
    val host = endpoint.substringBeforeLast(":").trim('[', ']')
    val port = endpoint.substringAfterLast(":").toIntOrNull() ?: 51820
    return ProxyNode("WireGuard 节点", "wireguard", host, port, text)
}

/**
 * YAML proxies parser with full passthrough: each node's original block
 * (all keys, nested maps/lists, unknown fields) is kept in [ProxyNode.raw]
 * dedented to column 0. Flow-style `- {name: .., ..}` is kept as one line
 * of `key: value` pairs. Only name/type/server/port are read for the UI.
 */
private fun parseClashYaml(text: String): List<ProxyNode> {
    val nodes = mutableListOf<ProxyNode>()
    var inProxies = false
    var block = mutableListOf<String>() // raw lines, first line is "- ..." rest
    var baseIndent = -1

    fun flush() {
        if (block.isEmpty()) return
        val dedented = dedentBlock(block)
        val fields = topLevelFields(dedented)
        val name = fields["name"]
        if (!name.isNullOrBlank()) {
            nodes += ProxyNode(
                name = name,
                type = fields["type"] ?: "",
                server = fields["server"] ?: "",
                port = fields["port"]?.toIntOrNull() ?: 0,
                raw = dedented.joinToString("\n"),
            )
        }
        block = mutableListOf(); baseIndent = -1
    }

    for (rawLine in text.lines()) {
        val line = rawLine.trimEnd()
        if (line.matches(Regex("^proxies:\\s*$"))) { inProxies = true; continue }
        if (!inProxies) continue
        if (line.isNotBlank() && !line[0].isWhitespace() && !line.startsWith("-")) {
            flush(); break // next top-level section
        }
        val trimmed = line.trimStart()
        val indent = line.length - trimmed.length
        if (trimmed.startsWith("- ") || trimmed == "-") {
            if (baseIndent < 0) baseIndent = indent
            if (indent == baseIndent) {
                flush(); baseIndent = indent
                block += line
                continue
            }
        }
        if (block.isNotEmpty()) block += line
    }
    flush()
    return nodes
}

/** Dedent a "- key: v /   key2: v" block so keys sit at column 0. */
private fun dedentBlock(block: List<String>): List<String> {
    val first = block.first()
    val dashIndent = first.length - first.trimStart().length
    val contentIndent = dashIndent + 2
    val out = mutableListOf<String>()
    block.forEachIndexed { i, line ->
        if (line.isBlank()) { out += ""; return@forEachIndexed }
        val stripped = when {
            i == 0 -> line.trimStart().removePrefix("-").trimStart()
            line.length >= contentIndent && line.take(contentIndent).isBlank() ->
                line.substring(contentIndent)
            else -> line.trimStart()
        }
        // Flow style on the dash line: expand to plain key: value lines.
        if (i == 0 && stripped.startsWith("{")) {
            splitFlow(stripped).forEach { out += it }
        } else out += stripped
    }
    while (out.isNotEmpty() && out.last().isBlank()) out.removeAt(out.lastIndex)
    return out
}

/** Split `{name: X, ws-opts: {path: /a}, port: 443}` respecting nesting/quotes. */
private fun splitFlow(s: String): List<String> {
    val inner = s.trim().removePrefix("{").removeSuffix("}")
    val parts = mutableListOf<String>()
    var depth = 0; var quote: Char? = null; val cur = StringBuilder()
    for (c in inner) {
        when {
            quote != null -> { cur.append(c); if (c == quote) quote = null }
            c == '"' || c == '\'' -> { quote = c; cur.append(c) }
            c == '{' || c == '[' -> { depth++; cur.append(c) }
            c == '}' || c == ']' -> { depth--; cur.append(c) }
            c == ',' && depth == 0 -> { parts += cur.toString().trim(); cur.clear() }
            else -> cur.append(c)
        }
    }
    if (cur.isNotBlank()) parts += cur.toString().trim()
    return parts.filter { it.contains(':') }
}

/** Top-level `key: value` pairs of a dedented block (nested lines ignored). */
private fun topLevelFields(lines: List<String>): Map<String, String> {
    val out = mutableMapOf<String, String>()
    for (line in lines) {
        if (line.isEmpty() || line[0].isWhitespace() || line.startsWith("#")) continue
        val kv = line.split(":", limit = 2)
        if (kv.size == 2) out.putIfAbsent(kv[0].trim(), unquote(kv[1].trim()))
    }
    return out
}

/**
 * rule-providers: section parser. Each provider block is kept verbatim;
 * behavior must be classical/domain/ipcidr (missing -> classical inserted
 * at generation). Inline payload lists and http/file providers both pass
 * through untouched.
 */
private fun parseRuleProvidersYaml(text: String): List<RuleProvider> {
    val providers = mutableListOf<RuleProvider>()
    var inSection = false
    var curName: String? = null
    var block = mutableListOf<String>()
    var nameIndent = -1

    fun flush() {
        val name = curName ?: return
        val dedented = dedentPlainBlock(block)
        val behavior = topLevelFields(dedented)["behavior"]?.lowercase()
            ?.takeIf { it in setOf("classical", "domain", "ipcidr") } ?: "classical"
        providers += RuleProvider(name, behavior, dedented.joinToString("\n"))
        curName = null; block = mutableListOf()
    }

    for (rawLine in text.lines()) {
        val line = rawLine.trimEnd()
        if (line.matches(Regex("^rule-providers:\\s*$"))) { inSection = true; continue }
        if (!inSection) continue
        if (line.isNotBlank() && !line[0].isWhitespace()) { flush(); break }
        if (line.isBlank()) { if (curName != null) block += line; continue }
        val trimmed = line.trimStart()
        val indent = line.length - trimmed.length
        // Provider name line: shallowest indent, `name:` with nothing after.
        val nameMatch = Regex("^([^:\\s][^:]*):\\s*$").matchEntire(trimmed)
        if (nameMatch != null && (nameIndent < 0 || indent == nameIndent)) {
            flush()
            nameIndent = indent
            curName = unquote(nameMatch.groupValues[1].trim())
            continue
        }
        if (curName != null) block += line
    }
    flush()
    return providers
}

private fun dedentPlainBlock(block: List<String>): List<String> {
    val nonBlank = block.filter { it.isNotBlank() }
    if (nonBlank.isEmpty()) return emptyList()
    val minIndent = nonBlank.minOf { it.length - it.trimStart().length }
    val out = block.map { if (it.length >= minIndent) it.substring(minIndent) else it.trimStart() }
        .toMutableList()
    while (out.isNotEmpty() && out.last().isBlank()) out.removeAt(out.lastIndex)
    return out
}

private fun unquote(s: String): String =
    s.trim().removeSurrounding("\"").removeSurrounding("'")

// ---------------------------------------------------------------- MASQUE

/**
 * MASQUE account JSON -> mihomo `type: masque` node.
 *
 * Field caliber: no MASQUE sample exists in this repo's records, so this
 * follows the mihomo MASQUE outbound fields (private-key / public-key are
 * base64 DER, PEM headers stripped; ip / ipv6 CIDR; mtu; udp; sni; uri;
 * network) and accepts the alias spellings produced by WARP account tools
 * (usque-style private_key / endpoint_v4 / endpoint_pub_key / ipv4 / ipv6,
 * camelCase variants, nested account/config objects). Chain exits default
 * to `network: h2` at generation time (entry may not pass QUIC/UDP).
 */
private fun parseJsonNodes(text: String): List<ProxyNode>? = runCatching {
    when {
        text.startsWith("[") -> {
            val arr = JSONArray(text)
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { jsonObjectToNode(it, text) }
            }
        }
        else -> listOfNotNull(jsonObjectToNode(JSONObject(text), text))
    }
}.getOrNull()

private fun jsonObjectToNode(obj: JSONObject, rawText: String): ProxyNode? {
    // Search this object and one level of nesting (account/config/data/...).
    val scopes = mutableListOf(obj)
    obj.keys().forEach { k -> obj.optJSONObject(k)?.let { scopes += it } }
    fun pick(vararg keys: String): String {
        for (s in scopes) for (k in keys) {
            val v = s.optString(k).trim()
            if (v.isNotEmpty() && v != "null") return v
        }
        return ""
    }
    val type = pick("type", "protocol").lowercase()
    val privateKey = pick(
        "private-key", "private_key", "privateKey", "ec_private_key",
        "ecPrivateKey", "masque_private_key",
    )
    val looksMasque = type == "masque" || privateKey.isNotEmpty() &&
        pick("public-key", "public_key", "publicKey", "endpoint_pub_key",
            "endpointPublicKey", "peer_public_key").isNotEmpty()
    if (looksMasque) return parseMasqueJson(obj, scopes, rawText)
    // Generic single-node JSON: {name,type,server,port,...}
    val server = pick("server", "host", "address")
    if (type.isNotEmpty() && server.isNotEmpty()) {
        return ProxyNode(
            name = pick("name", "ps", "remark").ifBlank { "未命名节点" },
            type = type, server = server,
            port = pick("port").toIntOrNull() ?: 0,
            raw = rawText,
        )
    }
    return null
}

private fun parseMasqueJson(
    obj: JSONObject,
    scopes: List<JSONObject>,
    rawText: String,
): ProxyNode {
    fun pick(vararg keys: String): String {
        for (s in scopes) for (k in keys) {
            val v = s.optString(k).trim()
            if (v.isNotEmpty() && v != "null") return v
        }
        return ""
    }
    fun stripPem(v: String): String = v
        .replace(Regex("-----BEGIN [^-]+-----"), "")
        .replace(Regex("-----END [^-]+-----"), "")
        .replace("\\s".toRegex(), "")
    val endpoint = pick(
        "endpoint", "endpoint_v4", "endpointV4", "server", "host", "address",
    ).ifBlank { pick("endpoint_v6", "endpointV6") }
    val hostPort = endpoint.removePrefix("https://").substringBefore("/")
    val host: String
    var port: Int
    if (hostPort.startsWith("[")) {
        host = hostPort.substringAfter("[").substringBefore("]")
        port = hostPort.substringAfter("]:", "").toIntOrNull() ?: 443
    } else {
        host = hostPort.substringBeforeLast(":").ifBlank { hostPort }
        port = hostPort.substringAfterLast(":", "").toIntOrNull() ?: 443
        if (host == hostPort) port = 443
    }
    pick("port").toIntOrNull()?.let { port = it }
    fun cidr(v: String, bits: Int): String =
        if (v.isBlank() || v.contains("/")) v else "$v/$bits"
    val fields = linkedMapOf<String, String>()
    fields["name"] = pick("name", "remark").ifBlank { "MASQUE 节点" }
    fields["type"] = "masque"
    fields["server"] = host
    fields["port"] = port.toString()
    fields["private-key"] = stripPem(pick(
        "private-key", "private_key", "privateKey", "ec_private_key", "ecPrivateKey",
    ))
    fields["public-key"] = stripPem(pick(
        "public-key", "public_key", "publicKey", "endpoint_pub_key",
        "endpointPublicKey", "peer_public_key",
    ))
    cidr(pick("ip", "ipv4", "address_v4", "local_ipv4"), 32)
        .takeIf { it.isNotBlank() }?.let { fields["ip"] = it }
    cidr(pick("ipv6", "address_v6", "local_ipv6"), 128)
        .takeIf { it.isNotBlank() }?.let { fields["ipv6"] = it }
    pick("mtu").takeIf { it.isNotBlank() }?.let { fields["mtu"] = it }
    pick("sni", "servername", "server_name").takeIf { it.isNotBlank() }
        ?.let { fields["sni"] = it }
    pick("uri", "connect_uri", "connectUri").takeIf { it.isNotBlank() }
        ?.let { fields["uri"] = it }
    fields["network"] = pick("network").ifBlank { "h2" }
    fields["udp"] = pick("udp").ifBlank { "true" }
    // raw = normalized YAML block, so generation passes it through like YAML.
    val raw = fields.entries.joinToString("\n") { (k, v) ->
        if (k in setOf("port", "mtu", "udp")) "$k: $v" else "$k: ${yamlQuote(v)}"
    }
    return ProxyNode(fields["name"]!!, "masque", host, port, raw)
}

// ------------------------------------------------------------ share links

private fun parseShareLink(line: String): ProxyNode? {
    val schemes = listOf(
        "ss://", "vmess://", "vless://", "trojan://",
        "hysteria2://", "hy2://", "wireguard://",
    )
    val scheme = schemes.firstOrNull { line.startsWith(it) } ?: return null
    val type = when (val t = scheme.removeSuffix("://")) {
        "hy2" -> "hysteria2"; else -> t
    }
    return try {
        when (type) {
            "vmess" -> {
                val json = JSONObject(
                    String(Base64.decode(line.removePrefix(scheme), Base64.DEFAULT))
                )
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

/** Query params of a share link, URL-decoded. */
private fun linkParams(line: String): Map<String, String> =
    line.substringBefore("#").substringAfter("?", "")
        .split('&').filter { it.contains('=') }.associate {
            val kv = it.split('=', limit = 2)
            kv[0] to runCatching { URLDecoder.decode(kv[1], "UTF-8") }.getOrDefault(kv[1])
        }

private fun linkUserInfo(line: String): String =
    line.substringAfter("://").substringBefore("#").substringBefore("?")
        .substringBeforeLast("@", "")

/**
 * Emit one proxy entry. YAML/MASQUE raw blocks pass through verbatim
 * (unknown fields kept); share links and WG .conf are expanded to the
 * mihomo fields they carry. [chain] adds dialer-proxy and forces MASQUE
 * chain exits to network: h2.
 */
private fun emitProxy(sb: StringBuilder, n: ProxyNode, displayName: String, chain: Boolean) {
    val raw = n.raw.trim()
    val isYamlBlock = raw.contains("\n") && raw.lines().any {
        it.startsWith("type:") || it.startsWith("type :")
    } && !raw.contains("[Interface]")
    sb.appendLine("  - name: ${yamlQuote(displayName)}")
    if (isYamlBlock) {
        raw.lines().forEach { line ->
            val key = line.substringBefore(":").trim()
            when {
                line.startsWith("name:") || line.startsWith("name :") -> Unit // replaced above
                chain && key == "dialer-proxy" && !line[0].isWhitespace() -> Unit
                chain && n.type == "masque" && key == "network" &&
                    !line[0].isWhitespace() -> sb.appendLine("    network: h2")
                line.isBlank() -> Unit
                else -> sb.appendLine("    $line")
            }
        }
        if (chain && n.type == "masque" &&
            raw.lines().none { it.startsWith("network:") }
        ) sb.appendLine("    network: h2")
    } else {
        sb.appendLine("    type: ${n.type.ifBlank { "ss" }}")
        sb.appendLine("    server: ${yamlQuote(n.server)}")
        sb.appendLine("    port: ${n.port}")
        emitLinkFields(sb, n)
        sb.appendLine("    udp: true")
    }
    if (chain) sb.appendLine("    dialer-proxy: 链式入口")
}

/** Credential/transport fields carried by a share link or WG .conf. */
private fun emitLinkFields(sb: StringBuilder, n: ProxyNode) {
    val raw = n.raw.trim()
    fun line(k: String, v: String) {
        if (v.isNotBlank()) sb.appendLine("    $k: ${yamlQuote(v)}")
    }
    when {
        raw.contains("[Interface]") -> {
            fun conf(key: String) = Regex("$key\\s*=\\s*(\\S+)").find(raw)
                ?.groupValues?.get(1) ?: ""
            line("private-key", conf("PrivateKey"))
            line("public-key", conf("PublicKey"))
            conf("Address").split(',').map { it.trim() }.forEach { addr ->
                if (addr.contains(":")) line("ipv6", addr) else line("ip", addr)
            }
            conf("MTU").toIntOrNull()?.let { sb.appendLine("    mtu: $it") }
            conf("PresharedKey").takeIf { it.isNotBlank() }
                ?.let { line("pre-shared-key", it) }
        }
        n.type == "vmess" && raw.startsWith("vmess://") -> {
            val j = runCatching {
                JSONObject(String(Base64.decode(raw.removePrefix("vmess://"), Base64.DEFAULT)))
            }.getOrNull() ?: return
            line("uuid", j.optString("id"))
            sb.appendLine("    alterId: ${j.optString("aid").toIntOrNull() ?: 0}")
            line("cipher", j.optString("scy").ifBlank { "auto" })
            val net = j.optString("net")
            if (net.isNotBlank() && net != "tcp") {
                line("network", net)
                if (j.optString("tls") == "tls") sb.appendLine("    tls: true")
                line("servername", j.optString("sni").ifBlank { j.optString("host") })
                if (net == "ws") {
                    sb.appendLine("    ws-opts:")
                    line("  path", j.optString("path").ifBlank { "/" })
                }
            } else if (j.optString("tls") == "tls") {
                sb.appendLine("    tls: true")
                line("servername", j.optString("sni").ifBlank { j.optString("host") })
            }
        }
        raw.contains("://") -> {
            val p = linkParams(raw)
            val user = linkUserInfo(raw)
            when (n.type) {
                "ss" -> {
                    val decoded = runCatching {
                        String(Base64.decode(
                            user.replace('-', '+').replace('_', '/'), Base64.DEFAULT))
                    }.getOrDefault(runCatching {
                        URLDecoder.decode(user, "UTF-8")
                    }.getOrDefault(user))
                    line("cipher", decoded.substringBefore(":", "aes-256-gcm"))
                    line("password", decoded.substringAfter(":", ""))
                }
                "trojan", "hysteria2" -> {
                    line("password", runCatching {
                        URLDecoder.decode(user, "UTF-8")
                    }.getOrDefault(user))
                    line("sni", p["sni"] ?: p["peer"] ?: "")
                    if (p["insecure"] == "1" || p["allowInsecure"] == "1")
                        sb.appendLine("    skip-cert-verify: true")
                    p["obfs"]?.let { line("obfs", it) }
                    p["obfs-password"]?.let { line("obfs-password", it) }
                }
                "vless" -> {
                    line("uuid", user)
                    p["flow"]?.let { line("flow", it) }
                    val security = p["security"] ?: ""
                    if (security == "tls" || security == "reality") {
                        sb.appendLine("    tls: true")
                        line("servername", p["sni"] ?: "")
                        p["fp"]?.let { line("client-fingerprint", it) }
                        if (security == "reality") {
                            sb.appendLine("    reality-opts:")
                            line("  public-key", p["pbk"] ?: "")
                            line("  short-id", p["sid"] ?: "")
                        }
                    }
                    val net = p["type"] ?: "tcp"
                    if (net != "tcp") {
                        line("network", net)
                        when (net) {
                            "ws" -> {
                                sb.appendLine("    ws-opts:")
                                line("  path", p["path"] ?: "/")
                                p["host"]?.let {
                                    sb.appendLine("      headers:")
                                    sb.appendLine("        Host: ${yamlQuote(it)}")
                                }
                            }
                            "grpc" -> {
                                sb.appendLine("    grpc-opts:")
                                line("  grpc-service-name", p["serviceName"] ?: "")
                            }
                        }
                    }
                }
                "wireguard" -> {
                    line("private-key", runCatching {
                        URLDecoder.decode(user, "UTF-8")
                    }.getOrDefault(user))
                    line("public-key", p["publickey"] ?: p["public-key"] ?: "")
                    (p["address"] ?: "").split(',').map { it.trim() }
                        .filter { it.isNotBlank() }.forEach { addr ->
                            if (addr.contains(":")) line("ipv6", addr) else line("ip", addr)
                        }
                    p["mtu"]?.toIntOrNull()?.let { sb.appendLine("    mtu: $it") }
                }
            }
        }
        raw.startsWith("{") -> {
            // Generic single-node JSON: pass scalar fields through.
            val j = runCatching { JSONObject(raw) }.getOrNull() ?: return
            j.keys().forEach { k ->
                if (k in setOf("name", "type", "server", "port")) return@forEach
                val v = j.opt(k)
                if (v is String || v is Number || v is Boolean) {
                    sb.appendLine("    $k: ${if (v is String) yamlQuote(v) else v}")
                }
            }
        }
    }
}

/** Everything the settings / chain / converter pages can really change. */
data class ConvertOptions(
    val chainEnabled: Boolean = true,
    val chainEntryNode: String = "",
    val converterEnabled: Boolean = true,
    val ipv6: Boolean = true,
    val sniffer: Boolean = false,
    val mixedPort: Int = 0,
    val dnsMode: String = "fake-ip",
    val dnsPreset: String = "aliyun",
    val logLevel: String = "warning",
    val selectedExplicit: Boolean = false,
)

/**
 * Chain status: (effective, human reason). True chain needs a valid entry
 * distinct from the exit; without one the chain auto-disables and says why
 * instead of silently pretending.
 */
fun chainStatus(
    nodes: List<ProxyNode>,
    exitNode: String,
    entryNode: String,
    enabled: Boolean,
): Pair<Boolean, String> {
    val real = nodes.realNodes()
    if (!enabled) return false to "链式已关闭，流量直达出口节点"
    if (real.isEmpty()) return false to "还没有节点，链式自动停用"
    val exit = if (real.any { it.name == exitNode }) exitNode else real.first().name
    // Safe default (2026-12-16 user device: domestic OK, all proxied traffic
    // dead): NEVER auto-pick an entry. The old behaviour silently used the
    // first subscription node as chain entry with the switch defaulting on;
    // if that node is dead or UDP-blocked, every proxied connection fails
    // while direct traffic works. Chain is effective only when the user has
    // explicitly configured a valid entry distinct from the exit; otherwise
    // 默认代理 falls back to the real exit node and no chain config is used.
    val entry = if (entryNode.isNotBlank() && real.any { it.name == entryNode }) entryNode else ""
    if (entry.isBlank()) return false to "未配置链式入口，链式自动停用，流量直达出口节点"
    if (entry == exit) return false to "入口与出口是同一个节点，链式自动停用"
    return true to "真链式：本地 → 入口「$entry」→ 出口「$exit」，全程不绕路"
}

/** Effective chain entry name: explicit user pick only, never auto-picked. */
fun effectiveChainEntry(nodes: List<ProxyNode>, exitNode: String, entryNode: String): String {
    val real = nodes.realNodes()
    if (entryNode.isNotBlank() && entryNode != exitNode &&
        real.any { it.name == entryNode }) return entryNode
    return ""
}

private fun dnsNameservers(preset: String): List<String> = when (preset) {
    "tencent" -> listOf("https://doh.pub/dns-query", "https://dns.alidns.com/dns-query")
    "cloudflare" -> listOf("https://cloudflare-dns.com/dns-query", "https://dns.google/dns-query")
    "google" -> listOf("https://dns.google/dns-query", "https://cloudflare-dns.com/dns-query")
    else -> listOf("https://dns.alidns.com/dns-query", "https://doh.pub/dns-query")
}

/**
 * Generate the mihomo config the core will run. Dual-stack baseline:
 * DNS answers v4+v6, fake-ip has both ranges, nameservers include v6,
 * TUN side (VpnService) hands out v4+v6 gateway/routes/DNS.
 * China direct, everything else via proxy, MATCH -> proxy.
 * Rule-providers (classical/domain/ipcidr) are emitted verbatim and
 * referenced with RULE-SET before MATCH; cn/direct-named providers go
 * DIRECT, the rest via 默认代理.
 *
 * With the local converter (托管脚本) off, generation is minimal: nodes +
 * groups + MATCH only, no rule-providers / geo rules / fake-ip tuning.
 * Every option here is wired to a visible settings control; nothing is
 * a decorative switch.
 */
fun generateConfig(
    nodes: List<ProxyNode>,
    selected: String,
    mode: String,
    providers: List<RuleProvider> = emptyList(),
    options: ConvertOptions = ConvertOptions(),
): String {
    @Suppress("NAME_SHADOWING") val nodes = nodes.realNodes()
    val names = nodes.map { it.name }.ifEmpty { listOf("DIRECT") }
    val sel = if (selected in names) selected else names.first()
    val (chainEffective, _) = chainStatus(nodes, sel, options.chainEntryNode, options.chainEnabled)
    val entry = effectiveChainEntry(nodes, sel, options.chainEntryNode)
    val orderedEntry = if (entry.isNotBlank())
        listOf(entry) + names.filter { it != entry } else names
    return buildString {
        appendLine("# Generated by AngelaClash concept client. Local only.")
        appendLine("mode: ${if (mode == "global") "global" else if (mode == "direct") "direct" else "rule"}")
        appendLine("ipv6: ${options.ipv6}")
        appendLine("allow-lan: false")
        if (options.mixedPort in 1..65535) appendLine("mixed-port: ${options.mixedPort}")
        appendLine("log-level: ${options.logLevel}")
        if (options.sniffer) {
            appendLine("sniffer:")
            appendLine("  enable: true")
            appendLine("  sniff:")
            appendLine("    HTTP:")
            appendLine("      ports: [80, 8080-8880]")
            appendLine("      override-destination: true")
            appendLine("    TLS:")
            appendLine("      ports: [443, 8443]")
            appendLine("    QUIC:")
            appendLine("      ports: [443, 8443]")
        }
        appendLine("dns:")
        appendLine("  enable: true")
        appendLine("  ipv6: ${options.ipv6}")
        if (options.converterEnabled && options.dnsMode == "fake-ip") {
            appendLine("  enhanced-mode: fake-ip")
            appendLine("  fake-ip-range: 198.18.0.1/16")
            if (options.ipv6) appendLine("  fake-ip-range6: fdfe:dcba:9876::1/64")
        } else {
            appendLine("  enhanced-mode: redir-host")
        }
        appendLine("  default-nameserver: [223.5.5.5, 119.29.29.29, 2400:3200::1]")
        // Node server hostnames must resolve domestically and directly,
        // before any proxy exists. Without proxy-server-nameserver the
        // core used the general nameserver + foreign fallback DoH
        // (1.1.1.1 direct, unreachable from CN) and every proxied
        // connection died with "dns resolve failed: couldn't find ip"
        // while direct traffic worked (2026-12-16 device evidence).
        appendLine("  proxy-server-nameserver: [223.5.5.5, 119.29.29.29, 2400:3200::1]")
        appendLine("  direct-nameserver: [223.5.5.5, 119.29.29.29, 2400:3200::1]")
        appendLine("  nameserver: [${dnsNameservers(options.dnsPreset).joinToString(", ")}]")
        if (options.converterEnabled) {
            // CN domains resolve domestically; non-CN via DoH through the
            // proxy group itself (never direct foreign DoH, which times
            // out and poisons the whole resolution).
            val domestic = dnsNameservers(
                if (options.dnsPreset in listOf("cloudflare", "google")) "aliyun"
                else options.dnsPreset
            ).joinToString(", ")
            appendLine("  nameserver-policy:")
            appendLine("    \"geosite:cn\": [$domestic]")
            appendLine("    \"geosite:geolocation-!cn\": " +
                "[\"https://1.1.1.1/dns-query#默认代理\", " +
                "\"https://dns.google/dns-query#默认代理\"]")
            if (options.dnsMode == "fake-ip") {
                appendLine("  fake-ip-filter:")
                appendLine("    - \"*.lan\"")
                appendLine("    - \"*.local\"")
                appendLine("    - \"+.msftconnecttest.com\"")
                appendLine("    - \"+.msftncsi.com\"")
                appendLine("    - \"localhost.ptlogin2.qq.com\"")
            }
        }
        appendLine("proxies:")
        nodes.forEach { emitProxy(this, it, it.name, chain = false) }
        // True-chain exits: copies whose dialer-proxy is the entry group.
        // Traffic runs entry -> exit end to end; no fallback around the exit.
        // MASQUE chain exits default to network: h2 (QUIC needs entry UDP).
        // Only emitted when the chain is actually effective: with no valid
        // entry configured there must be no dialer-proxy copies at all, so
        // nothing can route into an empty/dead chain by accident.
        if (chainEffective) {
            nodes.forEach { emitProxy(this, it, it.name + " ·链式", chain = true) }
        }
        val chainNames = nodes.map { it.name + " ·链式" }
        // Group order matches the in-app converter baseline:
        // 默认代理 -> 链式落地 -> 链式入口 -> 自动优选. Select groups default
        // to their first member, so ordering IS the selection mechanism:
        // 链式落地 first = selected exit, 链式入口 first = chosen entry.
        val orderedNames = listOf(sel) + names.filter { it != sel }
        val orderedChain = if (nodes.isEmpty()) chainNames
            else listOf("$sel ·链式") + chainNames.filter { it != "$sel ·链式" }
        appendLine("proxy-groups:")
        appendLine("  - name: 默认代理")
        appendLine("    type: select")
        if (chainEffective) {
            appendLine("    proxies: [链式落地, 自动优选, ${orderedNames.joinToString(", ") { yamlQuote(it) }}]")
            appendLine("  - name: 链式落地")
            appendLine("    type: select")
            appendLine("    proxies: [${orderedChain.joinToString(", ") { yamlQuote(it) }}]")
            appendLine("  - name: 链式入口")
            appendLine("    type: select")
            appendLine("    proxies: [${orderedEntry.joinToString(", ") { yamlQuote(it) }}]")
        } else {
            // No chain groups at all. Manual pick -> that node first;
            // otherwise 自动优选 first (grouping default), so a dead
            // first node cannot black-hole all proxied traffic.
            if (options.selectedExplicit) {
                appendLine("    proxies: [${orderedNames.joinToString(", ") { yamlQuote(it) }}, 自动优选]")
            } else {
                appendLine("    proxies: [自动优选, ${orderedNames.joinToString(", ") { yamlQuote(it) }}]")
            }
        }
        appendLine("  - name: 自动优选")
        appendLine("    type: url-test")
        appendLine("    url: ${DelaySettings.url}")
        appendLine("    interval: 300")
        appendLine("    proxies: [${names.joinToString(", ") { yamlQuote(it) }}]")
        if (options.converterEnabled && providers.isNotEmpty()) {
            appendLine("rule-providers:")
            providers.forEach { p ->
                appendLine("  ${yamlQuote(p.name)}:")
                val lines = p.raw.lines().filter { it.isNotBlank() }
                if (lines.none { it.startsWith("behavior:") }) {
                    appendLine("    behavior: ${p.behavior}")
                }
                if (lines.none { it.startsWith("type:") }) {
                    appendLine("    type: inline")
                }
                lines.forEach { appendLine("    $it") }
            }
        }
        appendLine("rules:")
        if (options.converterEnabled) {
            appendLine("  - GEOSITE,cn,DIRECT")
            appendLine("  - GEOIP,CN,DIRECT,no-resolve")
            providers.forEach { p ->
                val lower = p.name.lowercase()
                val policy = if (listOf("cn", "china", "direct", "国内")
                        .any { lower.contains(it) }) "DIRECT" else "默认代理"
                val noResolve = if (p.behavior == "ipcidr") ",no-resolve" else ""
                appendLine("  - RULE-SET,${p.name},$policy$noResolve")
            }
        }
        appendLine("  - MATCH,默认代理")
        appendLine("# selected: ${yamlQuote(sel)}")
    }
}

private fun yamlQuote(s: String): String = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

// ------------------------------------------------------------------ delay

/**
 * Delay measurement with an honest method label.
 *
 * When the Go core is running, the ONLY measurement is the kernel's
 * through-proxy delay test (URLTest via that exact proxy) — UDP nodes
 * (hysteria2 / wireguard / masque) are measured correctly there, and a
 * failure is reported as a failure, never silently re-measured over TCP
 * (that misjudged every UDP node as timeout on a real device).
 * TCP connect timing is only the degraded path when the core is not
 * running, and is labelled as such.
 *
 * Returns (delayMs or null on failure, method label for UI/log).
 */
/** Process-wide delay-test settings, fed from Store (settings page). */
object DelaySettings {
    const val DEFAULT_URL = "https://www.gstatic.com/generate_204"
    @Volatile var url: String = DEFAULT_URL
    @Volatile var timeoutMs: Int = 8000
}

fun measureNodeDelay(node: ProxyNode): Pair<Long?, String> {
    if (GoCore.isRunning()) {
        val d = GoCore.delay(node.name, DelaySettings.url, DelaySettings.timeoutMs)
        return (if (d >= 0) d else null) to "内核经代理测速"
    }
    return measureTcpDelay(node, DelaySettings.timeoutMs) to
        "TCP 连接计时（内核未运行，UDP 节点可能误判）"
}

/** Real TCP connect timing in ms, or null on timeout/refusal. Blocking: IO only. */
fun measureTcpDelay(node: ProxyNode, timeoutMs: Int = 5000): Long? {
    if (node.server.isBlank() || node.port !in 1..65535) return null
    val t0 = System.nanoTime()
    return try {
        Socket().use { it.connect(InetSocketAddress(node.server, node.port), timeoutMs) }
        (System.nanoTime() - t0) / 1_000_000
    } catch (e: Exception) {
        null
    }
}

// ------------------------------------------------------------------- logs

/**
 * Redact anything credential-shaped before it can reach a log line or the
 * log page: URLs (subscription links), share links, key=value secrets,
 * UUIDs, bearer tokens, long base64 blobs (keys/passwords).
 */
fun redactLog(text: String): String {
    var s = text
    // share links first (scheme://userinfo@host?params#name)
    s = s.replace(
        Regex("""\b(ss|vmess|vless|trojan|hysteria2|hy2|wireguard)://\S+"""),
        "$1://***",
    )
    // any URL: keep scheme only (host/path/query may carry tokens)
    s = s.replace(Regex("""https?://\S+"""), "https://***")
    // bearer tokens
    s = s.replace(Regex("""(?i)\bBearer\s+\S+"""), "Bearer ***")
    // key=value / key: value secrets
    s = s.replace(
        Regex(
            """(?i)\b(token|password|passwd|pwd|secret|uuid|private[-_]?key|public[-_]?key|pre[-_]?shared[-_]?key|authorization|api[-_]?key|access[-_]?token|license)\b(\s*[:=]\s*)("[^"]*"|'[^']*'|\S+)""",
        ),
        "$1$2***",
    )
    // UUIDs anywhere
    s = s.replace(
        Regex("""\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\b"""),
        "***-uuid-***",
    )
    // long base64-ish blobs (keys, encoded credentials); keep short words
    s = s.replace(Regex("""\b[A-Za-z0-9+/=_-]{40,}\b"""), "***")
    return s
}

/** Self-test with generic sample data only. Returns failure descriptions. */
fun redactSelfTest(): List<String> {
    val cases = listOf(
        "fetch https://example.com/sub?token=abc123XYZ failed" to "abc123XYZ",
        "node vless://11111111-2222-3333-4444-555555555555@example.com:443?security=tls#x" to "11111111",
        "uuid: 11111111-2222-3333-4444-555555555555" to "11111111",
        "password=hunter2secret" to "hunter2secret",
        "private-key: QUJDREVGR0hJSktMTU5PUFFSU1RVVldYWVphYmNkZWZnaGlqa2xtbm9wcQ==" to "QUJDREVG",
        "Authorization: Bearer abcdefghijklmnopqrstuvwxyz0123456789" to "abcdefghijklmnopqrstuvwxyz",
        "ss://YWVzLTI1Ni1nY206cGFzc3dvcmQ=@example.com:8388#node" to "cGFzc3dvcmQ",
    )
    return cases.mapNotNull { (input, secret) ->
        if (redactLog(input).contains(secret)) "未打码: $secret" else null
    }
}

data class LogEntry(val at: Long, val level: String, val message: String)

/** In-memory ring buffer (local only, no telemetry, always redacted). */
object AppLog {
    private const val MAX = 200
    private val entries = ArrayDeque<LogEntry>()
    private val listeners = mutableListOf<() -> Unit>()

    fun log(level: String, message: String) {
        val now = System.currentTimeMillis()
        val redacted = redactLog(message)
        synchronized(entries) {
            // Dedupe: the same line repeated within 10s (e.g. tapping
            // 脱敏自检 repeatedly) is written once, not spammed.
            val last = entries.lastOrNull()
            if (last != null && last.level == level && last.message == redacted &&
                now - last.at < 10_000
            ) return
            entries.addLast(LogEntry(now, level, redacted))
            while (entries.size > MAX) entries.removeFirst()
        }
        synchronized(listeners) { listeners.toList() }.forEach { it() }
    }

    fun info(message: String) = log("INFO", message)
    fun warn(message: String) = log("WARN", message)
    fun error(message: String) = log("ERROR", message)

    fun snapshot(): List<LogEntry> = synchronized(entries) { entries.toList().reversed() }
    fun clear() {
        synchronized(entries) { entries.clear() }
        synchronized(listeners) { listeners.toList() }.forEach { it() }
    }

    fun addListener(l: () -> Unit) { synchronized(listeners) { listeners += l } }
    fun removeListener(l: () -> Unit) { synchronized(listeners) { listeners -= l } }
}

/** Mask node credentials/servers for the config preview page. */
fun redactConfigPreview(config: String): String =
    config.lines().joinToString("\n") { line ->
        val t = line.trimStart()
        when {
            t.startsWith("server:") -> line.substringBefore("server:") + "server: ***"
            else -> redactLog(line)
        }
    }

/**
 * Backup: subscriptions + settings as one JSON document. Contains
 * subscription URLs and node credentials — the UI warns before export,
 * and it only ever goes where the user picks in the system file dialog.
 */
fun exportBackup(store: Store): String {
    val subs = JSONArray()
    store.loadSubscriptions().forEach { sub ->
        val nodes = JSONArray()
        sub.nodes.forEach { n ->
            nodes.put(JSONObject().apply {
                put("name", n.name); put("type", n.type)
                put("server", n.server); put("port", n.port); put("raw", n.raw)
            })
        }
        val providers = JSONArray()
        sub.providers.forEach { p ->
            providers.put(JSONObject().apply {
                put("name", p.name); put("behavior", p.behavior); put("raw", p.raw)
            })
        }
        subs.put(JSONObject().apply {
            put("id", sub.id); put("name", sub.name); put("url", sub.url)
            put("updatedAt", sub.updatedAt); put("nodes", nodes)
            put("providers", providers); put("autoUpdate", sub.autoUpdate)
            put("upload", sub.upload); put("download", sub.download)
            put("total", sub.total); put("expire", sub.expire)
        })
    }
    val settings = JSONObject().apply {
        put("theme", store.themeKey); put("mode", store.mode)
        put("selectedNode", store.selectedNode)
        put("chain", store.chainEnabled); put("chainEntry", store.chainEntryNode)
        put("converter", store.converterEnabled); put("ipv6", store.ipv6Enabled)
        put("sniffer", store.snifferEnabled); put("mixedPort", store.mixedPort)
        put("dnsMode", store.dnsMode); put("dnsPreset", store.dnsPreset)
        put("logLevel", store.logLevel); put("delayUrl", store.delayUrl)
        put("delayTimeout", store.delayTimeoutSec)
    }
    return JSONObject().apply {
        put("app", "AngelaClash"); put("backupVersion", 1)
        put("subscriptions", subs); put("settings", settings)
    }.toString(2)
}

/** Restore a backup document; returns subscription count. Throws on bad input. */
fun importBackup(store: Store, text: String): Int {
    val root = JSONObject(text)
    require(root.optString("app") == "AngelaClash") { "不是 AngelaClash 备份文件" }
    val subs = root.optJSONArray("subscriptions") ?: JSONArray()
    var count = 0
    for (i in 0 until subs.length()) {
        val o = subs.getJSONObject(i)
        val nodes = mutableListOf<ProxyNode>()
        val arr = o.optJSONArray("nodes") ?: JSONArray()
        for (j in 0 until arr.length()) {
            val n = arr.getJSONObject(j)
            nodes += ProxyNode(
                n.optString("name"), n.optString("type"),
                n.optString("server"), n.optInt("port"), n.optString("raw"),
            )
        }
        val providers = mutableListOf<RuleProvider>()
        val parr = o.optJSONArray("providers") ?: JSONArray()
        for (j in 0 until parr.length()) {
            val p = parr.getJSONObject(j)
            providers += RuleProvider(
                p.optString("name"), p.optString("behavior", "classical"),
                p.optString("raw"),
            )
        }
        store.saveSubscription(
            Subscription(
                o.optString("id").ifBlank { "sub-restore-$i-${System.currentTimeMillis()}" },
                o.optString("name", "恢复的订阅"), o.optString("url"),
                o.optLong("updatedAt", System.currentTimeMillis()),
                nodes.realNodes(), providers,
                o.optBoolean("autoUpdate", true),
                o.optLong("upload"), o.optLong("download"),
                o.optLong("total"), o.optLong("expire"),
            )
        )
        count++
    }
    root.optJSONObject("settings")?.let { st ->
        if (st.has("mode")) store.mode = st.optString("mode", store.mode)
        if (st.has("selectedNode")) store.selectedNode = st.optString("selectedNode")
        if (st.has("chain")) store.chainEnabled = st.optBoolean("chain", true)
        if (st.has("chainEntry")) store.chainEntryNode = st.optString("chainEntry")
        if (st.has("converter")) store.converterEnabled = st.optBoolean("converter", true)
        if (st.has("ipv6")) store.ipv6Enabled = st.optBoolean("ipv6", true)
        if (st.has("sniffer")) store.snifferEnabled = st.optBoolean("sniffer", false)
        if (st.has("mixedPort")) store.mixedPort = st.optInt("mixedPort", 0)
        if (st.has("dnsMode")) store.dnsMode = st.optString("dnsMode", "fake-ip")
        if (st.has("dnsPreset")) store.dnsPreset = st.optString("dnsPreset", "aliyun")
        if (st.has("logLevel")) store.logLevel = st.optString("logLevel", "warning")
        if (st.has("delayUrl")) store.delayUrl = st.optString("delayUrl", DelaySettings.DEFAULT_URL)
        if (st.has("delayTimeout")) store.delayTimeoutSec = st.optInt("delayTimeout", 8)
        store.applyDelaySettings()
    }
    return count
}

/**
 * Check the public GitHub releases of dukangalex/AngelaClash.
 * Returns (latestTag, htmlUrl) or throws with a human message.
 * User-triggered only; no telemetry, no account.
 */
fun checkLatestRelease(): Pair<String, String> {
    val conn = URL("https://api.github.com/repos/dukangalex/AngelaClash/releases/latest")
        .openConnection() as HttpURLConnection
    conn.connectTimeout = 10000
    conn.readTimeout = 15000
    conn.setRequestProperty("Accept", "application/vnd.github+json")
    conn.setRequestProperty("User-Agent", "AngelaClash-concept")
    try {
        val code = conn.responseCode
        if (code !in 200..299) throw FetchException("检查更新失败：GitHub 返回 $code")
        val body = conn.inputStream.bufferedReader().use { it.readText() }
        val o = JSONObject(body)
        return o.optString("tag_name", "未知") to o.optString("html_url", "")
    } catch (e: FetchException) {
        throw e
    } catch (e: Exception) {
        throw FetchException("检查更新失败：网络不通，请稍后重试")
    } finally {
        conn.disconnect()
    }
}
