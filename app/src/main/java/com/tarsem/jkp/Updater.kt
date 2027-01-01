package com.tarsem.jkp

import android.app.*
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.net.URL

class Updater(private val a: Activity) {
    private var busy = false

    fun afterUpdate() {
        val p = a.getSharedPreferences("upd", 0)
        val seen = p.getInt("seen", 0)
        val info = a.packageManager.getPackageInfo(a.packageName, 0)
        val updated = info.firstInstallTime != info.lastUpdateTime
        if (seen != BuildConfig.VERSION_CODE && (seen > 0 || updated))
            AlertDialog.Builder(a).setTitle("🎉 ऐप अपडेट हो गया")
                .setMessage("नया वर्जन ${BuildConfig.VERSION_NAME} चालू है")
                .setPositiveButton("ठीक है", null).show()
        p.edit().putInt("seen", BuildConfig.VERSION_CODE).apply()
    }

    fun check() = Thread {
        try {
            val r = JSONObject(URL("https://api.github.com/repos/${BuildConfig.REPO}/releases/latest").readText())
            val code = r.getString("tag_name").removePrefix("v").toInt()
            val url = r.getJSONArray("assets").getJSONObject(0).getString("browser_download_url")
            if (code > BuildConfig.VERSION_CODE) a.runOnUiThread {
                if (!a.isFinishing) AlertDialog.Builder(a).setTitle("⬇️ नया अपडेट आया है")
                    .setMessage(r.optString("name"))
                    .setPositiveButton("अपडेट करें") { _, _ -> download(url) }
                    .setNegativeButton("बाद में", null).show()
            }
        } catch (e: Exception) { }
    }.start()

    private fun download(url: String) {
        if (Build.VERSION.SDK_INT >= 26 && !a.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(a, "इंस्टॉल की अनुमति चालू करें, फिर ऐप दोबारा खोलें", Toast.LENGTH_LONG).show()
            a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}")))
            return
        }
        if (busy) return
        busy = true
        val d = ProgressDialog(a).apply {
            setTitle("डाउनलोड हो रहा है")
            setProgressStyle(ProgressDialog.STYLE_HORIZONTAL)
            setCancelable(false)
            show()
        }
        Thread {
            try {
                val c = URL(url).openConnection()
                val total = c.contentLength
                val f = File(a.cacheDir, "update.apk")
                c.getInputStream().use { input -> f.outputStream().use { out ->
                    val buf = ByteArray(65536)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) a.runOnUiThread { d.progress = (done * 100 / total).toInt() }
                    }
                } }
                install(f)
            } catch (e: Exception) {
                a.runOnUiThread { Toast.makeText(a, "अपडेट नहीं हुआ: ${e.message}", Toast.LENGTH_LONG).show() }
            }
            a.runOnUiThread { d.dismiss(); busy = false }
        }.start()
    }

    private fun install(f: File) {
        val pi = a.packageManager.packageInstaller
        val id = pi.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL))
        pi.openSession(id).use { s ->
            s.openWrite("apk", 0, f.length()).use { out -> f.inputStream().use { it.copyTo(out) }; s.fsync(out) }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val done = PendingIntent.getActivity(a, id, Intent(a, MainActivity::class.java), flags)
            s.commit(done.intentSender)
        }
    }
}
