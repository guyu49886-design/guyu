package com.gaeul.allin.ui

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

private val Green2 = Color(0xFF34A853)
private val Bg2 = Color(0xFFF5F6F8)
private val Txt2 = Color(0xFF1C1E21)
private val Sub2 = Color(0xFF8B909A)

@Composable
private fun card() = androidx.compose.material3.CardDefaults.cardColors(containerColor = Color.White)

/** 治理：guard 配置 */
object GuardStore {
    data class Guard(
        val enabled: Boolean, val maxContextTokens: Int, val reserveTokens: Int,
        val maxOutputTokens: Int, val maxBodyBytes: Int, val keepRecent: Int,
        val requestTimeoutSeconds: Int, val connectTimeoutSeconds: Int
    )
    fun load(ctx: android.content.Context): Guard {
        val g = GatewayBridge.loadConfig(ctx)?.optJSONObject("guard")
        return Guard(
            g?.optBoolean("enabled", true) ?: true,
            g?.optInt("maxContextTokens", 0) ?: 0,
            g?.optInt("reserveTokens", 4096) ?: 4096,
            g?.optInt("maxOutputTokens", 0) ?: 0,
            g?.optInt("maxBodyBytes", 0) ?: 0,
            g?.optInt("keepRecent", 12) ?: 12,
            g?.optInt("requestTimeoutSeconds", 120) ?: 120,
            g?.optInt("connectTimeoutSeconds", 30) ?: 30
        )
    }
    fun save(ctx: android.content.Context, v: Guard): Boolean {
        val cfg = GatewayBridge.loadConfig(ctx) ?: return false
        val g = cfg.optJSONObject("guard") ?: JSONObject()
        g.put("enabled", v.enabled); g.put("maxContextTokens", v.maxContextTokens)
        g.put("reserveTokens", v.reserveTokens); g.put("maxOutputTokens", v.maxOutputTokens)
        g.put("maxBodyBytes", v.maxBodyBytes); g.put("keepRecent", v.keepRecent)
        g.put("requestTimeoutSeconds", v.requestTimeoutSeconds)
        g.put("connectTimeoutSeconds", v.connectTimeoutSeconds)
        cfg.put("guard", g)
        return GatewayBridge.saveConfig(ctx, cfg)
    }
}

/** 隐私：脱敏开关 */
object PrivacyStore {
    data class P(
        val enabled: Boolean, val maskEmails: Boolean, val maskPhones: Boolean,
        val maskLandlines: Boolean, val maskBankCards: Boolean, val maskIds: Boolean,
        val maskApiKeys: Boolean
    )
    fun load(ctx: android.content.Context): P {
        val p = GatewayBridge.loadConfig(ctx)?.optJSONObject("privacy")
        return P(
            p?.optBoolean("enabled", true) ?: true,
            p?.optBoolean("maskEmails", true) ?: true,
            p?.optBoolean("maskPhones", true) ?: true,
            p?.optBoolean("maskLandlines", true) ?: true,
            p?.optBoolean("maskBankCards", true) ?: true,
            p?.optBoolean("maskIds", true) ?: true,
            p?.optBoolean("maskApiKeys", true) ?: true
        )
    }
    fun save(ctx: android.content.Context, v: P): Boolean {
        val cfg = GatewayBridge.loadConfig(ctx) ?: return false
        val p = cfg.optJSONObject("privacy") ?: JSONObject()
        p.put("enabled", v.enabled); p.put("maskEmails", v.maskEmails)
        p.put("maskPhones", v.maskPhones); p.put("maskLandlines", v.maskLandlines)
        p.put("maskBankCards", v.maskBankCards); p.put("maskIds", v.maskIds)
        p.put("maskApiKeys", v.maskApiKeys)
        cfg.put("privacy", p)
        return GatewayBridge.saveConfig(ctx, cfg)
    }
}

@Composable
fun AccessTab(activity: Activity) {
    var cfg by remember { mutableStateOf<JSONObject?>(null) }
    val clip = LocalClipboardManager.current
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { cfg = GatewayBridge.loadConfig(activity) } }

    val port = GatewayBridge.serverPort(cfg)
    val key = GatewayBridge.serverAuthKey(cfg)
    val base = "http://127.0.0.1:$port/v1"

    LazyColumn(Modifier.fillMaxSize().background(Bg2).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text("网关接入", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Txt2) }
        item { Text("把这个地址和密钥填进任意客户端", fontSize = 13.sp, color = Sub2) }
        item {
            Card(shape = RoundedCornerShape(16.dp), colors = card()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Base URL", fontSize = 12.sp, color = Sub2)
                    Text(base, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Txt2,
                        fontFamily = FontFamily.Monospace)
                    Spacer(Modifier.height(10.dp))
                    Row {
                        Button(onClick = { clip.setText(AnnotatedString(base)) }) { Text("复制地址") }
                    }
                    Spacer(Modifier.height(16.dp))
                    Text("API Key", fontSize = 12.sp, color = Sub2)
                    Text(key, fontSize = 13.sp, color = Txt2, fontFamily = FontFamily.Monospace)
                    Spacer(Modifier.height(10.dp))
                    Row {
                        Button(onClick = { clip.setText(AnnotatedString(key)) }) { Text("复制密钥") }
                    }
                }
            }
        }
        item {
            Card(shape = RoundedCornerShape(16.dp), colors = card()) {
                Column(Modifier.padding(16.dp)) {
                    Text("可用模型", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Txt2)
                    Spacer(Modifier.height(6.dp))
                    GatewayBridge.routeGroups(cfg).forEach { g ->
                        Text("group/${g.id}", fontSize = 13.sp, color = Txt2, fontFamily = FontFamily.Monospace)
                        Text("${g.name} · ${g.size} 个目标", fontSize = 12.sp, color = Sub2)
                        Spacer(Modifier.height(6.dp))
                    }
                }
            }
        }
    }
}

