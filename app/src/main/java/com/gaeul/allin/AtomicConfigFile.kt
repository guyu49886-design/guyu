package com.gaeul.allin

import android.annotation.TargetApi
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Same-directory, fsynced configuration replacement; never truncates the live file. */
internal object AtomicConfigFile {

    @JvmStatic
    @Throws(IOException::class)
    fun write(target: File, json: String) = write(target, json, false)

    /** Returns true only when a Win32 write-through rename already made metadata durable. */
    @JvmStatic
    @Throws(IOException::class)
    fun writeFence(target: File, text: String): Boolean {
        val windows = File.separatorChar == '\\' && !isAndroidRuntime(System.getProperty("java.vm.name", ""))
        write(target, text, windows)
        return windows
    }

    @Throws(IOException::class)
    private fun write(target: File, json: String, writeThrough: Boolean) {
        val absolute = target.absoluteFile
        val parent = absolute.parentFile
        if (parent == null || !parent.isDirectory) throw IOException("Configuration directory missing")
        val temporary = File.createTempFile("config-", ".tmp", parent)
        try {
            FileOutputStream(temporary).use { output ->
                output.write(json.toByteArray(Charsets.UTF_8))
                output.flush()
                output.fd.sync()
            }
            if (writeThrough) DesktopDurableReplace.replace(temporary, absolute)
            else replace(temporary, absolute)
        } finally {
            // A failed replacement leaves the previous configuration untouched.
            if (temporary.exists()) temporary.delete()
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun replace(source: File, target: File) {
        if (source.canonicalFile.parentFile != target.canonicalFile.parentFile)
            throw IOException("Configuration replacement must stay in the same directory")
        // Android's Linux rename supports replacing an existing file, including API 24/25.
        if (source.renameTo(target)) return
        // java.nio.file is unavailable on Android 7.x. Keep all such references in a
        // separate desktop-only class and fail closed on Android if rename failed.
        if (isAndroidRuntime(System.getProperty("java.vm.name", "")))
            throw IOException("Atomic configuration rename failed")
        DesktopMove.replace(source, target)
    }

    @JvmStatic
    fun isAndroidRuntime(vmName: String?): Boolean =
        "Dalvik" == vmName || "ART" == vmName

    @TargetApi(26)
    private object DesktopMove {
        @Throws(IOException::class)
        fun replace(source: File, target: File) {
            // On Windows File.renameTo refuses an existing destination. OpenJDK's
            // atomic move uses replacement semantics. Unsupported filesystems fail
            // without falling back to deleting or copying over the live file.
            var attempt = 0
            while (true) {
                try {
                    Files.move(
                        source.toPath(), target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE
                    )
                    return
                } catch (denied: AccessDeniedException) {
                    // Windows readers/virus scanners may briefly hold a handle without
                    // delete sharing. Retry only while both files remain ordinary files;
                    // a permanent denial still fails without altering the destination.
                    if (attempt >= 49 || !source.isFile || !target.isFile) throw denied
                    try {
                        Thread.sleep(10)
                    } catch (interrupted: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw IOException("Interrupted while replacing configuration", interrupted)
                    }
                    attempt++
                }
            }
        }
    }
}