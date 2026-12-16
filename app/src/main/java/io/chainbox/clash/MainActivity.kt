package io.chainbox.clash

import android.app.Activity
import android.content.Intent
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
    var subs by remember { mutableStateOf(store.loadSubscriptions()) }
    var mode by remember { mutableStateOf(store.mode) }
    var selectedNode by remember { mutableStateOf(store.selectedNode) }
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
                            if (selectedNode.isBlank() && sub.nodes.isNotEmpty()) {
                                selectedNode = sub.nodes.first().name
                                store.selectedNode = selectedNode
                            }
                        },
                    )
                    tab == Tab.SETTINGS -> SettingsScreen(
                        store = store,
                        theme = theme,
                        onOpenThemes = { showThemes = true },
                    )
                }
            }
            BottomBar(
                tab = tab,
                onTab = { tab = it; showThemes = false },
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
) {
    val t = LocalTheme.current
    val dest = remember(selectedNode) {
        when {
            selectedNode.contains("东京") || selectedNode.contains("日本") -> "东京"
            selectedNode.contains("香港") -> "香港"
            selectedNode.contains("新加坡") -> "新加坡"
            selectedNode.contains("洛杉矶") || selectedNode.contains("美国") -> "洛杉矶"
            selectedNode.isNotBlank() -> selectedNode.take(6)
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
                MiniStat("—", "当前延迟", Modifier.weight(1f))
                MiniStat("—", "下载速度", Modifier.weight(1f))
                MiniStat("—", "上传速度", Modifier.weight(1f))
            }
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
                    Text("默认代理", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = t.text)
                    Text("平时走这条 · 当前：${selectedNode.ifBlank { "自动优选" }}",
                        fontSize = 13.sp, color = t.dim)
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
                            NodeRow(node, node.name == selectedNode) { onSelect(node.name) }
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
private fun NodeRow(node: ProxyNode, selected: Boolean, onClick: () -> Unit) {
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
    }
}

@Composable
private fun SubsScreen(subs: List<Subscription>, onImported: (Subscription) -> Unit) {
    val t = LocalTheme.current
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }

    Column(Modifier.fillMaxSize()) {
        Header("订阅", "导入一次，之后自动更新")
        LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(bottom = 20.dp),
        ) {
            item {
                FloatingCard(Modifier.fillMaxWidth()) {
                    Text("导入订阅", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = t.text)
                    Spacer(Modifier.height(6.dp))
                    Text("把服务商给你的订阅链接粘贴进来，其余什么都不用管。节点会自动整理好。",
                        fontSize = 14.sp, color = t.dim)
                    Spacer(Modifier.height(14.dp))
                    Box(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                            .background(t.bg0).padding(horizontal = 16.dp, vertical = 14.dp)
                    ) {
                        if (input.isEmpty()) {
                            Text("粘贴订阅链接…", fontSize = 14.sp, color = t.dim)
                        }
                        BasicTextField(
                            value = input,
                            onValueChange = { input = it },
                            textStyle = TextStyle(color = t.text, fontSize = 14.sp),
                            cursorBrush = SolidColor(t.accent),
                            modifier = Modifier.fillMaxWidth(),
                            maxLines = 3,
                        )
                    }
                    if (message.isNotBlank()) {
                        Spacer(Modifier.height(10.dp))
                        Text(message, fontSize = 13.sp, color = t.accent)
                    }
                    Spacer(Modifier.height(14.dp))
                    Box(
                        Modifier.fillMaxWidth().height(54.dp)
                            .shadow(12.dp, RoundedCornerShape(18.dp))
                            .clip(RoundedCornerShape(18.dp))
                            .background(Brush.linearGradient(listOf(t.accent, t.accent2)))
                            .clickable(enabled = !busy && input.isNotBlank()) {
                                busy = true; message = "正在导入…"
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        runCatching {
                                            val body = if (input.trim().startsWith("http"))
                                                fetchSubscription(input.trim()) else input.trim()
                                            parseSubscription(body)
                                        }
                                    }
                                    busy = false
                                    result.onSuccess { nodes ->
                                        if (nodes.isEmpty()) {
                                            message = "没解析出节点，请检查链接是否完整"
                                        } else {
                                            onImported(
                                                Subscription(
                                                    id = "sub-${System.currentTimeMillis()}",
                                                    name = "订阅 ${subs.size + 1}",
                                                    url = if (input.trim().startsWith("http"))
                                                        input.trim() else "",
                                                    updatedAt = System.currentTimeMillis(),
                                                    nodes = nodes,
                                                )
                                            )
                                            input = ""
                                            message = "导入成功：${nodes.size} 个节点"
                                        }
                                    }.onFailure {
                                        message = "导入失败：${it.javaClass.simpleName}，请检查网络与链接"
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(if (busy) "导入中…" else "导入订阅",
                            fontSize = 16.sp, fontWeight = FontWeight.Bold, color = t.onAccent)
                    }
                }
            }
            if (subs.isNotEmpty()) {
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
                                Text("使用中", fontSize = 12.sp, color = t.accent,
                                    fontWeight = FontWeight.Bold)
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "${sub.nodes.size} 个节点 · " +
                                SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
                                    .format(Date(sub.updatedAt)) + " 更新",
                            fontSize = 13.sp, color = t.dim,
                        )
                    }
                }
            }
            item {
                Text("订阅链接只存在这台手机上，不上传、不共享。",
                    fontSize = 13.sp, color = t.dim,
                    modifier = Modifier.padding(horizontal = 6.dp))
            }
        }
    }
}

@Composable
private fun SettingsScreen(store: Store, theme: ZodiacTheme, onOpenThemes: () -> Unit) {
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
                    SettingRow("日志", "本地滚动保存，导出前脱敏")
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
