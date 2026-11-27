package io.github.valix.cleanphone

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.graphics.Color
import android.graphics.PixelFormat
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Auto mode without Shizuku: opens each app's App info page, goes into its battery page and
 * taps Restricted (or Optimised, to undo), the way a person would. Only acts while a job runs.
 * Matches the labels in the phone's own language, read from the Settings and Xiaomi Security apps,
 * plus the English ones used by AOSP/Pixel, Samsung and Xiaomi.
 */
class AutoService : AccessibilityService() {
    class Job(val pkg: String, val restrict: Boolean)

    private val handler = Handler(Looper.getMainLooper())

    // Labels in the phone's language first, then English
    private val batteryEntry by lazy { local(BATTERY_ENTRY_RES) + BATTERY_ENTRY }
    private val restrict by lazy { local(RESTRICT_RES) + RESTRICT }
    private val allow by lazy { local(ALLOW_RES) + ALLOW }
    private val backgroundSwitch by lazy { local(BACKGROUND_SWITCH_RES) + BACKGROUND_SWITCH }
    private val confirm by lazy {
        (local(CONFIRM_RES) + Resources.getSystem().getString(android.R.string.ok) + CONFIRM).distinct()
    }

    /** The given string resources ("package/name") as the phone shows them, skipping any a phone doesn't have. */
    private fun local(names: List<String>): List<String> = names.mapNotNull { full ->
        val (pkg, name) = full.split('/')
        runCatching {
            val res = packageManager.getResourcesForApplication(pkg)
            val id = res.getIdentifier(name, "string", pkg)
            if (id == 0) null else res.getString(id).trim()
        }.getOrNull()?.takeIf { it.isNotEmpty() }
    }.distinct()
    private var jobs: List<Job> = emptyList()
    private var index = 0
    private var onDone: ((Set<String>) -> Unit)? = null
    private val succeeded = mutableSetOf<String>()

    // Per-app progress
    private var startedAt = 0L
    private var openedBattery = false
    private var scrolls = 0
    private var clickedAt = 0L

