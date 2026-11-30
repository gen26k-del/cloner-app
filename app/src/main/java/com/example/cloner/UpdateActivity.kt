package com.example.cloner

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * v1.0.176: the in-app update screen (opened from the "CloneMe update
 * available" notification or a manual check). Shows the new version
 * and its notes; the Update button downloads the APK with progress
 * and then hands it to the system installer (one tap on "Install").
 */
class UpdateActivity : Activity() {

    companion object {
        const val EXTRA_VERSION = "upd_version"
        const val EXTRA_NOTES = "upd_notes"
        const val EXTRA_URL = "upd_url"
    }

    private var downloading = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val version = intent.getStringExtra(EXTRA_VERSION) ?: ""
        val notes = intent.getStringExtra(EXTRA_NOTES) ?: ""
        val apkUrl = intent.getStringExtra(EXTRA_URL) ?: ""

        val pad = (20 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        val title = TextView(this).apply {
            text = "CloneMe update available"
            textSize = 20f
            gravity = Gravity.START
        }
        val ver = TextView(this).apply {
            text = "Version $version is ready to install."
            textSize = 15f
        }
        val notesView = TextView(this).apply {
            text = notes
            textSize = 14f
        }
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            visibility = android.view.View.GONE
            max = 100
        }
        val button = Button(this).apply { text = "Update" }
        root.addView(title)
        root.addView(ver)
        root.addView(notesView)
        root.addView(progress)
        root.addView(button)
        setContentView(root)

        button.setOnClickListener {
            if (downloading) return@setOnClickListener
            if (apkUrl.isEmpty()) {
                Toast.makeText(this, "Download link is missing", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            downloading = true
            button.isEnabled = false
            button.text = "Downloading..."
            progress.visibility = android.view.View.VISIBLE
            Thread({
                val file = download(apkUrl) { pct ->
                    runOnUiThread {
                        if (pct >= 0) {
                            progress.isIndeterminate = false
                            progress.progress = pct
                        }
                    }
                }
                runOnUiThread {
                    downloading = false
                    if (file != null) {
                        button.text = "Install"
                        install(file)
                        finish()
                    } else {
                        button.isEnabled = true
                        button.text = "Update"
                        progress.visibility = android.view.View.GONE
                        Toast.makeText(this, "Download failed - please try again", Toast.LENGTH_LONG).show()
                    }
                }
            }, "UpdateDownload").start()
        }
    }

    /** Download with manual redirect following (release URLs redirect). */
    private fun download(urlText: String, onProgress: (Int) -> Unit): File? {
        return try {
            val dir = File(cacheDir, "updates").apply { mkdirs() }
            val out = File(dir, "cloneme-update.apk")
            var url = URL(urlText)
            var conn: HttpURLConnection? = null
            var redirects = 0
            while (true) {
                conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "GET"
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 15000
                conn.readTimeout = 30000
                val code = conn.responseCode
                if (code in intArrayOf(301, 302, 303, 307, 308)) {
                    val loc = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (loc == null || ++redirects > 5) return null
                    url = URL(url, loc)
                    continue
                }
                if (code != 200) return null
                val total = conn.contentLengthLong
                conn.inputStream.use { input ->
                    FileOutputStream(out).use { fos ->
                        val buf = ByteArray(64 * 1024)
                        var done = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            fos.write(buf, 0, n)
                            done += n
                            if (total > 0) onProgress((done * 100 / total).toInt())
                        }
                    }
                }
                conn.disconnect()
                return if (out.length() > 0) out else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun install(file: File) {
        try {
            val uri: Uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "Could not open the installer", Toast.LENGTH_LONG).show()
        }
    }
}
