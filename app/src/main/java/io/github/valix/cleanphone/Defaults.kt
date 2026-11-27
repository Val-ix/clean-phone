package io.github.valix.cleanphone

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.provider.Telephony
import android.telecom.TelecomManager

/**
 * Apps that must not just disappear: the phone's default phone, texts and home screen apps
 * (removing them can leave the phone unable to call or text), and apps that look like banking,
 * passwords or messaging, which get a warning before removal.
 */
object Defaults {
    /** package -> what it is the default for, e.g. "phone and texts app" */
    fun roles(ctx: Context): Map<String, String> {
        val m = linkedMapOf<String, MutableList<String>>()
        fun add(pkg: String?, role: String) { if (!pkg.isNullOrEmpty() && pkg != "android") m.getOrPut(pkg) { mutableListOf() } += role }
        add(runCatching { ctx.getSystemService(TelecomManager::class.java).defaultDialerPackage }.getOrNull(), "phone")
        add(runCatching { Telephony.Sms.getDefaultSmsPackage(ctx) }.getOrNull(), "texts")
        add(ctx.packageManager.resolveActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY
        )?.activityInfo?.packageName, "home screen")
        return m.mapValues { (_, r) -> r.joinToString(" and ") + " app" }
    }

    fun openDefaultApps(ctx: Context) = runCatching {
        ctx.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
    }.onFailure { ctx.startActivity(Intent(Settings.ACTION_SETTINGS)) }

    private val SENSITIVE = Regex(
        "bank|money|monzo|revolut|starling|capital|credit|loan|invest|wallet|paypal|\\bpay\\b|finance|" +
            "authenticat|password|bitwarden|lastpass|1password|nhs|whatsapp|messenger|signal|telegram|viber|orca",
        RegexOption.IGNORE_CASE,
    )

    fun sensitive(pkg: String, label: String) = SENSITIVE.containsMatchIn(pkg) || SENSITIVE.containsMatchIn(label)
}
