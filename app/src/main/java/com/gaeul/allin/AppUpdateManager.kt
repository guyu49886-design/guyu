package com.gaeul.allin

import android.app.Activity
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import com.gaeul.allin.json.JSONObject
import java.io.IOException

/** Independent update preferences; never touches config.json or account credentials. */
internal object AppUpdateManager {
    const val PREFS = "allin_app_updates"

    @JvmField
    val JOB_ID: Int = 0x414C5501

    private var instance: AppUpdateCore? = null

    fun interface Callback {
        fun done(result: JSONObject)
    }

    @JvmStatic
    fun core(context: Context): AppUpdateCore {
        synchronized(AppUpdateManager::class.java) {
            var existing = instance
            if (existing == null) {
                var app = context.applicationContext ?: context
                val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                var code = 0
                var name = ""
                try {
                    val p = app.packageManager.getPackageInfo(app.packageName, 0)
                    code = p.versionCode
                    name = p.versionName ?: ""
                } catch (ignored: Exception) { }
                existing = AppUpdateCore(
                    object : AppUpdateCore.Store {
                        override fun read(): JSONObject =
                            try {
                                AppUpdateCore.`object`(prefs.getString("state", "{}"))
                            } catch (invalid: Exception) {
                                JSONObject()
                            }

                        override fun write(state: JSONObject) {
                            if (!prefs.edit().putString("state", state.toString()).commit())
                                throw IOException("update preferences not saved")
                        }
                    },
                    AppUpdateTransport(),
                    { System.currentTimeMillis() },
                    code,
                    name
                )
                instance = existing
            }
            return existing
        }
    }

    @JvmStatic
    fun check(context: Context, manual: Boolean, callback: Callback?) {
        val core = core(context)
        Thread({
            val result = core.check(manual)
            if (!result.optBoolean("busy") && !result.optBoolean("cached") &&
                result.optString("error").isEmpty()
            ) schedule(context, true)
            callback?.done(result)
        }, "AllIn-UpdateCheck").start()
    }

    @JvmStatic
    fun openBrowser(context: Context): Boolean =
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(AppUpdateCore.DOWNLOAD))
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (unavailable: Exception) {
            false
        }

    @JvmStatic
    fun nextDelay(state: JSONObject, now: Long): Long {
        if (state.optBoolean("busy")) return 30000
        val last = state.optLong("lastChecked", 0)
        if (last > now) return 1000
        val next = if (last > 0) last + AppUpdateCore.INTERVAL
        else now + if (state.optString("error").isEmpty()) AppUpdateCore.INTERVAL else AppUpdateCore.ERROR_BACKOFF
        val retry = state.optLong("retryAfter", 0)
        val adjusted = if (retry > now && retry - now <= AppUpdateCore.MAX_BACKOFF) maxOf(next, retry) else next
        return maxOf(1000, minOf(AppUpdateCore.MAX_BACKOFF, adjusted - now))
    }

    @JvmStatic
    fun schedule(context: Context) = schedule(context, false)

    @JvmStatic
    fun schedule(context: Context, reset: Boolean) {
        try {
            val jobs = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            val component = ComponentName(context, AppUpdateJobService::class.java)
            val existing = jobs.getPendingJob(JOB_ID)
            val state = core(context).snapshot(false)
            if (!reset && existing != null && !existing.isPeriodic && component == existing.service) return
            jobs.schedule(
                JobInfo.Builder(JOB_ID, component)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .setMinimumLatency(nextDelay(state, System.currentTimeMillis()))
                    .build()
            )
        } catch (ignored: Exception) {
            // Opening the app still supplements system-delayed checks.
        }
    }
}