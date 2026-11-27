package io.github.valix.cleanphone

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku

/**
 * Apps that came with the phone. Through Shizuku they are removed for this user only
 * (pm uninstall -k --user 0): the app stays in the phone's system files, so Restore
 * (cmd package install-existing) brings it straight back, and a factory reset restores all.
 * Only apps with an icon, plus known background bloat, are offered; core parts of Android,
 * the Play Store, the keyboard and the default phone/texts/home apps never are.
 */
class PreinstalledActivity : Activity() {
    private class App(val pkg: String, val label: String, val icon: Drawable?, val known: Boolean)

    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private lateinit var action: Button
    private lateinit var removeBtn: Button
    private val picked = linkedMapOf<String, String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_preinstalled)
        list = findViewById(R.id.list)
        status = findViewById(R.id.status)
        action = findViewById(R.id.action)
        removeBtn = findViewById(R.id.removeSelected)
        removeBtn.setOnClickListener { confirmRemove() }
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    private fun ready() = Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED

    private fun load() {
        list.removeAllViews()
        picked.clear()
        updateRemove()
        if (!ready()) {
            status.text = "Removing apps that came with the phone needs Shizuku running and allowed. " +
                "Normal uninstall can't remove them." + ShizukuApp.oldAndroidNote()
            action.visibility = View.VISIBLE
            action.text = if (ShizukuApp.installed(this)) "Open Shizuku" else "Options (get Shizuku)"
            action.setOnClickListener {
                if (ShizukuApp.installed(this)) {
                    if (Shizuku.pingBinder()) Shizuku.requestPermission(5) else ShizukuApp.open(this)
                } else startActivity(Intent(this, OptionsActivity::class.java))
            }
            return
        }
        action.visibility = View.GONE
        status.text = "Checking…"
        Thread {
            val (removable, removed) = runCatching { collect() }.getOrDefault(emptyList<App>() to emptyList())
            runOnUiThread { show(removable, removed) }
        }.start()
    }

    private fun collect(): Pair<List<App>, List<App>> {
        val pm = packageManager
        val roles = Defaults.roles(this)
        val ime = runCatching {
            getSystemService(InputMethodManager::class.java).enabledInputMethodList.map { it.packageName }
        }.getOrDefault(emptyList())
        val keep = CORE + roles.keys + ime + setOf(packageName, ShizukuApp.PKG)

        val removable = pm.getInstalledApplications(0)
            .filter { it.flags and ApplicationInfo.FLAG_SYSTEM != 0 && it.packageName !in keep }
            .filter { pm.getLaunchIntentForPackage(it.packageName) != null || it.packageName in KNOWN }
            .map { App(it.packageName, it.loadLabel(pm).toString(), it.loadIcon(pm), it.packageName in KNOWN) }
            .sortedWith(compareBy({ !it.known }, { it.label.lowercase() }))

        // System apps installed on the phone but removed for this user (by this screen, adb or another tool)
        val all = ShizukuApp.runAsShell("pm list packages -s -u").lines().map { it.removePrefix("package:").trim() }
        val present = ShizukuApp.runAsShell("pm list packages -s").lines().map { it.removePrefix("package:").trim() }.toSet()
        val removed = all.filter { it.isNotEmpty() && it !in present }.map { p ->
            val ai = runCatching { pm.getApplicationInfo(p, PackageManager.MATCH_UNINSTALLED_PACKAGES) }.getOrNull()
            App(p, ai?.loadLabel(pm)?.toString() ?: p, ai?.loadIcon(pm), p in KNOWN)
        }.sortedBy { it.label.lowercase() }
        return removable to removed
    }

    private fun show(removable: List<App>, removed: List<App>) {
        list.removeAllViews()
        status.text = "Apps that came with the phone. Removing one takes it away for you only: it stays in the " +
            "phone's system files, so Restore puts it back straight away (a factory reset also brings everything back).\n\n" +
            "Marked \"Usually safe\" = known background or advert apps. Leave anything you don't recognise."
        heading("Can be removed (${removable.size})")
        for (a in removable) row(a, if (a.known) "Usually safe to remove · ${a.pkg}" else a.pkg, null) { on ->
            if (on) picked[a.pkg] = a.label else picked.remove(a.pkg)
            updateRemove()
        }
        if (removed.isNotEmpty()) {
            heading("Removed (${removed.size})")
            for (a in removed) row(a, a.pkg, "Restore" to { restore(a) }, null)
        }
    }

    private fun heading(t: String) {
        val dp = resources.displayMetrics.density
        list.addView(TextView(this).apply {
            text = t
            textSize = 19f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, (24 * dp).toInt(), 0, (8 * dp).toInt())
        })
    }

    private fun row(a: App, info: String, button: Pair<String, () -> Unit>?, onTick: ((Boolean) -> Unit)?) {
        val r = layoutInflater.inflate(R.layout.row_check, list, false)
        a.icon?.let { r.findViewById<ImageView>(R.id.icon).setImageDrawable(it) }
        r.findViewById<TextView>(R.id.label).text = a.label
        r.findViewById<TextView>(R.id.info).text = info
        r.findViewById<Button>(R.id.go).apply {
            if (button == null) visibility = View.GONE
            else { text = button.first; setOnClickListener { button.second() } }
        }
        if (onTick != null) r.findViewById<CheckBox>(R.id.pick).apply {
            visibility = View.VISIBLE
            setOnCheckedChangeListener { _, on -> onTick(on) }
            r.setOnClickListener { toggle() }
        }
        list.addView(r)
    }

    private fun updateRemove() {
        removeBtn.visibility = if (picked.isEmpty()) View.GONE else View.VISIBLE
        removeBtn.text = "Remove ${picked.size} selected app" + if (picked.size == 1) "" else "s"
    }

    private fun confirmRemove() {
        AlertDialog.Builder(this)
            .setTitle("Remove ${picked.size} app" + if (picked.size == 1) "?" else "s?")
            .setMessage(picked.values.joinToString("\n") + "\n\nThey can be put back any time from the Removed list below.")
            .setPositiveButton("Remove") { _, _ -> exec(picked.keys.toList(), "pm uninstall -k --user 0", "Removed") }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun restore(a: App) = exec(listOf(a.pkg), "cmd package install-existing", "Restored")

    private fun exec(pkgs: List<String>, cmd: String, done: String) {
        status.text = "Working…"
        list.removeAllViews()
        removeBtn.visibility = View.GONE
        Thread {
            val out = runCatching {
                ShizukuApp.runAsShell(pkgs.joinToString("\n") { "$cmd '$it' 2>&1 | grep -q -i -E 'success|installed for user' && echo ok" })
            }.getOrDefault("")
            val ok = out.lines().count { it.trim() == "ok" }
            runOnUiThread {
                Toast.makeText(this, "$done $ok of ${pkgs.size}", Toast.LENGTH_LONG).show()
                load()
            }
        }.start()
    }

    companion object {
        /** Never offered: removing these breaks the phone, the Play Store or Google sign-in. */
        private val CORE = setOf(
            "android", "com.android.systemui", "com.android.settings", "com.android.vending",
            "com.google.android.gms", "com.google.android.gsf", "com.android.phone", "com.android.shell",
            "com.android.packageinstaller", "com.google.android.packageinstaller",
            "com.android.permissioncontroller", "com.google.android.permissioncontroller",
            "com.android.documentsui", "com.google.android.documentsui", "com.android.providers.downloads.ui",
            "com.android.stk", "com.android.server.telecom", "com.android.bluetooth", "com.android.nfc",
            "com.google.android.webview", "com.android.webview", "com.google.android.trichromelibrary",
            "com.android.launcher3", "com.google.android.apps.nexuslauncher", "com.miui.home", "com.sec.android.app.launcher",
            "com.miui.securitycenter", "com.android.emergency", "com.google.android.contacts",
        )

        /** Background and advert apps phone makers add, safe to remove (no icon, so listed by name). */
        private val KNOWN = setOf(
            "com.facebook.services", "com.facebook.system", "com.facebook.appmanager", "com.facebook.katana",
            "com.facebook.orca", "com.instagram.android", "com.netflix.mediaclient", "com.netflix.partner.activation",
            "com.linkedin.android", "com.spotify.music", "com.amazon.mShop.android.shopping", "com.amazon.appmanager",
            "com.booking", "com.tiktok", "com.zhiliaoapp.musically", "com.microsoft.office.officehubrow",
            "com.microsoft.skydrive", "com.microsoft.teams", "com.truecaller",
            "com.motorola.demo", "com.motorola.help", "com.motorola.motocare", "com.motorola.motocare.internal",
            "com.motorola.genie", "com.motorola.motocit", "com.motorola.bach.modemstats", "com.motorola.timeweatherwidget",
            "com.motorola.ccc.devicemanagement", "com.motorola.ccc.notification", "com.lmi.motorola.rescuesecurity",
            "com.lenovo.lsf.user",
            "com.miui.analytics", "com.miui.msa.global", "com.miui.daemon", "com.xiaomi.mipicks", "com.miui.videoplayer",
            "com.mi.globalbrowser", "com.miui.player", "com.xiaomi.glgm", "com.miui.bugreport",
            "com.samsung.android.bixby.agent", "com.samsung.android.app.spage", "com.samsung.android.game.gamehome",
            "com.google.android.apps.youtube.music", "com.google.android.videos", "com.google.android.apps.wellbeing",
            "com.google.android.apps.tachyon", "com.google.android.feedback",
        )
    }
}
