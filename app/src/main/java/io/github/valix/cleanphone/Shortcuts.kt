package io.github.valix.cleanphone

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.StatusBarManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.TileService
import android.text.format.DateUtils
import android.widget.RemoteViews
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** When the phone was last cleaned and what it freed, kept so the home screen and widget can show it. */
object LastClean {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("lastClean", Context.MODE_PRIVATE)

    fun save(ctx: Context, result: String) {
        prefs(ctx).edit().putLong("at", System.currentTimeMillis()).putString("result", result).apply()
        CleanWidget.update(ctx)
    }

    fun at(ctx: Context) = prefs(ctx).getLong("at", 0L)

    /** e.g. "Last cleaned 2 days ago\nStorage freed: 1.2 GB …", or "" before the first clean. */
    fun summary(ctx: Context): String {
        val at = at(ctx)
        if (at == 0L) return ""
        val now = System.currentTimeMillis()
        val ago = if (now - at < DateUtils.MINUTE_IN_MILLIS) "just now"
            else DateUtils.getRelativeTimeSpanString(at, now, DateUtils.MINUTE_IN_MILLIS)
        val freed = prefs(ctx).getString("result", "")!!.lines().filter { it.contains("freed") }
        return "Last cleaned ${ago.toString().replaceFirstChar { it.lowercase() }}" +
            freed.joinToString("") { "\n$it" }
    }

    fun shortDate(ctx: Context): String {
        val at = at(ctx)
        return if (at == 0L) "Tap to clean" else "Cleaned " + SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(at))
    }
}

/** Opens Clean phone and starts the clean, for the tile, widget and reminder. */
fun cleanIntent(ctx: Context): Intent = Intent(ctx, MainActivity::class.java)
    .putExtra(MainActivity.EXTRA_CLEAN, true)
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

private fun cleanPending(ctx: Context, request: Int) =
    PendingIntent.getActivity(ctx, request, cleanIntent(ctx), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

/** Tile and widget are off until switched on in Options (their components start disabled in the manifest). */
object Shortcuts {
    private fun isOn(ctx: Context, cls: Class<*>) =
        ctx.packageManager.getComponentEnabledSetting(ComponentName(ctx, cls)) ==
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    private fun set(ctx: Context, cls: Class<*>, on: Boolean) = ctx.packageManager.setComponentEnabledSetting(
        ComponentName(ctx, cls),
        if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
        PackageManager.DONT_KILL_APP)

    fun tileOn(ctx: Context) = isOn(ctx, CleanTileService::class.java)
    fun widgetOn(ctx: Context) = isOn(ctx, CleanWidget::class.java)

    /** Switching on also offers to place it: Android 13+ adds the tile with one tap, launchers pin the widget. */
    fun setTile(act: Activity, on: Boolean) {
        set(act, CleanTileService::class.java, on)
        if (on && Build.VERSION.SDK_INT >= 33) runCatching {
            act.getSystemService(StatusBarManager::class.java).requestAddTileService(
                ComponentName(act, CleanTileService::class.java), "Clean",
                Icon.createWithResource(act, R.drawable.ic_sparkle), act.mainExecutor) {}
        }
    }

    fun setWidget(act: Activity, on: Boolean) {
        set(act, CleanWidget::class.java, on)
        if (!on) return
        // The launcher needs a moment to see the newly enabled widget before it can be pinned
        android.os.Handler(act.mainLooper).postDelayed({
            runCatching {
                val awm = act.getSystemService(AppWidgetManager::class.java)
                // Some launchers (Xiaomi) don't offer it: say where to find it instead
                if (!awm.isRequestPinAppWidgetSupported ||
                    !awm.requestPinAppWidget(ComponentName(act, CleanWidget::class.java), null, null))
                    android.widget.Toast.makeText(act, "Long-press the home screen → Widgets → Clean phone",
                        android.widget.Toast.LENGTH_LONG).show()
            }
        }, 800)
    }
}

/** Quick Settings tile: tap opens Clean phone and cleans. */
class CleanTileService : TileService() {
    override fun onClick() {
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(cleanPending(this, 1))
        else @Suppress("DEPRECATION") startActivityAndCollapse(cleanIntent(this))
    }
}

/** Home screen widget: the Clean button with the date of the last clean. */
class CleanWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, awm: AppWidgetManager, ids: IntArray) = update(ctx)

    companion object {
        fun update(ctx: Context) {
            val awm = AppWidgetManager.getInstance(ctx)
            val ids = runCatching { awm.getAppWidgetIds(ComponentName(ctx, CleanWidget::class.java)) }.getOrNull()
            if (ids == null || ids.isEmpty()) return
            val views = RemoteViews(ctx.packageName, R.layout.widget_clean).apply {
                setTextViewText(R.id.widgetSub, LastClean.shortDate(ctx))
                setOnClickPendingIntent(R.id.widgetRoot, cleanPending(ctx, 2))
            }
            awm.updateAppWidget(ids, views)
        }
    }
}

/**
 * Optional weekly reminder: a daily check posts a notification once a week since the last clean.
 * One-off jobs that book the next one, re-booked whenever the app opens: HyperOS dropped a periodic job after its first run.
 */
object Reminder {
    private const val JOB = 1
    private const val CHANNEL = "reminder"
    private const val WEEK = 7 * DateUtils.DAY_IN_MILLIS
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("reminder", Context.MODE_PRIVATE)

    fun isOn(ctx: Context) = prefs(ctx).getBoolean("on", false)

    fun set(act: Activity, on: Boolean) {
        prefs(act).edit().putBoolean("on", on).apply()
        if (!on) { act.getSystemService(JobScheduler::class.java).cancel(JOB); return }
        if (Build.VERSION.SDK_INT >= 33 &&
            act.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            act.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
        book(act)
    }

    /** Books the next daily check unless one is already waiting. */
    fun ensure(ctx: Context) {
        if (isOn(ctx) && ctx.getSystemService(JobScheduler::class.java).getPendingJob(JOB) == null) book(ctx)
    }

    fun book(ctx: Context) {
        ctx.getSystemService(JobScheduler::class.java).schedule(
            JobInfo.Builder(JOB, ComponentName(ctx, ReminderJob::class.java))
                .setMinimumLatency(DateUtils.DAY_IN_MILLIS)
                .setOverrideDeadline(DateUtils.DAY_IN_MILLIS + 6 * DateUtils.HOUR_IN_MILLIS)
                .setPersisted(true)
                .build())
    }

    fun check(ctx: Context) {
        if (!isOn(ctx)) return
        val now = System.currentTimeMillis()
        val last = maxOf(LastClean.at(ctx), prefs(ctx).getLong("remindedAt", 0L))
        if (now - last < WEEK) return
        if (last == 0L) { prefs(ctx).edit().putLong("remindedAt", now).apply(); return } // start counting from today
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Weekly reminder", NotificationManager.IMPORTANCE_DEFAULT))
        nm.notify(1, android.app.Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_sparkle)
            .setContentTitle("Time for a clean")
            .setContentText("It's been a week. Tap to clean the phone.")
            .setContentIntent(cleanPending(ctx, 3))
            .setAutoCancel(true)
            .build())
        prefs(ctx).edit().putLong("remindedAt", now).apply()
    }
}

class ReminderJob : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        Reminder.check(this)
        if (Reminder.isOn(this)) Reminder.book(this)
        return false
    }
    override fun onStopJob(params: JobParameters?) = false
}
