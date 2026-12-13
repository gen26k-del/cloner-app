package com.example.cloner

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import top.niunaijun.blackbox.BlackBoxCore
import java.io.File
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lab 1.0.193: microG bootstrap + Play-services nag sweeper.
 *
 * Phone verdict on 1.0.192 (2026-12-13): fresh install, guests
 * launched before any manual microG download, and the
 * "Install/Get Google Play services" nags STILL surfaced despite
 * the proxy + server-side drops. Two lessons:
 *  1. Manual download step is the failure mode - on a fresh Lab
 *     install there is no cached microg.apk, ensureMicroGForSlot
 *     silently returned, and guests launched GMS-less. So: download
 *     automatically on first Lab open, and gate clone launch until
 *     microG is present in that slot (Meta guests exempt - GMS is
 *     deliberately hidden from them, see GmsHidePolicy).
 *  2. The nag can reach the shade through a path that bypasses
 *     both in-guest proxy and virtual server (e.g. a guest
 *     secondary process without hooks, or a NotificationManager
 *     service cached before hook injection). Whatever the path,
 *     it is posted under the HOST package, so the host can cancel
 *     it: sweep active notifications and cancel Play-services
 *     install/get nags. This catches every posting path.
 *
 * Everything here is gated to the Lab package (.lab); the real
 * CloneMe is untouched.
 */
object LabMicroG {
    const val PKG = "com.google.android.gms"
    private const val VERSION = "0.3.18.252432"
    private const val URL_STR =
        "https://github.com/microg/GmsCore/releases/download/v0.3.18.252432/com.google.android.gms-252432036.apk"
    private const val SHA256 =
        "1094fa60ace2367ac52bd08d1bd4f33fa8144ba930e355121b28234b8ebbf382"
    private const val SIZE = 108520063L

    // Guests GMS is deliberately hidden from (GmsHidePolicy) - they
    // must never be gated on microG.
    private val GATE_EXEMPT = setOf("com.facebook.katana", "com.facebook.orca")

    @Volatile var downloadState: String = "not started"
        private set

    private val bootstrapStarted = AtomicBoolean(false)
    private val sweeperStarted = AtomicBoolean(false)

    fun isLab(ctx: Context): Boolean = ctx.packageName.endsWith(".lab")

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    // Lab 1.0.194: hashing 108 MB on every launch-gate call made
    // taps feel dead. Cache by size+mtime after first full verify.
    @Volatile private var verifiedStamp: String? = null

    private fun verifiedApk(ctx: Context): File? {
        val apk = File(ctx.cacheDir, "microg.apk")
        if (!apk.exists() || apk.length() != SIZE) return null
        val stamp = "${apk.length()}:${apk.lastModified()}"
        if (verifiedStamp == stamp) return apk
        return if (sha256(apk) == SHA256) {
            verifiedStamp = stamp
            apk
        } else null
    }

    // Lab 1.0.194 launch trace: every gated/attempted launch is
    // recorded so Diagnostics can show WHY a clone did not open
    // (gate message, launchApk false, exception) instead of the
    // user seeing nothing happen.
    fun traceLaunch(ctx: Context, line: String) {
        if (!isLab(ctx)) return
        runCatching {
            val f = File(ctx.cacheDir, "lab_launch_trace.txt")
            val prev = if (f.exists()) f.readLines().takeLast(29) else emptyList()
            f.writeText((prev + "${System.currentTimeMillis()} $line").joinToString("\n") + "\n")
        }
    }

    fun launchTrace(ctx: Context): List<String> =
        runCatching {
            File(ctx.cacheDir, "lab_launch_trace.txt")
                .takeIf { it.exists() }?.readLines()?.takeLast(10) ?: emptyList()
        }.getOrDefault(emptyList())

