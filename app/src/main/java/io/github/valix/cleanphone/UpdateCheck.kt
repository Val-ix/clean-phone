package io.github.valix.cleanphone

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.Button
import android.widget.TextView
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * "Check for updates" on the About page. Runs only when the button is tapped: one request to
 * GitHub for the latest release of this app, nothing else is sent. A newer version gets a
 * Download button that opens the APK link in the browser; Android then asks before installing.
 */
object UpdateCheck {
    private const val REPO = "Val-ix/clean-phone"
    private const val API = "https://api.github.com/repos/$REPO/releases/latest"
    const val RELEASES = "https://github.com/$REPO/releases/latest"

    class Release(val version: String, val apkUrl: String?, val pageUrl: String)

    fun attach(a: Activity, check: Button, result: TextView, download: Button) {
        val installed = a.packageManager.getPackageInfo(a.packageName, 0).versionName ?: "0"
        check.setOnClickListener {
            check.isEnabled = false
            download.visibility = View.GONE
            result.visibility = View.VISIBLE
            result.text = "Checking…"
            Thread {
                var release: Release? = null
                val text = try {
                    val r = latest()
                    if (newer(r.version, installed)) {
                        release = r
                        "Version ${r.version} is available (you have $installed)." +
                            if (a.packageName.startsWith("io.github.")) ""
                            else "\n\nThis copy has its own app ID, so the GitHub download would install as a second app next to it."
                    } else "You have the latest version ($installed)."
                } catch (e: Exception) {
                    "Couldn't reach GitHub. Check the internet connection and try again."
                }
                a.runOnUiThread {
                    if (a.isFinishing) return@runOnUiThread
                    check.isEnabled = true
                    result.text = text
                    val r = release ?: return@runOnUiThread
                    download.text = "Download ${r.version}"
                    download.visibility = View.VISIBLE
                    download.setOnClickListener {
                        try {
                            a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(r.apkUrl ?: r.pageUrl)))
                        } catch (e: Exception) {
                            result.text = "No browser found. The download is at ${r.pageUrl}"
                        }
                    }
                }
            }.start()
        }
    }

    private fun latest(): Release {
        val c = URL(API).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15000
            c.readTimeout = 15000
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.setRequestProperty("User-Agent", "update-check")
            if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode}")
            val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            val assets = j.optJSONArray("assets")
            var apk: String? = null
            if (assets != null) for (i in 0 until assets.length()) {
                val u = assets.getJSONObject(i).optString("browser_download_url")
                if (u.endsWith(".apk")) { apk = u; break }
            }
            return Release(j.getString("tag_name").trimStart('v', 'V'), apk, j.optString("html_url", RELEASES))
        } finally {
            c.disconnect()
        }
    }

    /** "5.10" is newer than "5.9"; missing parts count as 0. */
    fun newer(remote: String, installed: String): Boolean {
        val r = remote.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val l = installed.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(r.size, l.size)) {
            val d = r.getOrElse(i) { 0 } - l.getOrElse(i) { 0 }
            if (d != 0) return d > 0
        }
        return false
    }
}
