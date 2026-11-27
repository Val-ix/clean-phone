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
 * With auto mode (AutoService) on, an AUTO step first does all the app steps in one go.
 */
class GuidedActivity : Activity() {
    private enum class Kind { AUTO, STOP, UNBLOCK, STORAGE }
    private class Step(val kind: Kind, val pkg: String? = null)

    private lateinit var steps: List<Step>
    private var index = 0
    private var opened = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_guided)
        steps = buildSteps(withAuto = true)
        index = savedInstanceState?.getInt("index") ?: 0
        opened = savedInstanceState?.getBoolean("opened") ?: false
        findViewById<Button>(R.id.skip).setOnClickListener { next() }
        findViewById<Button>(R.id.extra).setOnClickListener {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        render()
    }

    private fun buildSteps(withAuto: Boolean): List<Step> {
        val list = if (intent.getBooleanExtra(EXTRA_UNBLOCK_ALL, false)) {
            Guided.done(this).filter { installed(it) }.map { Step(Kind.UNBLOCK, it) }
        } else {
            buildCleanSteps()
        }
        val appSteps = list.count { it.kind == Kind.STOP || it.kind == Kind.UNBLOCK }
        // No point offering auto mode where the phone won't let it be switched on
        val autoPossible = AutoService.instance != null || !Restricted.deadEnd(this)
        return if (withAuto && appSteps > 0 && autoPossible) listOf(Step(Kind.AUTO)) + list else list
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
                    Kind.STORAGE, Kind.AUTO -> {}
                }
            }
            next()
        } else if (steps.getOrNull(index)?.kind == Kind.AUTO) {
            render() // back from turning auto mode on
        }
    }

    /** Hand every app step to AutoService; whatever it couldn't do stays as a manual step. */
    private fun runAuto() {
        val svc = AutoService.instance ?: return render()
        val jobs = steps.filter { it.kind == Kind.STOP || it.kind == Kind.UNBLOCK }
            .map { AutoService.Job(it.pkg!!, it.kind == Kind.STOP) }
        svc.run(jobs) { ok ->
            for (j in jobs) if (j.pkg in ok) {
                if (j.restrict) Guided.markDone(this, j.pkg) else Guided.unmark(this, j.pkg)
            }
            steps = buildSteps(withAuto = false)
            index = 0
            render()
            val left = jobs.size - ok.size
            findViewById<TextView>(R.id.progress).text =
                "Done ${ok.size} of ${jobs.size} automatically" + if (left > 0) ". $left left to do by hand below" else ""
            svc.startActivity(Intent(svc, GuidedActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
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
            Kind.AUTO -> {
                val n = steps.count { it.kind == Kind.STOP || it.kind == Kind.UNBLOCK }
                icon.visibility = View.GONE
                progress.text = ""
                skip.text = "Cancel, do them by hand"
                if (AutoService.instance != null) {
                    title.text = "Do all $n apps in one go"
                    body.text = "Clean phone sets each app's battery use to Restricted for you, " +
                        "in about ${n * 2} seconds. This only needs doing once per app.\n\n" +
                        "You can tap Stop at any time and do the rest by hand."
                    go.text = "Start"
                    go.setOnClickListener { runAuto() }
                } else {
                    title.text = "Do all $n apps in one go?"
                    body.text = "Turn on auto mode once (it takes a couple of minutes) and Clean phone sets every app for you. " +
                        "Take your time: when it's switched on, you're brought back here automatically.\n\n" +
                        "1. Tap Open Accessibility settings below.\n" +
                        "2. Find Clean phone. It may be under Downloaded apps (Xiaomi) or Installed apps (Samsung).\n" +
                        "3. Tap it, switch Use Clean phone on, then tap Allow or OK on the warning.\n\n" +
                        "If the switch is greyed out or you see \"Restricted setting\":\n" +
                        "a. Come back here and tap Allow restricted settings.\n" +
                        "b. On the App info page, tap the ⋮ menu (top right) → Allow restricted settings, and confirm with your PIN or fingerprint.\n" +
                        "c. Go back to step 1.\n\n" +
                        "Changed your mind? Tap Cancel to do the apps by hand."
                    go.text = "Open Accessibility settings"
                    go.setOnClickListener {
                        AutoService.setupStartedAt = System.currentTimeMillis()
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                    if (Restricted.canAllow(this)) {
                        extra.visibility = View.VISIBLE
                        extra.text = "Allow restricted settings"
                    }
                }
            }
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
            Kind.AUTO -> return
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
