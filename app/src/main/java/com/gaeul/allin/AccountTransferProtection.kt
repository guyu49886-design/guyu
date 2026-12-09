package com.gaeul.allin

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.util.Arrays
import java.util.Comparator
import java.util.LinkedHashMap
import java.util.Locale
import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject

/** Carries only relevant spent/unknown credential digests, never a whole device's private fence file. */
internal class AccountTransferProtection private constructor() {

    companion object {
        const val FIELD: String = "transferRefreshFences"
        const val FILE: String = "refresh-uncertain.fence"
        const val PREFIX: String = "refresh-uncertain."
        const val SUFFIX: String = ".fence"

        @JvmField
        val MATERIAL: Array<String> = arrayOf(
            "access", "token", "refresh", "jwt", "idToken", "deviceToken", "deviceRefresh"
        )

        private const val HEX64 = "[0-9a-f]{64}"
        private const val MAX_FENCE_BYTES = 512 * 1024L
        private const val MAX_FIELD_ENTRIES = 2048

        @JvmStatic
        fun digest(provider: String?, value0: String?): String? {
            var value = value0 ?: return null
            if ("raccoon" == provider) {
                value = value.trim().replaceFirst(Regex("(?i)^Bearer\\s+"), "").trim()
            }
            if (value.isEmpty()) return null
            try {
                val md = MessageDigest.getInstance("SHA-256")
                md.update("allin-refresh-uncertain".toByteArray(StandardCharsets.UTF_8))
                for (part in arrayOf(provider ?: "", value)) {
                    md.update(0)
                    md.update(part.toByteArray(StandardCharsets.UTF_8))
                }
                val result = StringBuilder()
                for (b in md.digest()) result.append(String.format(Locale.US, "%02x", b.toInt() and 255))
                return result.toString()
            } catch (impossible: NoSuchAlgorithmException) {
                throw IllegalStateException("digest unavailable")
            }
        }

        @JvmStatic
        fun validate(account: JSONObject) {
            if (!account.has(FIELD)) return
            val map = account.optJSONObject(FIELD)
            if (map == null || map.length() > MAX_FIELD_ENTRIES) {
                throw AccountTransferCodec.invalid("迁移刷新保护记录无效")
            }
            val it = map.keys()
            while (it.hasNext()) {
                val key = it.next()
                val tag = map.opt(key)
                if (!key.matches(Regex(HEX64)) || tag !is String || !(tag == "unknown" || tag == "spent")) {
                    throw AccountTransferCodec.invalid("迁移刷新保护记录无效")
                }
            }
        }

        @JvmStatic
        @Throws(IOException::class)
        fun read(file: File): Map<String, String> {
            val result = LinkedHashMap<String, String>()
            if (!file.exists()) return result
            if (!file.isFile || file.length() > MAX_FENCE_BYTES) {
                throw IOException("credential protection unavailable")
            }
            val bytes: ByteArray = FileInputStream(file).use { input: InputStream -> AccountTransferCodec.readBounded(input) }
            if (bytes.size > MAX_FENCE_BYTES) throw IOException("credential protection unavailable")
            for (line in String(bytes, StandardCharsets.US_ASCII).split("\n")) {
                if (line.trim().isEmpty()) continue
                val fields = line.trim().split(" ")
                val hash: String
                val tag: String
                if (fields.size == 1 && fields[0].matches(Regex(HEX64))) {
                    hash = fields[0]
                    tag = "unknown"
                } else if (fields.size == 2 && fields[1].matches(Regex(HEX64))) {
                    hash = fields[1]
                    tag = "unknown"
                } else if (fields.size == 3 && fields[2].matches(Regex(HEX64)) &&
                    (fields[0] == "u" || fields[0] == "s" || fields[0] == "unknown" || fields[0] == "spent")
                ) {
                    hash = fields[2]
                    tag = if (fields[0] == "s" || fields[0] == "spent") "spent" else "unknown"
                } else {
                    throw IOException("credential protection unavailable")
                }
                if (tag == "spent" || !result.containsKey(hash)) result[hash] = tag
            }
            return result
        }

        /** Read legacy shared fence plus every per-provider compartment in dir; fail closed if any file is damaged. */
        @JvmStatic
        @Throws(IOException::class)
        fun readAllFromDirectory(dir: File?): Map<String, String> {
            val combined = LinkedHashMap<String, String>()
            if (dir == null || !dir.exists()) return combined
            if (!dir.isDirectory) throw IOException("credential protection unavailable")
            mergeRecords(combined, read(File(dir, FILE)))
            val entries = dir.listFiles() ?: throw IOException("credential protection unavailable")
            Arrays.sort(entries, Comparator.comparing(File::getName))
            for (entry in entries) {
                val name = entry.name
                if (name.startsWith(PREFIX) && name.endsWith(SUFFIX) && name.length > PREFIX.length + SUFFIX.length) {
                    mergeRecords(combined, read(entry))
                }
            }
            return combined
        }

        private fun mergeRecords(target: MutableMap<String, String>, source: Map<String, String>) {
            for (e in source.entries) {
                if (e.value == "spent" || !target.containsKey(e.key)) target[e.key] = e.value
            }
        }

        @JvmStatic
        @Throws(IOException::class)
        fun decorate(original: JSONObject, nativeRecords: Map<String, String>): JSONObject {
            val config = AccountTransferCodec.copy(original)
            val ps = config.optJSONArray("providers")
            var i = 0
            while (ps != null && i < ps.length()) {
                val p = ps.optJSONObject(i) ?: run { i++; null } ?: continue
                val provider = p.optString("id")
                val aa = p.optJSONArray("accounts")
                var j = 0
                while (aa != null && j < aa.length()) {
                    val a = aa.optJSONObject(j)
                    j++
                    if (a == null) continue
                    validate(a)
                    val existing = a.optJSONObject(FIELD)
                    val own = if (existing == null) JSONObject() else AccountTransferCodec.copy(existing)
                    for (field in MATERIAL) {
                        val hash = digest(provider, a.optString(field)) ?: continue
                        val tag = nativeRecords[hash] ?: continue
                        own.put(hash, if (tag.startsWith("spent ") || tag == "spent") "spent" else "unknown")
                    }
                    if (own.length() > 0) a.put(FIELD, own)
                }
                i++
            }
            return config
        }

        @JvmStatic
        @Throws(IOException::class)
        fun decorateMiniMax(
            config: JSONObject,
            selected: Set<Int>,
            journal: MiniMaxRefreshJournal
        ): JSONObject {
            val copy = AccountTransferCodec.copy(config)
            val rows = AccountTransferCodec.exportEntries(copy)
            for (row in rows) {
                if (row.index !in selected || row.provider != "minimax-code" || row.kind != "accounts") continue
                val refresh = row.value.optString("refresh")
                if (refresh.isEmpty()) continue
                val tag = journal.protectionTag(refresh)
                if (tag.isEmpty()) continue
                val ps = copy.getJSONArray("providers")
                for (i in 0 until ps.length()) {
                    val p = ps.getJSONObject(i)
                    if (row.provider != p.optString("id")) continue
                    val aa = p.optJSONArray("accounts") ?: continue
                    for (j in 0 until aa.length()) {
                        val a = aa.optJSONObject(j) ?: continue
                        if (refresh != a.optString("refresh")) continue
                        val map = a.optJSONObject(FIELD) ?: JSONObject()
                        map.put(digest(row.provider, refresh), tag)
                        a.put(FIELD, map)
                    }
                }
            }
            return copy
        }

        @JvmStatic
        fun tag(config: JSONObject?, provider: String?, value: String?): String {
            val hash = digest(provider, value)
            if (hash == null || config == null) return ""
            var found = ""
            val ps = config.optJSONArray("providers")
            var i = 0
            while (ps != null && i < ps.length()) {
                val p = ps.optJSONObject(i)
                i++
                if (p == null || provider != p.optString("id")) continue
                val aa = p.optJSONArray("accounts") ?: continue
                for (j in 0 until aa.length()) {
                    val a = aa.optJSONObject(j) ?: continue
                    val map = a.optJSONObject(FIELD) ?: continue
                    when (map.optString(hash)) {
                        "spent" -> return "spent"
                        "unknown" -> found = "unknown"
                    }
                }
            }
            return found
        }

        @JvmStatic
        fun preserve(old: JSONObject?, incoming: JSONObject) {
            val a = old?.optJSONObject(FIELD)
            val b = incoming.optJSONObject(FIELD)
            if (a == null && b == null) return
            val merged = if (b == null) JSONObject() else AccountTransferCodec.copy(b)
            if (a != null) {
                val it = a.keys()
                while (it.hasNext()) {
                    val key = it.next()
                    if (!merged.has(key) || a.optString(key) == "spent") merged.put(key, a.opt(key))
                }
            }
            incoming.put(FIELD, merged)
            validate(incoming)
        }
    }
}