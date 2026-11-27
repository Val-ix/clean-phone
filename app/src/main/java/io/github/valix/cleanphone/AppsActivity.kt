package io.github.valix.cleanphone

import android.app.Activity
import android.app.usage.UsageStatsManager
import rikka.shizuku.Shizuku
import android.content.Intent
import android.graphics.drawable.Drawable
import android.net.Uri
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView

/** Tick list of installed apps to stop and keep blocked from running in the background. */
class AppsActivity : Activity() {
    private class App(val pkg: String, val label: String, val icon: Drawable)

    private lateinit var all: List<App>
    private var shown: List<App> = emptyList()
    private val ticked = mutableSetOf<String>()
    private var suggested: Map<String, String> = emptyMap()
    private var blockedNow: Set<String> = emptySet()
    private val defaultColor by lazy { TextView(this).textColors }
    private lateinit var adapter: BaseAdapter
    private lateinit var count: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_apps)
        count = findViewById(R.id.count)

        val pm = packageManager
        val skip = setOf(packageName, "moe.shizuku.privileged.api")
        all = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.applicationInfo }
            .distinctBy { it.packageName }
            .filter { it.packageName !in skip }
            .map { App(it.packageName, it.loadLabel(pm).toString(), it.loadIcon(pm)) }

        fun installed(p: String) = runCatching { pm.getApplicationInfo(p, 0) }.getOrNull()
        // Nothing is ticked until the person chooses; suggestions are only marked
        ticked += Blocklist.ticked(this)
        suggested = suggestions()
        findViewById<TextView>(R.id.usageSteps).text = "Turn on Usage access to get suggestions:\n" + UsageAccess.steps(this)
        findViewById<Button>(R.id.allowRestricted).apply {
            visibility = if (Restricted.canAllow(this@AppsActivity)) View.VISIBLE else View.GONE
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        }
        Shizuku.addRequestPermissionResultListener(shizukuResult)
        // Nothing to switch on where the phone blocks it; the list still works without suggestions
        if (Restricted.deadEnd(this)) findViewById<Button>(R.id.usageOn).visibility = View.GONE
        findViewById<Button>(R.id.usageOn).setOnClickListener {
            runCatching {
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:$packageName")))
            }.onFailure { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
        }
        // Ticked apps with no launcher icon still need a row so they can be unticked
        val listed = all.map { it.pkg }.toSet()
        all = all + ticked.filter { it !in listed }.mapNotNull { p ->
            installed(p)?.let { App(p, it.loadLabel(pm).toString(), it.loadIcon(pm)) }
        }
        // Ticked first, then suggested, then A-Z (order fixed on open so rows don't jump while ticking)
        all = all.sortedWith(compareBy<App>({ it.pkg !in ticked }, { it.pkg !in suggested }, { it.label.lowercase() }))
        shown = all

        adapter = object : BaseAdapter() {
            override fun getCount() = shown.size
            override fun getItem(i: Int) = shown[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, convert: View?, parent: ViewGroup): View {
                val v = convert ?: layoutInflater.inflate(R.layout.row_app, parent, false)
                val app = shown[i]
                v.findViewById<ImageView>(R.id.icon).setImageDrawable(app.icon)
                v.findViewById<TextView>(R.id.label).text = app.label
                v.findViewById<TextView>(R.id.pkg).apply {
                    val why = if (app.pkg in blockedNow) "Already blocked on this phone"
                        else suggested[app.pkg]?.let { "Suggested: $it" }
                    text = why ?: app.pkg
                    setTextColor(if (why != null) SUGGEST_GREEN else defaultColor)
                }
                v.findViewById<CheckBox>(R.id.check).isChecked = app.pkg in ticked
                return v
            }
        }
        val list = findViewById<ListView>(R.id.list)
        list.adapter = adapter
        list.setOnItemClickListener { _, _, i, _ ->
            val p = shown[i].pkg
            if (!ticked.remove(p)) ticked += p
            adapter.notifyDataSetChanged()
            updateCount()
        }

        findViewById<EditText>(R.id.search).addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable) {
                val q = s.toString().trim().lowercase()
                shown = if (q.isEmpty()) all else all.filter { q in it.label.lowercase() || q in it.pkg }
                adapter.notifyDataSetChanged()
            }
            override fun beforeTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
        })

        findViewById<Button>(R.id.save).setOnClickListener {
            Blocklist.addBlocked(this, blockedNow)
            Blocklist.save(this, ticked)
            setResult(RESULT_OK)
            finish()
        }
        updateCount()
        loadBlocked()
    }

    /**
     * With Shizuku, show which apps are already blocked on the phone (e.g. after reinstalling
     * Clean phone, whose list was lost). On a first open they start ticked, since they're blocked already.
     */
    private fun loadBlocked() {
        val firstOpen = !Blocklist.isConfigured(this)
        Thread {
            val found = UsageAccess.blockedOnPhone(this)
            if (found.isEmpty()) return@Thread
            val pm = packageManager
            val extra = found.filter { p -> all.none { it.pkg == p } }.mapNotNull { p ->
                runCatching { pm.getApplicationInfo(p, 0) }.getOrNull()
                    ?.let { App(p, it.loadLabel(pm).toString(), it.loadIcon(pm)) }
            }
            runOnUiThread {
                blockedNow = found
                if (firstOpen) ticked += found.filter { p -> extra.any { it.pkg == p } || all.any { it.pkg == p } }
                all = (all + extra).sortedWith(compareBy<App>({ it.pkg !in ticked }, { it.pkg !in blockedNow },
                    { it.pkg !in suggested }, { it.label.lowercase() }))
                val q = findViewById<EditText>(R.id.search).text.toString().trim().lowercase()
                shown = if (q.isEmpty()) all else all.filter { q in it.label.lowercase() || q in it.pkg }
                adapter.notifyDataSetChanged()
                updateCount()
            }
        }.start()
    }

    // Suggestions need Usage access: switch it on via Shizuku if possible, else offer the setting.
    // Re-checked on return from Settings; rows are re-sorted only then, never while ticking.
    override fun onResume() {
        super.onResume()
        if (UsageAccess.granted(this)) {
            findViewById<View>(R.id.usageBanner).visibility = View.GONE
            if (suggested.isEmpty()) refreshSuggestions()
            return
        }
        // Shizuku running but not yet allowed (fresh install): ask, then grant Usage access through it
        if (UsageAccess.shizukuNeedsAllow() && !askedShizuku) {
            askedShizuku = true
            Shizuku.requestPermission(2)
        }
        Thread {
            val ok = UsageAccess.grantViaShizuku(this)
            runOnUiThread {
                findViewById<View>(R.id.usageBanner).visibility = if (ok) View.GONE else View.VISIBLE
                if (ok) refreshSuggestions()
            }
        }.start()
    }

    private var askedShizuku = false
    private val shizukuResult = Shizuku.OnRequestPermissionResultListener { _, result ->
        if (result == PackageManager.PERMISSION_GRANTED) runOnUiThread { onResume() }
    }

    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(shizukuResult)
        super.onDestroy()
    }

    private fun refreshSuggestions() {
        suggested = suggestions()
        if (suggested.isEmpty()) return
        all = all.sortedWith(compareBy<App>({ it.pkg !in ticked }, { it.pkg !in blockedNow },
            { it.pkg !in suggested }, { it.label.lowercase() }))
        val q = findViewById<EditText>(R.id.search).text.toString().trim().lowercase()
        shown = if (q.isEmpty()) all else all.filter { q in it.label.lowercase() || q in it.pkg }
        adapter.notifyDataSetChanged()
    }

    /**
     * Apps worth blocking, measured on this phone: ones that ran in the background far more
     * than they were opened this week (needs Usage access). Never ticked automatically.
     */
    private fun suggestions(): Map<String, String> {
        val out = linkedMapOf<String, String>()
        runCatching {
            val usm = getSystemService(UsageStatsManager::class.java)
            val now = System.currentTimeMillis()
            for ((p, u) in usm.queryAndAggregateUsageStats(now - 7 * 86_400_000L, now)) {
                // The phone's own system apps (Security, Settings…) run all the time; blocking them can break things
                val info = runCatching { packageManager.getApplicationInfo(p, 0) }.getOrNull() ?: continue
                if (info.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0) continue
                val bg = u.totalTimeForegroundServiceUsed / 60_000
                val fg = u.totalTimeInForeground / 60_000
                if (bg >= 60 && bg > fg * 3) out[p] = "ran %.0f h in the background this week".format(bg / 60.0)
            }
        }
        return out
    }

    private fun updateCount() {
        count.text = "${ticked.size} ticked"
    }

    companion object {
        private val SUGGEST_GREEN = android.content.res.ColorStateList.valueOf(android.graphics.Color.rgb(0, 163, 108))
    }
}
