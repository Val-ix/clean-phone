package io.github.valix.cleanphone

import android.Manifest
import android.app.Activity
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
import android.content.pm.PackageManager
import android.os.Build
import android.text.format.DateUtils
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.Button
import android.widget.TextView
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * "Check for updates" on the About page. Runs only when the button is tapped: one request to
 * GitHub for the latest release of this app, nothing else is sent. The same request is made
 * once a week in the background while "Tell me about new versions" is on, to post a notification. A newer version gets a
 * Download button that opens the APK link in the browser; Android then asks before installing.
 */
object UpdateCheck {
    private const val REPO = "Val-ix/clean-phone"
    private const val API = "https://api.github.com/repos/$REPO/releases/latest"
    const val RELEASES = "https://github.com/$REPO/releases/latest"
    private const val NAME = "Clean phone"

    class Release(val version: String, val apkUrl: String?, val pageUrl: String)

    /** Set on the notification's intent: the About page then checks straight away. */
    const val EXTRA_CHECK = "checkNow"

    fun attach(a: Activity, check: Button, result: TextView, download: Button) {
        val installed = a.packageManager.getPackageInfo(a.packageName, 0).versionName ?: "0"
        check.setOnClickListener {
            check.isEnabled = false
            download.visibility = View.GONE
            result.visibility = View.VISIBLE
            result.text = "Checking…"
            Thread {
                var release: Release? = null
                val text = try {
                    val r = latest()
                    if (newer(r.version, installed)) {
                        release = r
                        "Version ${r.version} is available (you have $installed)." +
                            if (a.packageName.startsWith("io.github.")) ""
                            else "\n\nThis copy has its own app ID, so the GitHub download would install as a second app next to it."
                    } else "You have the latest version ($installed)."
                } catch (e: Exception) {
                    "Couldn't reach GitHub. Check the internet connection and try again."
                }
                a.runOnUiThread {
                    if (a.isFinishing) return@runOnUiThread
                    check.isEnabled = true
                    result.text = text
                    val r = release ?: return@runOnUiThread
                    download.text = "Download ${r.version}"
                    download.visibility = View.VISIBLE
                    download.setOnClickListener {
                        try {
                            a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(r.apkUrl ?: r.pageUrl)))
                        } catch (e: Exception) {
                            result.text = "No browser found. The download is at ${r.pageUrl}"
                        }
                    }
                }
            }.start()
        }
    }

    // ---- Weekly check in the background, with a notification for a new version ----
    private const val JOB = 42
    private const val CHANNEL = "updates"
    private const val WEEK = 7 * DateUtils.DAY_IN_MILLIS
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("updates", Context.MODE_PRIVATE)

    fun notifyOn(ctx: Context) = prefs(ctx).getBoolean("notify", true)

    fun setNotify(a: Activity, on: Boolean) {
        prefs(a).edit().putBoolean("notify", on).apply()
        if (on) { askPermission(a, true); book(a) }
        else a.getSystemService(JobScheduler::class.java).cancel(JOB)
    }

    /** On app open: books the weekly check if none is waiting, and asks once for notifications (Android 13+). */
    fun ensure(a: Activity) {
        if (!notifyOn(a)) return
        askPermission(a, false)
        if (a.getSystemService(JobScheduler::class.java).getPendingJob(JOB) == null) book(a)
    }

    private fun askPermission(a: Activity, always: Boolean) {
        if (Build.VERSION.SDK_INT < 33 ||
            a.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        if (!always && prefs(a).getBoolean("asked", false)) return
        prefs(a).edit().putBoolean("asked", true).apply()
        a.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 8)
    }

    /** Daily wake-up that rebooks itself (some phones drop periodic jobs); it only asks GitHub once a week. */
    fun book(ctx: Context) = try {
        ctx.getSystemService(JobScheduler::class.java).schedule(
            JobInfo.Builder(JOB, ComponentName(ctx, UpdateJob::class.java))
                .setMinimumLatency(DateUtils.DAY_IN_MILLIS)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build())
    } catch (e: Exception) { JobScheduler.RESULT_FAILURE } // never let the update check stop the app opening

    /** Blocking; run off the main thread. */
    fun weekly(ctx: Context) {
        if (!notifyOn(ctx)) return
        val now = System.currentTimeMillis()
        if (now - prefs(ctx).getLong("checkedAt", 0L) < WEEK) return
        val r = try { latest() } catch (e: Exception) { return }
        prefs(ctx).edit().putLong("checkedAt", now).apply()
        val installed = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "0"
        if (!newer(r.version, installed) || prefs(ctx).getString("told", "") == r.version) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (!nm.areNotificationsEnabled()) return // not "told" yet: tries again next week once notifications are allowed
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "New versions", NotificationManager.IMPORTANCE_DEFAULT))
        val open = Intent(ctx, AboutActivity::class.java).putExtra(EXTRA_CHECK, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        nm.notify(42, Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_sparkle)
            .setContentTitle("$NAME ${r.version} is available")
            .setContentText("You have $installed. Tap to download it.")
            .setContentIntent(PendingIntent.getActivity(ctx, 42, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setAutoCancel(true)
            .build())
        prefs(ctx).edit().putString("told", r.version).apply()
    }

    private fun latest(): Release {
        val c = URL(API).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15000
            c.readTimeout = 15000
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.setRequestProperty("User-Agent", "update-check")
            if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode}")
            val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            val assets = j.optJSONArray("assets")
            var apk: String? = null
            if (assets != null) for (i in 0 until assets.length()) {
                val u = assets.getJSONObject(i).optString("browser_download_url")
                if (u.endsWith(".apk")) { apk = u; break }
            }
            return Release(j.getString("tag_name").trimStart('v', 'V'), apk, j.optString("html_url", RELEASES))
        } finally {
            c.disconnect()
        }
    }

    /** "5.10" is newer than "5.9"; missing parts count as 0. */
    fun newer(remote: String, installed: String): Boolean {
        val r = remote.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val l = installed.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(r.size, l.size)) {
            val d = r.getOrElse(i) { 0 } - l.getOrElse(i) { 0 }
            if (d != 0) return d > 0
        }
        return false
    }
}

class UpdateJob : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        Thread {
            UpdateCheck.weekly(this)
            if (UpdateCheck.notifyOn(this)) UpdateCheck.book(this)
            jobFinished(params, false)
        }.start()
        return true
    }
    override fun onStopJob(params: JobParameters?) = true
}
