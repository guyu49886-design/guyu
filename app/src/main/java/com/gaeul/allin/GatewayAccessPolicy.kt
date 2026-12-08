package com.gaeul.allin

import java.net.URI

/** One route classification for auth and compatibility aliases. No implicit loopback privilege. */
internal object GatewayAccessPolicy {

    private val PROVIDER_ICON_STRICT = Regex("/provider-icons/[a-z0-9_-]+[.](svg|png)")
    private val HOST_IPV4_PART = Regex("[0-9]{1,3}")

    @JvmStatic
    fun canonical(path: String): String = if ("/responses" == path) "/v1/responses" else path

    @JvmStatic
    fun responses(path: String?): Boolean = "/responses" == path || "/v1/responses" == path

    @JvmStatic
    fun model(path: String?): Boolean {
        val p = canonical(path ?: return false)
        return "/v1/chat/completions" == p || "/v1/messages" == p ||
            "/v1/responses" == p || "/v1/models" == p ||
            "/v1/images/generations" == p || miniMaxMedia(p) ||
            "/backend-api/codex/responses" == p ||
            "/backend-api/codex/responses/compact" == p ||
            "/backend-api/codex/models" == p
    }

    @JvmStatic
    fun miniMaxMedia(path: String?): Boolean =
        path != null && ("/v1/images/edits" == path || "/v1/videos" == path ||
            path.startsWith("/v1/videos/"))

    @JvmStatic
    fun mediaIngress(path: String?): Boolean =
        "/v1/images/generations" == path || "/v1/images/edits" == path || "/v1/videos" == path

    @JvmStatic
    fun management(path: String?): Boolean =
        path != null && ("/api" == path || path.startsWith("/api/")) && "/api/health" != path

    @JvmStatic
    fun staticRoute(path: String?): Boolean =
        "/" == path || "/index.html" == path || "/dashboard.html" == path || "/licenses.html" == path ||
            "/icon.png" == path || "/favicon.ico" == path || "/favicon.png" == path ||
            (path != null && PROVIDER_ICON_STRICT.matches(path))

    @JvmStatic
    fun publicRoute(path: String?): Boolean =
        "/" == path || "/index.html" == path || "/dashboard.html" == path || "/licenses.html" == path ||
            "/icon.png" == path || "/favicon.ico" == path || "/favicon.png" == path ||
            "/auth/callback" == path || "/api/health" == path ||
            (path != null && PROVIDER_ICON_STRICT.matches(path))

    @JvmStatic
    fun known(path: String?): Boolean =
        model(path) || management(path) || publicRoute(path)

    @JvmStatic
    fun managementCredential(headers: Map<String, String>?): Boolean {
        if (headers == null) return false
        if (GatewayManagementCredential.matches(headers["x-all-in-management"])) return true
        val auth = headers["authorization"] ?: return false
        return auth.regionMatches(0, "Bearer ", 0, 7, ignoreCase = true) &&
            GatewayManagementCredential.matches(auth.substring(7).trim())
    }

    @JvmStatic
    fun hostAllowed(authority: String?): Boolean {
        if (authority == null || authority.isEmpty()) return false
        return try {
            val uri = URI("http://$authority")
            var host = uri.host
            if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null ||
                "" != uri.rawPath || host == null || uri.port < -1 || uri.port > 65535
            ) return false
            if ("localhost".equals(host, ignoreCase = true)) return true
            if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length - 1)
            if (host.indexOf(':') >= 0) return Regex("[0-9a-fA-F:.]+").matches(host)
            val parts = host.split(".").toTypedArray()  // 字面量点，等价 Java split("\\.", -1)
            if (parts.size != 4) return false
            for (p in parts) {
                if (!HOST_IPV4_PART.matches(p) || p.toInt() > 255) return false
            }
            true
        } catch (invalid: Exception) {
            false
        }
    }

    @JvmStatic
    fun originAllowed(headers: Map<String, String>?): Boolean {
        if (headers == null) return false
        val host = headers["host"]
        val origin = headers["origin"]
        if (host == null || !hostAllowed(host)) return false
        if (origin == null) return true // Native/SDK callers still need an actual credential.
        if ("null" == origin) return managementCredential(headers)
        return try {
            val u = URI(origin)
            val target = URI("http://$host")
            if ("http" != u.scheme || u.userInfo != null || u.rawQuery != null ||
                u.rawFragment != null || u.rawPath.isNotEmpty()
            ) return false
            val a = if (u.port < 0) 80 else u.port
            val b = if (target.port < 0) 80 else target.port
            u.host != null && u.host.equals(target.host, ignoreCase = true) && a == b
        } catch (invalid: Exception) {
            false
        }
    }
}