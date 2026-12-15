package org.aerovision.hub

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context

class ControllerSyncJob : JobService() {
    private var current: JobParameters? = null
    override fun onStartJob(params: JobParameters): Boolean {
        val sync = (application as HubApplication).synchronization ?: return false
        current = params
        sync.backgroundPass { retry ->
            if (current === params) { current = null; jobFinished(params, retry) }
        }
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean { current = null; return true }
    companion object {
        private const val JOB_ID = 9011
        @Synchronized fun schedule(context: Context) {
            if (BuildConfig.CONTROLLER_PROJECT_ID.isEmpty() && (!BuildConfig.DEBUG || BuildConfig.CONTROLLER_HOST.isEmpty())) return
            val jobs = context.getSystemService(JobScheduler::class.java)
            if (jobs.getPendingJob(JOB_ID) == null) jobs.schedule(
                JobInfo.Builder(JOB_ID, ComponentName(context, ControllerSyncJob::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true)
                    .setMinimumLatency(1000).setBackoffCriteria(10_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL).build())
        }
    }
}
