package com.example.cloner

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/**
 * v1.0.176: automatic smart-report upload.
 *
 * The full smart-report text (built by the SAME builder the UI uses,
 * SmartReport.kt) is POSTed to the owner's report receiver, which
 * stores it as a file in his Google Drive:
 *   POST https://script.google.com/macros/s/AKfycbxW.../exec?k=...
 * Apps Script answers a POST with a 302 redirect and does the work on
 * the first request; success is confirmed by GETting the redirect
 * Location and receiving the body "ok". HttpURLConnection does not
 * follow POST redirects, so the two steps are done manually.
 *
 * Triggers (anti-flood balance):
 *  - EVENT-DRIVEN (primary): a problem event (guest/host crash, ANR,
 *    engine error, guest death - see HealthMarkers) arms a ~3-minute
 *    debounce marker; the main process polls it and uploads when
 *    HealthMarkers.fold() judges the change trigger-worthy: a
 *    category's first occurrence, a recovery, or a significant
 *    escalation (count doubled since the last upload, or a recurrence
 *    after >=6 quiet hours). Plain recurrences do NOT upload - the
 *    category stays visible in the header's OPEN section instead.
 *  - BACKSTOP: at least one upload per ~20 hours regardless, so every
 *    still-open problem is re-reported daily.
 *  - BASELINE: the first run after an update (the stored versionCode
 *    differs) uploads soon after startup with header trigger
 *    "update_first_run" - the new build's baseline report.
 *  - Global cap: at most one upload per 30 minutes.
 * Failures are silent; everything runs on background threads; uploads
 * happen only from the host main process, never from inside a guest.
 */
object ReportUploader {

    const val ENDPOINT =
        "https://script.google.com/macros/s/AKfycbxWVTxy3N8SgBRMn4WfdZWO9JocT0dZl6q--dPfTCWNeOV9obiu_RqbLlWQS49I4cze/exec?k=cmr-x7k9-2026"
    private const val MIN_BETWEEN_UPLOADS_MS = 30 * 60 * 1000L
    private const val BACKSTOP_MS = 20 * 3600 * 1000L

    private val running = AtomicBoolean(false)

    private fun isMainProcess(ctx: Context): Boolean = try {
        val proc = File("/proc/self/cmdline").readText().replace("\u0000", " ").trim()
        proc == ctx.packageName
    } catch (_: Exception) {
        false
    }

    private fun networkAvailable(ctx: Context): Boolean = try {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
            caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        } else {
            @Suppress("DEPRECATION")
            cm?.activeNetworkInfo?.isConnected == true
        }
    } catch (_: Exception) {
        false
    }

    /**
     * Check whether an upload is due and, if so, do it on a background
     * thread. Safe to call often (app start, a ~2-minute poll while the
     * main process lives, activity resume); single-flight and silent.
     */
    fun kick(ctx: Context) {
        val app = ctx.applicationContext
        if (!isMainProcess(app)) return
        if (!running.compareAndSet(false, true)) return
        Thread({
            try {
                doKick(app)
            } catch (_: Exception) {
                // silent by design
            } finally {
                running.set(false)
            }
        }, "ReportUploadKick").start()
    }

    private fun doKick(ctx: Context) {
        val now = System.currentTimeMillis()
        // Clone list first (the fold needs to know whether clones exist,
        // and a due upload reuses the same list for the report body).
        val saved = runCatching { readSavedClones(ctx) }.getOrDefault(emptySet())
        val engineClones = runCatching { Engine.current.listClones() }.getOrDefault(emptyList())
        val cloneList = (saved.mapNotNull { CloneId.parse(it) } + engineClones)
            .filter { !isGmsSystemPackage(it.pkg) }
            .distinct()

        val pi = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0) }.getOrNull()
        @Suppress("DEPRECATION")
        val vc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pi?.longVersionCode?.toInt() ?: 0
        else pi?.versionCode ?: 0
        // First run after an update (stored versionCode differs): this
        // upload is the new build's baseline, header trigger
        // "update_first_run". A never-seen version (-1, e.g. the first
        // .176 run over .175) counts too.
        val baseline = HealthMarkers.seenVersionCode(ctx) != vc

        val fold = HealthMarkers.fold(ctx, cloneList.isNotEmpty())
        val lastAttempt = HealthMarkers.lastUploadAttempt(ctx)
        val backstopDue = lastAttempt == 0L || now - lastAttempt > BACKSTOP_MS

        val dueFile = HealthMarkers.dueFile(ctx)
        val dueTs = if (dueFile.exists()) dueFile.readText().trim().toLongOrNull() ?: 0L else 0L
        val debouncePassed = dueTs in 1..now
        val wantEvent = fold.trigger && debouncePassed
        if (!baseline && !backstopDue && !wantEvent) {
            // Events were folded but nothing trigger-worthy: drop the
            // debounce marker so it does not fire later for stale news.
            if (dueFile.exists() && !fold.trigger) runCatching { dueFile.delete() }
            return
        }
        if (!networkAvailable(ctx)) return // retry at the next kick
        if (now - lastAttempt < MIN_BETWEEN_UPLOADS_MS) {
            // Global cap: re-arm the debounce for when the cap lifts.
            // A pending baseline stays pending (the seen version is
            // only stored after a successful upload).
            runCatching {
                dueFile.writeText((lastAttempt + MIN_BETWEEN_UPLOADS_MS).toString())
            }
            return
        }
        HealthMarkers.setLastUploadAttempt(ctx, now)

        val gms = runCatching {
            val core = top.niunaijun.blackbox.BlackBoxCore.get()
            when {
                !core.isSupportGms() -> "unsupported"
                core.isInstallGms(0) -> "installed"
                else -> "ready"
            }
        }.getOrDefault("checking")
        val reason = when {
            baseline -> "update_first_run"
            backstopDue && fold.trigger -> "event+backstop"
            fold.trigger -> "event"
            else -> "backstop"
        }
        val header = HealthMarkers.buildHeader(ctx, pi?.versionName ?: "?", vc, reason)
        val body = header + buildSmartReportText(ctx, cloneList, gms)

        if (upload(body)) {
            HealthMarkers.markUploaded(ctx)
            HealthMarkers.setSeenVersionCode(ctx, vc)
            runCatching { dueFile.delete() }
        }
    }

    /** POST the report; true only when the receiver answered "ok". */
    private fun upload(text: String): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(ENDPOINT).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.requestMethod = "POST"
            conn.setRequestProperty("Content-Type", "text/plain; charset=utf-8")
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.doOutput = true
            val bytes = text.toByteArray(Charsets.UTF_8)
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            if (code in intArrayOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location") ?: return false
                conn.disconnect()
                val c2 = URL(loc).openConnection() as HttpURLConnection
                try {
                    c2.requestMethod = "GET"
                    c2.connectTimeout = 15000
                    c2.readTimeout = 30000
                    val body = c2.inputStream.bufferedReader().use { it.readText() }
                    body.trim() == "ok"
                } finally {
                    c2.disconnect()
                }
            } else if (code == 200) {
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                body.trim() == "ok"
            } else {
                false
            }
        } catch (_: Exception) {
            false
        } finally {
            conn?.disconnect()
        }
    }
}
