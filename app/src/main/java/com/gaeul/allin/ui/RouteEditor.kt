package com.gaeul.allin.ui

import org.json.JSONArray
import org.json.JSONObject

/** 路由组编辑与全量模型目录（原生 UI 侧）。 */
object RouteEditor {

    data class Full(var id: String, var name: String, var strategy: String, val targets: MutableList<String>)

    fun groups(ctx: android.content.Context): List<Full> {
        val cfg = GatewayBridge.loadConfig(ctx) ?: return emptyList()
        val arr = cfg.optJSONArray("groups") ?: return emptyList()
        val out = ArrayList<Full>()
        for (i in 0 until arr.length()) {
            val g = arr.optJSONObject(i) ?: continue
            val ts = ArrayList<String>()
            val ta = g.optJSONArray("targets")
            if (ta != null) for (j in 0 until ta.length()) ts.add(ta.optString(j))
            out.add(Full(g.optString("id"), g.optString("name"), g.optString("strategy", "order"), ts))
        }
        return out
    }

    private fun mutate(ctx: android.content.Context, fn: (MutableList<Full>) -> Boolean): Boolean {
        val cfg = GatewayBridge.loadConfig(ctx) ?: return false
        val list = groups(ctx).toMutableList()
        if (!fn(list)) return false
        val arr = JSONArray()
        for (g in list) {
            val o = JSONObject()
            o.put("id", g.id); o.put("name", g.name); o.put("strategy", g.strategy)
            val ta = JSONArray()
            for (t in g.targets) ta.put(t)
            o.put("targets", ta)
            arr.put(o)
        }
        cfg.put("groups", arr)
        return GatewayBridge.saveConfig(ctx, cfg)
    }

    fun create(ctx: android.content.Context, name: String, strategy: String): String {
        val id = "group-" + (System.currentTimeMillis() / 1000)
        mutate(ctx) { list -> list.add(Full(id, name, strategy, mutableListOf())); true }
        return id
    }

    fun delete(ctx: android.content.Context, id: String) = mutate(ctx) { list -> list.removeAll { it.id == id } }

    fun rename(ctx: android.content.Context, id: String, name: String) =
        mutate(ctx) { list -> list.find { it.id == id }?.let { it.name = name; true } ?: false }

    fun setStrategy(ctx: android.content.Context, id: String, strategy: String) =
        mutate(ctx) { list -> list.find { it.id == id }?.let { it.strategy = strategy; true } ?: false }

    fun addTarget(ctx: android.content.Context, id: String, target: String) =
        mutate(ctx) { list -> list.find { it.id == id }?.let { if (!it.targets.contains(target)) it.targets.add(target); true } ?: false }

    fun removeTarget(ctx: android.content.Context, id: String, target: String) =
        mutate(ctx) { list -> list.find { it.id == id }?.let { it.targets.remove(target); true } ?: false }

    fun move(ctx: android.content.Context, id: String, index: Int, delta: Int): Boolean = mutate(ctx) { list ->
        val g = list.find { it.id == id } ?: return@mutate false
        val to = index + delta
        if (to < 0 || to >= g.targets.size) return@mutate false
        val t = g.targets.removeAt(index)
        g.targets.add(to, t)
        true
    }

    data class ModelEntry(val providerId: String, val providerName: String, val model: String)

    /** 全部启用供应商的入池模型目录 */
    fun allModels(ctx: android.content.Context): List<ModelEntry> {
        val cfg = GatewayBridge.loadConfig(ctx) ?: return emptyList()
        val arr = cfg.optJSONArray("providers") ?: return emptyList()
        val out = ArrayList<ModelEntry>()
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            if (!p.optBoolean("enabled", false)) continue
            val pid = p.optString("id"); val pname = p.optString("name")
            val ms = p.optJSONArray("models") ?: continue
            for (j in 0 until ms.length()) out.add(ModelEntry(pid, pname, ms.optString(j)))
        }
        return out
    }
}
