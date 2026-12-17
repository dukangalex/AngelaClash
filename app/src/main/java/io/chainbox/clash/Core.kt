package io.chainbox.clash

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * JNI wrapper over the Rust rule-matching module (angelaclash-core).
 * Switchable: when disabled or when loading fails with "unsupported:",
 * the host falls back to the Go engine for the whole rule set.
 */
object RuleMatch {
    @Volatile var available: Boolean = false
        private set

    @Volatile var loadError: String = ""
        private set

    init {
        available = runCatching {
            System.loadLibrary("angelaclash_rule_match")
            System.loadLibrary("acrm_jni")
            true
        }.getOrElse {
            loadError = "${it.javaClass.simpleName}: ${it.message}"
            android.util.Log.e("ACRM_SELFTEST", "load failed: $loadError")
            false
        }
    }

    private external fun nativeLoad(configJson: String): Long
    private external fun nativeLastError(): String
    private external fun nativeVersion(): String
    private external fun nativeMatch(handle: Long, queryJson: String): String
    private external fun nativeRuleCount(handle: Long): Int
    private external fun nativeFree(handle: Long)

    fun version(): String = if (available) runCatching { nativeVersion() }.getOrDefault("") else ""

    class Loaded(val handle: Long, val ruleCount: Int) {
        fun match(queryJson: String): Pair<Int, String> {
            val r = nativeMatch(handle, queryJson)
            val idx = r.substringBefore("|").toIntOrNull() ?: -2
            return idx to r.substringAfter("|", "")
        }
        fun close() = nativeFree(handle)
    }

    /** Returns null on failure; error text via [lastError]. */
    fun load(configJson: String): Loaded? {
        if (!available) return null
        val h = nativeLoad(configJson)
        if (h == 0L) return null
        return Loaded(h, nativeRuleCount(h))
    }

    fun lastError(): String = if (available) runCatching { nativeLastError() }.getOrDefault("") else loadError
}

data class SelfTestResult(
    val ok: Boolean,
    val total: Int,
    val mismatches: Int,
    val loadMs: Long,
    val runMs: Long,
    val message: String,
)

/**
 * In-app differential self-test: golden corpus (mihomo engine output)
 * vs the Rust module, through the real JNI path.
 */
fun runRuleMatchSelfTest(context: Context): SelfTestResult {
    if (!RuleMatch.available) {
        return SelfTestResult(false, 0, 0, 0, 0, "原生库不可用：${RuleMatch.lastError()}")
    }
    val dataDir = File(context.filesDir, "geodata").apply { mkdirs() }
    for (name in listOf("GeoSite.dat", "GeoIP.dat")) {
        val out = File(dataDir, name)
        if (!out.exists() || out.length() == 0L) {
            context.assets.open(name).use { input ->
                out.outputStream().use { input.copyTo(it) }
            }
        }
    }
    val golden = JSONObject(
        context.assets.open("selftest-golden.json").bufferedReader().use { it.readText() }
    )
    val config = JSONObject().apply {
        put("rules", golden.getJSONArray("rules"))
        put("dataDir", dataDir.absolutePath)
    }
    val t0 = System.nanoTime()
    val loaded = RuleMatch.load(config.toString())
        ?: return SelfTestResult(false, 0, 0, 0, 0, "加载失败：${RuleMatch.lastError()}")
    val loadMs = (System.nanoTime() - t0) / 1_000_000

    val queries = golden.getJSONArray("queries")
    val expected = golden.getJSONArray("expected")
    var mismatches = 0
    val t1 = System.nanoTime()
    for (i in 0 until queries.length()) {
        val q = queries.getJSONObject(i)
        val queryJson = JSONObject().apply {
            put("host", q.optString("host"))
            put("dstIp", q.optString("dstIP"))
            put("srcIp", q.optString("srcIP"))
            put("dstPort", q.optInt("dstPort"))
            put("srcPort", q.optInt("srcPort"))
            put("process", q.optString("process"))
            put("processPath", q.optString("processPath"))
            put("udp", q.optString("network") == "udp")
        }.toString()
        val (idx, _) = loaded.match(queryJson)
        if (idx != expected.getInt(i)) mismatches++
    }
    val runMs = (System.nanoTime() - t1) / 1_000_000
    loaded.close()
    return SelfTestResult(
        ok = mismatches == 0,
        total = queries.length(),
        mismatches = mismatches,
        loadMs = loadMs,
        runMs = runMs,
        message = if (mismatches == 0) "差分 ${queries.length()} 条查询，0 不一致"
                  else "差分 ${queries.length()} 条查询，$mismatches 条不一致",
    )
}

