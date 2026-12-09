package com.gaeul.allin

import android.app.job.JobParameters
import android.app.job.JobService

/** Inexact 9-hour network job. It only caches results; never opens a popup from background. */
class AppUpdateJobService : JobService() {
    private var worker: Thread? = null

    @Volatile
    private var generation: Long = 0

    override fun onStartJob(params: JobParameters): Boolean {
        val ticket = ++generation
        val thread = Thread({
            AppUpdateManager.core(applicationContext).check(false)
            if (ticket == generation) {
                jobFinished(params, false)
                AppUpdateManager.schedule(applicationContext, true)
            }
        }, "AllIn-UpdateJob")
        worker = thread
        thread.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        generation++
        worker?.interrupt()
        worker = null
        return true
    }

    override fun onDestroy() {
        generation++
        worker?.interrupt()
        worker = null
        super.onDestroy()
    }
}