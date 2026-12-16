package io.chainbox.clash

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Automation hooks for device verification (no user data involved).
        if (intent?.getBooleanExtra("selftest", false) == true) {
            Thread {
                val r = runCatching { runRuleMatchSelfTest(this) }
                android.util.Log.i(
                    "ACRM_SELFTEST",
                    r.fold(
                        { "ok=${it.ok} total=${it.total} mismatches=${it.mismatches} loadMs=${it.loadMs} runMs=${it.runMs} msg=${it.message}" },
                        { "error=${it.javaClass.simpleName}:${it.message}" },
                    ),
                )
            }.start()
        }

        // Core end-to-end hook: start kernel in mixed-port mode (no TUN),
        // delay-test the default group, log result. Device verification only.
        if (intent?.getBooleanExtra("coretest", false) == true) {
            Thread {
                val r = runCatching {
                    val store = Store(this)
                    val subs = store.loadSubscriptions()
                    val nodes = subs.flatMap { it.nodes }
                    val home = java.io.File(filesDir, "core").apply { mkdirs() }
                    for (name in listOf("GeoSite.dat", "GeoIP.dat")) {
                        val out = java.io.File(home, name)
                        if (!out.exists() || out.length() == 0L) {
                            assets.open(name).use { i -> out.outputStream().use { i.copyTo(it) } }
                        }
                    }
                    val cfg = java.io.File(home, "config.yaml")
                    cfg.writeText(
                        "mixed-port: 17890\n" + generateConfig(
                            nodes, store.selectedNode, store.mode,
                            subs.flatMap { it.providers }, store.chainEnabled,
                        )
                    )
                    val ok = GoCore.start(cfg.absolutePath, home.absolutePath, -1)
                    val delay = if (ok) GoCore.delay(
                        "默认代理", "https://www.gstatic.com/generate_204", 8000
                    ) else -1
                    "coreOk=$ok running=${GoCore.isRunning()} delayMs=$delay " +
                        "version=${GoCore.version()} err=${GoCore.lastError()}"
                }
                android.util.Log.i(
                    "ACRM_CORETEST",
                    r.fold({ it }, { "error=${it.javaClass.simpleName}:${it.message}" }),
                )
            }.start()
        }
        if (intent?.getBooleanExtra("corestop", false) == true) {
            Thread { GoCore.stop() }.start()
        }
        val startTab = intent?.getStringExtra("tab")
        setContent { App(startTab) }
    }
}

private enum class Tab(val label: String) {
    HOME("首页"), PROXY("代理"), SUBS("订阅"), SETTINGS("设置")
}

@Composable
private fun App(startTab: String? = null) {
    val context = LocalContext.current
    val store = remember { Store(context) }
    var theme by remember {
        mutableStateOf(ZodiacThemes.firstOrNull { it.key == store.themeKey } ?: DefaultTheme)
    }
    var tab by remember {
        mutableStateOf(Tab.entries.firstOrNull { it.name.equals(startTab, true) } ?: Tab.HOME)
    }
    var showThemes by remember { mutableStateOf(false) }
    var showLogs by remember { mutableStateOf(false) }
    var subs by remember { mutableStateOf(store.loadSubscriptions()) }
    var mode by remember { mutableStateOf(store.mode) }
    var selectedNode by remember {
        // A stored selection may point at an info entry from an older
        // build; fall back to the first real node.
        val all = subs.flatMap { it.nodes }
        val valid = store.selectedNode.takeIf { sel -> all.any { it.name == sel } }
            ?: all.firstOrNull()?.name ?: ""
        if (valid != store.selectedNode) store.selectedNode = valid
        mutableStateOf(valid)
    }
    var connected by remember { mutableStateOf(CoreState.connected) }
    var coreError by remember { mutableStateOf("") }

    DisposableEffect(Unit) {
        val listener: (Boolean, String) -> Unit = { v, e -> connected = v; coreError = e }
        CoreState.addListener(listener)
        onDispose { CoreState.removeListener(listener) }
    }

    val vpnLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            context.startService(Intent(context, ClashVpnService::class.java))
        } else {
            coreError = "未获得 VPN 授权"
        }
    }

    CompositionLocalProvider(LocalTheme provides theme) {
        val t = theme
        Box(
            Modifier.fillMaxSize().background(
                Brush.radialGradient(
                    colors = listOf(t.bg2, t.bg, t.bg0),
                    center = Offset(900f, -100f), radius = 1400f,
                )
            )
        ) {
            Column(Modifier.fillMaxSize().padding(bottom = 96.dp)) {
                when {
                    showLogs -> LogsScreen(
                        connected = connected,
                        coreError = coreError,
                        mode = mode,
                        selectedNode = selectedNode,
                        nodeCount = subs.sumOf { it.nodes.size },
                        onBack = { showLogs = false },
                    )
                    showThemes -> ThemesScreen(
                        current = theme,
                        onPick = { picked ->
                            theme = picked; store.themeKey = picked.key
                        },
                        onBack = { showThemes = false },
                    )
                    tab == Tab.HOME -> HomeScreen(
                        connected = connected,
                        coreError = coreError,
                        mode = mode,
                        selectedNode = selectedNode,
                        nodeCount = subs.sumOf { it.nodes.size },
                        onMode = { mode = it; store.mode = it },
                        onToggle = {
                            if (connected) {
                                context.startService(
                                    Intent(context, ClashVpnService::class.java)
                                        .setAction(ClashVpnService.ACTION_STOP)
                                )
                            } else {
                                val prep = VpnService.prepare(context)
                                if (prep != null) vpnLauncher.launch(prep)
                                else context.startService(Intent(context, ClashVpnService::class.java))
                            }
                        },
                        onGoSubs = { tab = Tab.SUBS },
                        onOpenLogs = { showLogs = true },
                    )
                    tab == Tab.PROXY -> ProxyScreen(
                        subs = subs,
                        selectedNode = selectedNode,
                        onSelect = { selectedNode = it; store.selectedNode = it },
                        onGoSubs = { tab = Tab.SUBS },
                    )
                    tab == Tab.SUBS -> SubsScreen(
                        subs = subs,
                        onImported = { sub ->
                            store.saveSubscription(sub)
                            subs = store.loadSubscriptions()
                            if ((selectedNode.isBlank() ||
                                    subs.flatMap { it.nodes }.none { it.name == selectedNode }) &&
                                sub.nodes.isNotEmpty()) {
                                selectedNode = sub.nodes.first().name
                                store.selectedNode = selectedNode
                            }
                            AppLog.info("导入完成：${sub.nodes.size} 个节点")
                            tab = Tab.PROXY // 导入成功后跳转代理页
                        },
                        onSave = { sub ->
                            store.saveSubscription(sub)
                            subs = store.loadSubscriptions()
                        },
                        onDelete = { sub ->
                            store.deleteSubscription(sub.id)
                            subs = store.loadSubscriptions()
                            AppLog.info("已删除订阅：${sub.name}")
                        },
                    )
                    tab == Tab.SETTINGS -> SettingsScreen(
                        store = store,
                        theme = theme,
                        onOpenThemes = { showThemes = true },
                        onOpenLogs = { showLogs = true },
                    )
                }
            }
            BottomBar(
                tab = tab,
                onTab = { tab = it; showThemes = false; showLogs = false },
                modifier = Modifier.align(Alignment.BottomCenter)
                    .padding(horizontal = 18.dp, vertical = 18.dp),
            )
        }
    }
}

