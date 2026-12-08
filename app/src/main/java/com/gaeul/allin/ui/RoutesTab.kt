package com.gaeul.allin.ui

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private val Green = Color(0xFF34A853)
private val BgColor = Color(0xFFF5F6F8)
private val TxtColor = Color(0xFF1C1E21)
private val SubColor = Color(0xFF8B909A)
private val ChipOn = Color(0xFFE8F5EC)

private val STRATEGIES = listOf("order" to "顺序主备", "rotate" to "轮询均摊", "manual" to "手动指定", "usage" to "低负载")

@Composable
fun RoutesTab(activity: Activity) {
    var groups by remember { mutableStateOf(List<RouteEditor.Full>(0) { RouteEditor.Full("", "", "", mutableListOf()) }) }
    var expanded by remember { mutableStateOf<String?>(null) }
    var pickerFor by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(tick) {
        withContext(Dispatchers.IO) { groups = RouteEditor.groups(activity) }
    }

    Box(Modifier.fillMaxSize().background(BgColor)) {
        LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("模型路由", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = TxtColor, modifier = Modifier.weight(1f))
                    Button(onClick = {
                        RouteEditor.create(activity, "新建路由组", "order")
                        tick++
                    }) { Text("新建") }
                }
            }
            item { Text("把多个模型绑成备用组，挂了自动切", fontSize = 13.sp, color = SubColor) }
            items(groups, key = { it.id }) { g ->
                RouteGroupCard(
                    g = g,
                    expanded = expanded == g.id,
                    onToggle = { expanded = if (expanded == g.id) null else g.id },
                    onRename = { n -> RouteEditor.rename(activity, g.id, n); tick++ },
                    onStrategy = { s -> RouteEditor.setStrategy(activity, g.id, s); tick++ },
                    onDelete = { RouteEditor.delete(activity, g.id); if (expanded == g.id) expanded = null; tick++ },
                    onMove = { idx, d -> RouteEditor.move(activity, g.id, idx, d); tick++ },
                    onRemove = { t -> RouteEditor.removeTarget(activity, g.id, t); tick++ },
                    onAdd = { pickerFor = g.id }
                )
            }
            item { Text("共 ${groups.size} 个分组 · 修改即时写盘生效", fontSize = 12.sp, color = SubColor) }
        }
    }

    if (pickerFor != null) {
        ModelPickerSheet(
            activity = activity,
            existing = groups.find { it.id == pickerFor }?.targets ?: emptyList(),
            onDismiss = { pickerFor = null; tick++ },
            onAdd = { t -> pickerFor?.let { RouteEditor.addTarget(activity, it, t) } },
            onRemove = { t -> pickerFor?.let { RouteEditor.removeTarget(activity, it, t) } }
        )
    }
}