    override fun onServiceConnected() {
        instance = this
        // Just switched on from the setup screen: go back to Clean phone and carry on
        if (System.currentTimeMillis() - setupStartedAt < SETUP_WINDOW_MS) {
            setupStartedAt = 0L
            startActivity(Intent(this, GuidedActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }
    }

    override fun onDestroy() {
        hideBar()
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    fun run(list: List<Job>, done: (Set<String>) -> Unit) {
        jobs = list
        index = -1
        succeeded.clear()
        onDone = done
        cancelled = false
        showBar()
        nextApp()
    }

    private fun nextApp() {
        index++
        val job = if (cancelled) null else jobs.getOrNull(index)
        if (job == null) {
            handler.removeCallbacksAndMessages(null)
            hideBar()
            val cb = onDone
            onDone = null
            jobs = emptyList()
            cb?.invoke(succeeded.toSet())
            return
        }
        barText?.text = "${if (job.restrict) "Restricting" else "Allowing"} apps… ${index + 1} of ${jobs.size}"
        barApp?.text = runCatching {
            packageManager.getApplicationInfo(job.pkg, 0).loadLabel(packageManager).toString()
        }.getOrDefault(job.pkg)
        startedAt = System.currentTimeMillis()
        openedBattery = false
        scrolls = 0
        clickedAt = 0L
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${job.pkg}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
        handler.postDelayed(::tick, FIRST_LOOK_MS)
    }

    private fun tick() {
        if (cancelled) return
        val job = jobs.getOrNull(index) ?: return
        val now = System.currentTimeMillis()
        if (now - startedAt > TIMEOUT_MS) {
            nextApp() // couldn't find the setting: left for the manual step
            return
        }
        val root = rootInActiveWindow
        if (root == null) {
            handler.postDelayed(::tick, POLL_MS)
            return
        }

        // Just picked the option: confirm any dialog, then move on
        if (clickedAt > 0) {
            find(root, confirm)?.let { click(it) }
            if (now - clickedAt > SETTLE_MS) {
                succeeded += job.pkg
                nextApp()
                return
            }
            handler.postDelayed(::tick, POLL_MS)
            return
        }

        val option = find(root, if (job.restrict) restrict else allow)
        val switch = findSwitch(root, backgroundSwitch)
        when {
            option != null -> {
                click(option)
                clickedAt = now
            }
            // Pixel / Android 14+: "Allow background usage" off = Restricted
            switch != null -> {
                if (switch.isChecked == job.restrict) click(switch)
                clickedAt = now
            }
            !openedBattery && find(root, batteryEntry) != null -> {
                click(find(root, batteryEntry)!!)
                openedBattery = true
            }
            scrolls < 4 -> {
                scrollable(root)?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                scrolls++
            }
        }
        handler.postDelayed(::tick, POLL_MS)
    }

    // Full-screen cover with progress and a Stop button, drawn over Settings while a job runs.
    // Accessibility actions still reach Settings underneath; stray taps don't.
    private var bar: View? = null
    private var barText: TextView? = null
    private var barApp: TextView? = null
    private var cancelled = false

    private fun showBar() {
        if (bar != null) return
        val dp = resources.displayMetrics.density
        val label = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 22f
            gravity = Gravity.CENTER
        }
        val app = TextView(this).apply {
            setTextColor(Color.rgb(0, 208, 132))
            textSize = 17f
            gravity = Gravity.CENTER
            setPadding(0, (12 * dp).toInt(), 0, (32 * dp).toInt())
        }
        val note = TextView(this).apply {
            setTextColor(Color.argb(170, 255, 255, 255))
            textSize = 14f
            gravity = Gravity.CENTER
            text = "Settings is being changed behind this screen.\nTap Stop to do the rest by hand."
            setPadding(0, 0, 0, (24 * dp).toInt())
        }
        val stop = Button(this).apply {
            text = "Stop"
            setOnClickListener {
                cancelled = true
                barText?.text = "Stopping…"
                handler.removeCallbacksAndMessages(null)
                handler.post { nextApp() }
            }
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.rgb(27, 43, 64))
            val pad = (32 * dp).toInt()
            setPadding(pad, pad, pad, pad)
            addView(label)
            addView(app)
            addView(note)
            addView(stop)
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.BOTTOM }
        runCatching { getSystemService(WindowManager::class.java).addView(layout, lp) }
            .onSuccess { bar = layout; barText = label; barApp = app }
    }

    private fun hideBar() {
        bar?.let { runCatching { getSystemService(WindowManager::class.java).removeView(it) } }
        bar = null
        barText = null
        barApp = null
    }

    /** First visible node whose text is exactly one of [labels], tried in order. */
    private fun find(root: AccessibilityNodeInfo, labels: List<String>): AccessibilityNodeInfo? {
        for (label in labels) {
            root.findAccessibilityNodeInfosByText(label)
                .firstOrNull { it.isVisibleToUser && it.text?.toString()?.trim().equals(label, ignoreCase = true) }
                ?.let { return it }
        }
        return null
    }

    /** The checkable node in the row labelled [label], if any. */
    private fun findSwitch(root: AccessibilityNodeInfo, labels: List<String>): AccessibilityNodeInfo? {
        val text = find(root, labels) ?: return null
        var row: AccessibilityNodeInfo? = text
        repeat(4) {
            val r = row ?: return null
            checkable(r)?.let { return it }
            row = r.parent
        }
        return null
    }

    private fun checkable(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (n.isCheckable) return n
        for (i in 0 until n.childCount) n.getChild(i)?.let { c -> checkable(c)?.let { return it } }
        return null
    }

    private fun scrollable(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (n.isScrollable) return n
        for (i in 0 until n.childCount) n.getChild(i)?.let { c -> scrollable(c)?.let { return it } }
        return null
    }

    private fun click(node: AccessibilityNodeInfo) {
        var n: AccessibilityNodeInfo? = node
        repeat(6) {
            val c = n ?: return
            if (c.isClickable) {
                c.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                return
            }
            n = c.parent
        }
    }

    companion object {
        private const val POLL_MS = 200L
        private const val FIRST_LOOK_MS = 450L
        private const val SETTLE_MS = 600L
        private const val TIMEOUT_MS = 12_000L
        private val BATTERY_ENTRY = listOf("App battery usage", "Battery", "Power", "Battery usage")
        private val RESTRICT = listOf("Restricted", "Restrict background apps")
        private val ALLOW = listOf("Optimized", "Optimised", "Battery saver (recommended)")
        private val BACKGROUND_SWITCH = listOf("Allow background usage")
        private val CONFIRM = listOf("OK", "Restrict", "Confirm")

        // The same labels by resource name (found in AOSP Settings and HyperOS Security), in the phone's language
        private const val S = "com.android.settings"
        private const val X = "com.miui.securitycenter"
        private val BATTERY_ENTRY_RES = listOf("$S/app_battery_usage_title", "$S/battery_details_title",
            "$X/app_manager_details_electric_title_new", "$X/app_manager_details_electric_title")
        private val RESTRICT_RES = listOf("$S/manager_battery_usage_restricted_title",
            "$X/app_manager_powerkeeper_restrict_bg", "$X/app_powerkeeper_restrict_bg")
        private val ALLOW_RES = listOf("$S/manager_battery_usage_optimized_title", "$X/app_powerkeeper_miui_auto")
        private val BACKGROUND_SWITCH_RES = listOf("$S/manager_battery_usage_allow_background_usage_title")
        private val CONFIRM_RES = listOf("$S/battery_tip_restrict_app_dialog_ok")

        private const val SETUP_WINDOW_MS = 10 * 60_000L

        @Volatile var instance: AutoService? = null

        /** Set when the person goes to switch auto mode on; they get 10 minutes to do it. */
        @Volatile var setupStartedAt = 0L

        fun isEnabled(ctx: Context): Boolean {
            val me = ComponentName(ctx, AutoService::class.java).flattenToString()
            val on = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
            return on.split(':').any { it.equals(me, ignoreCase = true) }
        }
    }
}
