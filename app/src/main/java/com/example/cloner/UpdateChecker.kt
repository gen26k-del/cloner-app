package com.example.cloner

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * v1.0.176: Play-Store-like self-update check.
 *
 * On app start (throttled to about once per 20 hours) and from the
 * home menu's "Check for updates", the app GETs update.json from the
 * project repo. If its versionCode is newer than the installed one, a
 * single notification is posted ("CloneMe update available"); tapping
 * it opens UpdateActivity, which shows the notes and installs the new
 * APK after one tap on its Update button.
 * All network failures are silent for the automatic check.
 */
object UpdateChecker {

    const val UPDATE_JSON_URL =
        "https://raw.githubusercontent.com/gen26k-del/cloner-app/main/update.json"
    const val CHANNEL_ID = "cloneme_update"
    const val NOTIF_ID = 17602
    private const val PREFS = "cloneme_update"
    private const val KEY_LAST_CHECK = "last_check"
    private const val AUTO_INTERVAL_MS = 20 * 3600 * 1000L

    data class UpdateInfo(val versionCode: Int, val versionName: String, val apkUrl: String, val notes: String)

    fun ownVersionCode(ctx: Context): Int = try {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pi.longVersionCode.toInt()
        else @Suppress("DEPRECATION") pi.versionCode
    } catch (_: Exception) {
        0
    }

    fun checkAuto(ctx: Context) {
        val app = ctx.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val last = prefs.getLong(KEY_LAST_CHECK, 0)
        if (System.currentTimeMillis() - last < AUTO_INTERVAL_MS) return
        prefs.edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
        runCheck(app, manual = false)
    }

    fun checkManual(ctx: Context) {
        val app = ctx.applicationContext
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
        runCheck(app, manual = true)
    }

    private fun toast(ctx: Context, msg: String) {
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun runCheck(ctx: Context, manual: Boolean) {
        Thread({
            val info = fetch()
            when {
                info == null -> if (manual) toast(ctx, "Could not check for updates")
                info.versionCode > ownVersionCode(ctx) -> {
                    if (manual) {
                        openUpdateScreen(ctx, info)
                    } else {
                        postNotification(ctx, info)
                    }
                }
                else -> if (manual) toast(ctx, "CloneMe is up to date")
            }
        }, "UpdateCheck").start()
    }

    private fun fetch(): UpdateInfo? {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(UPDATE_JSON_URL).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            if (conn.responseCode != 200) return null
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val j = JSONObject(text)
            UpdateInfo(
                versionCode = j.getInt("versionCode"),
                versionName = j.optString("versionName", ""),
                apkUrl = j.optString("apkUrl", ""),
                notes = j.optString("notes", "")
            )
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun openUpdateScreen(ctx: Context, info: UpdateInfo) {
        val intent = Intent(ctx, UpdateActivity::class.java).apply {
            putExtra(UpdateActivity.EXTRA_VERSION, info.versionName)
            putExtra(UpdateActivity.EXTRA_NOTES, info.notes)
            putExtra(UpdateActivity.EXTRA_URL, info.apkUrl)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(intent)
    }

    private fun postNotification(ctx: Context, info: UpdateInfo) {
        try {
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(
                    CHANNEL_ID, "CloneMe updates", NotificationManager.IMPORTANCE_DEFAULT
                )
                ch.description = "A new CloneMe version is ready"
                nm.createNotificationChannel(ch)
            }
            val intent = Intent(ctx, UpdateActivity::class.java).apply {
                putExtra(UpdateActivity.EXTRA_VERSION, info.versionName)
                putExtra(UpdateActivity.EXTRA_NOTES, info.notes)
                putExtra(UpdateActivity.EXTRA_URL, info.apkUrl)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            else PendingIntent.FLAG_UPDATE_CURRENT
            val pi = PendingIntent.getActivity(ctx, 0, intent, flags)
            val icon = try {
                ctx.applicationInfo.icon.takeIf { it != 0 } ?: android.R.drawable.sym_def_app_icon
            } catch (_: Exception) {
                android.R.drawable.sym_def_app_icon
            }
            val n = NotificationCompat.Builder(ctx, CHANNEL_ID)
                .setContentTitle("CloneMe update available")
                .setContentText("Version ${info.versionName} is ready")
                .setSmallIcon(icon)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            nm.notify(NOTIF_ID, n)
        } catch (_: Exception) { }
    }
}
