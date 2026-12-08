package com.gaeul.allin

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Arrays

internal object AccountExportDocument {

    @JvmStatic
    @Throws(IOException::class)
    fun writeAndVerify(resolver: ContentResolver, uri: Uri, bytes: ByteArray?) {
        if (bytes == null || bytes.isEmpty()) throw IOException("no export data")
        resolver.openOutputStream(uri, "wt").use { out ->
            if (out == null) throw IOException()
            out.write(bytes)
            out.flush()
        }
        // Completion means exact persisted bytes, not an opened stream or a creation result.
        resolver.openInputStream(uri).use { input ->
            if (input == null) throw IOException()
            val back = AccountTransferCodec.readBounded(input)
            try {
                if (!Arrays.equals(bytes, back)) throw IOException()
            } finally {
                Arrays.fill(back, 0.toByte())
            }
        }
    }

    @JvmStatic
    fun removeOwnedEmpty(resolver: ContentResolver, uri: Uri, proposedName: String?): Boolean {
        // Do not delete user-named/reused files or a cloud provider's placeholders. The default
        // name contains a fresh random UUID, and only Android's local document providers qualify.
        val authority = uri.authority
        if (!("com.android.externalstorage.documents" == authority ||
                "com.android.providers.downloads.documents" == authority)
        ) return false
        if (proposedName == null ||
            !Regex("AllIn-[a-z0-9_-]+-[0-9]{8}-[0-9]{6}-[0-9a-f-]{36}[.]json").matches(proposedName)
        ) return false
        return try {
            resolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null, null, null
            ).use { row ->
                if (row == null || !row.moveToFirst() || proposedName != row.getString(0) ||
                    row.isNull(1) || row.getLong(1) != 0L
                ) return false
            }
            resolver.openInputStream(uri).use { input ->
                if (input == null || input.read() != -1) return false
            }
            DocumentsContract.deleteDocument(resolver, uri)
        } catch (denied: Exception) {
            false
        }
    }
}