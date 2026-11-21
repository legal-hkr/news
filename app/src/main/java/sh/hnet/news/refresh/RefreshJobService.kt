package sh.hnet.news.refresh

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.NetworkCapabilities
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import java.util.concurrent.ConcurrentHashMap
import sh.hnet.news.NewsApplication
import sh.hnet.news.RefreshSettings

/**
 * Refresh in the background (SPEC §10.1, §14.5): one periodic job of the system's own scheduler,
 * with the network and charging conditions of the settings. The system picks the moment; nothing
 * is shown. Kept across restarts of the phone.
 *
 * Never while the app is on screen (the owner's rule of 21 Nov 2026): articles that arrive unseen
 * would join the list and go with "Mark all as read". A run due then is left out and made up for
 * by a one-time job when the app leaves the screen ([catchUp]); one under way when the app comes to
 * the screen is stopped there, keeping what it fetched.
 */
class RefreshJobService : JobService() {
    /** Per job (the periodic one and a catch-up may run at once): its coroutine, and the refresh it started – the only one it may stop. */
    private val waiting = ConcurrentHashMap<Int, Job>()
    private val own = ConcurrentHashMap<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        val app = application as NewsApplication
        if (app.onScreen) {
            app.missedRefresh()
            return false
        }
        waiting[params.jobId] = app.appScope.launch {
            // A refresh by the user may be under way (one feed, perhaps): the background one comes after it, not instead of it
            var refresh = app.refresher.start(background = true)
            while (refresh == null) {
                app.refresher.current()?.join() ?: yield()
                // The app may have come to the screen meanwhile
                if (app.onScreen) {
                    app.missedRefresh()
                    finish(params)
                    return@launch
                }
                refresh = app.refresher.start(background = true)
            }
            own[params.jobId] = refresh
            app.backgroundRefresh = refresh
            // The app came to the screen between the check above and this line: MainActivity.onStart could not stop it yet
            if (app.onScreen) {
                app.missedRefresh()
                refresh.cancel()
            }
            refresh.join()
            if (app.backgroundRefresh === refresh) app.backgroundRefresh = null
            finish(params)
        }
        return true
    }

    private fun finish(params: JobParameters) {
        waiting.remove(params.jobId)
        own.remove(params.jobId)
        jobFinished(params, false)
    }

    /**
     * The conditions are gone (the network changed, the time ran out): what was fetched stays. The
     * periodic job comes again by itself; a catch-up asks to be tried again, as it would not.
     */
    override fun onStopJob(params: JobParameters): Boolean {
        waiting.remove(params.jobId)?.cancel()
        own.remove(params.jobId)?.cancel()
        return params.jobId == CATCH_UP_ID
    }

    companion object {
        private const val JOB_ID = 1
        /** The one-time run that makes up for one left out while the app was on screen. */
        private const val CATCH_UP_ID = 2

        /** Makes up for a background refresh left out while the app was on screen: once, as soon as the settings' conditions allow. */
        fun catchUp(context: Context, settings: RefreshSettings) {
            if (settings.intervalHours == 0) return
            context.getSystemService(JobScheduler::class.java).schedule(
                JobInfo.Builder(CATCH_UP_ID, ComponentName(context, RefreshJobService::class.java))
                    .setRequiredNetworkType(if (settings.unmeteredOnly) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
                    .setRequiresCharging(settings.chargingOnly)
                    .build(),
            )
        }

        /** Brings the scheduled job in line with the settings; leaves a job that already matches alone, so its period isn't restarted. */
        fun schedule(context: Context, settings: RefreshSettings) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (settings.intervalHours == 0) {
                scheduler.cancel(JOB_ID)
                scheduler.cancel(CATCH_UP_ID)
                return
            }
            val period = settings.intervalHours * 60 * 60 * 1000L
            val network = if (settings.unmeteredOnly) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY
            val pending = scheduler.getPendingJob(JOB_ID)
            val unmetered = pending?.requiredNetwork?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
            if (pending != null && pending.intervalMillis == period && unmetered == settings.unmeteredOnly && pending.isRequireCharging == settings.chargingOnly) return
            // A catch-up waiting with the conditions that were: the next one comes with the new ones
            scheduler.cancel(CATCH_UP_ID)
            scheduler.schedule(
                JobInfo.Builder(JOB_ID, ComponentName(context, RefreshJobService::class.java))
                    .setPeriodic(period)
                    .setRequiredNetworkType(network)
                    .setRequiresCharging(settings.chargingOnly)
                    .setPersisted(true)
                    .build(),
            )
        }
    }
}