@Composable
fun GuardTab(activity: Activity) {
    var g by remember { mutableStateOf(GuardStore.load(activity)) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(tick) { withContext(Dispatchers.IO) { g = GuardStore.load(activity) } }

    LazyColumn(Modifier.fillMaxSize().background(Bg2).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Text("治理", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Txt2) }
        item { Text("上下文裁剪与超时保护", fontSize = 13.sp, color = Sub2) }
        item {
            Card(shape = RoundedCornerShape(16.dp), colors = card()) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("启用治理", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Txt2)
                            Text("关闭则不做上下文裁剪", fontSize = 12.sp, color = Sub2)
                        }
                        Switch(checked = g.enabled, onCheckedChange = {
                            g = g.copy(enabled = it); GuardStore.save(activity, g)
                        })
                    }
                    Spacer(Modifier.height(10.dp))
                    NumRow("保留最近消息数", g.keepRecent) {
                        g = g.copy(keepRecent = it); GuardStore.save(activity, g)
                    }
                    NumRow("预留 Token", g.reserveTokens) {
                        g = g.copy(reserveTokens = it); GuardStore.save(activity, g)
                    }
                    NumRow("最大上下文 Token（0=不限）", g.maxContextTokens) {
                        g = g.copy(maxContextTokens = it); GuardStore.save(activity, g)
                    }
                    NumRow("最大输出 Token（0=不限）", g.maxOutputTokens) {
                        g = g.copy(maxOutputTokens = it); GuardStore.save(activity, g)
                    }
                    NumRow("请求超时（秒）", g.requestTimeoutSeconds) {
                        g = g.copy(requestTimeoutSeconds = it); GuardStore.save(activity, g)
                    }
                    NumRow("连接超时（秒）", g.connectTimeoutSeconds) {
                        g = g.copy(connectTimeoutSeconds = it); GuardStore.save(activity, g)
                    }
                }
            }
        }
    }
}

@Composable
private fun NumRow(label: String, value: Int, onChange: (Int) -> Unit) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
        Text(label, fontSize = 14.sp, color = Txt2, modifier = Modifier.weight(1f))
        OutlinedTextField(
            value = text, onValueChange = { s ->
                text = s.filter { it.isDigit() }
                text.toIntOrNull()?.let(onChange)
            },
            singleLine = true, modifier = Modifier.width(110.dp),
            textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp)
        )
    }
}

@Composable
fun PrivacyTab(activity: Activity) {
    var p by remember { mutableStateOf(PrivacyStore.load(activity)) }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { p = PrivacyStore.load(activity) } }

    LazyColumn(Modifier.fillMaxSize().background(Bg2).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Text("隐私", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Txt2) }
        item { Text("出站前自动脱敏", fontSize = 13.sp, color = Sub2) }
        item {
            Card(shape = RoundedCornerShape(16.dp), colors = card()) {
                Column(Modifier.padding(16.dp)) {
                    ToggleRow("启用脱敏", "总开关", p.enabled) { p = p.copy(enabled = it); PrivacyStore.save(activity, p) }
                    Divider(Modifier.padding(vertical = 6.dp))
                    ToggleRow("邮箱", "mask Emails", p.maskEmails) { p = p.copy(maskEmails = it); PrivacyStore.save(activity, p) }
                    ToggleRow("手机号", "mask Phones", p.maskPhones) { p = p.copy(maskPhones = it); PrivacyStore.save(activity, p) }
                    ToggleRow("座机", "mask Landlines", p.maskLandlines) { p = p.copy(maskLandlines = it); PrivacyStore.save(activity, p) }
                    ToggleRow("银行卡", "mask BankCards", p.maskBankCards) { p = p.copy(maskBankCards = it); PrivacyStore.save(activity, p) }
                    ToggleRow("身份证", "mask Ids", p.maskIds) { p = p.copy(maskIds = it); PrivacyStore.save(activity, p) }
                    ToggleRow("API Key", "mask ApiKeys", p.maskApiKeys) { p = p.copy(maskApiKeys = it); PrivacyStore.save(activity, p) }
                }
            }
        }
    }
}

@Composable
private fun ToggleRow(title: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Txt2)
            Text(sub, fontSize = 12.sp, color = Sub2)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun Divider(m: Modifier = Modifier) {
    Box(m.fillMaxWidth().height(1.dp).background(Color(0xFFEFF1F4)))
}