package io.github.valix.cleanphone

import android.app.Activity
import android.app.AlertDialog
import android.app.usage.StorageStatsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStats
import android.app.usage.UsageStatsManager
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.storage.StorageManager
import android.provider.Settings
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku

/**
 * App check: from the phone's own usage records, lists apps not opened for a long time
 * (uninstall), apps busy in the background but rarely opened (add to block list) and big
 * apps rarely used. Needs Usage access; with Shizuku it's switched on automatically.
 */
class AppCheckActivity : Activity() {
    private class App(
        val pkg: String, val label: String, val icon: android.graphics.drawable.Drawable,
        val daysUnused: Long, val neverOpened: Boolean, val bytes: Long, val notifies: Boolean,
        val bgMinutesWeek: Long, val fgMinutesWeek: Long,
    )

    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private lateinit var action: Button
    private lateinit var removeBtn: Button
    private val picked = linkedMapOf<String, String>()      // ticked for batch removal: package -> label
    private val queue = ArrayDeque<String>()                // batch removal without Shizuku, one dialog each
    private var roles = emptyMap<String, String>()          // default phone/texts/home apps: not removable here
    @Volatile private var thinHistory = false               // too little usage record for "not used" to mean much

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_app_check)
        list = findViewById(R.id.list)
        status = findViewById(R.id.status)
        action = findViewById(R.id.action)
        removeBtn = findViewById(R.id.removeSelected)
        removeBtn.setOnClickListener { confirmRemove() }
        Shizuku.addRequestPermissionResultListener(shizukuResult)
    }

    // Also re-scans after an uninstall or after Usage access is switched on
    override fun onResume() {
        super.onResume()
        if (queue.isNotEmpty()) return   // still working through a batch removal
        if (hasUsageAccess()) scan() else askForAccess()
    }

    private fun hasUsageAccess() = UsageAccess.granted(this)

    private val shizukuResult = Shizuku.OnRequestPermissionResultListener { _, result ->
        if (result == PackageManager.PERMISSION_GRANTED) runOnUiThread { onResume() }
    }

    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(shizukuResult)
        super.onDestroy()
    }

    private fun askForAccess() {
        list.removeAllViews()
        if (Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
            status.text = "Switching on Usage access…"
            action.visibility = View.GONE
            Thread {
                val ok = UsageAccess.grantViaShizuku(this)
                runOnUiThread { if (ok) scan() else showAccessSteps() }
            }.start()
        } else {
            showAccessSteps()
        }
    }

    private fun showAccessSteps() {
        status.text = "App check reads the phone's own record of when each app was last used. " +
            "It needs Usage access, switched on once:\n\n" + UsageAccess.steps(this) +
            "\n\nNothing leaves the phone: Clean phone has no internet access."
        if (UsageAccess.shizukuNeedsAllow()) Shizuku.requestPermission(3)
        findViewById<Button>(R.id.allowRestricted).apply {
            visibility = if (Restricted.canAllow(this@AppCheckActivity)) View.VISIBLE else View.GONE
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        }
        action.visibility = if (Restricted.deadEnd(this)) View.GONE else View.VISIBLE
        action.text = "Turn on Usage access"
        action.setOnClickListener {
            runCatching {
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:$packageName")))
            }.onFailure { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
        }
    }

    private fun scan() {
        status.text = "Checking your apps…"
        action.visibility = View.GONE
        findViewById<Button>(R.id.allowRestricted).visibility = View.GONE
        Thread {
            val apps = runCatching { collect() }.getOrDefault(emptyList())
            runOnUiThread { show(apps) }
        }.start()
    }

    private fun collect(): List<App> {
        val pm = packageManager
        val usm = getSystemService(UsageStatsManager::class.java)
        val now = System.currentTimeMillis()
        val day = 86_400_000L
        val year = usm.queryAndAggregateUsageStats(now - 365 * day, now)
        val week = usm.queryAndAggregateUsageStats(now - 7 * day, now)
        val storage = getSystemService(StorageStatsManager::class.java)
        val skip = setOf(packageName, ShizukuApp.PKG)
        // A phone that was off, reset or barely used has almost no usage record: every app then looks unused
        val recent = year.values.count { it.lastTimeUsed > now - 30 * day && it.packageName != packageName }
        thinHistory = recent < 5
        // Apps that work through notifications (doorbells, alarms) count as in use
        val notified = mutableSetOf<String>()
        runCatching {
            val events = usm.queryEvents(now - 30 * day, now)
            val e = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(e)
                if (e.eventType == NOTIFICATION_INTERRUPTION) notified += e.packageName
            }
        }

        return pm.getInstalledApplications(0)
            .filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 && it.packageName !in skip }
            .filter { pm.getLaunchIntentForPackage(it.packageName) != null }
            .map { ai ->
                val p = ai.packageName
                val installed = runCatching { pm.getPackageInfo(p, 0).firstInstallTime }.getOrDefault(now)
                val lastUsed = year[p]?.let { maxOf(it.lastTimeUsed, it.lastTimeVisible) } ?: 0L
                val never = lastUsed <= 0L
                val since = if (never) installed else lastUsed
                val bytes = runCatching {
                    storage.queryStatsForPackage(StorageManager.UUID_DEFAULT, p, Process.myUserHandle())
                        .let { it.appBytes + it.dataBytes + it.cacheBytes }
                }.getOrDefault(0L)
                App(
                    p, ai.loadLabel(pm).toString(), ai.loadIcon(pm),
                    (now - since) / day, never, bytes, p in notified,
                    week[p]?.let(::backgroundMinutes) ?: 0, (week[p]?.totalTimeInForeground ?: 0) / 60_000,
                )
            }
    }

    private fun backgroundMinutes(u: UsageStats) = u.totalTimeForegroundServiceUsed / 60_000

    private fun show(apps: List<App>) {
        list.removeAllViews()
        picked.clear()
        updateRemove()
        roles = Defaults.roles(this)
        // None of the installed apps used in 60 days = the record is thin, not that nothing is used
        if (apps.size >= 3 && apps.none { !it.neverOpened && it.daysUnused < UNUSED_DAYS }) thinHistory = true
        val ticked = Blocklist.ticked(this)

        val unused = apps.filter { it.daysUnused >= UNUSED_DAYS && !it.notifies }.sortedByDescending { it.daysUnused }
        val busy = apps.filter {
            it.pkg !in ticked && it.bgMinutesWeek >= 60 && it.bgMinutesWeek > it.fgMinutesWeek * 3
        }.sortedByDescending { it.bgMinutesWeek }
        val big = apps.filter {
            it !in unused && !it.notifies && it.bytes >= BIG_BYTES && it.daysUnused >= 30
        }.sortedByDescending { it.bytes }

        status.text = if (unused.isEmpty() && busy.isEmpty() && big.isEmpty())
            "Nothing to suggest: all ${apps.size} of your apps are in use and none are busy in the background. They are all listed below."
        else
            "Checked ${apps.size} apps you installed. Think twice before removing or blocking doorbell, " +
                "alarm, banking or messaging apps."
        if (thinHistory) status.text = "⚠ This phone has hardly any record of app use (it may have been switched off for " +
            "a long time, reset, or barely used), so \"not used\" below may be wrong. Only remove apps you know aren't needed.\n\n" +
            status.text

        section("Not used for a long time", "Not opened for $UNUSED_DAYS days or more. Uninstalling frees space and stops them running.", unused, pickable = true) { a ->
            detail(a) to Pair("Uninstall") { uninstall(a.pkg) }
        }
        section("Busy in the background", "Ran in the background for an hour or more this week, but hardly opened. Blocking stops that from the next clean.", busy) { a ->
            "${hours(a.bgMinutesWeek)} in the background this week, opened ${hours(a.fgMinutesWeek)}" to
                Pair("Add to block list") {
                    Blocklist.save(this, Blocklist.ticked(this) + a.pkg)
                    scan()
                }
        }
        section("Big apps you rarely use", "500 MB or more, not used for a month.", big, pickable = true) { a ->
            detail(a) to Pair("Uninstall") { uninstall(a.pkg) }
        }
        // 5.1: everything else you installed, so any app can be ticked and removed (user asked)
        val shown = (unused + big).map { it.pkg }.toSet()
        val rest = apps.filter { it.pkg !in shown }.sortedByDescending { it.bytes }
        section("All other apps", "Everything else you installed, biggest first. Not a suggestion: in use or recently sent a notification.", rest, pickable = true) { a ->
            detail(a) to Pair("Uninstall") { uninstall(a.pkg) }
        }
    }

    private fun detail(a: App): String {
        // No record = not opened since installed, or not within the phone's usage history (about a year)
        val used = if (a.neverOpened) "Not opened since installed ${ago(a.daysUnused)}" else "Last used ${ago(a.daysUnused)}"
        return if (a.bytes > 0) "$used · ${Formatter.formatShortFileSize(this, a.bytes)}" else used
    }

    private fun ago(days: Long) = when {
        days >= 365 -> "over a year ago"
        days >= 60 -> "${days / 30} months ago"
        else -> "$days days ago"
    }

    private fun hours(min: Long) = if (min >= 60) "%.1f h".format(min / 60.0) else "$min min"

    private fun uninstall(pkg: String) =
        startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")))

    private fun section(
        title: String, note: String, apps: List<App>, pickable: Boolean = false,
        row: (App) -> Pair<String, Pair<String, () -> Unit>>,
    ) {
        if (apps.isEmpty()) return
        val dp = resources.displayMetrics.density
        list.addView(TextView(this).apply {
            text = "$title (${apps.size})"
            textSize = 19f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, (24 * dp).toInt(), 0, (4 * dp).toInt())
        })
        list.addView(TextView(this).apply {
            text = note
            textSize = 13f
            alpha = 0.7f
            setPadding(0, 0, 0, (8 * dp).toInt())
        })
        for (a in apps) {
            val (info, btn) = row(a)
            val r = layoutInflater.inflate(R.layout.row_check, list, false)
            r.findViewById<ImageView>(R.id.icon).setImageDrawable(a.icon)
            r.findViewById<TextView>(R.id.label).text = a.label
            r.findViewById<TextView>(R.id.info).text = info
            val role = roles[a.pkg]
            if (role != null) {
                // Removing the default phone/texts/home app can leave the phone unable to call or text
                r.findViewById<TextView>(R.id.info).text = "Your default $role: choose another default first · $info"
                r.findViewById<Button>(R.id.go).apply {
                    text = "Change default"
                    setOnClickListener { Defaults.openDefaultApps(this@AppCheckActivity) }
                }
                if (pickable) r.findViewById<CheckBox>(R.id.pick).apply { visibility = View.VISIBLE; isEnabled = false }
            } else if (pickable) r.findViewById<CheckBox>(R.id.pick).apply {
                visibility = View.VISIBLE
                isChecked = a.pkg in picked
                setOnCheckedChangeListener { _, on ->
                    if (on) picked[a.pkg] = a.label else picked.remove(a.pkg)
                    updateRemove()
                }
            }
            if (role == null) r.findViewById<Button>(R.id.go).apply {
                text = btn.first
                setOnClickListener { btn.second() }
            }
            list.addView(r)
        }
    }

    private fun updateRemove() {
        removeBtn.visibility = if (picked.isEmpty()) View.GONE else View.VISIBLE
        removeBtn.text = "Remove ${picked.size} selected app" + if (picked.size == 1) "" else "s"
    }

    private fun confirmRemove() {
        if (picked.isEmpty()) return
        val shizuku = Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        AlertDialog.Builder(this)
            .setTitle("Remove ${picked.size} app" + if (picked.size == 1) "?" else "s?")
            .setMessage(picked.entries.joinToString("\n") { (p, l) -> if (Defaults.sensitive(p, l)) "⚠ $l" else l } +
                (if (picked.entries.any { (p, l) -> Defaults.sensitive(p, l) })
                    "\n\n⚠ looks like a banking, password or messaging app. Removing it can lose logins, codes or chats."
                else "") + "\n\n" + if (shizuku)
                "They are removed together, with their data. This can't be undone."
            else
                "Android asks you to confirm each one in turn.")
            .setPositiveButton("Remove") { _, _ -> if (shizuku) removeWithShizuku() else removeOneByOne() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** One shell script through Shizuku: no dialog per app. */
    private fun removeWithShizuku() {
        val pkgs = picked.keys.toList()
        status.text = "Removing ${pkgs.size} app" + (if (pkgs.size == 1) "…" else "s…")
        list.removeAllViews()
        removeBtn.visibility = View.GONE
        Thread {
            val out = runCatching {
                ShizukuApp.runAsShell(pkgs.joinToString("\n") { "pm uninstall '$it' >/dev/null 2>&1 && echo ok" })
            }.getOrDefault("")
            val ok = out.lines().count { it.trim() == "ok" }
            runOnUiThread {
                Toast.makeText(this, "Removed $ok of ${pkgs.size}", Toast.LENGTH_LONG).show()
                scan()
            }
        }.start()
    }

    /** Without Shizuku: the system uninstall dialog for each ticked app, one after another. */
    private fun removeOneByOne() {
        queue.clear()
        queue.addAll(picked.keys)
        nextRemove()
    }

    private fun nextRemove() {
        val pkg = queue.removeFirstOrNull() ?: return scan()
        if (queue.isEmpty()) queue.add(DONE)   // keeps onResume from rescanning before the last dialog closes
        @Suppress("DEPRECATION")
        startActivityForResult(
            Intent(Intent.ACTION_UNINSTALL_PACKAGE, Uri.parse("package:$pkg")).putExtra(Intent.EXTRA_RETURN_RESULT, true),
            REQ_REMOVE,
        )
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_REMOVE) return
        if (queue.firstOrNull() == DONE) { queue.clear(); scan() } else nextRemove()
    }

    companion object {
        private const val REQ_REMOVE = 41
        private const val DONE = "\u0000done"
        // UsageEvents.Event.NOTIFICATION_INTERRUPTION (hidden in the SDK, reported to usage-access apps)
        private const val NOTIFICATION_INTERRUPTION = 12
        private const val UNUSED_DAYS = 60L
        private const val BIG_BYTES = 500L * 1024 * 1024
    }
}
