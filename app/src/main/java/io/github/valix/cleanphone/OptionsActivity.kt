package io.github.valix.cleanphone

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku

@Suppress("DEPRECATION") // android.widget.Switch: fine without AndroidX
class OptionsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_options)

        findViewById<Button>(R.id.apps).setOnClickListener {
            startActivity(Intent(this, AppsActivity::class.java))
        }
        findViewById<Switch>(R.id.clearCaches).apply {
            isChecked = Blocklist.clearCaches(this@OptionsActivity)
            setOnCheckedChangeListener { _, on -> Blocklist.setClearCaches(this@OptionsActivity, on) }
        }
        findViewById<Switch>(R.id.killBackground).apply {
            isChecked = Blocklist.killBackground(this@OptionsActivity)
            setOnCheckedChangeListener { _, on -> Blocklist.setKillBackground(this@OptionsActivity, on) }
        }
        findViewById<Switch>(R.id.tile).apply {
            isChecked = Shortcuts.tileOn(this@OptionsActivity)
            setOnCheckedChangeListener { _, on -> Shortcuts.setTile(this@OptionsActivity, on) }
        }
        findViewById<Switch>(R.id.widget).apply {
            isChecked = Shortcuts.widgetOn(this@OptionsActivity)
            setOnCheckedChangeListener { _, on -> Shortcuts.setWidget(this@OptionsActivity, on) }
        }
        findViewById<Switch>(R.id.reminder).apply {
            isChecked = Reminder.isOn(this@OptionsActivity)
            setOnCheckedChangeListener { _, on -> Reminder.set(this@OptionsActivity, on) }
        }
        findViewById<Button>(R.id.preinstalled).setOnClickListener {
            startActivity(Intent(this, PreinstalledActivity::class.java))
        }
        speedSwitch(R.id.fastAnim, { fastAnimations() }) { on ->
            val v = if (on) "0.5" else "1.0"
            "settings put global window_animation_scale $v; settings put global transition_animation_scale $v; " +
                "settings put global animator_duration_scale $v"
        }
        speedSwitch(R.id.noScan, { noScanning() }) { on ->
            val v = if (on) 0 else 1
            "settings put global wifi_scan_always_enabled $v; settings put global ble_scan_always_enabled $v"
        }
        findViewById<TextView>(R.id.oldAndroid).apply {
            if (ShizukuApp.oldAndroid) { visibility = View.VISIBLE; text = ShizukuApp.oldAndroidNote().trim() }
        }
        findViewById<Button>(R.id.openShizuku).setOnClickListener { ShizukuApp.open(this) }
        findViewById<Button>(R.id.playStore).setOnClickListener { ShizukuApp.openPlayStore(this) }
        findViewById<Button>(R.id.github).setOnClickListener { ShizukuApp.openGitHub(this) }
        findViewById<Button>(R.id.allowAll).setOnClickListener { allowAll() }
        findViewById<Button>(R.id.bootSetup).setOnClickListener { setUpBoot() }
        findViewById<Button>(R.id.autoOn).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<Button>(R.id.allowRestricted).apply {
            visibility = if (Restricted.canAllow(this@OptionsActivity)) View.VISIBLE else View.GONE
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        }
    }

    private fun fastAnimations() =
        Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) < 0.75f

    private fun noScanning() =
        Settings.Global.getInt(contentResolver, "wifi_scan_always_enabled", 0) == 0 &&
            Settings.Global.getInt(contentResolver, "ble_scan_always_enabled", 0) == 0

    /** A switch whose state lives in the phone's settings; changing it runs [command] through Shizuku. */
    private fun speedSwitch(id: Int, current: () -> Boolean, command: (Boolean) -> String) {
        val sw = findViewById<Switch>(id)
        sw.isChecked = current()
        sw.setOnCheckedChangeListener { _, on ->
            if (on == current()) return@setOnCheckedChangeListener
            if (!shizukuReady()) {
                Toast.makeText(this, "Needs Shizuku running and allowed", Toast.LENGTH_LONG).show()
                sw.isChecked = !on
                return@setOnCheckedChangeListener
            }
            Thread {
                runCatching { ShizukuApp.runAsShell(command(on)) }
                runOnUiThread { sw.isChecked = current() }
            }.start()
        }
    }

    private fun shizukuReady() =
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED

    private fun bootReady() = packageManager.checkPermission(
        "android.permission.WRITE_SECURE_SETTINGS", ShizukuApp.PKG) == PackageManager.PERMISSION_GRANTED

    /**
     * Shizuku's non-root "Start on boot" needs WRITE_SECURE_SETTINGS, which normally takes a
     * computer to grant. The shell user can grant it, so do it through Shizuku itself; also stop
     * battery saving (and Xiaomi's autostart block) from killing Shizuku.
     */
    private fun setUpBoot() {
        if (!shizukuReady()) {
            Toast.makeText(this, "Shizuku needs to be running and allowed first", Toast.LENGTH_LONG).show()
            return
        }
        val pkg = ShizukuApp.PKG
        val script = """
            pm grant $pkg android.permission.WRITE_SECURE_SETTINGS
            cmd deviceidle whitelist +$pkg >/dev/null
            [ -n "${'$'}(getprop ro.miui.ui.version.code)" ] && cmd appops set $pkg 10008 allow
            true
        """.trimIndent()
        Thread {
            val r = runCatching { ShizukuApp.runAsShell(script) }
            runOnUiThread {
                onResume()
                if (r.isSuccess && bootReady()) {
                    Toast.makeText(this, "Done. Now turn on Start on boot in Shizuku's settings", Toast.LENGTH_LONG).show()
                    ShizukuApp.open(this)
                } else {
                    Toast.makeText(this, "Couldn't set it up: ${r.exceptionOrNull() ?: "permission not granted"}",
                        Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    /** Undo every block (e.g. before uninstalling Clean phone) and clear the tick list. */
    private fun allowAll() {
        if (!shizukuReady()) {
            // Blocks set by hand in guided mode are undone by hand too
            if (Guided.done(this).isEmpty()) {
                Toast.makeText(this, "Nothing to undo", Toast.LENGTH_LONG).show()
            } else {
                startActivity(Intent(this, GuidedActivity::class.java).putExtra(GuidedActivity.EXTRA_UNBLOCK_ALL, true))
            }
            return
        }
        val pkgs = Blocklist.everBlocked(this)
        val script = pkgs.joinToString("\n") { "cmd appops set $it RUN_ANY_IN_BACKGROUND allow" }
        Thread {
            val ok = runCatching { ShizukuApp.runAsShell(script) }.isSuccess
            runOnUiThread {
                if (ok) {
                    Blocklist.clearAll(this)
                    onResume()
                    Toast.makeText(this, "${pkgs.size} apps allowed in background again", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this, "Failed, try again", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    override fun onResume() {
        super.onResume()
        findViewById<Button>(R.id.apps).text = "Apps to block (${Blocklist.ticked(this).size})"
        val autoBlocked = !AutoService.isEnabled(this) && Restricted.deadEnd(this)
        findViewById<TextView>(R.id.autoStatus).text = when {
            AutoService.isEnabled(this) -> "On ✓"
            autoBlocked -> "Not available: this phone blocks it for apps installed from a downloaded file. " +
                "Guided clean still works, and with Shizuku it isn't needed."
            else -> "Off"
        }
        findViewById<Button>(R.id.autoOn).visibility = if (autoBlocked) View.GONE else View.VISIBLE
        findViewById<Button>(R.id.allowRestricted).visibility = if (Restricted.canAllow(this)) View.VISIBLE else View.GONE
        // With Shizuku, lift the block quietly so Usage access and auto mode work
        if (shizukuReady() && Restricted.blocked(this)) Thread {
            UsageAccess.grantViaShizuku(this)
            if (!Restricted.blocked(this)) runOnUiThread { onResume() }
        }.start()
        val installed = ShizukuApp.installed(this)
        findViewById<TextView>(R.id.shizukuStatus).text = when {
            !installed -> "Not installed"
            !Shizuku.pingBinder() -> "Installed, not running"
            Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> "Running, Clean phone not allowed yet"
            else -> "Running and allowed ✓"
        }
        findViewById<Button>(R.id.openShizuku).isEnabled = installed
        findViewById<Button>(R.id.bootSetup).apply {
            when {
                Build.VERSION.SDK_INT < Build.VERSION_CODES.R -> {
                    text = "Start on boot needs Android 11+"
                    isEnabled = false
                }
                installed && bootReady() -> text = "Start on boot: set up ✓ (redo)"
                else -> text = "Let Shizuku start on boot"
            }
        }
    }
}
