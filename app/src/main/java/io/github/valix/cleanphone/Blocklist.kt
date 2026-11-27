package io.github.valix.cleanphone

import android.content.Context

/**
 * Options: the ticked apps, which ones were blocked last run (so unticked ones get unblocked)
 * and the on/off switches for each cleaning step.
 */
object Blocklist {
    private val validPkg = Regex("""^[A-Za-z0-9_.]+$""")

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("blocklist", Context.MODE_PRIVATE)

    fun isConfigured(ctx: Context) = prefs(ctx).contains("ticked")

    fun ticked(ctx: Context): Set<String> =
        prefs(ctx).getStringSet("ticked", null)?.toSet() ?: emptySet()

    fun save(ctx: Context, pkgs: Set<String>) =
        prefs(ctx).edit().putStringSet("ticked", pkgs.filter { validPkg.matches(it) }.toSet()).apply()

    private fun lastBlocked(ctx: Context): Set<String> =
        prefs(ctx).getStringSet("lastBlocked", null)?.toSet() ?: emptySet()

    /** Shell lines that set HOGS and UNBLOCK for clean.sh. */
    fun scriptHeader(ctx: Context): String {
        val hogs = ticked(ctx).filter { validPkg.matches(it) }.sorted()
        val unblock = (lastBlocked(ctx) - hogs.toSet()).filter { validPkg.matches(it) }.sorted()
        return "HOGS=\"${hogs.joinToString(" ")}\"\nUNBLOCK=\"${unblock.joinToString(" ")}\"\n" +
            "CLEAR_CACHES=${if (clearCaches(ctx)) 1 else 0}\nKILL_BG=${if (killBackground(ctx)) 1 else 0}\n"
    }

    fun clearCaches(ctx: Context) = prefs(ctx).getBoolean("clearCaches", true)
    fun setClearCaches(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("clearCaches", on).apply()
    fun killBackground(ctx: Context) = prefs(ctx).getBoolean("killBackground", true)
    fun setKillBackground(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("killBackground", on).apply()

    /** Every app this app may have blocked, for "Allow all again". */
    fun everBlocked(ctx: Context) = (ticked(ctx) + lastBlocked(ctx)).filter { validPkg.matches(it) }

    fun clearAll(ctx: Context) =
        prefs(ctx).edit().putStringSet("ticked", emptySet()).putStringSet("lastBlocked", emptySet()).apply()

    /** Apps found already blocked on the phone (e.g. after a reinstall): unticking them unblocks them next clean. */
    fun addBlocked(ctx: Context, pkgs: Set<String>) =
        prefs(ctx).edit().putStringSet("lastBlocked", lastBlocked(ctx) + pkgs.filter { validPkg.matches(it) }).apply()

    fun markRun(ctx: Context) =
        prefs(ctx).edit().putStringSet("lastBlocked", ticked(ctx)).apply()
}
