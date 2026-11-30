package com.example.cloner

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * v1.0.176: lightweight persistent health markers for the automatic
 * report upload (see ReportUploader).
 *
 * Any CloneMe process can APPEND an event line to
 * cacheDir/health_events.log ("millis|category|detail") via noteEvent()
 * - appends are the only cross-process writes, so there is no
 * read-modify-write race. Only the host MAIN process folds the events
 * into the marker state (filesDir/health_state.txt), evaluates
 * recoveries/escalations, and builds the AUTO-REPORT header.
 *
 * Categories (key = category, or category:pkg):
 *  - host_crash          Java crash in the host main process
 *  - guest_crash[:pkg]   Java crash in a guest stub process (pkg when known)
 *  - anr                 ANR watchdog wrote a report (any process)
 *  - engine_error        BlackBox init failure (BlackInit)
 *  - guest_death[:pkg]   unexpected guest process death (from the
 *                        system ApplicationExitInfo scan at fold time)
 *  - notifications_silent  synthetic: clones exist, engine ready >24h,
 *                        and not a single NotifyPost has ever been seen
 * Positive signals (never listed as problems):
 *  - notify_ok (detail=pkg)  a guest posted a notification
 *  - launch_ok (detail=pkg)  a clone launch succeeded
 *
 * A category is OPEN from its first event until its recovery condition
 * fires at a fold (the "proving window"):
 *  - guest_crash:pkg / guest_death:pkg: a successful launch of that pkg
 *    AFTER the last failure, with no new failure within 30 minutes
 *    (a guest session that ran without that failure), OR the generic
 *    clean window below.
 *  - every category: ~60 minutes with zero new events in that
 *    category while the app/engine is alive (a fold only runs in the
 *    live main process, so reaching a later fold proves uptime).
 *  - notifications_silent: the first notify_ok ever recorded.
 *
 * v1.0.177 ("testing mode", owner's spec): launch_ok / launch_fail
 * events also produce PER-APP LAUNCH verdicts - the first launch of
 * each clone in each build earns one upload (verdict: opened /
 * did_not_open / opened_then_died), and a pkg failure after a
 * reported clean open earns one follow-up upload. Problem uploads
 * are CHANGE-ONLY: a first occurrence, a recovery, an escalation,
 * or a material REDUCTION (current-period event rate at most half
 * the previous period's). Identical state is never re-sent.
 * These are deliberate approximations - simple and robust beats exact.
 */
object HealthMarkers {

    private const val EVENTS_FILE = "health_events.log"
    private const val STATE_FILE = "health_state.txt"
    private const val DUE_FILE = "health_upload_due"
    const val DEBOUNCE_MS = 3 * 60 * 1000L

    class Cat {
        var first: Long = 0
        var last: Long = 0
        var count: Int = 0
        var open: Boolean = false
        var countAtLastUpload: Int = 0
        // v1.0.177: the period counters rotated at each successful
        // upload; the reduction check compares the current period's
        // event rate against the previous period's.
        var countPrevPeriod: Int = 0
        var prevPeriodMs: Long = 0
    }

    class State {
        val cats = LinkedHashMap<String, Cat>()
        val launchOk = HashMap<String, Long>()
        var logOffset: Long = 0
        var lastExitScan: Long = 0
        var engineReadyFirst: Long = 0
        var lastUploadAttempt: Long = 0
        var lastUploadSuccess: Long = 0
        var seenVersionCode: Int = -1
        val pendingNew = LinkedHashSet<String>()
        val pendingRecovered = LinkedHashSet<String>()
        // v1.0.177: per-app launch reporting (scoped to launchVc's
        // build) and reduction reporting.
        var launchVc: Int = -1
        val launchReported = HashSet<String>()
        val launchFollowupSent = HashSet<String>()
        val launchReportTs = HashMap<String, Long>()
        val pendingLaunch = LinkedHashMap<String, String>()
        val pendingFollowup = LinkedHashSet<String>()
        val pendingReduced = LinkedHashSet<String>()
        val reducedReported = HashSet<String>()
        // v1.0.177: upload-attempt timestamps inside the last hour
        // (the safety ceiling in ReportUploader).
        val uploadHour = ArrayList<Long>()
    }

    /** Append one event; callable from ANY process. Also (re)arms the
     *  ~3-minute debounce marker the main process polls. */
    fun noteEvent(ctx: Context, category: String, detail: String = "") {
        try {
            val now = System.currentTimeMillis()
            val f = File(ctx.cacheDir, EVENTS_FILE)
            f.appendText("$now|$category|$detail\n")
            val due = File(ctx.cacheDir, DUE_FILE)
            val existing = if (due.exists()) due.readText().trim().toLongOrNull() ?: 0L else 0L
            if (existing <= now) due.writeText((now + DEBOUNCE_MS).toString())
        } catch (_: Exception) { }
    }

    fun dueFile(ctx: Context): File = File(ctx.cacheDir, DUE_FILE)

    // ---------------- state load/save (main process only) ----------------

    private fun stateFile(ctx: Context) = File(ctx.filesDir, STATE_FILE)

    fun loadState(ctx: Context): State {
        val st = State()
        try {
            val f = stateFile(ctx)
            if (!f.exists()) return st
            for (line in f.readLines()) {
                val p = line.split("|")
                when (p.getOrNull(0)) {
                    "cat" -> if (p.size >= 8) {
                        val c = Cat()
                        c.first = p[2].toLongOrNull() ?: 0
                        c.last = p[3].toLongOrNull() ?: 0
                        c.count = p[4].toIntOrNull() ?: 0
                        c.open = p[5] == "1"
                        c.countAtLastUpload = p[6].toIntOrNull() ?: 0
                        c.countPrevPeriod = p.getOrNull(7)?.toIntOrNull() ?: 0
                        c.prevPeriodMs = p.getOrNull(8)?.toLongOrNull() ?: 0
                        st.cats[p[1]] = c
                    }
                    "launchok" -> if (p.size >= 3) {
                        st.launchOk[p[1]] = p[2].toLongOrNull() ?: 0
                    }
                    "meta" -> if (p.size >= 3) {
                        when (p[1]) {
                            "logOffset" -> st.logOffset = p[2].toLongOrNull() ?: 0
                            "lastExitScan" -> st.lastExitScan = p[2].toLongOrNull() ?: 0
                            "engineReadyFirst" -> st.engineReadyFirst = p[2].toLongOrNull() ?: 0
                            "lastUploadAttempt" -> st.lastUploadAttempt = p[2].toLongOrNull() ?: 0
                            "lastUploadSuccess" -> st.lastUploadSuccess = p[2].toLongOrNull() ?: 0
                            "seenVersionCode" -> st.seenVersionCode = p[2].toIntOrNull() ?: -1
                            "launchVc" -> st.launchVc = p[2].toIntOrNull() ?: -1
                            "uploadHour" -> p[2].split(",")
                                .mapNotNullTo(st.uploadHour) { it.toLongOrNull() }
                        }
                    }
                    "pnew" -> if (p.size >= 2) st.pendingNew.add(p[1])
                    "prec" -> if (p.size >= 2) st.pendingRecovered.add(p[1])
                    "pred" -> if (p.size >= 2) st.pendingReduced.add(p[1])
                    "reduced" -> if (p.size >= 2) st.reducedReported.add(p[1])
                    "launchrep" -> if (p.size >= 2) st.launchReported.add(p[1])
                    "launchfol" -> if (p.size >= 2) st.launchFollowupSent.add(p[1])
                    "launchts" -> if (p.size >= 3) {
                        st.launchReportTs[p[1]] = p[2].toLongOrNull() ?: 0
                    }
                    "launchpend" -> if (p.size >= 3) st.pendingLaunch[p[1]] = p[2]
                    "launchfup" -> if (p.size >= 2) st.pendingFollowup.add(p[1])
                }
            }
        } catch (_: Exception) { }
        return st
    }

    fun saveState(ctx: Context, st: State) {
        try {
            val sb = StringBuilder()
            for ((k, c) in st.cats) {
                sb.append("cat|$k|${c.first}|${c.last}|${c.count}|${if (c.open) 1 else 0}|${c.countAtLastUpload}|${c.countPrevPeriod}|${c.prevPeriodMs}|\n")
            }
            for ((k, v) in st.launchOk) sb.append("launchok|$k|$v\n")
            sb.append("meta|logOffset|${st.logOffset}\n")
            sb.append("meta|lastExitScan|${st.lastExitScan}\n")
            sb.append("meta|engineReadyFirst|${st.engineReadyFirst}\n")
            sb.append("meta|lastUploadAttempt|${st.lastUploadAttempt}\n")
            sb.append("meta|lastUploadSuccess|${st.lastUploadSuccess}\n")
            sb.append("meta|seenVersionCode|${st.seenVersionCode}\n")
            sb.append("meta|launchVc|${st.launchVc}\n")
            sb.append("meta|uploadHour|${st.uploadHour.joinToString(",")}\n")
            for (k in st.pendingNew) sb.append("pnew|$k\n")
            for (k in st.pendingRecovered) sb.append("prec|$k\n")
            for (k in st.pendingReduced) sb.append("pred|$k\n")
            for (k in st.reducedReported) sb.append("reduced|$k\n")
            for (k in st.launchReported) sb.append("launchrep|$k\n")
            for (k in st.launchFollowupSent) sb.append("launchfol|$k\n")
            for ((k, v) in st.launchReportTs) sb.append("launchts|$k|$v\n")
            for ((k, v) in st.pendingLaunch) sb.append("launchpend|$k|$v\n")
            for (k in st.pendingFollowup) sb.append("launchfup|$k\n")
            stateFile(ctx).writeText(sb.toString())
        } catch (_: Exception) { }
    }

    // ---------------- folding (main process only) ----------------

    class FoldResult(val trigger: Boolean, val launchDue: Boolean, val anyActivity: Boolean)

    private fun catFor(st: State, key: String): Cat = st.cats.getOrPut(key) { Cat() }

    /** Apply one failure event; returns true if it (re)opened the category. */
    private fun applyFailure(st: State, key: String, ts: Long): Boolean {
        val c = catFor(st, key)
        // v1.0.177: fresh activity voids any reduction verdict for
        // this category (it is plainly not quiet any more).
        st.reducedReported.remove(key)
        st.pendingReduced.remove(key)
        var reopened = false
        if (!c.open) {
            c.open = true
            reopened = true
            st.pendingNew.add(key)
            st.pendingRecovered.remove(key)
        }
        if (c.first == 0L) c.first = ts
        c.count++
        c.last = ts
        return reopened
    }

    /**
     * Fold new events + the exit-info scan into the state, evaluate
     * recoveries and the anti-flood trigger rules, save, and report
     * whether an event upload is warranted:
     *  - a category's FIRST occurrence (or re-occurrence after recovery)
     *  - a RECOVERY
     *  - a significant ESCALATION: since the last upload the category's
     *    count at least doubled (and grew by >=2), or it recurred after
     *    >=6 quiet hours.
     *  - v1.0.177: a material REDUCTION (step 7 below).
     * Plain recurrences do NOT trigger - the category rides along in
     * the OPEN section of the next upload instead. The result's
     * launchDue separately reports pending per-app launch verdicts
     * (step 6 below).
     */
    fun fold(ctx: Context, clonesExist: Boolean): FoldResult {
        val st = loadState(ctx)
        val now = System.currentTimeMillis()
        var trigger = false
        val batchNew = HashMap<String, Int>()
        val batchPrevLast = HashMap<String, Long>()
        val batchFirstTs = HashMap<String, Long>()
        // v1.0.177: this batch's launch signals and per-category last
        // failure timestamps, for the launch verdicts in step 6.
        val batchLaunchOk = HashMap<String, Long>()
        val batchLaunchFail = HashMap<String, Long>()
        val batchFailLast = HashMap<String, Long>()

        fun failure(key: String, ts: Long) {
            val c = catFor(st, key)
            if (!batchNew.containsKey(key)) {
                batchPrevLast[key] = c.last
                batchFirstTs[key] = ts
            }
            batchNew[key] = (batchNew[key] ?: 0) + 1
            if (ts > (batchFailLast[key] ?: 0)) batchFailLast[key] = ts
            if (applyFailure(st, key, ts)) trigger = true
        }

        // 1) event log
        try {
            val f = File(ctx.cacheDir, EVENTS_FILE)
            if (f.exists()) {
                if (f.length() < st.logOffset) st.logOffset = 0
                val bytes = f.readBytes()
                if (bytes.size > st.logOffset) {
                    val text = String(bytes, st.logOffset.toInt(), bytes.size - st.logOffset.toInt(), Charsets.UTF_8)
                    st.logOffset = bytes.size.toLong()
                    for (line in text.split("\n")) {
                        val p = line.split("|")
                        if (p.size < 2) continue
                        val ts = p[0].toLongOrNull() ?: continue
                        val category = p[1]
                        val detail = p.getOrNull(2) ?: ""
                        when (category) {
                            "launch_ok" -> if (detail.isNotEmpty()) {
                                val prev = st.launchOk[detail] ?: 0
                                if (ts > prev) st.launchOk[detail] = ts
                                if (ts > (batchLaunchOk[detail] ?: 0)) {
                                    batchLaunchOk[detail] = ts
                                }
                            }
                            "launch_fail" -> if (detail.isNotEmpty()) {
                                if (ts > (batchLaunchFail[detail] ?: 0)) {
                                    batchLaunchFail[detail] = ts
                                }
                            }
                            "notify_ok" -> {
                                val c = catFor(st, "notify_ok")
                                c.count++
                                c.last = ts
                                if (c.first == 0L) c.first = ts
                            }
                            else -> failure(if (detail.isEmpty()) category else "$category:$detail", ts)
                        }
                    }
                }
            }
        } catch (_: Exception) { }

        // 2) system exit-info scan (API 30+): guest deaths and crashes
        //    that produced no Java crash report still land here.
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                val am = ctx.getSystemService(android.app.ActivityManager::class.java)
                val infos = am?.getHistoricalProcessExitReasons(ctx.packageName, 0, 50).orEmpty()
                var maxTs = st.lastExitScan
                for (info in infos) {
                    val ts = info.timestamp
                    if (ts <= st.lastExitScan) continue
                    if (ts > maxTs) maxTs = ts
                    val proc = info.processName ?: continue
                    val isGuest = proc.startsWith(ctx.packageName + ":p")
                    val isMain = proc == ctx.packageName
                    when (info.reason) {
                        android.app.ApplicationExitInfo.REASON_CRASH,
                        android.app.ApplicationExitInfo.REASON_CRASH_NATIVE ->
                            if (isGuest) failure("guest_crash", ts) else if (isMain) failure("host_crash", ts)
                        android.app.ApplicationExitInfo.REASON_ANR ->
                            failure("anr", ts)
                        android.app.ApplicationExitInfo.REASON_SIGNALED,
                        android.app.ApplicationExitInfo.REASON_LOW_MEMORY,
                        android.app.ApplicationExitInfo.REASON_OTHER ->
                            if (isGuest) failure("guest_death", ts)
                        else -> { }
                    }
                }
                st.lastExitScan = maxTs
            }
        } catch (_: Exception) { }

        // 3) engine-ready marker + notifications_silent evaluation
        try {
            if (st.engineReadyFirst == 0L && Engine.current.isReady()) {
                st.engineReadyFirst = now
            }
            val notifyOk = st.cats["notify_ok"]
            val silent = catFor(st, "notifications_silent")
            if (notifyOk != null && notifyOk.count > 0) {
                if (silent.open) {
                    silent.open = false
                    st.pendingRecovered.add("notifications_silent")
                    st.pendingNew.remove("notifications_silent")
                    trigger = true
                }
            } else if (clonesExist && st.engineReadyFirst > 0 &&
                now - st.engineReadyFirst > 24 * 3600 * 1000L && !silent.open
            ) {
                silent.open = true
                silent.first = now
                silent.last = now
                silent.count = 1
                st.pendingNew.add("notifications_silent")
                trigger = true
            }
        } catch (_: Exception) { }

        // 4) recoveries
        val recoveredKeys = mutableListOf<String>()
        for ((key, c) in st.cats) {
            if (!c.open) continue
            if (key == "notify_ok" || key == "notifications_silent") continue
            val pkg = key.substringAfter(":", "")
            val recovered = when {
                pkg.isNotEmpty() && (key.startsWith("guest_crash") || key.startsWith("guest_death")) -> {
                    val lo = st.launchOk[pkg] ?: 0
                    (lo > c.last && now - lo > 30 * 60 * 1000L) ||
                        now - c.last > 60 * 60 * 1000L
                }
                else -> now - c.last > 60 * 60 * 1000L
            }
            if (recovered) recoveredKeys.add(key)
        }
        for (key in recoveredKeys) {
            val c = st.cats[key] ?: continue
            c.open = false
            st.pendingRecovered.add(key)
            st.pendingNew.remove(key)
            st.pendingReduced.remove(key)
            st.reducedReported.remove(key)
            trigger = true
        }

        // 5) escalations
        for ((key, n) in batchNew) {
            val c = st.cats[key] ?: continue
            if (!c.open) continue
            val sinceUpload = c.count - c.countAtLastUpload
            val doubled = sinceUpload >= 2 && sinceUpload >= c.countAtLastUpload
            val prevLast = batchPrevLast[key] ?: 0
            val firstTs = batchFirstTs[key] ?: 0
            val afterQuiet = prevLast > 0 && firstTs - prevLast >= 6 * 3600 * 1000L
            if (doubled || afterQuiet) trigger = true
        }

        // 6) v1.0.177: per-app launch verdicts (owner's "testing
        //    mode"). The FIRST launch of each clone in this build
        //    earns one upload stating the verdict; a pkg failure
        //    landing after a reported clean open earns ONE follow-up
        //    upload. Verdicts derive from this batch's launch
        //    signals plus the pkg failure categories, and the report
        //    body carries the same clone's trace section.
        val launchPkgs = HashSet<String>()
        launchPkgs.addAll(batchLaunchOk.keys)
        launchPkgs.addAll(batchLaunchFail.keys)
        for (pkg in launchPkgs) {
            val okTs = batchLaunchOk[pkg] ?: 0L
            val diedTs = maxOf(
                batchFailLast["guest_crash:$pkg"] ?: 0L,
                batchFailLast["guest_death:$pkg"] ?: 0L
            )
            if (pkg in st.pendingLaunch) {
                // Still unsent: a death after the open upgrades the
                // pending verdict instead of earning a second report.
                if (okTs > 0 && diedTs > okTs) {
                    st.pendingLaunch[pkg] = "opened_then_died"
                }
            } else if (pkg !in st.launchReported) {
                st.pendingLaunch[pkg] = when {
                    okTs > 0 && diedTs > okTs -> "opened_then_died"
                    okTs > 0 -> "opened"
                    else -> "did_not_open"
                }
            }
        }
        for ((key, ts) in batchFailLast) {
            if (!key.startsWith("guest_crash:") && !key.startsWith("guest_death:")) continue
            val pkg = key.substringAfter(":", "")
            if (pkg.isEmpty()) continue
            // A death landing while the launch verdict is still
            // unsent upgrades that verdict instead of following up.
            if (pkg in st.pendingLaunch) {
                val okTs = st.launchOk[pkg] ?: 0L
                if (okTs > 0 && ts > okTs) st.pendingLaunch[pkg] = "opened_then_died"
                continue
            }
            val reportedTs = st.launchReportTs[pkg] ?: continue
            if (pkg in st.launchReported && pkg !in st.launchFollowupSent &&
                pkg !in st.pendingFollowup && ts > reportedTs
            ) {
                st.pendingFollowup.add(pkg)
            }
        }
        val launchDue = st.pendingLaunch.isNotEmpty() || st.pendingFollowup.isNotEmpty()

        // 7) v1.0.177: material REDUCTION. An open category whose
        //    event rate in the current period fell to half or less
        //    of the previous period's rate is itself a change worth
        //    one upload (the owner wants decreases reported too, not
        //    only escalations). Judged once per period per category;
        //    fresh activity (applyFailure) resets the eligibility.
        if (st.lastUploadSuccess > 0 && now - st.lastUploadSuccess >= 3 * 3600 * 1000L) {
            for ((key, c) in st.cats) {
                if (!c.open || key == "notify_ok") continue
                if (key in st.reducedReported || key in st.pendingReduced) continue
                if (c.countPrevPeriod < 3 || c.prevPeriodMs <= 0) continue
                val prevRate = c.countPrevPeriod.toDouble() / c.prevPeriodMs.toDouble()
                val curRate = (c.count - c.countAtLastUpload).toDouble() /
                    (now - st.lastUploadSuccess).toDouble()
                if (curRate * 2 <= prevRate) {
                    st.pendingReduced.add(key)
                    trigger = true
                }
            }
        }

        // v1.0.178: any health activity since the last successful
        // upload, trigger-worthy or not - the session-report rule in
        // ReportUploader uses it so a test session's traces reach the
        // owner even when nothing "changed" in the trigger sense
        // (e.g. a notification that silently never arrived leaves no
        // event of its own, but the session around it did).
        val anyActivity = st.cats.values.any { it.count != it.countAtLastUpload }

        saveState(ctx, st)
        return FoldResult(trigger, launchDue, anyActivity)
    }

    // ---------------- header (main process only) ----------------

    private fun displayKey(key: String): String =
        if (key.contains(":")) key.replaceFirst(":", " ") else key

    private fun dateOf(ts: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(ts))

    /** The machine-readable header prepended to every uploaded report.
     *  [trigger] says why this upload happened: update_first_run,
     *  launch, change, backstop, or a "+"-joined combination.
     *  v1.0.177 adds a "reduced:" list (categories whose event rate
     *  materially dropped), one "launch:" line per clone whose
     *  first-launch verdict this upload carries, and one
     *  "launch-followup:" line per clone that failed after a
     *  reported clean open. */
    fun buildHeader(ctx: Context, versionName: String, versionCode: Int, trigger: String): String {
        val st = loadState(ctx)
        val sb = StringBuilder()
        sb.append("AUTO-REPORT version=$versionName vc=$versionCode time=")
            .append(SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date()))
            .append("\n")
        sb.append("trigger: ").append(trigger).append("\n")
        sb.append("new: [").append(st.pendingNew.joinToString(", ") { displayKey(it) }).append("]\n")
        sb.append("recovered: [").append(st.pendingRecovered.joinToString(", ") { displayKey(it) }).append("]\n")
        if (st.pendingReduced.isNotEmpty()) {
            sb.append("reduced: [").append(st.pendingReduced.joinToString(", ") { displayKey(it) }).append("]\n")
        }
        for ((pkg, verdict) in st.pendingLaunch) {
            sb.append("launch: ").append(pkg).append(" verdict=").append(verdict).append("\n")
        }
        for (pkg in st.pendingFollowup) {
            sb.append("launch-followup: ").append(pkg).append(" failed_after_open\n")
        }
        val open = st.cats.entries.filter { it.value.open && it.key != "notify_ok" }
        if (open.isEmpty()) {
            sb.append("OPEN: none\n")
        } else {
            for ((k, c) in open) {
                sb.append("OPEN: ").append(displayKey(k))
                    .append(" first=").append(dateOf(c.first))
                    .append(" count=").append(c.count).append("\n")
            }
        }
        sb.append("\n")
        return sb.toString()
    }

    /** After a successful upload: clear the change lists and snapshot
     *  the counts the next escalation check compares against.
     *  v1.0.177: also rotate the period counters the reduction check
     *  compares, mark reductions as reported, and settle the launch
     *  pendings the header just carried. */
    fun markUploaded(ctx: Context) {
        val st = loadState(ctx)
        val now = System.currentTimeMillis()
        st.pendingNew.clear()
        st.pendingRecovered.clear()
        st.reducedReported.addAll(st.pendingReduced)
        st.pendingReduced.clear()
        val periodMs = if (st.lastUploadSuccess > 0) now - st.lastUploadSuccess else 0L
        for ((_, c) in st.cats) {
            c.countPrevPeriod = c.count - c.countAtLastUpload
            c.prevPeriodMs = periodMs
            c.countAtLastUpload = c.count
        }
        for ((pkg, _) in st.pendingLaunch) {
            st.launchReported.add(pkg)
            st.launchReportTs[pkg] = now
        }
        st.pendingLaunch.clear()
        st.launchFollowupSent.addAll(st.pendingFollowup)
        st.pendingFollowup.clear()
        st.lastUploadSuccess = now
        saveState(ctx, st)
    }

    fun lastUploadAttempt(ctx: Context): Long = loadState(ctx).lastUploadAttempt

    /** v1.0.178: wall-clock of the last SUCCESSFUL upload. */
    fun lastUploadSuccess(ctx: Context): Long = loadState(ctx).lastUploadSuccess

    fun setLastUploadAttempt(ctx: Context, ts: Long) {
        val st = loadState(ctx)
        st.lastUploadAttempt = ts
        // v1.0.177: rolling one-hour window for the safety ceiling.
        st.uploadHour.add(ts)
        st.uploadHour.removeAll { ts - it > 3600 * 1000L }
        saveState(ctx, st)
    }

    /** v1.0.177: upload attempts inside the last [windowMs]. */
    fun recentUploadCount(ctx: Context, windowMs: Long): Int {
        val now = System.currentTimeMillis()
        return loadState(ctx).uploadHour.count { now - it <= windowMs }
    }

    /** v1.0.177: the per-app launch-report state belongs to ONE
     *  build; when the running versionCode differs, start a fresh
     *  launch cycle (every clone's first launch in the new build is
     *  reported again). */
    fun syncLaunchBuild(ctx: Context, vc: Int) {
        val st = loadState(ctx)
        if (st.launchVc == vc) return
        st.launchVc = vc
        st.launchReported.clear()
        st.launchFollowupSent.clear()
        st.launchReportTs.clear()
        st.pendingLaunch.clear()
        st.pendingFollowup.clear()
        saveState(ctx, st)
    }

    fun seenVersionCode(ctx: Context): Int = loadState(ctx).seenVersionCode

    fun setSeenVersionCode(ctx: Context, vc: Int) {
        val st = loadState(ctx)
        st.seenVersionCode = vc
        saveState(ctx, st)
    }
}
