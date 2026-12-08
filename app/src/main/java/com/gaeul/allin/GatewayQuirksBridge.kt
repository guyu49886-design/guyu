package com.gaeul.allin

import android.content.Context
import android.os.Build
import com.gaeul.allin.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

/** API 26+ updater classes remain isolated behind the guarded nested factory. */
internal abstract class GatewayQuirksBridge {

    abstract fun snapshot(): ProviderQuirks.Snapshot?
    abstract fun status(): JSONObject
    abstract fun check(): JSONObject
    abstract fun close()

    companion object {
        @JvmStatic
        @Throws(Exception::class)
        fun create(context: Context, builtin: ByteArray): GatewayQuirksBridge? {
            if (Build.VERSION.SDK_INT < 26) return null
            return Api26.create(context, builtin)
        }

        private object Api26 {
            @Throws(Exception::class)
            fun create(context: Context, builtin: ByteArray): GatewayQuirksBridge {
                var descriptor: ByteArray? = null
                try {
                    context.assets.open("quirks_trust.json").use { input ->
                        ByteArrayOutputStream().use { out ->
                            val b = ByteArray(1024)
                            var total = 0
                            while (true) {
                                val n = input.read(b)
                                if (n == -1) break
                                total += n
                                if (total > 8192) throw IOException("descriptor too large")
                                out.write(b, 0, n)
                            }
                            descriptor = out.toByteArray()
                        }
                    }
                } catch (missing: FileNotFoundException) {
                    // no distribution configured
                }
                val trust = QuirksUpdateController.TrustConfig.fromApkAsset(descriptor)
                val updater = QuirksUpdateController(
                    trust,
                    File(context.filesDir, "quirks-lkg.bin"),
                    builtin,
                    Build.VERSION.SDK_INT
                )
                return object : GatewayQuirksBridge() {
                    override fun snapshot(): ProviderQuirks.Snapshot? = updater.snapshot()
                    override fun status(): JSONObject = updater.status().toJson()
                    override fun check(): JSONObject = updater.check().toJson()
                    override fun close() { updater.close() }
                }
            }
        }
    }
}