@Composable
private fun BottomBar(tab: Tab, onTab: (Tab) -> Unit, modifier: Modifier = Modifier) {
    val t = LocalTheme.current
    Row(
        modifier.fillMaxWidth()
            .shadow(24.dp, RoundedCornerShape(28.dp))
            .clip(RoundedCornerShape(28.dp))
            .background(t.glass)
            .padding(8.dp),
        horizontalArrangement = Arrangement.SpaceAround,
    ) {
        Tab.entries.forEach { item ->
            val sel = item == tab
            Column(
                Modifier.clip(RoundedCornerShape(20.dp))
                    .background(if (sel) t.accentSoft else Color.Transparent)
                    .clickable { onTab(item) }
                    .padding(horizontal = 22.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                TabIcon(item, if (sel) t.accent else t.dim)
                Spacer(Modifier.height(3.dp))
                Text(item.label, fontSize = 12.sp,
                    color = if (sel) t.accent else t.dim,
                    fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal)
            }
        }
    }
}

@Composable
private fun TabIcon(tab: Tab, color: Color) {
    Canvas(Modifier.size(24.dp)) {
        val w = size.width; val h = size.height
        when (tab) {
            Tab.HOME -> {
                val p = Path().apply {
                    moveTo(w * 0.15f, h * 0.85f)
                    cubicTo(w * 0.45f, h * 0.8f, w * 0.45f, h * 0.4f, w * 0.85f, h * 0.18f)
                }
                drawPath(p, color, style = Stroke(2.2.dp.toPx(), cap = StrokeCap.Round))
                drawCircle(color, 3.dp.toPx(), Offset(w * 0.15f, h * 0.85f))
                drawCircle(color, 3.6.dp.toPx(), Offset(w * 0.85f, h * 0.18f))
            }
            Tab.PROXY -> {
                drawCircle(color, 3.dp.toPx(), Offset(w * 0.25f, h * 0.75f), style = Stroke(2.dp.toPx()))
                drawCircle(color, 3.dp.toPx(), Offset(w * 0.75f, h * 0.25f), style = Stroke(2.dp.toPx()))
                drawCircle(color, 3.dp.toPx(), Offset(w * 0.75f, h * 0.75f), style = Stroke(2.dp.toPx()))
                drawLine(color, Offset(w * 0.32f, h * 0.68f), Offset(w * 0.68f, h * 0.32f), 2.dp.toPx())
                drawLine(color, Offset(w * 0.32f, h * 0.75f), Offset(w * 0.68f, h * 0.75f), 2.dp.toPx())
            }
            Tab.SUBS -> {
                drawRoundRect(color, Offset(w * 0.22f, h * 0.12f),
                    androidx.compose.ui.geometry.Size(w * 0.56f, h * 0.76f),
                    androidx.compose.ui.geometry.CornerRadius(3.dp.toPx()),
                    style = Stroke(2.dp.toPx()))
                drawLine(color, Offset(w * 0.36f, h * 0.38f), Offset(w * 0.64f, h * 0.38f), 2.dp.toPx())
                drawLine(color, Offset(w * 0.36f, h * 0.56f), Offset(w * 0.64f, h * 0.56f), 2.dp.toPx())
            }
            Tab.SETTINGS -> {
                drawCircle(color, 3.4.dp.toPx(), center, style = Stroke(2.dp.toPx()))
                for (i in 0 until 8) {
                    val a = i * PI / 4
                    drawLine(
                        color,
                        Offset(center.x + (cos(a) * w * 0.30f).toFloat(),
                               center.y + (sin(a) * h * 0.30f).toFloat()),
                        Offset(center.x + (cos(a) * w * 0.42f).toFloat(),
                               center.y + (sin(a) * h * 0.42f).toFloat()),
                        2.2.dp.toPx(), StrokeCap.Round,
                    )
                }
            }
        }
    }
}

@Composable
private fun Header(title: String, sub: String, badge: String? = null) {
    val t = LocalTheme.current
    Row(
        Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 56.dp, bottom = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 34.sp, fontWeight = FontWeight.ExtraBold, color = t.text)
            Spacer(Modifier.height(4.dp))
            Text(sub, fontSize = 14.sp, color = t.dim)
        }
        if (badge != null) {
            Box(
                Modifier.clip(RoundedCornerShape(50)).background(t.accentSoft)
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Text(badge, fontSize = 13.sp, color = t.accent, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun FloatingCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val t = LocalTheme.current
    Column(
        modifier.shadow(18.dp, RoundedCornerShape(28.dp))
            .clip(RoundedCornerShape(28.dp))
            .background(t.surface)
            .padding(20.dp),
        content = content,
    )
}

@Composable
private fun HomeScreen(
    connected: Boolean,
    coreError: String,
    mode: String,
    selectedNode: String,
    nodeCount: Int,
    onMode: (String) -> Unit,
    onToggle: () -> Unit,
    onGoSubs: () -> Unit,
    onOpenLogs: () -> Unit = {},
) {
    val t = LocalTheme.current
    val dest = remember(selectedNode) {
        when {
            selectedNode.contains("东京") || selectedNode.contains("日本") -> "东京"
            selectedNode.contains("香港") -> "香港"
            selectedNode.contains("新加坡") -> "新加坡"
            selectedNode.contains("洛杉矶") || selectedNode.contains("美国") -> "洛杉矶"
            selectedNode.contains("台北") || selectedNode.contains("台湾") -> "台北"
            selectedNode.contains("首尔") || selectedNode.contains("韩国") -> "首尔"
            selectedNode.contains("法兰克福") || selectedNode.contains("德国") -> "法兰克福"
            selectedNode.contains("伦敦") || selectedNode.contains("英国") -> "伦敦"
            // Unknown region: never splice the raw node name into the title.
            else -> "远方"
        }
    }
    Column(Modifier.fillMaxSize()) {
        Header(
            title = "今晚去$dest",
            sub = when {
                connected -> "航线已接通"
                nodeCount == 0 -> "先导入订阅，其余交给它"
                else -> "航线待命 · $nodeCount 个节点"
            },
            badge = if (connected) "● 已连接" else "○ 未连接",
        )
        RouteMap(connected = connected, destLabel = selectedNode.ifBlank { "尚未选择节点" })
        Spacer(Modifier.height(6.dp))
        FloatingCard(Modifier.padding(horizontal = 18.dp).fillMaxWidth()) {
            Text(
                if (nodeCount == 0) "还没有订阅。导入一次，节点会自动整理好。"
                else "国内直连，国外走代理。当前节点：${selectedNode.ifBlank { "自动优选" }}",
                fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = t.text,
            )
            Spacer(Modifier.height(4.dp))
            Text("全程加密，出口说了算。断线时先停流量，不裸奔。",
                fontSize = 13.sp, color = t.dim)
            if (coreError.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(coreError, fontSize = 13.sp, color = t.accent)
            }
            Spacer(Modifier.height(16.dp))
            Box(
                Modifier.fillMaxWidth().height(58.dp)
                    .shadow(14.dp, RoundedCornerShape(20.dp))
                    .clip(RoundedCornerShape(20.dp))
                    .background(Brush.linearGradient(listOf(t.accent, t.accent2)))
                    .clickable { if (nodeCount == 0) onGoSubs() else onToggle() },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    when {
                        nodeCount == 0 -> "导入订阅"
                        connected -> "断开连接"
                        else -> "连接"
                    },
                    fontSize = 17.sp, fontWeight = FontWeight.Bold, color = t.onAccent,
                )
            }
            Spacer(Modifier.height(14.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .background(t.surface2).padding(4.dp)
            ) {
                listOf("rule" to "规则", "global" to "全局", "direct" to "直连").forEach { (k, label) ->
                    val sel = mode == k
                    Box(
                        Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                            .background(if (sel) t.text else Color.Transparent)
                            .clickable { onMode(k) }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(label, fontSize = 14.sp,
                            color = if (sel) t.bg0 else t.dim,
                            fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal)
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                // Honest placeholders until the Go core reports real numbers.
                MiniStat("未测", "当前延迟", Modifier.weight(1f))
                MiniStat("—", "下载速度", Modifier.weight(1f))
                MiniStat("—", "上传速度", Modifier.weight(1f))
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "连接与日志 ›",
                fontSize = 14.sp, color = t.accent, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable { onOpenLogs() }.padding(vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun MiniStat(value: String, label: String, modifier: Modifier = Modifier) {
    val t = LocalTheme.current
    Column(
        modifier.clip(RoundedCornerShape(18.dp)).background(t.surface2).padding(14.dp)
    ) {
        Text(value, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = t.text)
        Spacer(Modifier.height(2.dp))
        Text(label, fontSize = 12.sp, color = t.dim)
    }
}

/** Dotted-map route visual: local -> entry -> exit. Narrative only. */
@Composable
private fun RouteMap(connected: Boolean, destLabel: String) {
    val t = LocalTheme.current
    Box(Modifier.fillMaxWidth().height(250.dp)) {
        Canvas(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            val w = size.width; val h = size.height
            // dotted landmass suggestion (east-asia centred blob field)
            val cols = 34; val rows = 17
            for (i in 0 until cols) for (j in 0 until rows) {
                val x = w * i / (cols - 1); val y = h * j / (rows - 1)
                val nx = i / (cols - 1f); val ny = j / (rows - 1f)
                val land = (nx - 0.42f) * (nx - 0.42f) / 0.16f +
                    (ny - 0.45f) * (ny - 0.45f) / 0.20f < 1f ||
                    (nx > 0.72f && ny < 0.35f && (nx - 0.82f) * (nx - 0.82f) + (ny - 0.2f) * (ny - 0.2f) < 0.02f)
                if (land) {
                    drawCircle(t.dim.copy(alpha = 0.35f), 2.2f, Offset(x, y))
                }
            }
            val local = Offset(w * 0.30f, h * 0.58f)
            val entry = Offset(w * 0.47f, h * 0.78f)
            val exit = Offset(w * 0.76f, h * 0.26f)
            val route = Path().apply {
                moveTo(local.x, local.y)
                quadraticBezierTo(w * 0.38f, h * 0.86f, entry.x, entry.y)
                quadraticBezierTo(w * 0.66f, h * 0.72f, exit.x, exit.y)
            }
            drawPath(
                route, t.accent.copy(alpha = if (connected) 0.95f else 0.55f),
                style = Stroke(
                    width = 3.dp.toPx(), cap = StrokeCap.Round,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(1f, 14f)),
                ),
            )
            drawCircle(t.text, 5.dp.toPx(), local, style = Stroke(2.4.dp.toPx()))
            drawCircle(t.accent, 6.dp.toPx(), entry, style = Stroke(2.6.dp.toPx()))
            drawCircle(t.accent.copy(alpha = 0.25f), 14.dp.toPx(), exit)
            drawCircle(t.accent, 7.dp.toPx(), exit)
            drawCircle(t.bg0, 3.dp.toPx(), exit)
        }
        PinLabel("本地", Modifier.align(Alignment.TopStart).padding(start = 52.dp, top = 128.dp))
        PinLabel("入口", Modifier.align(Alignment.TopStart).padding(start = 150.dp, top = 200.dp))
        PinLabel(destLabel, Modifier.align(Alignment.TopEnd).padding(end = 36.dp, top = 36.dp))
    }
}

@Composable
private fun PinLabel(text: String, modifier: Modifier = Modifier) {
    val t = LocalTheme.current
    Box(
        modifier.shadow(8.dp, RoundedCornerShape(50)).clip(RoundedCornerShape(50))
            .background(t.glass).padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(text, fontSize = 12.sp, color = t.text, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ProxyScreen(
    subs: List<Subscription>,
    selectedNode: String,
    onSelect: (String) -> Unit,
    onGoSubs: () -> Unit,
) {
    val t = LocalTheme.current
    val nodes = subs.flatMap { it.nodes }
    val scope = rememberCoroutineScope()
    // Delay state per node name: null = 未测 (never fabricated).
    var delays by remember { mutableStateOf<Map<String, Long?>>(emptyMap()) }
    var testing by remember { mutableStateOf<Set<String>>(emptySet()) }
    fun testNodes(targets: List<ProxyNode>) {
        if (targets.isEmpty()) return
        testing = testing + targets.map { it.name }
        scope.launch {
            // Real measurement: core delay when integrated (see contract in
            // Data.kt), otherwise a local TCP connect to server:port.
            val results = withContext(Dispatchers.IO) {
                coroutineScope {
                    targets.map { node ->
                        async {
                            node.name to (coreDelayOrNull(node.name)
                                ?: measureTcpDelay(node))
                        }
                    }.awaitAll()
                }
            }
            delays = delays + results.toMap()
            testing = testing - targets.map { it.name }.toSet()
            val ok = results.count { it.second != null }
            AppLog.info("测速完成：$ok/${results.size} 个节点可达（TCP 连接计时）")
        }
    }
    Column(Modifier.fillMaxSize()) {
        Header("代理", "点一个节点，立即改道", badge = if (nodes.isEmpty()) null else "${nodes.size} 个节点")
        if (nodes.isEmpty()) {
            FloatingCard(Modifier.padding(horizontal = 18.dp).fillMaxWidth()) {
                Text("还没有节点", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = t.text)
                Spacer(Modifier.height(6.dp))
                Text("导入订阅后，节点会出现在这里，按地区自动分组。",
                    fontSize = 14.sp, color = t.dim)
                Spacer(Modifier.height(14.dp))
                Box(
                    Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(18.dp))
                        .background(Brush.linearGradient(listOf(t.accent, t.accent2)))
                        .clickable { onGoSubs() },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("去导入订阅", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = t.onAccent)
                }
            }
            return@Column
        }
        val groups = remember(nodes) { groupNodes(nodes) }
        LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(bottom = 20.dp),
        ) {
            item {
                FloatingCard(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("默认代理", fontSize = 17.sp,
                                fontWeight = FontWeight.Bold, color = t.text)
                            Text("平时走这条 · 当前：${selectedNode.ifBlank { "自动优选" }}",
                                fontSize = 13.sp, color = t.dim)
                        }
                        Box(
                            Modifier.clip(RoundedCornerShape(50)).background(t.accentSoft)
                                .clickable(enabled = testing.isEmpty()) { testNodes(nodes) }
                                .padding(horizontal = 16.dp, vertical = 9.dp)
                        ) {
                            Text(if (testing.isEmpty()) "全部测速" else "测速中…",
                                fontSize = 13.sp, color = t.accent,
                                fontWeight = FontWeight.Bold)
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (GoCore.available) "延迟为经代理实测"
                        else "内核未接通：延迟为本机到节点服务器的 TCP 连接计时，UDP 节点可能显示超时",
                        fontSize = 12.sp, color = t.dim,
                    )
                }
            }
            groups.forEach { (groupName, groupNodes) ->
                item {
                    FloatingCard(Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(groupName, fontSize = 17.sp,
                                fontWeight = FontWeight.Bold, color = t.text)
                            Spacer(Modifier.width(8.dp))
                            Text("地区组 · ${groupNodes.size} 个", fontSize = 12.sp, color = t.dim)
                        }
                        Spacer(Modifier.height(10.dp))
                        groupNodes.forEach { node ->
                            NodeRow(
                                node = node,
                                selected = node.name == selectedNode,
                                delayMs = delays[node.name],
                                tested = delays.containsKey(node.name),
                                testing = node.name in testing,
                                onClick = { onSelect(node.name) },
                                onTest = { testNodes(listOf(node)) },
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun groupNodes(nodes: List<ProxyNode>): List<Pair<String, List<ProxyNode>>> {
    val regions = listOf(
        "日本" to listOf("日本", "东京", "大阪", "JP", "Japan"),
        "香港" to listOf("香港", "HK", "Hong Kong"),
        "新加坡" to listOf("新加坡", "SG", "Singapore"),
        "美国" to listOf("美国", "洛杉矶", "西雅图", "US", "United States"),
        "台湾" to listOf("台湾", "台北", "TW", "Taiwan"),
        "韩国" to listOf("韩国", "首尔", "KR", "Korea"),
    )
    val grouped = mutableMapOf<String, MutableList<ProxyNode>>()
    val rest = mutableListOf<ProxyNode>()
    nodes.forEach { node ->
        val region = regions.firstOrNull { (_, keys) ->
            keys.any { node.name.contains(it, ignoreCase = true) }
        }?.first
        if (region != null) grouped.getOrPut(region) { mutableListOf() } += node
        else rest += node
    }
    val out = regions.mapNotNull { (name, _) -> grouped[name]?.let { name to it } }
    return if (rest.isEmpty()) out else out + ("其他" to rest)
}

@Composable
private fun NodeRow(
    node: ProxyNode,
    selected: Boolean,
    delayMs: Long? = null,
    tested: Boolean = false,
    testing: Boolean = false,
    onClick: () -> Unit,
    onTest: () -> Unit = {},
) {
    val t = LocalTheme.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(if (selected) t.selBg else Color.Transparent)
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(22.dp).clip(CircleShape)
                .background(if (selected) t.accent else t.surface2),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) Text("✓", fontSize = 12.sp, color = t.onAccent, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(node.name, fontSize = 15.sp, color = t.text,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
            Text(listOf(node.type.uppercase(), if (selected) "当前节点" else "手动选择")
                .filter { it.isNotBlank() }.joinToString(" · "),
                fontSize = 12.sp, color = t.dim)
        }
        // Delay badge: 未测 until a real measurement lands; tap to test one.
        Box(
            Modifier.clip(RoundedCornerShape(50)).background(t.surface2)
                .clickable(enabled = !testing) { onTest() }
                .padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            Text(
                when {
                    testing -> "测速中…"
                    !tested -> "未测"
                    delayMs != null -> "$delayMs ms"
                    else -> "超时"
                },
                fontSize = 12.sp,
                color = when {
                    delayMs != null && delayMs < 200 -> t.accent
                    tested && delayMs == null -> t.dim
                    else -> t.dim
                },
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun SubsScreen(
    subs: List<Subscription>,
    onImported: (Subscription) -> Unit,
    onSave: (Subscription) -> Unit,
    onDelete: (Subscription) -> Unit,
) {
    val t = LocalTheme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var manualInput by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var confirmDeleteId by remember { mutableStateOf<String?>(null) }
    var updatingId by remember { mutableStateOf<String?>(null) }

    fun importBody(body: String, name: String, url: String, info: FetchResult? = null) {
        val nodes = parseSubscription(body)
        if (nodes.isEmpty()) {
            message = "没解析出节点，请检查内容是否完整"
            AppLog.warn("导入失败：未解析出节点")
            return
        }
        onImported(
            Subscription(
                id = "sub-${System.currentTimeMillis()}",
                name = name,
                url = url,
                updatedAt = System.currentTimeMillis(),
                nodes = nodes,
                providers = parseRuleProviders(body),
                upload = info?.upload ?: 0,
                download = info?.download ?: 0,
                total = info?.total ?: 0,
                expire = info?.expire ?: 0,
            )
        )
    }

    fun importFromText(text: String, name: String) {
        // Long links often arrive wrapped with line breaks: join them.
        // Pasted subscription content keeps its internal newlines.
        val trimmed = if (text.trim().startsWith("http")) cleanPastedLink(text)
            else text.trim()
        if (trimmed.isBlank() || busy) return
        busy = true; message = "正在导入…"
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                        val r = fetchSubscriptionWithInfo(trimmed)
                        Triple(r.body, trimmed, r)
                    } else Triple(trimmed, "", null)
                }
            }
            busy = false
            result.onSuccess { (body, url, info) -> importBody(body, name, url, info) }
                .onFailure {
                    message = humanFetchError(it)
                    AppLog.error(humanFetchError(it))
                }
        }
    }

    fun updateSub(sub: Subscription) {
        if (sub.url.isBlank()) {
            message = "「${sub.name}」没有订阅链接（手动/文件导入），无法在线更新"
            return
        }
        if (updatingId != null) return
        updatingId = sub.id; message = "正在更新「${sub.name}」…"
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { fetchSubscriptionWithInfo(sub.url) }
            }
            updatingId = null
            result.onSuccess { r ->
                val nodes = parseSubscription(r.body)
                if (nodes.isEmpty()) {
                    message = "更新失败：新内容没解析出节点，已保留旧节点"
                    AppLog.warn("订阅更新未解析出节点，保留旧节点")
                } else {
                    onSave(
                        sub.copy(
                            nodes = nodes,
                            providers = parseRuleProviders(r.body),
                            updatedAt = System.currentTimeMillis(),
                            upload = r.upload, download = r.download,
                            total = r.total, expire = r.expire,
                        )
                    )
                    message = "「${sub.name}」已更新：${nodes.size} 个节点"
                    AppLog.info("订阅更新完成：${nodes.size} 个节点")
                }
            }.onFailure {
                message = humanFetchError(it) + "，已保留旧节点"
                AppLog.error(humanFetchError(it))
            }
        }
    }

    // Auto-update: on opening this page, refresh stale (>24h) opted-in subs.
    // (No background scheduler yet; the toggle is stored per subscription.)
    var autoChecked by remember { mutableStateOf(false) }
    LaunchedEffect(subs) {
        if (autoChecked) return@LaunchedEffect
        autoChecked = true
        val stale = subs.filter {
            it.autoUpdate && it.url.isNotBlank() &&
                System.currentTimeMillis() - it.updatedAt > 24 * 3600 * 1000L
        }
        stale.forEach { updateSub(it) }
    }

    // File import via SAF: no storage permission needed.
    val fileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true; message = "正在读取文件…"
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)
                        ?.bufferedReader()?.use { it.readText() }
                        ?: error("无法打开文件")
                }
            }
            busy = false
            result.onSuccess { importBody(it, "文件导入 ${subs.size + 1}", "") }
                .onFailure { message = "文件读取失败：无法打开所选文件，请换一个文件重试" }
        }
    }

    // QR scan via the ZXing intent protocol (Apache-2.0). This build does
    // not bundle a camera scanner: the manifest carries no CAMERA
    // permission and no scanner library is on the classpath, so scanning
    // is delegated to an installed scanner app; without one we say so
    // plainly instead of pretending. Bundling CameraX + a decoder needs
    // manifest/gradle changes outside this stage's file scope.
    val scanLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val contents = result.data?.getStringExtra("SCAN_RESULT")
        if (result.resultCode == Activity.RESULT_OK && !contents.isNullOrBlank()) {
            importFromText(contents, "扫码导入 ${subs.size + 1}")
        } else if (result.resultCode != Activity.RESULT_CANCELED) {
            message = "扫码未完成，可改用粘贴链接或文件导入"
        }
    }
    fun launchScan() {
        try {
            scanLauncher.launch(
                Intent("com.google.zxing.client.android.SCAN").apply {
                    putExtra("SCAN_MODE", "QR_CODE_MODE")
                }
            )
        } catch (e: ActivityNotFoundException) {
            message = "本机没有可用的扫码应用，本版未内置相机扫码；请改用粘贴链接、文件或手动添加"
            AppLog.warn("扫码不可用：无扫码应用")
        }
    }

    fun addManualNode() {
        val text = manualInput.trim()
        if (text.isBlank() || busy) return
        val nodes = parseSubscription(text)
        if (nodes.isEmpty()) {
            message = "没解析出节点：请粘贴分享链接、单节点 YAML、WireGuard .conf 或 MASQUE JSON"
            return
        }
        val existing = subs.firstOrNull { it.name == "手动节点" }
        if (existing != null) {
            manualInput = ""
            onImported(
                existing.copy(
                    nodes = existing.nodes + nodes,
                    updatedAt = System.currentTimeMillis(),
                )
            )
            AppLog.info("手动添加节点：${nodes.size} 个")
        } else {
            manualInput = ""
            onImported(
                Subscription(
                    id = "sub-manual-${System.currentTimeMillis()}",
                    name = "手动节点",
                    url = "",
                    updatedAt = System.currentTimeMillis(),
                    nodes = nodes,
                    autoUpdate = false,
                )
            )
        }
    }

    Column(Modifier.fillMaxSize()) {
        Header("订阅", "五种导入方式，任选其一")
        LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(bottom = 20.dp),
        ) {
            item {
                // Entry grid: always visible, including the empty state.
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        EntryButton("扫码导入", "二维码", Modifier.weight(1f)) { launchScan() }
                        EntryButton("从文件导入", "YAML / conf / JSON", Modifier.weight(1f)) {
                            fileLauncher.launch(arrayOf("*/*"))
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        EntryButton("订阅链接", "粘贴后点导入", Modifier.weight(1f)) {
                            message = "在下方粘贴订阅链接，再点「导入订阅」"
                        }
                        EntryButton("手动添加节点", "分享链接单节点", Modifier.weight(1f)) {
                            message = "在下方「手动添加节点」粘贴分享链接"
                        }
                    }
                }
            }
            item {
                FloatingCard(Modifier.fillMaxWidth()) {
                    Text("导入订阅", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = t.text)
                    Spacer(Modifier.height(6.dp))
                    Text("粘贴订阅链接，或直接粘贴订阅内容（Clash YAML、分享链接列表、WireGuard .conf、MASQUE JSON）。",
                        fontSize = 14.sp, color = t.dim)
                    Spacer(Modifier.height(14.dp))
                    Box(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                            .background(t.bg0).padding(horizontal = 16.dp, vertical = 14.dp)
                    ) {
                        if (input.isEmpty()) {
                            Text("粘贴订阅链接或内容…", fontSize = 14.sp, color = t.dim)
                        }
                        BasicTextField(
                            value = input,
                            onValueChange = { input = it },
                            textStyle = TextStyle(color = t.text, fontSize = 14.sp),
                            cursorBrush = SolidColor(t.accent),
                            modifier = Modifier.fillMaxWidth(),
                            maxLines = 8,
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    Box(
                        Modifier.fillMaxWidth().height(54.dp)
                            .shadow(12.dp, RoundedCornerShape(18.dp))
                            .clip(RoundedCornerShape(18.dp))
                            .background(Brush.linearGradient(listOf(t.accent, t.accent2)))
                            .clickable(enabled = !busy && input.isNotBlank()) {
                                val text = input; input = ""
                                importFromText(text, "订阅 ${subs.size + 1}")
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(if (busy) "导入中…" else "导入订阅",
                            fontSize = 16.sp, fontWeight = FontWeight.Bold, color = t.onAccent)
                    }
                }
            }
            item {
                FloatingCard(Modifier.fillMaxWidth()) {
                    Text("手动添加节点", fontSize = 18.sp,
                        fontWeight = FontWeight.Bold, color = t.text)
                    Spacer(Modifier.height(6.dp))
                    Text("粘贴一条分享链接（ss/vmess/vless/trojan/hysteria2），或单节点 YAML / WireGuard .conf / MASQUE JSON，加入「手动节点」组。",
                        fontSize = 14.sp, color = t.dim)
                    Spacer(Modifier.height(14.dp))
                    Box(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                            .background(t.bg0).padding(horizontal = 16.dp, vertical = 14.dp)
                    ) {
                        if (manualInput.isEmpty()) {
                            Text("粘贴分享链接…", fontSize = 14.sp, color = t.dim)
                        }
                        BasicTextField(
                            value = manualInput,
                            onValueChange = { manualInput = it },
                            textStyle = TextStyle(color = t.text, fontSize = 14.sp),
                            cursorBrush = SolidColor(t.accent),
                            modifier = Modifier.fillMaxWidth(),
                            maxLines = 8,
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    Box(
                        Modifier.fillMaxWidth().height(50.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(t.surface2)
                            .clickable(enabled = !busy && manualInput.isNotBlank()) {
                                addManualNode()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("添加节点", fontSize = 16.sp,
                            fontWeight = FontWeight.Bold, color = t.text)
                    }
                }
            }
            if (message.isNotBlank()) {
                item {
                    Text(message, fontSize = 13.sp, color = t.accent,
                        modifier = Modifier.padding(horizontal = 6.dp))
                }
            }
            if (subs.isEmpty()) {
                item {
                    FloatingCard(Modifier.fillMaxWidth()) {
                        Text("还没有订阅", fontSize = 17.sp,
                            fontWeight = FontWeight.Bold, color = t.text)
                        Spacer(Modifier.height(6.dp))
                        Text("用上面的任一入口导入：扫码、文件、链接、粘贴内容或手动添加单个节点。导入后会自动跳到代理页。",
                            fontSize = 14.sp, color = t.dim)
                    }
                }
            } else {
                item {
                    Text("我的订阅 · ${subs.size} 份", fontSize = 15.sp,
                        fontWeight = FontWeight.Bold, color = t.text,
                        modifier = Modifier.padding(start = 6.dp))
                }
                items(subs) { sub ->
                    FloatingCard(Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(sub.name, fontSize = 16.sp,
                                fontWeight = FontWeight.Bold, color = t.text)
                            Spacer(Modifier.weight(1f))
                            Box(
                                Modifier.clip(RoundedCornerShape(50)).background(t.accentSoft)
                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text("${sub.nodes.size} 个节点", fontSize = 12.sp,
                                    color = t.accent, fontWeight = FontWeight.Bold)
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
                                .format(Date(sub.updatedAt)) + " 更新" +
                                if (sub.providers.isNotEmpty())
                                    " · ${sub.providers.size} 个规则集" else "",
                            fontSize = 13.sp, color = t.dim,
                        )
                        if (sub.total > 0) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "剩余流量 ${formatBytes(sub.remaining)} / ${formatBytes(sub.total)}" +
                                    if (sub.expire > 0) " · " +
                                        SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
                                            .format(Date(sub.expire * 1000)) + " 到期"
                                    else "",
                                fontSize = 13.sp, color = t.dim,
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("自动更新", fontSize = 14.sp, color = t.text)
                                Text(
                                    if (sub.url.isBlank()) "无订阅链接，不自动更新"
                                    else "打开订阅页时刷新过期订阅",
                                    fontSize = 12.sp, color = t.dim,
                                )
                            }
                            Switch(
                                checked = sub.autoUpdate && sub.url.isNotBlank(),
                                onCheckedChange = { v ->
                                    onSave(sub.copy(autoUpdate = v))
                                },
                                enabled = sub.url.isNotBlank(),
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = t.onAccent,
                                    checkedTrackColor = t.accent,
                                    uncheckedThumbColor = t.dim,
                                    uncheckedTrackColor = t.surface2,
                                    uncheckedBorderColor = Color.Transparent,
                                ),
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Box(
                                Modifier.weight(1f).height(44.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(t.surface2)
                                    .clickable(enabled = updatingId == null) {
                                        updateSub(sub)
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    when {
                                        updatingId == sub.id -> "更新中…"
                                        sub.url.isBlank() -> "无链接可更新"
                                        else -> "立即更新"
                                    },
                                    fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                                    color = t.text,
                                )
                            }
                            Box(
                                Modifier.weight(1f).height(44.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(
                                        if (confirmDeleteId == sub.id) t.accent else t.surface2
                                    )
                                    .clickable {
                                        if (confirmDeleteId == sub.id) {
                                            confirmDeleteId = null
                                            onDelete(sub)
                                        } else {
                                            confirmDeleteId = sub.id
                                            message = "再点一次「确认删除」将删除「${sub.name}」"
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    if (confirmDeleteId == sub.id) "确认删除" else "删除",
                                    fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                                    color = if (confirmDeleteId == sub.id) t.onAccent else t.text,
                                )
                            }
                        }
                    }
                }
            }
            item {
                Text("订阅链接与原文只存在这台手机上，不上传、不共享；日志自动脱敏。",
                    fontSize = 13.sp, color = t.dim,
                    modifier = Modifier.padding(horizontal = 6.dp))
            }
        }
    }
}

@Composable
private fun EntryButton(
    title: String,
    sub: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val t = LocalTheme.current
    Column(
        modifier.shadow(14.dp, RoundedCornerShape(22.dp))
            .clip(RoundedCornerShape(22.dp))
            .background(t.surface)
            .clickable { onClick() }
            .padding(16.dp)
    ) {
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = t.text)
        Spacer(Modifier.height(3.dp))
        Text(sub, fontSize = 12.sp, color = t.dim)
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 ->
        String.format(Locale.US, "%.1f GB", bytes / 1073741824.0)
    bytes >= 1024L * 1024 ->
        String.format(Locale.US, "%.0f MB", bytes / 1048576.0)
    bytes >= 1024 -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}

@Composable
private fun SettingsScreen(
    store: Store,
    theme: ZodiacTheme,
    onOpenThemes: () -> Unit,
    onOpenLogs: () -> Unit = {},
) {
    val t = LocalTheme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var chain by remember { mutableStateOf(store.chainEnabled) }
    var ruleMatch by remember { mutableStateOf(store.ruleMatchEnabled) }
    var selfTest by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        Header("设置", "默认就是好用的，不改也行")
        LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(bottom = 20.dp),
        ) {
            item {
                SettingsGroup("通用") {
                    SettingRow("主题", "${theme.name} · ${theme.colorName}", onClick = onOpenThemes)
                    SettingRow("语言", "简体中文")
                }
            }
            item {
                SettingsGroup("代理") {
                    SwitchRow("链式代理", "入口转发、出口说了算，全程不绕路", chain) {
                        chain = it; store.chainEnabled = it
                    }
                    SwitchRow("规则匹配加速", "Rust 模块 · 加载失败自动回退 Go 引擎", ruleMatch) {
                        ruleMatch = it; store.ruleMatchEnabled = it
                    }
                }
            }
            item {
                SettingsGroup("内核") {
                    SettingRow("规则引擎", "Rust ${RuleMatch.version()}")
                    SettingRow("Go 核心", if (GoCore.available) "已就绪" else "下一阶段接入")
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                            .background(t.surface2)
                            .clickable(enabled = !testing) {
                                testing = true; selfTest = "自检中…"
                                scope.launch {
                                    val r = withContext(Dispatchers.IO) {
                                        runRuleMatchSelfTest(context)
                                    }
                                    testing = false
                                    selfTest = "${r.message} · 加载 ${r.loadMs} ms · 跑完 ${r.runMs} ms"
                                }
                            }
                            .padding(16.dp)
                    ) {
                        Text(if (testing) "差分自检中…" else "运行规则匹配差分自检",
                            fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = t.text)
                        Text(
                            selfTest.ifBlank { "金标准语料对 Rust 模块，逐条比对" },
                            fontSize = 13.sp, color = t.dim,
                        )
                    }
                }
            }
            item {
                SettingsGroup("隐私与关于") {
                    SettingRow("连接与日志", "本地保存，自动脱敏", onClick = onOpenLogs)
                    SettingRow("遥测", "无")
                    SettingRow("版本", "0.1.0 概念车 · GPL-3.0")
                }
            }
        }
    }
}

@Composable
private fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    val t = LocalTheme.current
    Column {
        Text(title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = t.dim,
            modifier = Modifier.padding(start = 6.dp, bottom = 8.dp))
        FloatingCard(Modifier.fillMaxWidth()) { content() }
    }
}

@Composable
private fun SettingRow(label: String, value: String, onClick: (() -> Unit)? = null) {
    val t = LocalTheme.current
    Row(
        Modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 15.sp, color = t.text, modifier = Modifier.weight(1f))
        Text(value, fontSize = 14.sp, color = t.dim)
        if (onClick != null) Text("  ›", fontSize = 16.sp, color = t.dim)
    }
}

@Composable
private fun SwitchRow(label: String, desc: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val t = LocalTheme.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 15.sp, color = t.text)
            Text(desc, fontSize = 12.sp, color = t.dim)
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = t.onAccent,
                checkedTrackColor = t.accent,
                uncheckedThumbColor = t.dim,
                uncheckedTrackColor = t.surface2,
                uncheckedBorderColor = Color.Transparent,
            ),
        )
    }
}

@Composable
private fun LogsScreen(
    connected: Boolean,
    coreError: String,
    mode: String,
    selectedNode: String,
    nodeCount: Int,
    onBack: () -> Unit,
) {
    val t = LocalTheme.current
    var entries by remember { mutableStateOf(AppLog.snapshot()) }
    var redactCheck by remember { mutableStateOf("") }
    DisposableEffect(Unit) {
        val listener: () -> Unit = { entries = AppLog.snapshot() }
        AppLog.addListener(listener)
        onDispose { AppLog.removeListener(listener) }
    }
    val modeLabel = when (mode) {
        "global" -> "全局"; "direct" -> "直连"; else -> "规则"
    }
    val oneLiner = when {
        connected -> "已连接 · $modeLabel 模式 · 当前节点 ${selectedNode.ifBlank { "自动优选" }}"
        coreError.isNotBlank() -> "未连接 · $coreError"
        nodeCount == 0 -> "未连接 · 还没有订阅，先导入节点"
        else -> "未连接 · $nodeCount 个节点待命 · $modeLabel 模式" +
            if (GoCore.available) "" else " · 内核通路未就绪"
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 56.dp, bottom = 10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Column(Modifier.weight(1f)) {
                Text("连接与日志", fontSize = 34.sp,
                    fontWeight = FontWeight.ExtraBold, color = t.text)
                Spacer(Modifier.height(4.dp))
                Text(oneLiner, fontSize = 14.sp, color = t.dim)
            }
            Box(
                Modifier.clip(RoundedCornerShape(50)).background(t.accentSoft)
                    .clickable { onBack() }
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Text("返回", fontSize = 14.sp, color = t.accent, fontWeight = FontWeight.Bold)
            }
        }
        LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(bottom = 20.dp),
        ) {
            item {
                FloatingCard(Modifier.fillMaxWidth()) {
                    Text("连接状态", fontSize = 17.sp,
                        fontWeight = FontWeight.Bold, color = t.text)
                    Spacer(Modifier.height(6.dp))
                    Text(oneLiner, fontSize = 14.sp, color = t.dim)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Go 核心：${if (GoCore.available) "已就绪" else "未接通"} · " +
                            "规则引擎：${RuleMatch.version().ifBlank { "不可用" }}",
                        fontSize = 13.sp, color = t.dim,
                    )
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    EntryButton("脱敏自检", "通用样例逐条核", Modifier.weight(1f)) {
                        val failures = redactSelfTest()
                        redactCheck = if (failures.isEmpty())
                            "脱敏自检通过：链接/token/UUID/密码/私钥样例全部打码"
                        else "脱敏自检未通过：${failures.joinToString("；")}"
                        AppLog.info("脱敏自检${if (failures.isEmpty()) "通过" else "未通过"}")
                    }
                    EntryButton("清空日志", "只清本机记录", Modifier.weight(1f)) {
                        AppLog.clear()
                        redactCheck = ""
                    }
                }
            }
            if (redactCheck.isNotBlank()) {
                item {
                    Text(redactCheck, fontSize = 13.sp, color = t.accent,
                        modifier = Modifier.padding(horizontal = 6.dp))
                }
            }
            if (entries.isEmpty()) {
                item {
                    FloatingCard(Modifier.fillMaxWidth()) {
                        Text("暂无日志", fontSize = 16.sp,
                            fontWeight = FontWeight.Bold, color = t.text)
                        Spacer(Modifier.height(6.dp))
                        Text("导入、更新、测速等动作会记在这里。订阅链接、token、UUID、密码与节点凭据一律打码，只存本机。",
                            fontSize = 14.sp, color = t.dim)
                    }
                }
            } else {
                item {
                    Text("日志 · ${entries.size} 条（已脱敏）", fontSize = 15.sp,
                        fontWeight = FontWeight.Bold, color = t.text,
                        modifier = Modifier.padding(start = 6.dp))
                }
                items(entries) { entry ->
                    FloatingCard(Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(entry.level, fontSize = 12.sp,
                                fontWeight = FontWeight.Bold, color = t.accent)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA)
                                    .format(Date(entry.at)),
                                fontSize = 12.sp, color = t.dim,
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(entry.message, fontSize = 14.sp, color = t.text)
                    }
                }
            }
        }
    }
}

