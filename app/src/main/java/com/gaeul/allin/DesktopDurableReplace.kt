package com.gaeul.allin

import java.io.File
import java.io.IOException

/** Windows-only build/test support. JNA is a test runtime dependency, never shipped in the APK. */
internal object DesktopDurableReplace {

    @JvmStatic
    @Throws(IOException::class)
    fun replace(source: File, target: File) {
        if (File.separatorChar != '\\' ||
            AtomicConfigFile.isAndroidRuntime(System.getProperty("java.vm.name", "")))
            throw IOException("Windows write-through replacement is not available")
        try {
            // NIO directory force is not supported on Windows. Use the documented Win32 durable
            // rename instead: MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH, same volume only.
            // Missing native support fails closed; it never degrades to an unflushed rename.
            val library = Class.forName("com.sun.jna.NativeLibrary")
            val function = Class.forName("com.sun.jna.Function")
            val wide = Class.forName("com.sun.jna.WString")
            val kernel = library.getMethod("getInstance", String::class.java).invoke(null, "kernel32")
            val convention = function.getField("ALT_CONVENTION").getInt(null)
            val move = library.getMethod("getFunction", String::class.java, Int::class.javaPrimitiveType)
                .invoke(kernel, "MoveFileExW", convention)
            val from = wide.getConstructor(String::class.java).newInstance(source.absolutePath)
            val to = wide.getConstructor(String::class.java).newInstance(target.absolutePath)
            val result = function.getMethod("invokeInt", Array<Any>::class.java)
                .invoke(move, arrayOf<Any>(from, to, 0x1 or 0x8)) as Int
            if (result == 0) {
                val code = Class.forName("com.sun.jna.Native")
                    .getMethod("getLastError").invoke(null) as Int
                throw IOException("Windows write-through replacement failed ($code)")
            }
        } catch (failure: IOException) {
            throw failure
        } catch (unavailable: Exception) {
            throw IOException("Windows durable replacement unavailable", unavailable)
        }
    }
}