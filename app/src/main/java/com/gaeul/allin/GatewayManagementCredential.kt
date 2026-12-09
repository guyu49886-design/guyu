package com.gaeul.allin

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale

/** Private management credential, deliberately independent of the inference configuration. */
internal object GatewayManagementCredential {
    private const val NAME = "gateway-management-credential"

    private var credential: String = ""
    private var initializedDirectory: File? = null
    private var error: String = "not_initialized"

    @JvmStatic
    @Synchronized
    fun init(filesDir: File?) {
        if (filesDir != null && filesDir.absoluteFile == initializedDirectory && credential.isNotEmpty()) return
        credential = ""
        initializedDirectory = null
        error = "management_credential_unavailable"
        if (filesDir == null) return
        var temporary: File? = null
        try {
            val dir = filesDir.canonicalFile
            if (!dir.isDirectory) return
            val target = File(dir, NAME)
            val lock = File(dir, NAME + ".lock")
            if (!safePath(lock)) return
            RandomAccessFile(lock, "rw").use { lockFile ->
                if (!privatePermissions(lock)) return
                lockFile.channel.lock().use {
                    if (!safePath(target)) return
                    if (target.exists()) {
                        credential = read(target)
                        if (credential.isNotEmpty()) {
                            initializedDirectory = filesDir.absoluteFile
                            error = ""
                        }
                        return
                    }
                    val random = ByteArray(32)
                    SecureRandom().nextBytes(random)
                    val hex = CharArray(64)
                    for (i in random.indices) {
                        val b = random[i].toInt() and 255
                        hex[i * 2] = ALPHABET[b ushr 4]
                        hex[i * 2 + 1] = ALPHABET[b and 15]
                    }
                    val created = File.createTempFile(".gateway-management-", ".tmp", dir)
                    temporary = created
                    if (!privatePermissions(created)) return
                    FileOutputStream(created).use { out ->
                        out.write(String(hex).toByteArray(Charsets.UTF_8))
                        out.flush()
                        out.fd.sync()
                    }
                    // All cooperating processes hold the lock; never replace an existing file.
                    if (!safePath(target) || target.exists() || !created.renameTo(target)) return
                    temporary = null
                    credential = read(target)
                    if (credential.isNotEmpty()) {
                        initializedDirectory = filesDir.absoluteFile
                        error = ""
                    }
                }
            }
        } catch (ignored: Exception) {
            credential = ""
        } finally {
            temporary?.delete()
        }
    }

    @JvmStatic
    @Synchronized
    fun get(): String = credential

    @JvmStatic
    @Synchronized
    fun error(): String = error

    @JvmStatic
    @Synchronized
    fun matches(presented: String?): Boolean {
        if (credential.isEmpty() || presented.isNullOrEmpty()) return false
        return try {
            MessageDigest.isEqual(
                credential.toByteArray(Charsets.UTF_8),
                presented.toByteArray(Charsets.UTF_8)
            )
        } catch (ignored: Exception) {
            false
        }
    }

    @Throws(Exception::class)
    private fun safePath(file: File): Boolean {
        if (file.absoluteFile != file.canonicalFile) return false
        // Canonical paths alone do not detect dangling links.
        if (System.getProperty("java.vm.name", "").lowercase(Locale.ROOT).contains("dalvik")) {
            val os = Class.forName("android.system.Os")
            try {
                os.getMethod("readlink", String::class.java).invoke(null, file.path)
                return false
            } catch (notLinkOrMissing: java.lang.reflect.InvocationTargetException) {
                return true
            }
        }
        val path = Class.forName("java.nio.file.Path")
        val value = File::class.java.getMethod("toPath").invoke(file)
        return !(Class.forName("java.nio.file.Files")
            .getMethod("isSymbolicLink", path).invoke(null, value) as Boolean)
    }

    private fun privatePermissions(file: File): Boolean {
        return try {
            PrivacyKeyStore.privateFile(file)
            true
        } catch (denied: java.io.IOException) {
            false
        }
    }

    @Throws(Exception::class)
    private fun read(file: File): String {
        if (!safePath(file) || !file.isFile || file.length() != 64L || !privatePermissions(file)) return ""
        val bytes = ByteArray(65)
        var length = 0
        FileInputStream(file).use { input ->
            while (length < bytes.size) {
                val n = input.read(bytes, length, bytes.size - length)
                if (n == -1) break
                length += n
            }
        }
        if (length != 64) return ""
        for (i in 0 until length) {
            val c = bytes[i].toInt() and 255
            val ok = (c >= '0'.code && c <= '9'.code) || (c >= 'a'.code && c <= 'f'.code)
            if (!ok) return ""
        }
        return String(bytes, 0, length, Charsets.UTF_8)
    }

    private val ALPHABET = "0123456789abcdef".toCharArray()
}