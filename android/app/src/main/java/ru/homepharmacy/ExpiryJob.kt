package ru.homepharmacy

import android.app.*
import android.app.job.*
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.*
import ru.homepharmacy.data.*
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit

object Expiry {
    private const val CHANNEL = "expiry"
    private const val PERIODIC = 901
    private const val NOW = 902
    const val PACKAGE = "expiry_package"

    // Удаление и публикация уведомлений выполняются на главном потоке.
    private var deletionVersion = 0L

    internal suspend fun deletePackage(
        id: Int,
        delete: suspend (Int) -> Unit,
        cancelNotification: (Int) -> Unit
    ) {
        delete(id)
        deletionVersion++
        cancelNotification(id)
    }

    fun allowed(context: Context): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(
            CHANNEL, "Сроки годности", NotificationManager.IMPORTANCE_DEFAULT
        ))
        return manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun schedule(context: Context) {
        val jobs = context.getSystemService(JobScheduler::class.java)
        val service = ComponentName(context, ExpiryJob::class.java)
        if (jobs.getPendingJob(PERIODIC) == null) {
            jobs.schedule(JobInfo.Builder(PERIODIC, service)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(TimeUnit.HOURS.toMillis(3)).setPersisted(true).build())
        }
        jobs.schedule(JobInfo.Builder(NOW, service)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build())
    }

    fun stop(context: Context) {
        val jobs = context.getSystemService(JobScheduler::class.java)
        jobs.cancel(PERIODIC)
        jobs.cancel(NOW)
        context.getSystemService(NotificationManager::class.java).cancelAll()
    }

    suspend fun check(app: App) {
        val token = app.tokenStore.token.value ?: return
        if (!allowed(app)) return
        val settings = app.api.settings()
        if (!settings.notificationsEnabled || token != app.tokenStore.token.value) return
        val user = app.api.me().id
        // Если за время запроса удалили упаковку, перечитываем список.
        var version: Long
        var items: List<PackageItem>
        do {
            version = deletionVersion
            items = app.api.packages("expiring", null)
        } while (version != deletionVersion && token == app.tokenStore.token.value)
        if (token != app.tokenStore.token.value || !allowed(app)) return

        // Обе задачи выполняют этот участок на главном потоке без приостановки.
        val today = LocalDate.now(ZoneId.of("Europe/Moscow")).toString()
        val prefs = app.getSharedPreferences("expiry_history", Context.MODE_PRIVATE)
        val sent = prefs.getStringSet(today, emptySet()).orEmpty().toMutableSet()
        val manager = app.getSystemService(NotificationManager::class.java)
        for (item in items) {
            val key = "$user/${item.id}"
            if (!shouldNotify(item, settings.thresholdDays, key in sent)) continue
            val intent = Intent(app, MainActivity::class.java)
                .putExtra(PACKAGE, item.id)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val action = PendingIntent.getActivity(app, item.id, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val notification = Notification.Builder(app, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(item.medicineName)
                .setContentText("Срок годности до ${formatDate(item.expiryDate)} · Упаковка № ${item.id}")
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setContentIntent(action).setAutoCancel(true).build()
            manager.notify(item.id, notification)
            sent.add(key)
            prefs.edit().clear().putStringSet(today, sent.toSet()).apply()
        }
    }
}

class ExpiryJob : JobService() {
    private val tasks = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        tasks[params.jobId] = CoroutineScope(Dispatchers.Main).launch {
            var retry = false
            try {
                Expiry.check(application as App)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                retry = e is java.io.IOException
                Log.w("ExpiryJob", "Проверка не выполнена: ${e.javaClass.simpleName}")
            } finally {
                if (isActive) {
                    tasks.remove(params.jobId)
                    jobFinished(params, retry)
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        tasks.remove(params.jobId)?.cancel()
        return true
    }
}
