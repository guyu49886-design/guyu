package com.gaeul.allin

import com.gaeul.allin.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream

/**
 * 跨 Activity 共享的网关口令读取（config.json 里的 server.authKey）。
 *
 * LocalBridge 需要它来给本机网关请求带上 Authorization，但 LocalBridge 是静态工具类，
 * 拿不到 Activity 的 getFilesDir()。这里由 App 启动时注入一次数据目录。
 */
internal object GatewayAuthKeyHolder {

    private var filesDir: File? = null
    private var cached: String? = null

    @JvmStatic
    @Synchronized
    fun init(dir: File?) {
        if (if (filesDir == null) dir != null else filesDir != dir) cached = null
        filesDir = dir
        GatewayManagementCredential.init(dir)
    }

    @JvmStatic
    @Synchronized
    fun get(): String {
        val cachedValue = cached
        if (cachedValue != null && cachedValue.isNotEmpty()) return cachedValue
        val dir = filesDir ?: return ""
        var input: FileInputStream? = null
        return try {
            val f = File(dir, "config.json")
            if (!f.exists()) return ""
            input = FileInputStream(f)
            val bo = ByteArrayOutputStream()
            val b = ByteArray(4096)
            while (true) {
                val n = input.read(b)
                if (n == -1) break
                bo.write(b, 0, n)
            }
            val c = JSONObject(String(bo.toByteArray(), Charsets.UTF_8))
            val server = c.optJSONObject("server")
            val k = server?.optString("authKey", "")?.trim() ?: ""
            cached = k
            k
        } catch (e: Throwable) {
            ""
        } finally {
            try {
                input?.close()
            } catch (ignored: Throwable) { }
        }
    }

    /** 网关口令被改过之后清掉缓存，下次重新读 */
    @JvmStatic
    @Synchronized
    fun invalidate() {
        cached = null
    }
}