@Composable
fun RouteGroupCard(
    g: RouteEditor.Full,
    expanded: Boolean,
    onToggle: () -> Unit,
    onRename: (String) -> Unit,
    onStrategy: (String) -> Unit,
    onDelete: () -> Unit,
    onMove: (Int, Int) -> Unit,
    onRemove: (String) -> Unit,
    onAdd: () -> Unit
) {
    Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = Color.White)) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (g.name.isEmpty()) "(未命名)" else g.name, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = TxtColor, modifier = Modifier.weight(1f))
                Text("${g.targets.size} 个目标", fontSize = 12.sp, color = SubColor)
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = onToggle) { Text(if (expanded) "收起" else "编辑", fontSize = 12.sp) }
            }
            Text("group/${g.id}", fontSize = 12.sp, color = SubColor)
            if (!expanded) {
                Spacer(Modifier.height(6.dp))
                val names = STRATEGIES.find { it.first == g.strategy }?.second ?: g.strategy
                Text("策略：$names · ${g.targets.size} 个目标", fontSize = 12.sp, color = SubColor)
            } else {
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = g.name, onValueChange = onRename,
                    label = { Text("组名称") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp)
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    STRATEGIES.forEach { (v, label) ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (g.strategy == v) ChipOn else Color(0xFFF1F3F5),
                            onClick = { onStrategy(v) }
                        ) {
                            Text(label, fontSize = 12.sp, color = if (g.strategy == v) Green else SubColor,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp))
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                val strategyHint = when (g.strategy) {
                    "order" -> "平时只用第 1 个，失败自动切下一个（最省额度）"
                    "rotate" -> "轮询均摊，防并发撞墙"
                    "manual" -> "客户端用 group/id?pick=模型 手动指定"
                    else -> "挑当前最闲的走"
                }
                Text(strategyHint, fontSize = 12.sp, color = SubColor)
                Spacer(Modifier.height(6.dp))
                g.targets.forEachIndexed { i, t ->
                    val model = t.substringAfter('/')
                    val prov = t.substringBefore('/')
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
                        Text("${i + 1}", fontSize = 12.sp, color = SubColor, modifier = Modifier.width(22.dp))
                        Column(Modifier.weight(1f)) {
                            Text(model, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = TxtColor)
                            Text(prov, fontSize = 11.sp, color = SubColor)
                        }
                        TextButton(onClick = { onMove(i, -1) }, enabled = i > 0, contentPadding = PaddingValues(4.dp)) { Text("↑") }
                        TextButton(onClick = { onMove(i, 1) }, enabled = i < g.targets.size - 1, contentPadding = PaddingValues(4.dp)) { Text("↓") }
                        TextButton(onClick = { onRemove(t) }, contentPadding = PaddingValues(4.dp)) { Text("✕", color = Color(0xFFE53935)) }
                    }
                }
                Button(onClick = onAdd, modifier = Modifier.fillMaxWidth()) { Text("+ 添加目标模型") }
                Spacer(Modifier.height(6.dp))
                OutlinedButton(onClick = onDelete, modifier = Modifier.fillMaxWidth()) {
                    Text("删除路由组", color = Color(0xFFE53935))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelPickerSheet(
    activity: Activity,
    existing: List<String>,
    onDismiss: () -> Unit,
    onAdd: (String) -> Unit,
    onRemove: (String) -> Unit
) {
    var all by remember { mutableStateOf(List<RouteEditor.ModelEntry>(0) { RouteEditor.ModelEntry("", "", "") }) }
    var query by remember { mutableStateOf("") }
    var provFilter by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { all = RouteEditor.allModels(activity) }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("添加目标模型", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = TxtColor, modifier = Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("完成") }
            }
            OutlinedTextField(
                value = query, onValueChange = { query = it },
                placeholder = { Text("搜索模型名称或 ID…") }, singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                val provs = all.map { it.providerName }.distinct()
                Surface(shape = RoundedCornerShape(8.dp),
                    color = if (provFilter == null) ChipOn else Color(0xFFF1F3F5),
                    onClick = { provFilter = null }) {
                    Text("全部", fontSize = 12.sp, color = if (provFilter == null) Green else SubColor,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp))
                }
                provs.forEach { pn ->
                    Surface(shape = RoundedCornerShape(8.dp),
                        color = if (provFilter == pn) ChipOn else Color(0xFFF1F3F5),
                        onClick = { provFilter = if (provFilter == pn) null else pn }) {
                        Text(pn, fontSize = 12.sp, color = if (provFilter == pn) Green else SubColor,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp))
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            val filtered = all.filter { e ->
                (provFilter == null || e.providerName == provFilter) &&
                (query.isEmpty() || e.model.contains(query, true) || e.providerName.contains(query, true))
            }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(filtered, key = { "${it.providerId}/${it.model}" }) { e ->
                    val target = "${e.providerId}/${e.model}"
                    val added = existing.contains(target)
                    Surface(shape = RoundedCornerShape(10.dp), color = Color(0xFFF7F8FA),
                        onClick = { if (added) onRemove(target) else onAdd(target) }) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(e.model, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = TxtColor)
                                Text(e.providerName, fontSize = 11.sp, color = SubColor)
                            }
                            Text(if (added) "✓ 已添加" else "+ 添加", fontSize = 12.sp,
                                color = if (added) Green else Color(0xFF1A73E8))
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
