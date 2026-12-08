package com.gaeul.allin

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException

/** Bounded reads and fsynced, same-directory atomic writes. */
internal object BackupFiles {

    @JvmStatic
    @Throws(IOException::class)
    fun read(input: InputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        try {
            while (true) {
                val n = input.read(buffer)
                if (n == -1) break
                if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
                if (n > limit - total) throw IOException("size limit")
                total += n
                out.write(buffer, 0, n)
            }
            return out.toByteArray()
        } finally {
            EncryptedConfigBackup.clear(buffer)
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun readFile(file: File, limit: Int): ByteArray =
        FileInputStream(file).use { read(it, limit) }

    @JvmStatic
    @Throws(IOException::class)
    fun atomicWrite(target: File, data: ByteArray) {
        val temp = stage(target, data)
        try {
            AtomicConfigFile.replace(temp, target)
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun stage(target: File, data: ByteArray): File {
        val parent = target.absoluteFile.parentFile
        if (parent == null || !parent.isDirectory) throw IOException("missing directory")
        val temp = File.createTempFile("backup-", ".tmp", parent)
        var ready = false
        try {
            if (!AtomicConfigFile.isAndroidRuntime(System.getProperty("java.vm.name", "")) &&
                System.getProperty("os.name", "").startsWith("Windows")
            ) {
                WindowsPrivateFile.restrict(temp)
            } else if (!temp.setReadable(false, false) || !temp.setWritable(false, false) ||
                !temp.setReadable(true, true) || !temp.setWritable(true, true)
            ) throw IOException("permissions")
            FileOutputStream(temp).use { out ->
                out.write(data)
                out.flush()
                out.fd.sync()
            }
            ready = true
            return temp
        } finally {
            if (!ready) temp.delete()
        }
    }

    // Desktop-only: Windows File.setWritable toggles the DOS readonly attribute and
    // cannot implement POSIX owner-only permissions. Fail closed if ACLs are absent.
    @android.annotation.TargetApi(26)
    private object WindowsPrivateFile {
        @Throws(IOException::class)
        fun restrict(file: File) {
            val path: java.nio.file.Path = file.toPath()
            val view = java.nio.file.Files.getFileAttributeView(
                path, java.nio.file.attribute.AclFileAttributeView::class.java
            ) ?: throw IOException("private ACL unavailable")
            val owner = view.owner
            val entry = java.nio.file.attribute.AclEntry.newBuilder()
                .setType(java.nio.file.attribute.AclEntryType.ALLOW)
                .setPrincipal(owner)
                .setPermissions(java.util.EnumSet.allOf(java.nio.file.attribute.AclEntryPermission::class.java))
                .build()
            view.acl = java.util.Collections.singletonList(entry)
            val actual = view.acl
            if (actual.size != 1 ||
                actual[0].type() != java.nio.file.attribute.AclEntryType.ALLOW ||
                owner != actual[0].principal() ||
                !actual[0].permissions().containsAll(
                    java.util.EnumSet.allOf(java.nio.file.attribute.AclEntryPermission::class.java)
                )
            ) throw IOException("private ACL not applied")
        }
    }
}