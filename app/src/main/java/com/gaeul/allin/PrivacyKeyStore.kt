package com.gaeul.allin

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.security.SecureRandom

/** Installation-scoped key. A missing key is created only while holding the lock. */
internal class PrivacyKeyStore : PrivacyMasker.KeyProvider {

    fun interface RandomSource {
        fun nextBytes(bytes: ByteArray)
    }

    private val dir: File
    private val random: RandomSource
    private var cached: ByteArray? = null

    constructor(dir: File?) : this(dir, RandomSource { bytes -> SecureRandom().nextBytes(bytes) })

    constructor(dir: File?, random: RandomSource?) {
        if (dir == null || random == null) throw IllegalArgumentException("Invalid privacy key configuration")
        this.dir = dir
        this.random = random
    }

    override fun key(): ByteArray {
        synchronized(PROCESS_LOCK) {
            cached?.let { return it.clone() }
            try {
                if (!dir.isDirectory) throw IOException()
                val lockPath = File(dir, "privacy-mask.lock")
                RandomAccessFile(lockPath, "rw").use { lockFile ->
                    lockFile.channel.use { channel ->
                        channel.lock().use {
                            privateFile(lockPath)
                            val target = File(dir, "privacy-mask.key")
                            if (!target.exists()) {
                                val generated = ByteArray(32)
                                random.nextBytes(generated)
                                val temp = File.createTempFile("privacy-mask-", ".tmp", dir)
                                try {
                                    privateFile(temp)
                                    FileOutputStream(temp).use { out ->
                                        out.write(generated)
                                        out.fd.sync()
                                    }
                                    if (!temp.renameTo(target)) throw IOException()
                                } finally {
                                    temp.delete()
                                    generated.fill(0)
                                }
                            }
                            if (!target.isFile || target.length() != 32L) throw IOException()
                            privateFile(target)
                            val key = ByteArray(32)
                            FileInputStream(target).use { input ->
                                var n = 0
                                while (n < key.size) {
                                    val read = input.read(key, n, key.size - n)
                                    if (read == -1) break
                                    n += read
                                }
                                if (n != key.size || input.read() != -1) throw IOException()
                            }
                            cached = key
                            return key.clone()
                        }
                    }
                }
            } catch (e: Exception) {
                throw PrivacyMasker.PrivacyException()
            }
        }
    }

    companion object {
        private val PROCESS_LOCK = Any()

        @JvmStatic
        @Throws(IOException::class)
        fun privateFile(file: File) {
            if (File.separatorChar == '\\') {
                privateWindowsFile(file)
                return
            }
            if (!file.setReadable(false, false) || !file.setWritable(false, false) ||
                !file.setExecutable(false, false) || !file.setReadable(true, true) ||
                !file.setWritable(true, true)
            ) throw IOException()
        }

        // ACL types are absent from Android's API, so resolve them only on Windows.
        @Suppress("UNCHECKED_CAST", "RAW_TYPES")
        @Throws(IOException::class)
        private fun privateWindowsFile(file: File) {
            try {
                val path = Class.forName("java.nio.file.Path")
                val files = Class.forName("java.nio.file.Files")
                val option = Class.forName("java.nio.file.LinkOption")
                val viewType = Class.forName("java.nio.file.attribute.AclFileAttributeView")
                val ownerView = Class.forName("java.nio.file.attribute.FileOwnerAttributeView")
                val principal = Class.forName("java.nio.file.attribute.UserPrincipal")
                val entry = Class.forName("java.nio.file.attribute.AclEntry")
                val entryType = Class.forName("java.nio.file.attribute.AclEntryType")
                val permission = Class.forName("java.nio.file.attribute.AclEntryPermission")
                val builder = Class.forName("java.nio.file.attribute.AclEntry\$Builder")
                val pathValue = File::class.java.getMethod("toPath").invoke(file)
                val options = java.lang.reflect.Array.newInstance(option, 0)
                val view = files.getMethod("getFileAttributeView", path, Class::class.java, options.javaClass)
                    .invoke(null, pathValue, viewType, options)
                    ?: throw IOException()
                val owner = ownerView.getMethod("getOwner").invoke(view) ?: throw IOException()
                val allow = java.lang.Enum.valueOf(entryType as Class<out Enum<*>>, "ALLOW")
                val b = entry.getMethod("newBuilder").invoke(null)
                builder.getMethod("setType", entryType).invoke(b, allow)
                builder.getMethod("setPrincipal", principal).invoke(b, owner)
                builder.getMethod("setPermissions", java.util.Set::class.java)
                    .invoke(b, java.util.EnumSet.allOf(permission as Class<out Enum<*>>))
                val ownerEntry = builder.getMethod("build").invoke(b)
                viewType.getMethod("setAcl", java.util.List::class.java)
                    .invoke(view, java.util.Collections.singletonList(ownerEntry))
                val acl = viewType.getMethod("getAcl").invoke(view) as java.util.List<*>
                if (acl.size != 1 || ownerEntry != acl[0] ||
                    owner != ownerView.getMethod("getOwner").invoke(view)
                ) throw IOException()
            } catch (e: Exception) {
                throw IOException(e)
            }
        }
    }
}