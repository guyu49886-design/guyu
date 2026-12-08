package com.gaeul.allin;

import com.gaeul.allin.json.JSONArray;
import com.gaeul.allin.json.JSONObject;

/**
 * OpenCode Zen 免费模型供应商（免登录，唯一凭据是 public）。
 *
 * <p>Zen 的免费层只认 OpenCode 自己的 TLS 握手指纹，JVM 无法呈现，因此真正的伪装由随包的
 * 本机中继 {@link ZenBridge} 完成；这里只负责供应商条目、种子模型与配置迁移。
 */
final class ZenProvider {

    static final String ID = "opencode-zen-free";
    static final String NAME = "OpenCode Zen Free";
    /** 供应商配置里的上游地址，仅供展示与目录探测；实际聊天走本机中继。 */
    static final String BASE = "https://opencode.ai/inference/openai/v1";
    /** 本机中继端口，仅监听 127.0.0.1。 */
    static final int PORT = 3428;
    static final String PUBLIC_KEY = "public";

    /** Zen 2026-12-03 的免费模型，首次安装时写入；在线列表可另行刷新。 */
    private static final String[] SEED_MODELS = {
            "big-pickle",
            "deepseek-v4.1-flash-free",
            "flint-40b-free",
            "hy4-flash-free",
            "iceman-free",
            "mimo-v2.6-flash-free",
            "nemotron-3.5-lightning-free",
            "nemotron-3.5-super-vl-free",
            "seaglass-alpha-free",
    };

    private ZenProvider() {
    }

    static JSONObject seed() {
        JSONObject p = new JSONObject();
        p.put("id", ID);
        p.put("name", NAME);
        p.put("status", "ported");
        p.put("plugin", "packages/zen-free");
        p.put("baseUrl", BASE);
        p.put("protocol", "openai");
        p.put("note", "OpenCode Zen 免费模型（public 凭证，免登录）；由本机中继伪装 OpenCode 客户端，"
                + "只服务 Zen 当前免费列表内的模型");
        p.put("enabled", true);
        JSONArray models = new JSONArray();
        for (String m : SEED_MODELS) models.put(m);
        p.put("models", models);
        JSONArray keys = new JSONArray();
        keys.put(PUBLIC_KEY);
        p.put("keys", keys);
        p.put("accounts", new JSONArray());
        return p;
    }

    /**
     * 把供应商补进配置：缺则整条加入；已存在则补齐被默认表合并清掉的 keys / models。
     * 返回 true 表示配置有变化，调用方负责保存。
     */
    static boolean migrate(JSONObject staged) {
        if (staged == null) return false;
        JSONArray providers = staged.optJSONArray("providers");
        if (providers == null) {
            providers = new JSONArray();
            staged.put("providers", providers);
        }
        JSONObject existing = null;
        for (int i = 0; i < providers.length(); i++) {
            JSONObject p = providers.optJSONObject(i);
            if (p != null && ID.equals(p.optString("id", ""))) {
                existing = p;
                break;
            }
        }
        if (existing == null) {
            providers.put(seed());
            return true;
        }
        boolean changed = false;
        if (!existing.has("enabled")) { existing.put("enabled", true); changed = true; }
        if (!existing.has("status")) { existing.put("status", "ported"); changed = true; }
        if (!existing.has("plugin")) { existing.put("plugin", "packages/zen-free"); changed = true; }
        if (!BASE.equals(existing.optString("baseUrl", ""))) { existing.put("baseUrl", BASE); changed = true; }
        if (!"openai".equals(existing.optString("protocol", ""))) { existing.put("protocol", "openai"); changed = true; }
        JSONArray keys = existing.optJSONArray("keys");
        if (keys == null || keys.length() == 0) {
            JSONArray next = new JSONArray();
            next.put(PUBLIC_KEY);
            existing.put("keys", next);
            changed = true;
        }
        JSONArray models = existing.optJSONArray("models");
        if (models == null || models.length() == 0) {
            JSONArray next = new JSONArray();
            for (String m : SEED_MODELS) next.put(m);
            existing.put("models", next);
            changed = true;
        }
        if (!existing.has("accounts")) { existing.put("accounts", new JSONArray()); changed = true; }
        return changed;
    }
}
