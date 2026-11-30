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
                        }
                    }
                    "pnew" -> if (p.size >= 2) st.pendingNew.add(p[1])
                    "prec" -> if (p.size >= 2) st.pendingRecovered.add(p[1])
                }
            }
        } catch (_: Exception) { }
        return st
    }

    fun saveState(ctx: Context, st: State) {
        try {
            val sb = StringBuilder()
            for ((k, c) in st.cats) {
                sb.append("cat|$k|${c.first}|${c.last}|${c.count}|${if (c.open) 1 else 0}|${c.countAtLastUpload}|\n")
            }
            for ((k, v) in st.launchOk) sb.append("launchok|$k|$v\n")
            sb.append("meta|logOffset|${st.logOffset}\n")
            sb.append("meta|lastExitScan|${st.lastExitScan}\n")
            sb.append("meta|engineReadyFirst|${st.engineReadyFirst}\n")
            sb.append("meta|lastUploadAttempt|${st.lastUploadAttempt}\n")
            sb.append("meta|lastUploadSuccess|${st.lastUploadSuccess}\n")
            sb.append("meta|seenVersionCode|${st.seenVersionCode}\n")
            for (k in st.pendingNew) sb.append("pnew|$k\n")
            for (k in st.pendingRecovered) sb.append("prec|$k\n")
            stateFile(ctx).writeText(sb.toString())
        } catch (_: Exception) { }
    }

    // ---------------- folding (main process only) ----------------

    class FoldResult(val trigger: Boolean)

    private fun catFor(st: State, key: String): Cat = st.cats.getOrPut(key) { Cat() }

    /** Apply one failure event; returns true if it (re)opened the category. */
    private fun applyFailure(st: State, key: String, ts: Long): Boolean {
        val c = catFor(st, key)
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
     * Plain recurrences do NOT trigger - the category rides along in
     * the OPEN section of the next upload instead.
     */
    fun fold(ctx: Context, clonesExist: Boolean): FoldResult {
        val st = loadState(ctx)
        val now = System.currentTimeMillis()
        var trigger = false
        val batchNew = HashMap<String, Int>()
        val batchPrevLast = HashMap<String, Long>()
        val batchFirstTs = HashMap<String, Long>()

        fun failure(key: String, ts: Long) {
            val c = catFor(st, key)
            if (!batchNew.containsKey(key)) {
                batchPrevLast[key] = c.last
                batchFirstTs[key] = ts
            }
            batchNew[key] = (batchNew[key] ?: 0) + 1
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

        saveState(ctx, st)
        return FoldResult(trigger)
    }

    // ---------------- header (main process only) ----------------

    private fun displayKey(key: String): String =
        if (key.contains(":")) key.replaceFirst(":", " ") else key

    private fun dateOf(ts: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(ts))

    /** The machine-readable header prepended to every uploaded report.
     *  [trigger] says why this upload happened: update_first_run,
     *  event, backstop, or event+backstop. */
    fun buildHeader(ctx: Context, versionName: String, versionCode: Int, trigger: String): String {
        val st = loadState(ctx)
        val sb = StringBuilder()
        sb.append("AUTO-REPORT version=$versionName vc=$versionCode time=")
            .append(SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date()))
            .append("\n")
        sb.append("trigger: ").append(trigger).append("\n")
        sb.append("new: [").append(st.pendingNew.joinToString(", ") { displayKey(it) }).append("]\n")
        sb.append("recovered: [").append(st.pendingRecovered.joinToString(", ") { displayKey(it) }).append("]\n")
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
     *  the counts the next escalation check compares against. */
    fun markUploaded(ctx: Context) {
        val st = loadState(ctx)
        st.pendingNew.clear()
        st.pendingRecovered.clear()
        for ((_, c) in st.cats) c.countAtLastUpload = c.count
        st.lastUploadSuccess = System.currentTimeMillis()
        saveState(ctx, st)
    }

    fun lastUploadAttempt(ctx: Context): Long = loadState(ctx).lastUploadAttempt

    fun setLastUploadAttempt(ctx: Context, ts: Long) {
        val st = loadState(ctx)
        st.lastUploadAttempt = ts
        saveState(ctx, st)
    }

    fun seenVersionCode(ctx: Context): Int = loadState(ctx).seenVersionCode

    fun setSeenVersionCode(ctx: Context, vc: Int) {
        val st = loadState(ctx)
        st.seenVersionCode = vc
        saveState(ctx, st)
    }
}
