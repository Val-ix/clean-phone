package io.github.valix.cleanphone

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView

/**
 * Cleaning without Shizuku: the first time, opens each ticked app's Settings page so the person
 * sets its battery use to Restricted (that setting sticks, so later runs skip it), then the
 * system storage page.
 * MODE_UNBLOCK walks through apps to allow in the background again instead.
 */
class GuidedActivity : Activity() {
    private enum class Kind { STOP, UNBLOCK, STORAGE }
    private class Step(val kind: Kind, val pkg: String? = null)

    private lateinit var steps: List<Step>
    private var index = 0
    private var opened = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_guided)
        steps = buildSteps()
        index = savedInstanceState?.getInt("index") ?: 0
        opened = savedInstanceState?.getBoolean("opened") ?: false
        findViewById<Button>(R.id.skip).setOnClickListener { next() }
        findViewById<Button>(R.id.extra).setOnClickListener {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        render()
    }

    private fun buildSteps(): List<Step> =
        if (intent.getBooleanExtra(EXTRA_UNBLOCK_ALL, false)) {
            Guided.done(this).filter { installed(it) }.map { Step(Kind.UNBLOCK, it) }
        } else {
            buildCleanSteps()
        }

    private fun buildCleanSteps(): List<Step> {
        val ticked = Blocklist.ticked(this).filter { installed(it) }
        val done = Guided.done(this)
        // Restricted sticks, so each app only needs one visit; force-stopping every run gains little
        val stop = ticked.filter { it !in done }
            .sortedBy { label(it).lowercase() }
            .map { Step(Kind.STOP, it) }
        val unblock = done.filter { it !in ticked && installed(it) }.map { Step(Kind.UNBLOCK, it) }
        val storage = if (Blocklist.clearCaches(this)) listOf(Step(Kind.STORAGE)) else emptyList()
        return stop + unblock + storage
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putInt("index", index)
        out.putBoolean("opened", opened)
    }

    // Back from Settings: count the step as done and move on
    override fun onResume() {
        super.onResume()
        if (opened) {
            opened = false
            steps.getOrNull(index)?.let { s ->
                when (s.kind) {
                    Kind.STOP -> Guided.markDone(this, s.pkg!!)
                    Kind.UNBLOCK -> Guided.unmark(this, s.pkg!!)
                    Kind.STORAGE -> {}
                }
            }
            next()
        }
    }

    private fun next() {
        index++
        render()
    }

    private fun render() {
        val icon = findViewById<ImageView>(R.id.icon)
        val progress = findViewById<TextView>(R.id.progress)
        val title = findViewById<TextView>(R.id.title)
        val body = findViewById<TextView>(R.id.body)
        val go = findViewById<Button>(R.id.go)
        val skip = findViewById<Button>(R.id.skip)
        val extra = findViewById<Button>(R.id.extra)

        val step = steps.getOrNull(index)
        if (step == null) {
            icon.visibility = View.GONE
            skip.visibility = View.GONE
            extra.visibility = View.GONE
            progress.text = ""
            title.text = "All done"
            body.text = summary()
            go.text = "Close"
            go.setOnClickListener { setResult(RESULT_OK); finish() }
            return
        }
        progress.text = "Step ${index + 1} of ${steps.size}"
        skip.visibility = View.VISIBLE
        skip.text = "Skip"
        extra.visibility = View.GONE
        go.setOnClickListener { opened = true; open(step) }
        when (step.kind) {
            Kind.STOP -> {
                icon.visibility = View.VISIBLE
                icon.setImageDrawable(packageManager.getApplicationIcon(step.pkg!!))
                title.text = "Restrict ${label(step.pkg)}"
                body.text = "Open Battery and choose Restricted, so it can't run in the background " +
                    "(Xiaomi: Power → Restrict background apps). This only needs doing once per app.\n\n" +
                    "Then come back here with the Back button."
                go.text = "Open ${label(step.pkg)} settings"
            }
            Kind.UNBLOCK -> {
                icon.visibility = View.VISIBLE
                icon.setImageDrawable(packageManager.getApplicationIcon(step.pkg!!))
                title.text = "Allow ${label(step.pkg)} again"
                body.text = "Open Battery and choose Optimised (Xiaomi: Power → Battery saver (recommended)).\n" +
                    "Then come back here with the Back button."
                go.text = "Open ${label(step.pkg)} settings"
            }
            Kind.STORAGE -> {
                icon.visibility = View.GONE
                title.text = "Free up space"
                body.text = "The Storage page opens next. Use its clean-up / free up space option if it has one, then come back."
                go.text = "Open storage cleaner"
            }
        }
    }

    private fun open(step: Step) {
        val intent = when (step.kind) {
            Kind.STOP, Kind.UNBLOCK ->
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${step.pkg}"))
            // ACTION_MANAGE_STORAGE pops an app chooser on some phones, so prefer the Storage page
            Kind.STORAGE -> Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)
        }
        try {
            startActivity(intent)
        } catch (e: Exception) {
            if (step.kind == Kind.STORAGE) startActivity(Intent(StorageManager.ACTION_MANAGE_STORAGE))
        }
    }

    private fun summary(): String {
        val ticked = Blocklist.ticked(this).filter { installed(it) }
        val restricted = ticked.count { it in Guided.done(this) }
        val free = StatFs(Environment.getDataDirectory().path).availableBytes / 1_073_741_824.0
        return (if (ticked.isNotEmpty()) "$restricted of ${ticked.size} ticked apps restricted.\n" else "") +
            "Storage free: %.1f GB".format(free)
    }

    private fun installed(p: String) = runCatching { packageManager.getApplicationInfo(p, 0) }.isSuccess
    private fun label(p: String) = runCatching {
        packageManager.getApplicationInfo(p, 0).loadLabel(packageManager).toString()
    }.getOrDefault(p)

    companion object {
        const val EXTRA_UNBLOCK_ALL = "unblockAll"
    }
}

/** Apps the person has set to Restricted through guided mode. */
object Guided {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("guided", Context.MODE_PRIVATE)
    fun done(ctx: Context): Set<String> = prefs(ctx).getStringSet("done", null)?.toSet() ?: emptySet()
    fun markDone(ctx: Context, p: String) = prefs(ctx).edit().putStringSet("done", done(ctx) + p).apply()
    fun unmark(ctx: Context, p: String) = prefs(ctx).edit().putStringSet("done", done(ctx) - p).apply()
}
