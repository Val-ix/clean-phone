package io.github.valix.cleanphone

import android.app.AppOpsManager
import android.content.Context
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import rikka.shizuku.Shizuku

/** Usage access: lets Clean phone read the phone's own record of app use (App check, suggestions). */
object UsageAccess {
    fun granted(ctx: Context): Boolean =
        ctx.getSystemService(AppOpsManager::class.java).unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName
        ) == AppOpsManager.MODE_ALLOWED

    /** Steps shown when it has to be switched on by hand (it's a restricted setting for sideloaded apps on Android 13+). */
    val STEPS = "1. Tap Turn on Usage access, switch on Permit access to app usage data, then press Back.\n" +
            "2. If it says Controlled by restricted setting (or the switch is greyed out): tap Allow restricted settings, " +
            "then the ⋮ menu (top right) → Allow restricted settings, confirm with your PIN or fingerprint, and do step 1 again."

    /** Steps for this phone: the by-hand steps, or why it can't be done here. */
    fun steps(ctx: Context) = if (Restricted.deadEnd(ctx)) Restricted.DEAD_END else STEPS

    /** Shizuku is running but hasn't allowed Clean phone yet (e.g. after a reinstall). */
    fun shizukuNeedsAllow() = Shizuku.pingBinder() && Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED

    fun shizukuReady() = Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED

    /** Apps already kept from running in the background on this phone. Blocking; call off the UI thread. */
    fun blockedOnPhone(ctx: Context): Set<String> {
        if (!shizukuReady()) return emptySet()
        val out = runCatching { ShizukuApp.runAsShell("cmd appops query-op --user 0 RUN_ANY_IN_BACKGROUND ignore") }
            .getOrDefault("")
        return out.lines().map { it.trim() }
            .filter { Regex("""^[A-Za-z0-9_.]+$""").matches(it) && it != ctx.packageName && it != ShizukuApp.PKG }
            .toSet()
    }

    /** With Shizuku running, switch it on without the Settings trip. Blocking; call off the UI thread. */
    fun grantViaShizuku(ctx: Context): Boolean {
        if (!Shizuku.pingBinder() || Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) return false
        // Also lifts the restricted-setting block, so auto mode can be switched on too
        runCatching { ShizukuApp.runAsShell(
            "appops set ${ctx.packageName} GET_USAGE_STATS allow\n" +
            "appops set ${ctx.packageName} ACCESS_RESTRICTED_SETTINGS allow") }
        return granted(ctx)
    }
}

/**
 * Android 13+ blocks Usage access and Accessibility for apps installed from a downloaded file
 * ("restricted settings") until the person allows them from App info's ⋮ menu. Store installs
 * aren't blocked. Xiaomi's App info has no such menu, so there it can't be lifted by hand.
 */
object Restricted {
    fun blocked(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        // Either of these switched on means the block has been lifted
        if (UsageAccess.granted(ctx) || AutoService.isEnabled(ctx)) return false
        // Apps can't read this op on some phones (SecurityException); then fall back below
        val mode = runCatching {
            ctx.getSystemService(AppOpsManager::class.java).unsafeCheckOpNoThrow(
                "android:access_restricted_settings", Process.myUid(), ctx.packageName)
        }
        when (mode.getOrNull()) {
            AppOpsManager.MODE_ALLOWED -> return false
            AppOpsManager.MODE_ERRORED, AppOpsManager.MODE_IGNORED -> return true
        }
        // Op unreadable: go by how the app was installed (from a file = restricted)
        val source = runCatching { ctx.packageManager.getInstallSourceInfo(ctx.packageName).packageSource }.getOrNull()
        return source == PackageInstaller.PACKAGE_SOURCE_LOCAL_FILE ||
            source == PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE
    }

    private val noMenu = Build.MANUFACTURER.lowercase() in setOf("xiaomi", "redmi", "poco")

    /** Blocked, and this phone has no way to unblock it by hand. */
    fun deadEnd(ctx: Context) = blocked(ctx) && noMenu

    /** Worth showing the Allow restricted settings button. */
    fun canAllow(ctx: Context) = blocked(ctx) && !noMenu

    const val DEAD_END = "This phone doesn't allow it for apps installed from a downloaded file, " +
        "and Xiaomi phones have no option to unblock it. Everything else still works.\n\n" +
        "To unlock it: start Shizuku (see Options) and open this page again, or install Clean phone from a store."
}