/**
 * TUN side. Dual-stack: v4+v6 addresses, default routes and DNS are
 * handed to the system; the Go core (JNI c-shared, next stage) takes
 * the fd. Fail-closed: if the core cannot start, the TUN is not kept
 * open as a black hole and the UI says so plainly.
 */
class ClashVpnService : VpnService() {
    private var tun: ParcelFileDescriptor? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopTun()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        // Foreground immediately: declared specialUse FGS, and Android
        // rejects background startService / kills non-foreground VPN
        // services when the screen locks.
        runCatching {
            val nm = getSystemService(android.app.NotificationManager::class.java)
            nm.createNotificationChannel(
                android.app.NotificationChannel(
                    "vpn", "VPN 连接",
                    android.app.NotificationManager.IMPORTANCE_LOW,
                )
            )
            val notif = android.app.Notification.Builder(this, "vpn")
                .setContentTitle("AngelaClash 已连接")
                .setContentText("流量经代理出口，国内直连")
                .setSmallIcon(android.R.drawable.ic_lock_lock)
                .build()
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                startForeground(
                    1, notif,
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                startForeground(1, notif)
            }
        }
        Thread {
            val started = startTun()
            CoreState.setConnected(started, if (started) "" else CoreState.lastError)
            if (!started) stopSelf()
        }.start()
        return START_STICKY
    }

    private fun startTun(): Boolean {
        return try {
            val store0 = Store(this)
            val builder = Builder()
                .setSession("AngelaClash")
                .setMtu(9000)
                .setBlocking(false)
                .addAddress("172.19.0.1", 30)
                .addRoute("0.0.0.0", 0)
                .addDnsServer("172.19.0.2")
            if (store0.ipv6Enabled) {
                builder.addAddress("fdfe:dcba:9876::1", 126)
                    .addRoute("::", 0)
                    .addDnsServer("fdfe:dcba:9876::2")
            }
            // Per-app proxying (settings page): all / only listed / except
            // listed. Own package always excluded to avoid a loop.
            when (store0.perAppMode) {
                "only" -> {
                    val allowed = store0.perAppList - packageName
                    if (allowed.isEmpty()) {
                        CoreState.lastError = "分应用代理已设为「仅选中应用」但还没选应用，先到设置里选"
                        return false
                    }
                    allowed.forEach { pkg ->
                        runCatching { builder.addAllowedApplication(pkg) }
                    }
                }
                "except" -> {
                    builder.addDisallowedApplication(packageName)
                    store0.perAppList.forEach { pkg ->
                        if (pkg != packageName)
                            runCatching { builder.addDisallowedApplication(pkg) }
                    }
                }
                else -> builder.addDisallowedApplication(packageName)
            }
            tun = builder.establish()
            if (tun == null) {
                CoreState.lastError = "系统拒绝建立 TUN"
                return false
            }
            if (!GoCore.available) {
                CoreState.lastError = "内核加载失败：${GoCore.loadError}"
                stopTun()
                return false
            }
            // Build the runtime config from local conversion output.
            // Subscription originals stay on device; nothing is logged.
            val store = Store(this)
            val subs = store.loadSubscriptions()
            val nodes = subs.flatMap { it.nodes }
            if (nodes.isEmpty()) {
                CoreState.lastError = "还没有订阅节点，先到订阅页导入"
                stopTun()
                return false
            }
            val home = File(filesDir, "core").apply { mkdirs() }
            for (name in listOf("GeoSite.dat", "GeoIP.dat")) {
                val out = File(home, name)
                if (!out.exists() || out.length() == 0L) {
                    assets.open(name).use { input ->
                        out.outputStream().use { input.copyTo(it) }
                    }
                }
            }
            val config = File(home, "config.yaml")
            config.writeText(
                generateConfig(
                    nodes, store.selectedNode, store.mode,
                    subs.flatMap { it.providers }, store.convertOptions(),
                )
            )
            val ok = GoCore.start(config.absolutePath, home.absolutePath, tun!!.fd)
            if (!ok) {
                CoreState.lastError = "内核启动失败：${GoCore.lastError()}"
                stopTun()
            }
            ok
        } catch (e: Exception) {
            CoreState.lastError = "TUN 建立失败：${e.javaClass.simpleName}"
            stopTun()
            false
        }
    }

    private fun stopTun() {
        GoCore.stop()
        runCatching { tun?.close() }
        tun = null
    }

    override fun onRevoke() {
        stopTun()
        CoreState.setConnected(false, "")
        stopSelf()
    }

    override fun onDestroy() {
        stopTun()
        CoreState.setConnected(false, CoreState.lastError)
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "io.chainbox.clash.STOP"
    }
}