    /** Download (hash-pinned) if needed. Blocking; call off main thread. */
    @Synchronized
    fun ensureDownloaded(ctx: Context): File {
        verifiedApk(ctx)?.let {
            downloadState = "ready"
            return it
        }
        downloadState = "downloading microG $VERSION (about 104 MB)"
        val tmp = File(ctx.cacheDir, "microg.apk.part")
        URL(URL_STR).openStream().use { input ->
            tmp.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    total += read
                    downloadState = "downloading microG ${(total * 100 / SIZE)}%"
                }
            }
        }
        check(tmp.length() == SIZE) { "microG download size mismatch: ${tmp.length()}" }
        check(sha256(tmp) == SHA256) { "microG SHA-256 mismatch - file refused" }
        val apk = File(ctx.cacheDir, "microg.apk")
        if (apk.exists()) apk.delete()
        check(tmp.renameTo(apk)) { "Could not save microG file" }
        downloadState = "ready"
        return apk
    }

    /** VersionName of in-space GMS in a slot, null if absent. */
    fun slotVersion(userId: Int): String? = runCatching {
        BlackBoxCore.getBPackageManager().getPackageInfo(PKG, 0, userId)?.versionName
    }.getOrNull()

    // Lab 1.0.196: isInstalled alone was not enough - if REAL host
    // GMS occupied the slot, microG never installed and signature
    // presentation never applied. Only the pinned microG counts.
    fun isInSlot(userId: Int): Boolean = slotVersion(userId) == VERSION

    /**
     * Make sure microG is installed in [userId]'s slot, downloading
     * first if needed. Blocking. Throws with a clear message on
     * failure so launch can be gated instead of launching GMS-less.
     */
    fun ensureInSlot(ctx: Context, userId: Int) {
        if (isInSlot(userId)) return
        val apk = ensureDownloaded(ctx)
        val result = BlackBoxCloneEngine().installApk(apk, userId)
        result.getOrThrow()
        check(isInSlot(userId)) {
            "microG install did not register in slot $userId" +
                " (slot GMS version now: ${slotVersion(userId) ?: "none"})"
        }
    }

    /**
     * Launch gate (Lab only): returns an error message if this
     * guest must wait for microG, null if it may launch. Tries to
     * install into the slot first when the file is already here;
     * if the download is still running, gates with progress text
     * rather than launching a GMS-less guest that will nag.
     */
    fun launchGate(ctx: Context, packageName: String, userId: Int): String? {
        if (!isLab(ctx)) return null
        if (packageName == PKG || packageName in GATE_EXEMPT) return null
        if (isInSlot(userId)) return null
        // File present: install now (fast, local).
        if (verifiedApk(ctx) != null) {
            val r = runCatching { ensureInSlot(ctx, userId) }
            if (r.isSuccess) return null
            return "microG setup failed: ${r.exceptionOrNull()?.message}"
        }
        // Not downloaded yet: kick bootstrap and gate.
        startBootstrap(ctx)
        return "Setting up Google services (microG) - $downloadState. " +
            "Wait for it to finish, then tap the clone again."
    }

    /** First-open bootstrap: download + install into slot 0 in background. */
    fun startBootstrap(ctx: Context) {
        if (!isLab(ctx)) return
        if (!bootstrapStarted.compareAndSet(false, true)) return
        val appCtx = ctx.applicationContext
        Thread({
            try {
                ensureInSlot(appCtx, 0)
                // Lab 1.0.194: pre-warm microG into every slot that
                // already has clones, so Chrome/Gemini in slot >=1
                // never wait on a gate install at tap time.
                runCatching {
                    BlackBoxCloneEngine().listClones()
                        .map { it.userId }.distinct()
                        .filter { it != 0 }
                        .forEach { uid -> runCatching { ensureInSlot(appCtx, uid) } }
                }
                downloadState = "ready"
            } catch (e: Throwable) {
                downloadState = "failed: ${e.message}"
                bootstrapStarted.set(false) // allow retry on next launch attempt
            }
        }, "lab-microg-bootstrap").apply { isDaemon = true }.start()
    }

    // ---- Nag sweeper (host side, catches every posting path) ----

    fun isPlayServicesNag(n: Notification?): Boolean {
        if (n == null) return false
        val texts = mutableListOf<String>()
        n.tickerText?.let { texts.add(it.toString()) }
        val extras = n.extras
        if (extras != null) {
            for (key in extras.keySet()) {
                val v = runCatching { extras.get(key) }.getOrNull()
                if (v is CharSequence) texts.add(v.toString())
            }
        }
        val joined = texts.joinToString(" | ")
        if (!joined.contains("Google Play services")) return false
        return joined.contains("Install") || joined.contains("Get Google") ||
            joined.contains("won't run") || joined.contains("missing")
    }

    /** Cancel any Play-services nag currently in the shade. */
    fun sweep(ctx: Context): Int {
        var cancelled = 0
        try {
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return 0
            for (sbn in nm.activeNotifications) {
                if (sbn.packageName != ctx.packageName) continue
                if (isPlayServicesNag(sbn.notification)) {
                    nm.cancel(sbn.tag, sbn.id)
                    cancelled++
                }
            }
        } catch (_: Throwable) { }
        return cancelled
    }

    fun startSweeper(ctx: Context) {
        if (!isLab(ctx)) return
        if (!sweeperStarted.compareAndSet(false, true)) return
        val appCtx = ctx.applicationContext
        Thread({
            while (true) {
                sweep(appCtx)
                try { Thread.sleep(2000) } catch (_: InterruptedException) { break }
            }
        }, "lab-nag-sweeper").apply { isDaemon = true }.start()
    }
}
