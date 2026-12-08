package com.gaeul.allin.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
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
import java.net.HttpURLConnection
import java.net.URL

/** 原生首页：无 WebView，直接读写 config + ping 网关。 */
class NativeMainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestHighRefreshRate()
        setContent { AllinNativeApp(this) }
    }

    /** 向系统申请最高刷新率，避免被默认 60Hz 限制。 */
    private fun requestHighRefreshRate() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                val best = display?.mode?.refreshRate ?: 0f
                val highest = display?.supportedModes?.maxByOrNull { it.refreshRate }?.refreshRate ?: best
                if (highest > 0f) {
                    val lp = window.attributes
                    lp.preferredDisplayModeId =
                        display?.supportedModes?.maxByOrNull { it.refreshRate }?.modeId ?: 0
                    if (lp.preferredDisplayModeId != 0) window.attributes = lp
                    window.attributes = window.attributes.apply {
                        preferredRefreshRate = highest
                    }
                }
            } else {
                @Suppress("DEPRECATION")
                window.attributes = window.attributes.apply {
                    preferredRefreshRate = (windowManager.defaultDisplay.refreshRate).coerceAtLeast(60f)
                }
            }
        } catch (ignore: Throwable) { }
    }
}

private val Green = Color(0xFF34A853)
private val BgColor = Color(0xFFF5F6F8)
private val TxtColor = Color(0xFF1C1E21)
private val SubColor = Color(0xFF8B909A)

@Composable
fun AllinNativeApp(activity: Activity) {
    var tab by remember { mutableIntStateOf(0) }
    val tabs = listOf("首页", "接入", "供应商", "路由", "治理", "隐私")
    MaterialTheme(colorScheme = lightColorScheme(primary = Green, background = BgColor)) {
        Scaffold(
            containerColor = BgColor,
            bottomBar = {
                NavigationBar(containerColor = Color.White) {
                    tabs.forEachIndexed { i, t ->
                        NavigationBarItem(
                            selected = tab == i,
                            onClick = { tab = i },
                            icon = {},
                            label = { Text(t, fontSize = 12.sp) })
                    }
                }
            }
        ) { pad ->
            Box(Modifier.padding(pad)) {
                when (tab) {
                    0 -> HomeTab(activity)
                    1 -> AccessTab(activity)
                    2 -> ProvidersTab(activity)
                    3 -> RoutesTab(activity)
                    4 -> GuardTab(activity)
                    5 -> PrivacyTab(activity)
                }
            }
        }
    }
}

@Composable
fun Wip(name: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("$name · 原生版施工中", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = TxtColor)
            Spacer(Modifier.height(8.dp))
            Text("本页在后续阶段交付，当前请用原版界面", fontSize = 13.sp, color = SubColor)
        }
    }
}

@Composable
fun HomeTab(activity: Activity) {
    var cfg by remember { mutableStateOf<JSONObject?>(null) }
    var gwUp by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(true) }
    var routingOn by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }
    // 解析结果缓存：避免每次重组都重新 walk 整个 config JSON
    var groups by remember { mutableStateOf(emptyList<GatewayBridge.GroupInfo>()) }
    var stats by remember { mutableStateOf(GatewayBridge.ProviderStat(0, 0, 0, 0)) }

    LaunchedEffect(tick) {
        checking = true
        withContext(Dispatchers.IO) {
            val c = GatewayBridge.loadConfig(activity)
            cfg = c
            stats = GatewayBridge.providerStats(c)
            groups = GatewayBridge.routeGroups(c)
            gwUp = pingGateway(GatewayBridge.serverPort(c), GatewayBridge.serverAuthKey(c))
        }
        routingOn = GatewayBridge.routingEnabled(cfg)
        checking = false
    }

    LazyColumn(
        Modifier.fillMaxSize().background(BgColor).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { Text("Allin One 原生版", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = TxtColor) }
        item {
            Card(shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = Color.White)) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(12.dp).background(if (gwUp) Green else Color(0xFFE53935), RoundedCornerShape(6.dp)))
                        Spacer(Modifier.width(8.dp))
                        Text(if (gwUp) "网关运行中 · :${GatewayBridge.serverPort(cfg)}" else "网关未响应",
                            fontSize = 16.sp, fontWeight = FontWeight.Bold, color = TxtColor)
                        Spacer(Modifier.weight(1f))
                        if (checking) Text("检测中…", fontSize = 12.sp, color = SubColor)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("已启用 ${stats.enabled}/${stats.total} 家供应商 · ${stats.accounts} 个账号 · ${stats.models} 个模型",
                        fontSize = 13.sp, color = SubColor)
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Button(onClick = { tick++ }, enabled = !checking) { Text("刷新") }
                OutlinedButton(onClick = {
                    try {
                        activity.startActivity(Intent(activity, Class.forName("com.gaeul.allin.MainActivity")))
                    } catch (t: Throwable) { }
                }) { Text("打开原版界面") }
            }
        }
        item {
            Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = Color.White)) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("备用分组自动切换", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = TxtColor)
                        Text("关闭后所有路由组停用", fontSize = 12.sp, color = SubColor)
                    }
                    Switch(checked = routingOn, onCheckedChange = { on ->
                        routingOn = on
                        GatewayBridge.setRoutingEnabled(activity, on)
                        tick++
                    })
                }
            }
        }
        item { Text("路由组", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = TxtColor) }
        items(groups, key = { it.id }) { g ->
            Card(shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = Color.White)) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(g.name, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = TxtColor, modifier = Modifier.weight(1f))
                        Text(if (g.strategy == "order") "主备" else g.strategy, fontSize = 12.sp, color = Green)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text("group/${g.id} · ${g.size} 个目标", fontSize = 12.sp, color = SubColor)
                }
            }
        }
        item { Text("原生版阶段 0 · 供应商页与路由编辑随后交付", fontSize = 12.sp, color = SubColor) }
    }
}

@Composable
fun ProvidersTab(activity: Activity) {
    var rows by remember { mutableStateOf(emptyList<GatewayBridge.ProviderRow>()) }
    var tick by remember { mutableIntStateOf(0) }

    LaunchedEffect(tick) {
        withContext(Dispatchers.IO) {
            rows = GatewayBridge.providerRows(GatewayBridge.loadConfig(activity))
        }
    }

    LazyColumn(
        Modifier.fillMaxSize().background(BgColor).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item { Text("供应商", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = TxtColor) }
        items(rows, key = { it.id }) { p ->
            Card(shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = Color.White)) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(p.name, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = TxtColor)
                        Text("${p.models} 模型 · ${p.accounts} 账号" + if (p.custom) " · 自定义" else "",
                            fontSize = 12.sp, color = SubColor)
                    }
                    Switch(checked = p.enabled, onCheckedChange = { on ->
                        GatewayBridge.setProviderEnabled(activity, p.id, on)
                        tick++
                    })
                }
            }
        }
    }
}

private fun pingGateway(port: Int, authKey: String): Boolean = try {
    val conn = URL("http://127.0.0.1:$port/v1/models").openConnection() as HttpURLConnection
    conn.connectTimeout = 1500
    conn.readTimeout = 2000
    if (authKey.isNotEmpty()) conn.setRequestProperty("Authorization", "Bearer $authKey")
    conn.responseCode == 200
} catch (t: Throwable) { false }