/**
 * Go mihomo core via JNI c-shared (core-go/libclash_core.so,
 * mihomo v1.19.35). Contract: core-go/README.md. Start blocks until
 * listeners are up — call from a worker thread. The core dups the
 * TUN fd; the service keeps ownership of its ParcelFileDescriptor.
 */
object GoCore {
    @Volatile var available: Boolean = false
        private set

    @Volatile var loadError: String = ""
        private set

    init {
        available = runCatching {
            System.loadLibrary("clash_core")
            System.loadLibrary("acrm_jni")
            true
        }.getOrElse {
            loadError = "${it.javaClass.simpleName}: ${it.message}"
            android.util.Log.e("ACRM_SELFTEST", "core load failed: $loadError")
            false
        }
    }

    private external fun nativeVersion(): String
    private external fun nativeStart(configPath: String, homeDir: String, tunFd: Int): Int
    private external fun nativeStop(): Int
    private external fun nativeIsRunning(): Boolean
    private external fun nativeLastError(): String
    private external fun nativeDelayTest(name: String, url: String, timeoutMs: Int): Int
    private external fun nativeTraffic(): LongArray?

    fun version(): String = if (available) runCatching { nativeVersion() }.getOrDefault("") else ""

    fun isRunning(): Boolean = available && runCatching { nativeIsRunning() }.getOrDefault(false)

    fun lastError(): String =
        if (available) runCatching { nativeLastError() }.getOrDefault("") else loadError

    /** Blocking. Returns true when the core is up. */
    fun start(configPath: String, homeDir: String, tunFd: Int): Boolean {
        if (!available) return false
        return runCatching { nativeStart(configPath, homeDir, tunFd) == 0 }
            .getOrElse {
                loadError = "${it.javaClass.simpleName}: ${it.message}"
                false
            }
    }

    fun stop() {
        if (available) runCatching { nativeStop() }
    }

    /** Real through-proxy delay in ms, -1 failure, -2 core not running. */
    fun delay(proxyName: String, testUrl: String, timeoutMs: Int): Long {
        if (!available || !isRunning()) return -2
        return runCatching { nativeDelayTest(proxyName, testUrl, timeoutMs).toLong() }
            .getOrDefault(-1)
    }

    /** Real per-second (up, down) bytes/s from the kernel, null if not running. */
    fun traffic(): Pair<Long, Long>? {
        if (!available || !isRunning()) return null
        val a = runCatching { nativeTraffic() }.getOrNull() ?: return null
        if (a.size < 2) return null
        return a[0] to a[1]
    }
}

object CoreState {
    @Volatile var connected: Boolean = false
        private set
    @Volatile var lastError: String = ""
    private val listeners = mutableListOf<(Boolean, String) -> Unit>()

    fun setConnected(v: Boolean, error: String) {
        connected = v
        lastError = error
        synchronized(listeners) { listeners.toList() }.forEach { it(v, error) }
    }

    fun addListener(l: (Boolean, String) -> Unit) {
        synchronized(listeners) { listeners += l }
    }

    fun removeListener(l: (Boolean, String) -> Unit) {
        synchronized(listeners) { listeners -= l }
    }
}
