package app.quietrelay.android

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context

class RetentionJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        (application as QuietRelayApp).relay.cleanExpired { jobFinished(params, false) }
        return true
    }
    override fun onStopJob(params: JobParameters) = true

    companion object {
        fun sync(context: Context, days: Int) = runCatching {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return@runCatching
            if (days == 0) scheduler.cancel(3204)
            else if (scheduler.getPendingJob(3204) == null) {
                scheduler.schedule(JobInfo.Builder(3204, ComponentName(context, RetentionJob::class.java))
                    .setPersisted(true).setPeriodic(24L * HOUR).build())
            }
        }
    }
}
