package io.chainbox.clash

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Chain / converter / per-app configuration pages. Every control here is
 * wired to Store + generateConfig / VpnService for real; there are no
 * decorative switches.
 */

@Composable
private fun PageHeader(title: String, sub: String, onBack: () -> Unit) {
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
        Box(
            Modifier.clip(RoundedCornerShape(50)).background(t.accentSoft)
                .clickable { onBack() }
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            Text("返回", fontSize = 14.sp, color = t.accent, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun Card2(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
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
private fun PasteBox(
    value: String,
    placeholder: String,
    onChange: (String) -> Unit,
) {
    val t = LocalTheme.current
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(t.bg0).padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        if (value.isEmpty()) Text(placeholder, fontSize = 14.sp, color = t.dim)
        BasicTextField(
            value = value,
            onValueChange = onChange,
            textStyle = TextStyle(color = t.text, fontSize = 14.sp),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(t.accent),
            modifier = Modifier.fillMaxWidth(),
            maxLines = 6,
        )
    }
}

@Composable
private fun PrimaryButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    val t = LocalTheme.current
    Box(
        Modifier.fillMaxWidth().height(50.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(
                if (enabled) Brush.linearGradient(listOf(t.accent, t.accent2))
                else Brush.linearGradient(listOf(t.surface2, t.surface2))
            )
            .clickable(enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text(text, fontSize = 15.sp, fontWeight = FontWeight.Bold,
            color = if (enabled) t.onAccent else t.dim)
    }
}

@Composable
private fun NodePickRow(
    node: ProxyNode,
    selected: Boolean,
    badge: String,
    onClick: () -> Unit,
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
            if (selected) Text("✓", fontSize = 12.sp, color = t.onAccent,
                fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(node.name, fontSize = 15.sp, color = t.text,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
            Text(node.type.uppercase(), fontSize = 12.sp, color = t.dim)
        }
        if (selected) Text(badge, fontSize = 12.sp, color = t.accent,
            fontWeight = FontWeight.Bold)
    }
}

/**
 * Import pasted text (subscription link or node content) as a new source
 * subscription and return its first node name. Real fetch/parse path,
 * same as the subscription page. Returns null + message on failure.
 */
private suspend fun importSource(
    store: Store,
    text: String,
    sourceName: String,
): Pair<String?, String> = withContext(Dispatchers.IO) {
    val trimmed = if (text.trim().startsWith("http")) cleanPastedLink(text) else text.trim()
    runCatching {
        val (body, url, info) = if (trimmed.startsWith("http://") ||
            trimmed.startsWith("https://")
        ) {
            val r = fetchSubscriptionWithInfo(trimmed)
            Triple(r.body, trimmed, r)
        } else Triple(trimmed, "", null)
        val nodes = parseSubscription(body)
        if (nodes.isEmpty()) return@withContext null to "没解析出节点，请检查内容是否完整"
        store.saveSubscription(
            Subscription(
                id = "sub-${System.currentTimeMillis()}",
                name = info?.title?.ifBlank { sourceName } ?: sourceName,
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
        AppLog.info("链式来源导入完成：${nodes.size} 个节点")
        nodes.first().name to "已导入 ${nodes.size} 个节点"
    }.getOrElse { null to humanFetchError(it) }
}

@Composable
fun ChainScreen(
    store: Store,
    subs: List<Subscription>,
    selectedNode: String,
    onSelectExit: (String) -> Unit,
    onSubsChanged: () -> Unit,
    onBack: () -> Unit,
) {
    val t = LocalTheme.current
    val scope = rememberCoroutineScope()
    var chain by remember { mutableStateOf(store.chainEnabled) }
    var entryPick by remember { mutableStateOf(store.chainEntryNode) }
    var entryInput by remember { mutableStateOf("") }
    var exitInput by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val nodes = subs.flatMap { it.nodes }
    val exit = if (nodes.any { it.name == selectedNode }) selectedNode
        else nodes.firstOrNull()?.name ?: ""
    val entry = effectiveChainEntry(nodes, exit, entryPick)
    val (chainOk, chainReason) = chainStatus(nodes, exit, entryPick, chain)

    fun addSource(text: String, isEntry: Boolean) {
        if (text.isBlank() || busy) return
        busy = true; message = "正在导入…"
        scope.launch {
            val (firstNode, msg) = importSource(
                store, text, if (isEntry) "链式入口源" else "链式出口源"
            )
            busy = false; message = msg
            if (firstNode != null) {
                onSubsChanged()
                if (isEntry) {
                    entryPick = firstNode; store.chainEntryNode = firstNode
                    entryInput = ""
                } else {
                    onSelectExit(firstNode)
                    exitInput = ""
                }
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        PageHeader("链式代理", "入口转发、出口说了算，全程不绕路", onBack)
        LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(bottom = 20.dp),
        ) {
            item {
                Card2(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("真链式", fontSize = 17.sp,
                                fontWeight = FontWeight.Bold, color = t.text)
                            Text(chainReason, fontSize = 13.sp, color = t.dim)
                        }
                        Switch(
                            checked = chain,
                            onCheckedChange = { chain = it; store.chainEnabled = it },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = t.onAccent,
                                checkedTrackColor = t.accent,
                                uncheckedThumbColor = t.dim,
                                uncheckedTrackColor = t.surface2,
                                uncheckedBorderColor = Color.Transparent,
                            ),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "组序：默认代理 → 链式落地（出口）→ 链式入口。改动重新连接后生效。",
                        fontSize = 12.sp, color = t.dim,
                    )
                    if (message.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(message, fontSize = 13.sp, color = t.accent)
                    }
                }
            }
            item {
                Card2(Modifier.fillMaxWidth()) {
                    Text("入口节点", fontSize = 17.sp,
                        fontWeight = FontWeight.Bold, color = t.text)
                    Text(
                        if (entry.isBlank()) "暂无可用入口"
                        else "当前入口：$entry" +
                            if (entryPick.isBlank()) "（自动）" else "",
                        fontSize = 13.sp, color = t.dim,
                    )
                    Spacer(Modifier.height(10.dp))
                    NodePickRow(
                        ProxyNode("自动选择入口", "auto", "", 0),
                        selected = entryPick.isBlank(),
                        badge = "自动",
                    ) { entryPick = ""; store.chainEntryNode = "" }
                    nodes.forEach { node ->
                        NodePickRow(node, selected = node.name == entry && entryPick.isNotBlank(),
                            badge = "入口") {
                            entryPick = node.name; store.chainEntryNode = node.name
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    PasteBox(entryInput, "粘贴入口订阅链接或节点（分享链接/YAML）…") {
                        entryInput = it
                    }
                    Spacer(Modifier.height(10.dp))
                    PrimaryButton(if (busy) "导入中…" else "添加为入口来源",
                        enabled = !busy && entryInput.isNotBlank()) {
                        addSource(entryInput, isEntry = true)
                    }
                }
            }
            item {
                Card2(Modifier.fillMaxWidth()) {
                    Text("出口节点", fontSize = 17.sp,
                        fontWeight = FontWeight.Bold, color = t.text)
                    Text(
                        if (exit.isBlank()) "暂无出口节点，先导入订阅"
                        else "当前出口：$exit（与代理页当前节点一致）",
                        fontSize = 13.sp, color = t.dim,
                    )
                    Spacer(Modifier.height(10.dp))
                    nodes.forEach { node ->
                        NodePickRow(node, selected = node.name == exit, badge = "出口") {
                            onSelectExit(node.name)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    PasteBox(exitInput, "粘贴出口订阅链接或节点（分享链接/YAML）…") {
                        exitInput = it
                    }
                    Spacer(Modifier.height(10.dp))
                    PrimaryButton(if (busy) "导入中…" else "添加为出口来源",
                        enabled = !busy && exitInput.isNotBlank()) {
                        addSource(exitInput, isEntry = false)
                    }
                }
            }
        }
    }
}

@Composable
fun ConverterScreen(
    store: Store,
    subs: List<Subscription>,
    selectedNode: String,
    mode: String,
    onBack: () -> Unit,
) {
    val t = LocalTheme.current
    val context = LocalContext.current
    var converter by remember { mutableStateOf(store.converterEnabled) }
    var chain by remember { mutableStateOf(store.chainEnabled) }
    var showPreview by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    val nodes = subs.flatMap { it.nodes }
    val options = store.convertOptions().copy(
        converterEnabled = converter, chainEnabled = chain,
    )
    val preview = remember(converter, chain, subs, selectedNode, mode) {
        if (nodes.isEmpty()) "" else redactConfigPreview(
            generateConfig(nodes, selectedNode, mode, subs.flatMap { it.providers }, options)
        )
    }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/yaml")
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val ok = runCatching {
            val full = generateConfig(
                nodes, selectedNode, mode, subs.flatMap { it.providers }, options
            )
            context.contentResolver.openOutputStream(uri)?.use {
                it.write(full.toByteArray(Charsets.UTF_8))
            } ?: error("no stream")
        }.isSuccess
        notice = if (ok) "配置已导出（内含节点凭据，请妥善保管）" else "导出失败，请换个位置重试"
        AppLog.info(if (ok) "生成配置已导出" else "生成配置导出失败")
    }

    Column(Modifier.fillMaxSize()) {
        PageHeader("本地转换", "托管脚本内置，本地运行、零外发", onBack)
        LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(bottom = 20.dp),
        ) {
            item {
                Card2(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("本地转换（托管脚本）", fontSize = 17.sp,
                                fontWeight = FontWeight.Bold, color = t.text)
                            Text(
                                "脚本直接做在项目里：订阅原文只存本机，转换全本地，" +
                                    "不经过任何外部托管服务。关掉后只生成最小配置" +
                                    "（节点+分组+MATCH，无规则集/GEO 分流/fake-ip 调优）。",
                                fontSize = 13.sp, color = t.dim,
                            )
                        }
                        Switch(
                            checked = converter,
                            onCheckedChange = { converter = it; store.converterEnabled = it },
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
            }
            item {
                Card2(Modifier.fillMaxWidth()) {
                    Text("当前转换口径", fontSize = 17.sp,
                        fontWeight = FontWeight.Bold, color = t.text)
                    Spacer(Modifier.height(8.dp))
                    val rows = listOf(
                        "运行模式" to when (mode) {
                            "global" -> "全局"; "direct" -> "直连"; else -> "规则（国内直连、国外代理）"
                        },
                        "链式" to chainStatus(nodes, selectedNode, store.chainEntryNode, chain).second,
                        "双栈" to if (store.ipv6Enabled) "IPv6/IPv4 双栈（DNS/TUN/fake-ip）" else "仅 IPv4",
                        "DNS" to "${store.dnsMode} · ${store.dnsPreset}",
                        "节点" to "${nodes.size} 个（信息条目已剔除）",
                        "规则集" to "${subs.sumOf { it.providers.size }} 个",
                    )
                    rows.forEach { (k, v) ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                            Text(k, fontSize = 14.sp, color = t.dim,
                                modifier = Modifier.width(84.dp))
                            Text(v, fontSize = 14.sp, color = t.text,
                                modifier = Modifier.weight(1f))
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("链式代理", fontSize = 15.sp, color = t.text,
                            modifier = Modifier.weight(1f))
                        Switch(
                            checked = chain,
                            onCheckedChange = { chain = it; store.chainEnabled = it },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = t.onAccent,
                                checkedTrackColor = t.accent,
                                uncheckedThumbColor = t.dim,
                                uncheckedTrackColor = t.surface2,
                                uncheckedBorderColor = Color.Transparent,
                            ),
                        )
                    }
                    Text("其余选项在设置页调整（DNS/双栈/嗅探/端口），改动重新连接后生效。",
                        fontSize = 12.sp, color = t.dim)
                }
            }
            item {
                Card2(Modifier.fillMaxWidth()) {
                    Text("生成配置预览（已脱敏）", fontSize = 17.sp,
                        fontWeight = FontWeight.Bold, color = t.text)
                    Spacer(Modifier.height(6.dp))
                    Text("服务器地址与凭据已打码；导出的是完整配置，妥善保管。",
                        fontSize = 13.sp, color = t.dim)
                    Spacer(Modifier.height(12.dp))
                    PrimaryButton(
                        if (showPreview) "收起预览" else "查看预览",
                        enabled = nodes.isNotEmpty(),
                    ) { showPreview = !showPreview }
                    if (showPreview && preview.isNotBlank()) {
                        Spacer(Modifier.height(12.dp))
                        Box(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                                .background(t.bg0).padding(14.dp)
                        ) {
                            Text(preview, fontSize = 11.sp, color = t.text,
                                fontFamily = FontFamily.Monospace)
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    PrimaryButton("导出完整配置", enabled = nodes.isNotEmpty()) {
                        exportLauncher.launch("angelaclash-config.yaml")
                    }
                    if (notice.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(notice, fontSize = 13.sp, color = t.accent)
                    }
                }
            }
        }
    }
}

@Composable
fun PerAppScreen(store: Store, onBack: () -> Unit) {
    val t = LocalTheme.current
    val context = LocalContext.current
    var mode by remember { mutableStateOf(store.perAppMode) }
    var picked by remember { mutableStateOf(store.perAppList) }
    var query by remember { mutableStateOf("") }
    val apps = remember {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        pm.queryIntentActivities(intent, 0)
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .distinctBy { it.first }
            .filter { it.first != context.packageName }
            .sortedBy { it.second.lowercase() }
    }
    val shown = apps.filter {
        query.isBlank() || it.second.contains(query, true) || it.first.contains(query, true)
    }
    Column(Modifier.fillMaxSize()) {
        PageHeader("分应用代理", "改动重新连接后生效", onBack)
        LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(bottom = 20.dp),
        ) {
            item {
                Card2(Modifier.fillMaxWidth()) {
                    listOf(
                        "all" to "全部应用走代理",
                        "only" to "仅选中应用走代理",
                        "except" to "选中应用不走代理",
                    ).forEach { (key, label) ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                                .background(if (mode == key) t.selBg else Color.Transparent)
                                .clickable { mode = key; store.perAppMode = key }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.size(22.dp).clip(CircleShape)
                                    .background(if (mode == key) t.accent else t.surface2),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (mode == key) Text("✓", fontSize = 12.sp,
                                    color = t.onAccent, fontWeight = FontWeight.Bold)
                            }
                            Spacer(Modifier.width(12.dp))
                            Text(label, fontSize = 15.sp, color = t.text)
                        }
                    }
                    if (mode == "only" && picked.isEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text("还没选应用：连接时会明确报错，不会假装已生效。",
                            fontSize = 13.sp, color = t.accent)
                    }
                }
            }
            if (mode != "all") {
                item {
                    PasteBox(query, "搜索应用…") { query = it }
                }
                items(shown) { (pkg, label) ->
                    Card2(Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(label, fontSize = 15.sp, color = t.text)
                                Text(pkg, fontSize = 12.sp, color = t.dim)
                            }
                            Switch(
                                checked = pkg in picked,
                                onCheckedChange = { on ->
                                    picked = if (on) picked + pkg else picked - pkg
                                    store.perAppList = picked
                                },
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
                }
            }
        }
    }
}
