package io.github.valix.cleanphone

import android.content.Context
import android.content.Intent
import android.net.Uri
import rikka.shizuku.Shizuku
import java.util.concurrent.TimeUnit

/** The Shizuku app (install / open) and running shell commands through it. */
object ShizukuApp {
    const val PKG = "moe.shizuku.privileged.api"
    private const val PLAY = "https://play.google.com/store/apps/details?id=$PKG"
    private const val GITHUB = "https://github.com/RikkaApps/Shizuku/releases/latest"

    fun installed(ctx: Context) = ctx.packageManager.getLaunchIntentForPackage(PKG) != null

    /** Android 10 and older have no Wireless debugging, so Shizuku can't start (or restart after a reboot) on its own. */
    val oldAndroid get() = android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R

    fun oldAndroidNote() = if (!oldAndroid) "" else
        "\n\nThis phone has Android 10 or older, so Shizuku can't start by itself: after every restart it has to be " +
            "started again from a computer with a USB cable (in Shizuku, see Start via computer). " +
            "Until then, use the guided clean."

    fun open(ctx: Context) {
        ctx.packageManager.getLaunchIntentForPackage(PKG)?.let { ctx.startActivity(it) }
    }

    fun openPlayStore(ctx: Context) = view(ctx, PLAY)
    fun openGitHub(ctx: Context) = view(ctx, GITHUB)

    private fun view(ctx: Context, url: String) =
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    /**
     * Runs the script as the adb shell user, the same way Shizuku's rish does.
     * (Shizuku's UserService route crashes on HyperOS / Android 16, and newProcess is
     * private in the 13.x API, hence the reflection.)
     */
    /** Lines starting "@step " are progress for [onStep], not part of the result. */
    fun runAsShell(script: String, onStep: (String) -> Unit = {}): String {
        val newProcess = Shizuku::class.java.getDeclaredMethod(
            "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java
        ).apply { isAccessible = true }
        val p = newProcess.invoke(null, arrayOf("sh", "-c", "{\n$script\n} 2>&1"), null, null) as Process
        p.outputStream.close()
        // Shizuku's remote process doesn't support waitFor(timeout), so wait on a thread instead
        val out = StringBuilder()
        val reader = Thread {
            p.inputStream.bufferedReader().useLines { lines ->
                for (l in lines) if (l.startsWith("@step ")) onStep(l.removePrefix("@step ")) else out.appendLine(l)
            }
            p.waitFor()
        }.apply { start() }
        reader.join(TimeUnit.SECONDS.toMillis(300))   // slow eMMC phones (Moto E7i): trim-caches alone took >90 s
        if (reader.isAlive) {
            p.destroy()
            throw IllegalStateException("Timed out after 5 minutes")
        }
        return out.toString().trim()
    }
}
