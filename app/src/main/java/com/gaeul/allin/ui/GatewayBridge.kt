package com.gaeul.allin.ui

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONObject
import java.io.File

/**
 * 原生 UI 与后端的桥接层（Kotlin）。
 * 直接读写 GatewayServer 使用的 config.json，并调用 AppUpdateCore 等既有 Java 能力，
 * 不经过 WebView 桥，避免原前端的卡顿路径。
 */
object GatewayBridge {

    fun configDir(ctx: Context): File = ctx.filesDir

    fun configFile(ctx: Context): File = File(ctx.filesDir, "config.json")

    fun loadConfig(ctx: Context): JSONObject? = try {
        val f = configFile(ctx)
        if (f.exists()) JSONObject(f.readText()) else null
    } catch (t: Throwable) { null }

    fun saveConfig(ctx: Context, cfg: JSONObject): Boolean = try {
        val f = configFile(ctx)
        val tmp = File(ctx.filesDir, "config.json.tmp")
        tmp.writeText(cfg.toString(2))
        if (f.exists()) f.delete()
        tmp.renameTo(f)
        true
    } catch (t: Throwable) { false }

    /** 网关监听端口 */
    fun serverPort(cfg: JSONObject?): Int = cfg?.optJSONObject("server")?.optInt("port", 3425) ?: 3425

    /** 网关鉴权 key */
    fun serverAuthKey(cfg: JSONObject?): String = cfg?.optJSONObject("server")?.optString("authKey", "") ?: ""

    /** 供应商统计 */
    data class ProviderStat(val total: Int, val enabled: Int, val accounts: Int, val models: Int)

    fun providerStats(cfg: JSONObject?): ProviderStat {
        val arr = cfg?.optJSONArray("providers") ?: return ProviderStat(0, 0, 0, 0)
        var enabled = 0; var accounts = 0; var models = 0
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            if (p.optBoolean("enabled", false)) enabled++
            accounts += p.optJSONArray("accounts")?.length() ?: 0
            models += p.optJSONArray("models")?.length() ?: 0
        }
        return ProviderStat(arr.length(), enabled, accounts, models)
    }

    /** 路由组统计 */
    data class GroupInfo(val id: String, val name: String, val size: Int, val strategy: String)

    fun routeGroups(cfg: JSONObject?): List<GroupInfo> {
        val arr = cfg?.optJSONArray("groups") ?: return emptyList()
        val out = ArrayList<GroupInfo>(arr.length())
        for (i in 0 until arr.length()) {
            val g = arr.optJSONObject(i) ?: continue
            out.add(GroupInfo(
                g.optString("id"), g.optString("name"),
                g.optJSONArray("targets")?.length() ?: 0,
                g.optString("strategy", "order")))
        }
        return out
    }

    /** 供应商明细（名称 + 启用 + 模型数） */
    data class ProviderRow(val id: String, val name: String, val enabled: Boolean, val models: Int, val accounts: Int, val custom: Boolean)

    fun providerRows(cfg: JSONObject?): List<ProviderRow> {
        val arr = cfg?.optJSONArray("providers") ?: return emptyList()
        val out = ArrayList<ProviderRow>(arr.length())
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            out.add(ProviderRow(
                p.optString("id"), p.optString("name"),
                p.optBoolean("enabled", false),
                p.optJSONArray("models")?.length() ?: 0,
                p.optJSONArray("accounts")?.length() ?: 0,
                p.optString("id").startsWith("custom-")))
        }
        return out
    }

    /** 启停供应商并落盘 */
    fun setProviderEnabled(ctx: Context, id: String, enabled: Boolean): Boolean {
        val cfg = loadConfig(ctx) ?: return false
        val arr = cfg.optJSONArray("providers") ?: return false
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            if (p.optString("id") == id) { p.put("enabled", enabled); return saveConfig(ctx, cfg) }
        }
        return false
    }

    /** 全局路由开关 */
    fun routingEnabled(cfg: JSONObject?): Boolean =
        cfg?.optJSONObject("routing")?.optBoolean("groupsEnabled", false) ?: false

    fun setRoutingEnabled(ctx: Context, enabled: Boolean): Boolean {
        val cfg = loadConfig(ctx) ?: return false
        val r = cfg.optJSONObject("routing") ?: return false
        r.put("groupsEnabled", enabled)
        return saveConfig(ctx, cfg)
    }
}
