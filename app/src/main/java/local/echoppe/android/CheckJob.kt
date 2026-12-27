package local.echoppe.android

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import local.echoppe.core.Settings
import local.echoppe.core.Versions

/** Looks for updates while nobody has the store open, tells about them, or installs them if that is wanted. */
class CheckJob : JobService() {
    private var scope: CoroutineScope? = null

    override fun onStartJob(params: JobParameters): Boolean {
        Store.init(this)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { own ->
            own.launch {
                Store.check()
                delay(1000) // for the list to be worked out
                val found = Store.state.value
                val installed = if (found.settings.automatic && found.access == Access.Ready) {
                    // Only what is newer for sure, from the source that is already followed
                    val sure = found.updates.filter { it.offer.news == Versions.News.Yes }
                    Store.update(sure, Way.Shizuku)
                    sure.filter { it.installed.name !in Store.state.value.failures }
                } else emptyList()
                News.show(this@CheckJob, found.updates - installed.toSet(), installed)
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        scope?.cancel()
        return true
    }

    companion object {
        fun schedule(context: Context, settings: Settings) {
            val jobs = context.getSystemService(JobScheduler::class.java)
            if (settings.hours <= 0) return jobs.cancel(1)
            jobs.schedule(
                JobInfo.Builder(1, ComponentName(context, CheckJob::class.java)).setPeriodic(settings.hours * 3_600_000L).setPersisted(true)
                    .setRequiredNetworkType(if (settings.unmetered) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
                    .setRequiresBatteryNotLow(true).build(),
            )
        }

        /** After an update of the store or a first start; one that is waiting keeps its time. */
        fun scheduleIfMissing(context: Context, settings: Settings) {
            if (context.getSystemService(JobScheduler::class.java).getPendingJob(1) == null) schedule(context, settings)
        }
    }
}

/** The one notification that the store has. */
internal object News {
    private const val CHANNEL = "updates"

    fun allowed(context: Context) = context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun show(context: Context, waiting: List<Update>, installed: List<Update>) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (waiting.isEmpty() && installed.isEmpty()) return manager.cancel(1)
        if (!allowed(context)) return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Updates", NotificationManager.IMPORTANCE_LOW))
        val names = { list: List<Update> -> list.joinToString(", ") { it.installed.label } }
        val title = if (waiting.isEmpty()) updated(installed.size) else if (waiting.size == 1) "1 update" else "${waiting.size} updates"
        val text = if (waiting.isEmpty()) names(installed) else names(waiting) + if (installed.isEmpty()) "" else "\n${updated(installed.size)}: ${names(installed)}"
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java).setAction(MainActivity.ACTION_UPDATES), PendingIntent.FLAG_IMMUTABLE)
        manager.notify(
            1, Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.sym_update).setContentTitle(title).setContentText(text.substringBefore('\n'))
                .setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true).setNumber(waiting.size).build(),
        )
    }

    private fun updated(count: Int) = if (count == 1) "1 app was updated" else "$count apps were updated"

    fun clear(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(1)
}
