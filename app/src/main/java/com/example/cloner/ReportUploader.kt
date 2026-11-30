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
 * Triggers (v1.0.177 "testing mode" - the owner's final spec:
 * report on CHANGE, promptly; identical state is never re-sent):
 *  - LAUNCH: the first launch of each clone app in each build earns
 *    ONE upload a few minutes after the launch settles, stating the
 *    app's launch verdict (opened / did not open / opened then
 *    died); a failure after a reported clean open earns ONE
 *    follow-up upload. Header trigger "launch".
 *  - CHANGE: a problem category's first occurrence, a recovery, a
 *    significant escalation, or a material REDUCTION (event rate
 *    dropped to half or less of the previous period's). Header
 *    trigger "change". Plain recurrences do NOT upload - the
 *    category stays visible in the header's OPEN section instead.
 *  - BASELINE: the first run after an update (the stored versionCode
 *    differs) uploads soon after startup with header trigger
 *    "update_first_run" - the new build's baseline report, i.e. the
 *    per-build "still broken?" verdict.
 *  - BACKSTOP: at least one upload per ~20 hours regardless, so every
 *    still-open problem is re-reported daily.
 *  - SESSION (v1.0.178): while testing, if any health activity has
 *    accumulated since the last successful upload and that upload is
 *    over 30 minutes old, upload once with header trigger "session".
 *    A silent failure (a notification that never arrives) produces no
 *    event of its own; this rule guarantees the traces of the session
 *    around it still reach the owner promptly. Identical state is
 *    still never re-sent: no activity since the last upload, no
 *    session upload.
 *  - Throttling: launch/change uploads wait only for the ~3-minute
 *    debounce marker (armed by every health event, so a burst of
 *    launches batches into one upload). There is NO 30-minute
 *    global cap any more; the only ceiling is a safety limit of
 *    30 upload attempts per hour against pathological loops.
 * Failures are silent; everything runs on background threads; uploads
 * happen only from the host main process, never from inside a guest.
 */
object ReportUploader {

    const val ENDPOINT =
        "https://script.google.com/macros/s/AKfycbxWVTxy3N8SgBRMn4WfdZWO9JocT0dZl6q--dPfTCWNeOV9obiu_RqbLlWQS49I4cze/exec?k=cmr-x7k9-2026"
    private const val MAX_UPLOADS_PER_HOUR = 30
    private const val BACKSTOP_MS = 20 * 3600 * 1000L
    private const val SESSION_MS = 30 * 60 * 1000L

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
        // v1.0.177: launch-report state is scoped to one build; a new
        // build starts a fresh launch cycle.
        HealthMarkers.syncLaunchBuild(ctx, vc)

        val fold = HealthMarkers.fold(ctx, cloneList.isNotEmpty())
        val lastAttempt = HealthMarkers.lastUploadAttempt(ctx)
        val backstopDue = lastAttempt == 0L || now - lastAttempt > BACKSTOP_MS

        val dueFile = HealthMarkers.dueFile(ctx)
        val dueTs = if (dueFile.exists()) dueFile.readText().trim().toLongOrNull() ?: 0L else 0L
        val debouncePassed = dueTs in 1..now
        // Launch and change uploads ride the ~3-minute debounce (it
        // batches a burst of launches / events into one upload);
        // baseline and backstop do not wait for it.
        val wantLaunch = fold.launchDue && debouncePassed
        val wantChange = fold.trigger && debouncePassed
        // v1.0.178: session report (see class doc). Rides no debounce -
        // by construction it is at least SESSION_MS after the last
        // successful upload.
        val lastSuccess = HealthMarkers.lastUploadSuccess(ctx)
        val sessionDue = !baseline && fold.anyActivity && lastSuccess > 0 &&
            now - lastSuccess > SESSION_MS
        if (!baseline && !backstopDue && !wantLaunch && !wantChange && !sessionDue) {
            // Events were folded but nothing trigger-worthy: drop the
            // debounce marker so it does not fire later for stale news.
            if (dueFile.exists() && !fold.trigger && !fold.launchDue) {
                runCatching { dueFile.delete() }
            }
            return
        }
        if (!networkAvailable(ctx)) return // retry at the next kick
        if (HealthMarkers.recentUploadCount(ctx, 3600 * 1000L) >= MAX_UPLOADS_PER_HOUR) {
            // Safety ceiling only (v1.0.177): re-arm the debounce so
            // pending news fires once the window frees up. A pending
            // baseline stays pending (the seen version is only stored
            // after a successful upload).
            runCatching { dueFile.writeText((now + HealthMarkers.DEBOUNCE_MS).toString()) }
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
        // The header's trigger names everything this upload carries
        // (the pendings are state-based, so a backstop-fired upload
        // still names the launch/change news it includes).
        val reasons = mutableListOf<String>()
        if (baseline) reasons.add("update_first_run")
        if (fold.launchDue) reasons.add("launch")
        if (fold.trigger) reasons.add("change")
        if (reasons.isEmpty()) reasons.add(if (sessionDue) "session" else "backstop")
        else if (backstopDue && !baseline) reasons.add("backstop")
        val reason = reasons.joinToString("+")
        val header = HealthMarkers.buildHeader(ctx, pi?.versionName ?: "?", vc, reason)
        val body = header + buildSmartReportText(ctx, cloneList, gms)

        if (upload(body)) {
            HealthMarkers.markUploaded(ctx)
            HealthMarkers.setSeenVersionCode(ctx, vc)
            runCatching { dueFile.delete() }
        }
    }

    /**
     * v1.0.179: manual "Send report now" (menu item the user asked
     * for). Uploads the current state immediately, bypassing every
     * due rule, the debounce and the hourly ceiling - a deliberate
     * user action - and reports the outcome via [onResult] on the
     * main thread (true = the receiver answered "ok"). A failed
     * manual send loses nothing: the automatic rules still carry
     * the same state later.
     */
    fun sendNow(ctx: Context, onResult: (Boolean) -> Unit) {
        val app = ctx.applicationContext
        if (!isMainProcess(app)) {
            onResult(false)
            return
        }
        if (!running.compareAndSet(false, true)) {
            onResult(false)
            return
        }
        Thread({
            var ok = false
            try {
                ok = doSendNow(app)
            } catch (_: Exception) {
                ok = false
            } finally {
                running.set(false)
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post { onResult(ok) }
        }, "ReportUploadManual").start()
    }

    private fun doSendNow(ctx: Context): Boolean {
        if (!networkAvailable(ctx)) return false
        val now = System.currentTimeMillis()
        val saved = runCatching { readSavedClones(ctx) }.getOrDefault(emptySet())
        val engineClones = runCatching { Engine.current.listClones() }.getOrDefault(emptyList())
        val cloneList = (saved.mapNotNull { CloneId.parse(it) } + engineClones)
            .filter { !isGmsSystemPackage(it.pkg) }
            .distinct()
        val pi = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0) }.getOrNull()
        @Suppress("DEPRECATION")
        val vc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pi?.longVersionCode?.toInt() ?: 0
        else pi?.versionCode ?: 0
        HealthMarkers.setLastUploadAttempt(ctx, now)
        val gms = runCatching {
            val core = top.niunaijun.blackbox.BlackBoxCore.get()
            when {
                !core.isSupportGms() -> "unsupported"
                core.isInstallGms(0) -> "installed"
                else -> "ready"
            }
        }.getOrDefault("checking")
        val header = HealthMarkers.buildHeader(ctx, pi?.versionName ?: "?", vc, "manual")
        val body = header + buildSmartReportText(ctx, cloneList, gms)
        val ok = upload(body)
        if (ok) {
            HealthMarkers.markUploaded(ctx)
            HealthMarkers.setSeenVersionCode(ctx, vc)
            runCatching { HealthMarkers.dueFile(ctx).delete() }
        }
        return ok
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