@Composable
private fun ThemesScreen(
    current: ZodiacTheme,
    onPick: (ZodiacTheme) -> Unit,
    onBack: () -> Unit,
) {
    val t = LocalTheme.current
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 56.dp, bottom = 10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Column(Modifier.weight(1f)) {
                Text("主题", fontSize = 34.sp, fontWeight = FontWeight.ExtraBold, color = t.text)
                Spacer(Modifier.height(4.dp))
                Text("十二生肖深色 · 当前 ${current.name} · ${current.colorName}",
                    fontSize = 14.sp, color = t.dim)
            }
            Box(
                Modifier.clip(RoundedCornerShape(50)).background(t.accentSoft)
                    .clickable { onBack() }
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Text("完成", fontSize = 14.sp, color = t.accent, fontWeight = FontWeight.Bold)
            }
        }
        LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(bottom = 20.dp),
        ) {
            items(ZodiacThemes.chunked(3)) { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { theme ->
                        ThemeCard(theme, theme.key == current.key, Modifier.weight(1f)) {
                            onPick(theme)
                        }
                    }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun ThemeCard(
    theme: ZodiacTheme,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Column(
        modifier.shadow(14.dp, RoundedCornerShape(24.dp))
            .clip(RoundedCornerShape(24.dp))
            .background(theme.surface)
            .clickable { onClick() }
            .padding(14.dp)
    ) {
        Box(
            Modifier.fillMaxWidth().height(54.dp).clip(RoundedCornerShape(16.dp))
                .background(Brush.linearGradient(listOf(theme.accent, theme.accent2))),
            contentAlignment = Alignment.TopEnd,
        ) {
            if (selected) {
                Box(
                    Modifier.padding(6.dp).size(22.dp).clip(CircleShape)
                        .background(theme.text),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("✓", fontSize = 12.sp, color = theme.bg0, fontWeight = FontWeight.Bold)
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Text("${theme.name} · ${theme.colorName}", fontSize = 14.sp,
            fontWeight = FontWeight.Bold, color = theme.text)
        Text(theme.desc, fontSize = 11.sp, color = theme.dim, lineHeight = 15.sp)
    }
}
