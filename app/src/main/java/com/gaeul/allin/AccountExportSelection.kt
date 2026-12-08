package com.gaeul.allin

import com.gaeul.allin.json.JSONArray
import com.gaeul.allin.json.JSONObject
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Arrays
import java.util.Collections
import java.util.Set

/** A volatile export recipe. Retaining it does not retain plaintext credentials. */
internal class AccountExportSelection(
    revision: ByteArray,
    rows: List<AccountTransferCodec.Entry>,
    indexes: MutableSet<Int>
) {
    private val initialRevision: ByteArray = revision.clone()
    private val selected: MutableMap<Int, String> = LinkedHashMap()

    init {
        for (row in rows) if (indexes.contains(row.index)) selected[row.index] = fingerprint(row)
        if (selected.isEmpty() || selected.size != indexes.size) throw changed()
    }

    fun size(): Int = selected.size

    @Throws(Exception::class)
    fun prepare(backend: AccountTransferPlan.Backend): ByteArray {
        // A config write between readConfig and export is fenced again by the backend.
        // One retry handles a concurrent write without revalidating stale credentials.
        var attempt = 0
        while (attempt < 2) {
            val config = backend.readConfig()
            try {
                val revision = AccountTransferCodec.digest(config)
                val indexes: MutableSet<Int> =
                    if (MessageDigest.isEqual(initialRevision, revision)) LinkedHashSet(selected.keys)
                    else resolve(AccountTransferCodec.exportEntries(JSONObject(AccountTransferCodec.decode(config))))
                try {
                    val bytes = backend.export(revision, indexes, System.currentTimeMillis())
                    if (bytes == null || bytes.isEmpty()) throw IOException("empty prepared export")
                    if (bytes.size > AccountTransferCodec.MAX_BYTES) {
                        Arrays.fill(bytes, 0.toByte())
                        throw IOException("oversize export")
                    }
                    return bytes
                } catch (e: AccountTransferCodec.TransferException) {
                    if (attempt != 0) throw e
                    val latest = backend.readConfig()
                    try {
                        if (MessageDigest.isEqual(revision, AccountTransferCodec.digest(latest))) throw e
                    } finally {
                        Arrays.fill(latest, 0.toByte())
                    }
                }
            } finally {
                Arrays.fill(config, 0.toByte())
            }
            attempt++
        }
        throw changed()
    }

    private fun resolve(rows: List<AccountTransferCodec.Entry>): MutableSet<Int> {
        val wanted = HashSet(selected.values)
        // Selection indexes alone are no longer safe when the configuration changes.
        if (wanted.size != selected.size) throw changed()
        val matches = HashMap<String, Int>()
        for (row in rows) {
            val key = fingerprint(row)
            if (wanted.contains(key) && matches.put(key, row.index) != null) throw changed()
        }
        if (matches.size != selected.size) throw changed()
        return LinkedHashSet(matches.values)
    }

    companion object {
        private fun changed(): AccountTransferCodec.TransferException =
            AccountTransferCodec.invalid("所选账号或密钥已变化，请返回重新选择后再导出")

        private fun fingerprint(row: AccountTransferCodec.Entry): String {
            val source = StringBuilder()
            appendCanonical(source, row.value)
            val bytes = source.toString().toByteArray(StandardCharsets.UTF_8)
            try {
                return "${row.provider}:${row.kind}:${Arrays.toString(AccountTransferCodec.digest(bytes))}"
            } finally {
                Arrays.fill(bytes, 0.toByte())
            }
        }

        private fun appendCanonical(out: StringBuilder, value: Any?) {
            if (value is JSONObject) {
                val keys = ArrayList<String>()
                val it = value.keys()
                while (it.hasNext()) keys.add(it.next())
                Collections.sort(keys)
                out.append('{')
                for (key in keys) {
                    out.append(JSONObject.quote(key)).append(':')
                    appendCanonical(out, value.opt(key))
                    out.append(',')
                }
                out.append('}')
            } else if (value is JSONArray) {
                out.append('[')
                var i = 0
                while (i < value.length()) {
                    appendCanonical(out, value.opt(i))
                    out.append(',')
                    i++
                }
                out.append(']')
            } else if (value is String) {
                out.append(JSONObject.quote(value))
            } else {
                out.append(value?.toString() ?: "null")
            }
        }
    }
}