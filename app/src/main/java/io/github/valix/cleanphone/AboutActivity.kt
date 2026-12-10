package io.github.valix.cleanphone

import android.app.Activity
import android.os.Bundle
import android.webkit.WebView
import android.widget.Button
import android.widget.TextView

/** Version and what changed in each version. The setup guide has its own button on the home screen. */
class AboutActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_about)
        val version = packageManager.getPackageInfo(packageName, 0).versionName
        findViewById<TextView>(R.id.version).text = "Version $version"
        UpdateCheck.attach(this, findViewById(R.id.checkUpdates), findViewById(R.id.updateResult), findViewById(R.id.download))
        findViewById<android.widget.Switch>(R.id.notifyUpdates).apply {
            isChecked = UpdateCheck.notifyOn(this@AboutActivity)
            setOnCheckedChangeListener { _, on -> UpdateCheck.setNotify(this@AboutActivity, on) }
        }
        if (intent.getBooleanExtra(UpdateCheck.EXTRA_CHECK, false)) findViewById<Button>(R.id.checkUpdates).performClick()
        val (latest, items) = CHANGES.first()
        findViewById<TextView>(R.id.latestTitle).text = "What's new in $latest"
        findViewById<TextView>(R.id.latest).text = items.joinToString("\n") { "• $it" }
        findViewById<TextView>(R.id.earlier).text = CHANGES.drop(1).joinToString("\n\n") { (v, list) ->
            "$v\n" + list.joinToString("\n") { "• $it" }
        }
    }

    companion object {
        /** Newest first. Add a line here with every version. */
        val CHANGES = listOf(
            "5.7" to listOf("Tells you when a new version is out: a notification after a weekly check with GitHub. Switch it off on the About page",),
            "5.6" to listOf(
                "About: Check for updates asks GitHub for the newest version and offers a Download button. This is the only time the app goes online",
            ),
            "5.5" to listOf(
                "Auto mode removed: some banking apps refuse to run while an app you installed yourself has Accessibility access. Use Shizuku, or the guided clean, instead",
            ),
            "5.4" to listOf(
                "Home screen shows when you last cleaned and what it freed",
                "Options: a Clean button for Quick Settings and a Clean widget for the home screen (both off until you switch them on)",
                "Options: weekly reminder notification (off until you switch it on)",
                "Auto mode works on phones set to other languages, not just English",
            ),
            "5.3" to listOf(
                "New home screen with big buttons for Clean, App check and Preinstalled apps",
                "Opening the app no longer cleans straight away: tap Clean when you want it",
                "Shows whether Shizuku is running, with an Open Shizuku button when it isn't",
                "Options moved to the top corner; Guide and About have their own buttons",
            ),
            "5.2" to listOf(
                "Preinstalled apps: remove apps that came with the phone (with Shizuku) and restore them any time",
                "The default phone, texts and home screen apps can't be removed by mistake: App check offers Change default instead",
                "Warning before removing banking, password or messaging apps",
                "Options: Faster animations, and stop background Wi-Fi/Bluetooth scanning",
                "Cleaning shows each step as it happens",
                "App check warns when the phone has too little usage history for its suggestions to be reliable",
                "Android 10 and older: explains that Shizuku must be started from a computer after every restart",
            ),
            "5.1" to listOf("App check also lists all your other apps (biggest first) with tick boxes, so any app can be removed"),
            "5.0" to listOf("App check: tick boxes next to apps in the uninstall lists, then Remove selected removes them all in one go (with Shizuku without a question per app)"),
            "4.9.2" to listOf("Cleaning can take up to 5 minutes on slower phones before it gives up (was 90 seconds)"),
            "4.9.1" to listOf("Setup guide: what to do if Shizuku won't pair or stops straight after Start"),
            "4.9" to listOf(
                "Setup guide and this About page are now in the app",
                "With Shizuku running, the first open sets everything up itself: Usage access and the restricted-setting block",
                "Apps already blocked on the phone (e.g. after reinstalling) show in the list as Already blocked",
                "The phone's own system apps are never suggested for blocking"),
            "4.8" to listOf("Spots more reliably when the phone blocks settings for downloaded apps (Xiaomi)"),
            "4.7" to listOf(
                "Opens on the main screen with Clean now; choosing apps is optional",
                "Keeps your place when you leave the app and come back",
                "No more dead-end steps on Xiaomi phones that block restricted settings"),
            "4.6" to listOf("Steps for Usage access when it's a restricted setting",
                "Asks Shizuku for permission again after a reinstall"),
            "4.5" to listOf("Suggestions come only from scanning this phone"),
            "4.4" to listOf("Nothing is ticked on a new install; suggested apps are marked instead"),
            "4.3" to listOf("App check: unused, busy and big apps"),
            "4.1" to listOf("Auto mode: sets every ticked app to Restricted in one go"),
            "3.3" to listOf("Guided mode restricts each app once instead of force stopping every time"),
            "3.2" to listOf("New icon"),
            "3.1" to listOf("Guided mode for phones without Shizuku"),
            "2.2" to listOf("Let Shizuku start on boot"),
            "2.1" to listOf("Tick list of apps to block, and Options"),
            "1.0" to listOf("One-tap clean through Shizuku"),
        )
    }
}

/** The setup guide, shown from the copy inside the app (no internet needed). */
class GuideActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val web = WebView(this)
        web.settings.javaScriptEnabled = false
        // Android 15 draws apps edge to edge; keep the page clear of the top bar like the other screens
        setContentView(android.widget.FrameLayout(this).apply { fitsSystemWindows = true; addView(web) })
        web.loadUrl("file:///android_asset/guide.html")
    }
}
