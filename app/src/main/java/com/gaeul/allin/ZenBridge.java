package com.gaeul.allin;

import android.content.Context;

import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 拉起并守护 OpenCode Zen 的本机中继。
 *
 * <p>Zen 免费层按 TLS 握手指纹判定「是不是 OpenCode」，JVM 的 TLS 栈无法呈现那个指纹：
 * 无论请求头、请求体多正确，直连一律 429 FreeUsageLimitError。随包的 libzenbridge.so 是一个
 * 很小的 Go 程序，按 OpenCode（Bun）的握手参数拨号、在本地 127.0.0.1:3428 收普通 OpenAI 请求，
 * 再由它换头换体上行。供应商只需把上游地址指向这个中继。
 */
final class ZenBridge {

    static final String BASE = "http://127.0.0.1:" + ZenProvider.PORT;
    private static final String LOG = "zen-bridge.log";

    private static Process process;
    private static String failure = "";

    private ZenBridge() {
    }

    /** 中继的上游基址；返回 null 表示中继起不来（此时不要直连上游，只会拿到 429）。 */
    static String relayBase(Context context) {
        return ensure(context) ? BASE + "/v1" : null;
    }

    static synchronized boolean ensure(Context context) {
        if (healthy()) return true;
        if (process != null && !process.isAlive()) process = null;
        failure = "";
        if (context == null) {
            failure = "no context";
            return false;
        }
        try {
            File binary = new File(context.getApplicationInfo().nativeLibraryDir, "libzenbridge.so");
            if (!binary.isFile()) {
                failure = "relay binary missing";
                return false;
            }
            ProcessBuilder builder = new ProcessBuilder(
                    binary.getAbsolutePath(),
                    "-addr", "127.0.0.1:" + ZenProvider.PORT,
                    "-home", context.getFilesDir().getAbsolutePath());
            builder.redirectErrorStream(true);
            process = builder.start();
            drain(process.getInputStream(), new File(context.getFilesDir(), LOG));
            long deadline = System.currentTimeMillis() + 5000L;
            while (System.currentTimeMillis() < deadline) {
                if (healthy()) return true;
                if (!process.isAlive()) {
                    failure = "relay exited";
                    break;
                }
                try {
                    Thread.sleep(100L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        } catch (Throwable error) {
            failure = error.getClass().getSimpleName();
        }
        return healthy();
    }

    private static void drain(final InputStream stream, final File logFile) {
        Thread reader = new Thread(new Runnable() {
            public void run() {
                byte[] buffer = new byte[4096];
                java.io.FileOutputStream out = null;
                try {
                    out = new java.io.FileOutputStream(logFile, false);
                    int read;
                    while ((read = stream.read(buffer)) > 0) {
                        out.write(buffer, 0, read);
                        out.flush();
                    }
                } catch (Throwable ignored) {
                } finally {
                    try { stream.close(); } catch (Throwable ignored) { }
                    try { if (out != null) out.close(); } catch (Throwable ignored) { }
                }
            }
        }, "zen-bridge-log");
        reader.setDaemon(true);
        reader.start();
    }

    private static boolean healthy() {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(BASE + "/health").openConnection();
            connection.setConnectTimeout(400);
            connection.setReadTimeout(800);
            connection.setRequestProperty("Accept", "application/json");
            return connection.getResponseCode() == 200;
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    static synchronized void stop() {
        if (process != null) {
            try { process.destroy(); } catch (Throwable ignored) { }
            process = null;
        }
    }

    static synchronized String state() {
        if (healthy()) return "running";
        if (process != null && process.isAlive()) return "starting";
        return failure.isEmpty() ? "stopped" : "failed:" + failure;
    }
}
