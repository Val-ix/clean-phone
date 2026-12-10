package io.github.valix.cleanphone

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import rikka.shizuku.Shizuku

/**
 * Home screen: a status card (Shizuku state, progress, the last result) and buttons for Clean, App check and
 * Preinstalled apps. Nothing runs until Clean is tapped; without a running Shizuku, Clean starts the guided clean.
 */
class MainActivity : Activity() {
    private lateinit var card: View
    private lateinit var headline: TextView
    private lateinit var output: TextView
    private lateinit var action: Button
    private lateinit var action2: Button
    private lateinit var cleanTile: View
    private lateinit var cleanSub: TextView
    private var running = false
    private var pendingRun = false
    /** A result or answer the user should keep seeing; the status card isn't refreshed over it. */
    private var held = false
    private var askedShizuku = false

    private val binderReceived = Shizuku.OnBinderReceivedListener {
        runOnUiThread { if (pendingRun) clean() else refreshStatus() }
    }

    private val permissionResult = Shizuku.OnRequestPermissionResultListener { _, result ->
        runOnUiThread {
            if (result == PackageManager.PERMISSION_GRANTED) {
                setUpViaShizuku()
                if (pendingRun) clean() else refreshStatus()
            } else {
                pendingRun = false
                hold("Shizuku permission denied", "Clean phone needs Shizuku to clear caches and stop apps. " +
                    "Without it, Clean does a guided clean.", "Ask again", warn = true) { Shizuku.requestPermission(1) }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.hide() // the home screen has its own title row with Options
        setContentView(R.layout.activity_main)
        card = findViewById(R.id.card)
        headline = findViewById(R.id.headline)
        output = findViewById(R.id.output)
        action = findViewById(R.id.action)
        action2 = findViewById(R.id.action2)
        cleanTile = findViewById(R.id.clean)
        cleanSub = findViewById(R.id.cleanSub)
        cleanTile.setOnClickListener { onCleanTapped() }
        findViewById<View>(R.id.appCheck).setOnClickListener { startActivity(Intent(this, AppCheckActivity::class.java)) }
        findViewById<View>(R.id.preinstalled).setOnClickListener {
            startActivity(Intent(this, PreinstalledActivity::class.java))
        }
        findViewById<Button>(R.id.options).setOnClickListener { startActivity(Intent(this, OptionsActivity::class.java)) }
        findViewById<Button>(R.id.guide).setOnClickListener { startActivity(Intent(this, GuideActivity::class.java)) }
        findViewById<Button>(R.id.about).setOnClickListener { startActivity(Intent(this, AboutActivity::class.java)) }
        Shizuku.addRequestPermissionResultListener(permissionResult)
        Shizuku.addBinderReceivedListenerSticky(binderReceived)
        refreshStatus()
        setUpViaShizuku()
        Reminder.ensure(this)
        UpdateCheck.ensure(this)
        if (savedInstanceState == null) handleCleanIntent(intent)
    }

    // Tile, widget or reminder tapped while the app is already open
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleCleanIntent(intent)
    }

    private fun handleCleanIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_CLEAN, false) != true) return
        intent.removeExtra(EXTRA_CLEAN)
        getSystemService(android.app.NotificationManager::class.java).cancel(1)
        if (!ShizukuApp.installed(this)) { onCleanTapped(); return }
        // Shizuku's connection arrives a moment after the app opens: binderReceived runs the clean then.
        // Still not there after 2 s = Shizuku isn't running, so the card says so instead.
        held = false
        pendingRun = true
        if (Shizuku.pingBinder()) clean()
        else cleanTile.postDelayed({ if (pendingRun && !Shizuku.pingBinder()) { pendingRun = false; refreshStatus() } }, 2000)
    }

    // Coming back from Shizuku (after Start) or Options updates the card
    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    /** With Shizuku, switch on Usage access and lift the restricted-setting block without any Settings trips. */
    private fun setUpViaShizuku() {
        if (!UsageAccess.shizukuReady() || (UsageAccess.granted(this) && !Restricted.blocked(this))) return
        Thread { UsageAccess.grantViaShizuku(this) }.start()
    }

    private fun refreshStatus() {
        val oneTap = ShizukuApp.installed(this) && Shizuku.pingBinder()
        cleanSub.text = if (oneTap) "Free up space and stop background apps" else "Guided clean: a few taps, step by step"
        if (running || held) return
        val configured = Blocklist.isConfigured(this)
        val choose = if (configured) "" else
            "\n\nTo also stop apps running in the background and draining the battery, choose apps to block. " +
                "Nothing is blocked until you choose."
        val chooseButton = if (configured) null else "Choose apps to block"
        val last = LastClean.summary(this).let { if (it.isEmpty()) "" else "\n\n$it" }
        when {
            !ShizukuApp.installed(this) -> show("Guided clean",
                "Tap Clean and it walks you through it. The first time, it opens each app you chose once so you can " +
                    "restrict it; after that it's just the storage step.\n\n" +
                    "For one-tap cleaning instead, install the free Shizuku app (see Options)." + last + choose,
                button = null, button2 = chooseButton, onClick2 = { openAppList() }) {}
            !Shizuku.pingBinder() -> show("Shizuku isn't running",
                "Open Shizuku and tap Start for the one-tap clean, or tap Clean below for a guided clean." +
                    ShizukuApp.oldAndroidNote() + last + choose,
                button = "Open Shizuku", button2 = chooseButton, warn = true, onClick2 = { openAppList() }) {
                ShizukuApp.open(this)
            }
            Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> {
                // Ask once by itself (e.g. first open on a new phone), so setup is done before choosing apps
                if (!askedShizuku) { askedShizuku = true; Shizuku.requestPermission(1) }
                show("Allow Clean phone in Shizuku", "Tap Allow on the Shizuku prompt, then tap Clean.",
                    button = "Allow", warn = true) { Shizuku.requestPermission(1) }
            }
            else -> {
                val n = Blocklist.ticked(this).size
                show("Ready", "Shizuku is running. Tap Clean to free up space" +
                    (if (n > 0) " and stop the $n ${if (n == 1) "app" else "apps"} you chose." else ".") + last + choose,
                    button = null, button2 = chooseButton, onClick2 = { openAppList() }) {}
            }
        }
    }

    private fun onCleanTapped() {
        if (running) return
        held = false
        if (!ShizukuApp.installed(this) || !Shizuku.pingBinder()) startGuided() else { pendingRun = true; clean() }
    }

    private fun openAppList() {
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(this, AppsActivity::class.java), REQ_APPS)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_APPS && resultCode == RESULT_OK)
            hold("Apps saved", "Tap Clean to block them and free up space.", null) {}
        if (requestCode == REQ_GUIDED && resultCode == RESULT_OK) {
            LastClean.save(this, "")
            hold("Guided clean done", "Tap Clean any time to run it again.", null) {}
        }
    }

    private fun startGuided() {
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(this, GuidedActivity::class.java), REQ_GUIDED)
    }

    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(permissionResult)
        Shizuku.removeBinderReceivedListener(binderReceived)
        super.onDestroy()
    }

    private fun clean() {
        if (running) return
        if (!ShizukuApp.installed(this) || !Shizuku.pingBinder()) { pendingRun = false; refreshStatus(); return }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            show("Allow Clean phone in Shizuku", "Tap Allow on the Shizuku prompt.", "Ask again", warn = true) {
                Shizuku.requestPermission(1)
            }
            Shizuku.requestPermission(1)
            return
        }
        pendingRun = false
        running = true
        cleanTile.alpha = 0.5f
        show("Cleaning…", "Starting…", null) {}
        val script = Blocklist.scriptHeader(this) +
            resources.openRawResource(R.raw.clean).bufferedReader().use { it.readText() }
        Thread {
            val result = runCatching {
                ShizukuApp.runAsShell(script) { step -> runOnUiThread { if (running) output.text = step } }
            }
            runOnUiThread {
                running = false
                cleanTile.alpha = 1f
                result.onSuccess {
                    Blocklist.markRun(this)
                    LastClean.save(this, it)
                    hold("Phone cleaned", it, null) {}
                }
                    .onFailure {
                        hold("Clean failed", it.cause?.toString() ?: it.toString(), "Try again", warn = true) {
                            onCleanTapped()
                        }
                    }
            }
        }.start()
    }

    private fun hold(title: String, body: String, button: String?, warn: Boolean = false, onClick: () -> Unit) {
        show(title, body, button, warn = warn, onClick = onClick)
        held = true
    }

    private fun show(title: String, body: String, button: String?, button2: String? = null, warn: Boolean = false,
                     onClick2: () -> Unit = {}, onClick: () -> Unit) {
        card.setBackgroundResource(if (warn) R.drawable.card_warn else R.drawable.card)
        headline.text = title
        output.text = body
        action.visibility = if (button == null) View.GONE else View.VISIBLE
        action.text = button
        action.setOnClickListener { onClick() }
        action2.visibility = if (button2 == null) View.GONE else View.VISIBLE
        action2.text = button2
        action2.setOnClickListener { onClick2() }
    }

    companion object {
        private const val REQ_APPS = 1
        private const val REQ_GUIDED = 2
        const val EXTRA_CLEAN = "clean"
    }
}
