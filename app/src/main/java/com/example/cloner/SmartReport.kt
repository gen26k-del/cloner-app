package com.example.cloner

import android.content.Context
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.core.env.BEnvironment

/**
 * v1.0.176: the smart-report builder, extracted unchanged from
 * MainActivity's generateReport() so the SAME full report text can also
 * be built outside the UI - the automatic report upload
 * (ReportUploader) builds it on a background thread at app start.
 * UI behaviour is identical: generateReport() calls this and shows the
 * returned text exactly as before.
 */
fun buildSmartReportText(ctx: Context, cloneList: List<CloneId>, gms: String): String {
    val sb = StringBuilder()
    val ver = runCatching {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
    }.getOrDefault("?")
    sb.append("=== CloneMe Smart Report ===\n")
    sb.append("Time: ${java.util.Date()}\nVersion: $ver\n")
    sb.append("Engine: ${if (Engine.current.isReady()) "on" else "off"}\n")
    sb.append("GMS: $gms\n")
    // Lab/microG diagnostics: is a virtual com.google.android.gms
    // present, and is it microG (versionName 0.3.x) or real GMS?
    runCatching {
        val core = BlackBoxCore.get()
        for (uid in 0..2) {
            val present = runCatching { core.isInstalled("com.google.android.gms", uid) }.getOrDefault(false)
            val vname = if (present) runCatching {
                BlackBoxCore.getBPackageManager()
                    .getPackageInfo("com.google.android.gms", 0, uid)?.versionName
            }.getOrNull() else null
            sb.append("MicroG: user$uid present=$present version=${vname ?: "-"}\n")
        }
        sb.append("Package: ${ctx.packageName}\n")
    }
    // বাইরের স্টোরেজ যাচাই (আগে /dev/null পাওয়া গিয়েছিল)
    val ext = runCatching { ctx.getExternalFilesDir(null) }.getOrNull()
    sb.append("External storage: ${ext?.absolutePath ?: "null (not found)"}\n")
    if (ext != null && ext.absolutePath.startsWith("/dev/null")) {
        sb.append("⚠️ Warning: external storage path /dev/null — wrong!\n")
    }
    val pm = BlackBoxCore.getBPackageManager()
    val trace = runCatching {
        java.io.File(ctx.cacheDir, "init_trace.txt")
            .takeIf { it.exists() }?.readText().orEmpty()
    }.getOrDefault("")
    val traceTail = trace.takeLast(1500)
    val verdicts = mutableListOf<String>()
    if (cloneList.isEmpty()) {
        sb.append("\nNo clones।\n")
    }
    for (clone in cloneList) {
        val pkg = clone.pkg
        sb.append("\n--- Clone: $pkg (user ${clone.userId}) ---\n")
        val installed = runCatching {
            BlackBoxCore.get().isInstalled(pkg, clone.userId)
        }.getOrDefault(false)
        sb.append("Installed: ${if (installed) "Yes" else "No"}\n")
        val intent = runCatching {
            pm.getLaunchIntentForPackage(pkg, clone.userId)
        }.getOrNull()
        sb.append("Launch intent: ${intent?.component?.className ?: "null (does not match)"}\n")
        val pkgInfo = runCatching {
            pm.getPackageInfo(
                pkg,
                android.content.pm.PackageManager.GET_ACTIVITIES,
                clone.userId
            )
        }.getOrNull()
        val target = pickLauncherActivity(pkgInfo?.activities)
        // আসল অ্যাক্টিভিটি: intent-এর কম্পোনেন্ট (alias হলে তার
        // target) — pickLauncherActivity শুধু ফলব্যাক, কারণ
        // ভার্চুয়াল activities তালিকায় alias থাকে না।
        var clsName: String? = resolveTraceActivityClass(
            ctx, intent?.component?.className, pkg, target
        )
        var aiFound = false
        if (clsName != null) {
            sb.append("Main activity: $clsName\n")
            aiFound = runCatching {
                pm.getActivityInfo(
                    android.content.ComponentName(pkg, clsName),
                    0,
                    clone.userId
                ) != null
            }.getOrDefault(false)
            sb.append("In component resolver: ${if (aiFound) "present" else "absent"}\n")
        } else {
            sb.append("Main activity: not found\n")
        }
        val libDir = runCatching { BEnvironment.getAppLibDir(pkg) }.getOrNull()
        val sos = libDir?.listFiles { f -> f.name.endsWith(".so") }
            ?.map { it.name } ?: emptyList()
        sb.append("Native libraries: ${if (sos.isEmpty()) "absent" else sos.size.toString() + " - " + sos.take(5).joinToString(", ")}\n")
        if (pkg == "com.android.chrome") {
            sb.append("libchrome.so: ${if (sos.contains("libchrome.so")) "present" else "absent"}\n")
        }
        val v = when {
            !installed -> "Not installed"
            intent == null && !aiFound -> "Not in component resolver - install/registration problem"
            intent == null && aiFound -> "Launch intent does not match, but the component exists - fallback launch is being used"
            else -> "Launch intent OK"
        }
        sb.append("Verdict: $v\n")
        verdicts.add("$pkg: $v")
        // ট্রেস বিশ্লেষণ — পুরো ট্রেস খুঁজো (শুধু শেষাংশ নয়),
        // নইলে আগের অ্যাপগুলোকে ভুল করে "bind হয়নি" বলা হয়।
        if (trace.isNotEmpty()) {
            val hasBind = trace.contains("handleBindApplication done: $pkg")
            val hasBindStart = trace.contains("handleBindApplication start: $pkg")
            val hasCreateStart = clsName != null &&
                trace.contains("callActivityOnCreate start: $clsName")
            val hasCreateDone = clsName != null &&
                trace.contains("callActivityOnCreate done: $clsName")
            val hasResume = clsName != null &&
                trace.contains("callActivityOnResume: $clsName")
            // v1.0.142: প্যাকেজ-স্তরের প্রমাণ — alias-এর আসল ক্লাস নাম
            // মিলাতে না পারলেও ওই প্যাকেজের কোনো অ্যাক্টিভিটি resume
            // হলেই অ্যাপ চলেছে (Meta অ্যাপে ভুল রায় এড়াতে)।
            val hasResumePkg = trace.contains("callActivityOnResume: $pkg.")
            val t = when {
                !hasBind && !hasBindStart -> "Trace: in this build bind never started - the app was not launched in this build"
                !hasBind -> "Trace: bind started but did not finish - bind-the process died in the middle of it"
                hasCreateStart && !hasCreateDone -> "Trace: onCreate started but did not finish - onCreate-stuck/crashed in it"
                hasCreateDone && !hasResume && !hasResumePkg -> "Trace: onCreate finished but onResume did not happen - the activity was closed"
                hasResume || hasResumePkg -> "Trace: onResume happened - the activity had started"
                else -> "Trace: bind happened, but the activity did not start"
            }
            sb.append("$t\n")
            verdicts.add("$pkg Trace: $t")
        }
    }
    val crashes = ctx.cacheDir.listFiles { f ->
        f.name.startsWith("last_crash") && f.name.endsWith(".txt")
    }?.sortedByDescending { it.lastModified() }?.take(3) ?: emptyList()
    sb.append("\n--- Crash reports (full text of all) ---\n")
    if (crashes.isEmpty()) {
        sb.append("No Java crash reports (a native crash leaves no report)\n")
    } else {
        for (f in crashes) {
            // শুধু প্রথম লাইন নয় — পুরো ক্র্যাশের লেখা দাও, যাতে এক রিপোর্টেই
            // সব সমস্যার কারণ দেখা যায় (প্রতি ফাইলে প্রথম 2500 অক্ষর)
            sb.append("\n[${f.name}]\n")
            sb.append(f.readText().take(2500))
            sb.append("\n")
        }
    }
    sb.append("\n=== Summary ===\n")
    if (verdicts.isEmpty()) {
        sb.append("No clones - clone an app first।\n")
    } else {
        sb.append(verdicts.joinToString("\n") + "\n")
    }
    // v1.0.153: সবচেয়ে দরকারি ডায়াগনসিস অংশগুলো সারাংশের
    // ঠিক পরেই — লম্বা ক্র্যাশ/মৃত্যু অংশগুলোর আগে। আগে এগুলো
    // রিপোর্টের একদম শেষে থাকত, আর পুরনো take(20000) সীমায়
    // রিপোর্ট PushTrace-এর মাঝখানে কেটে যেত (v1.0.152-এর
    // রিপোর্ট "Pu"-তে থেমেছিল) — তাই কপি আংশিক হলেও এই
    // অংশগুলো এখন সবার আগে পৌঁছায়।
    // MainStall / MainStallStack: হোস্ট মেইন থ্রেড আটকে থাকার
    // সময়কাল আর সেই মুহূর্তের স্ট্যাক ফ্রেম (v1.0.150/152)।
    val mainStallAll = trace.lines().filter { it.contains("MainStall:") }
    val mainStallStackAll = trace.lines().filter { it.contains("MainStallStack:") }
    sb.append("\n--- MainStall / MainStallStack (separate section) ---\n")
    sb.append("MainStall: total " + mainStallAll.size + " lines\n")
    if (mainStallAll.isNotEmpty()) sb.append(mainStallAll.takeLast(10).joinToString("\n") + "\n")
    sb.append("MainStallStack: total " + mainStallStackAll.size + " lines\n")
    // v1.0.165: পুরো রিপোর্ট এক পেস্টে ধরাতে শেষ ৬টি স্যাম্পলই
    // দেখাও (আগে: শেষ ৩০ লাইন)। স্যাম্পল শুরু হয় "== sample"
    // হেডার লাইনে; প্রথম হেডারের আগের ফ্রেমগুলো আগের
    // স্যাম্পলের (হেডারবিহীন প্রথম স্যাম্পলের) অংশ।
    if (mainStallStackAll.isNotEmpty()) {
        val headerIdx165 = mainStallStackAll.indices.filter {
            mainStallStackAll[it].contains("== sample")
        }
        val segCount165 = headerIdx165.size + 1
        val firstKept165 = maxOf(0, segCount165 - 6)
        val start165 = if (firstKept165 == 0) 0 else headerIdx165[firstKept165 - 1]
        val shownStack165 = mainStallStackAll.drop(start165)
        sb.append("MainStallStack: last " + (segCount165 - firstKept165) + " samples shown (" + shownStack165.size + " lines)\n")
        sb.append(shownStack165.joinToString("\n") + "\n")
    }
    // v1.0.165: হোস্ট মেইন প্রসেসের নিজের stall — ClonerApp-র
    // HostStall watchdog (শুধু main প্রসেসে, 2s threshold,
    // পুরো stack + হোস্টের foreground activity)। পুরনো
    // MainStall watchdog সব প্রসেসে চললেও হোস্টে তার জাল
    // মোটা ছিল (4s/3s) — ডায়ালগ দেখা গেলেও লাইন নাও
    // লেখা হতে পারত (.164-এর ফাঁক)।
    val hostStallAll = trace.lines().filter { it.contains("HostStall:") }
    sb.append("\n--- HostStall (separate section) ---\n")
    sb.append("HostStall: total " + hostStallAll.size + " lines\n")
    if (hostStallAll.isNotEmpty()) sb.append(hostStallAll.takeLast(60).joinToString("\n") + "\n")
    // v1.0.165: সিস্টেমের নিজের ANR রেকর্ড — কোন প্রসেস
    // (main / :black / :pN) আসলেই ANR খেয়েছে তার প্রমাণ।
    // ANR ডায়ালগে সব প্রসেসেই একই প্যাকেজ-নাম ("CloneMe")
    // দেখায়, তাই ডায়ালগ দেখে প্রসেস চেনা যায় না — এই
    // রেকর্ডই নাম ধরে বলে দেয়। নিচের সাধারণ মৃত্যু-রেকর্ড
    // অংশ (সব reason, শেষ ১০টি) থেকে আলাদা: এখানে শুধু
    // ANR, শেষ ৫০টি রেকর্ড থেকে ছাঁকা, আর সবচেয়ে নতুন
    // ANR-টির সিস্টেম ট্রেসের প্রথম অংশ (থাকলে)।
    sb.append("\n--- AnrExit (System ANR records) ---\n")
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
        val anrInfos165 = runCatching {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            am.getHistoricalProcessExitReasons(ctx.packageName, 0, 50)
                .filter { it.reason == android.app.ApplicationExitInfo.REASON_ANR }
        }.getOrDefault(emptyList<android.app.ApplicationExitInfo>())
        sb.append("AnrExit: total " + anrInfos165.size + " ANR records\n")
        for (info in anrInfos165) {
            sb.append("AnrExit: ${java.util.Date(info.timestamp)} proc=${info.processName} pid=${info.pid} importance=${info.importance} rss=${info.rss}kB desc=${info.description}\n")
        }
        val newestAnr165 = anrInfos165.firstOrNull()
        if (newestAnr165 != null) {
            val anrTrace165 = runCatching {
                newestAnr165.traceInputStream?.bufferedReader()?.readText()
            }.getOrNull()
            if (!anrTrace165.isNullOrEmpty()) {
                sb.append("AnrExitTrace: newest ANR (${java.util.Date(newestAnr165.timestamp)}, ${newestAnr165.processName}) — first 30 lines:\n")
                anrTrace165.lines().take(30).forEach { sb.append("AnrExitTrace: $it\n") }
            } else {
                sb.append("AnrExitTrace: System trace not found\n")
            }
        }
    } else {
        sb.append("API 30-this record is not available below that API level।\n")
    }
    // v1.0.162: :black startup-এর ধাপভিত্তিক ট্রেস —
    // SystemCallProvider.onCreate থেকে BlackBoxSystem.startup
    // -এর প্রতিটি systemReady, PmReady scan/resolver,
    // BcastReg, PreInstall পর্যন্ত begin/done লাইন। wake-এ
    // :black মরলে শেষ "done" লাইনটাই বলে দেয় মৃত্যু কোন
    // ধাপে (যে ধাপের begin আছে কিন্তু done নেই)। একটা পুরো
    // startup ~২০ লাইন, তাই শেষ ৪০ লাইন = প্রায় দুটো start।
    val blackStageAll = trace.lines().filter { it.contains("BlackStage:") }
    sb.append("\n--- BlackStage (separate section) ---\n")
    // v1.0.165: রিপোর্ট এক পেস্টে ধরাতে শেষ ২টি স্টার্টআপের
    // লাইনই যথেষ্ট — পুরনো স্টার্টআপগুলো একই ধাপের
    // পুনরাবৃত্তি। স্টার্টআপ শুরু হয় "startup begin" লাইনে,
    // সেখান থেকে কাটো যাতে অর্ধেক স্টার্টআপ না আসে।
    val bsStarts165 = blackStageAll.indices.filter {
        blackStageAll[it].contains("BlackStage: startup begin")
    }
    val bsFrom165 = when {
        bsStarts165.size >= 2 -> bsStarts165[bsStarts165.size - 2]
        bsStarts165.size == 1 -> bsStarts165[0]
        else -> maxOf(0, blackStageAll.size - 40)
    }
    val bsShown165 = blackStageAll.drop(bsFrom165)
    sb.append("BlackStage: total " + blackStageAll.size + " lines - last 2 startups shown (" + bsShown165.size + " lines)\n")
    if (bsShown165.isNotEmpty()) sb.append(bsShown165.joinToString("\n") + "\n")
    // v1.0.155: launch timing — guest প্রসেসে activity launch
    // শুরু (HCallbackProxy) থেকে onResume (AppInstrumentation)
    // পর্যন্ত সময়। SlowLaunch = 2.5s-এর বেশি লাগা launch;
    // .154-এর রিপোর্টে ভারী launch (Reels/ভিডিও) আটকানোর
    // অভিযোগের সরাসরি মাপ এটাই।
    val launchTimeAll = trace.lines().filter { it.contains("LaunchTime:") }
    val slowLaunchAll = trace.lines().filter { it.contains("SlowLaunch:") }
    sb.append("\n--- LaunchTime / SlowLaunch (separate section) ---\n")
    sb.append("LaunchTime: total " + launchTimeAll.size + " lines\n")
    if (launchTimeAll.isNotEmpty()) sb.append(launchTimeAll.takeLast(10).joinToString("\n") + "\n")
    sb.append("SlowLaunch: total " + slowLaunchAll.size + " lines\n")
    if (slowLaunchAll.isNotEmpty()) sb.append(slowLaunchAll.takeLast(10).joinToString("\n") + "\n")
    // v1.0.151: পুশ-তদন্তের আলাদা অংশ — পুশ শৃঙ্খলের কোন
    // ধাপ পর্যন্ত ঘটনা পৌঁছায় তার প্রমাণ। PushRx = raw
    // C2DM broadcast :black receiver-এ এসেছে; PushBcast =
    // কোনো guest (যেমন guest GMS) ভেতরে C2DM broadcast
    // পাঠিয়েছে; PushSvc = FirebaseMessagingService/MQTT
    // সার্ভিস চালুর চেষ্টা; NotifyChannel = guest তার
    // notification channel তৈরি করেছে। সব ০ মানে পুশ
    // ভার্চুয়াল পরিবেশের ভেতরে কোথাও জাগেইনি।
    // (v1.0.153-তে এই অংশটা রিপোর্টের শেষ থেকে এখানে আনা হলো।)
    val pushRxAll = trace.lines().filter { it.contains("PushRx:") }
    val pushBcastAll = trace.lines().filter { it.contains("PushBcast:") }
    val pushSvcAll = trace.lines().filter { it.contains("PushSvc:") }
    val notifyChannelAll = trace.lines().filter { it.contains("NotifyChannel:") }
    sb.append("\n--- PushTrace (separate section) ---\n")
    sb.append("PushRx: total " + pushRxAll.size + " lines\n")
    if (pushRxAll.isNotEmpty()) sb.append(pushRxAll.takeLast(10).joinToString("\n") + "\n")
    sb.append("PushBcast: total " + pushBcastAll.size + " lines\n")
    if (pushBcastAll.isNotEmpty()) sb.append(pushBcastAll.takeLast(10).joinToString("\n") + "\n")
    sb.append("PushSvc: total " + pushSvcAll.size + " lines\n")
    if (pushSvcAll.isNotEmpty()) sb.append(pushSvcAll.takeLast(10).joinToString("\n") + "\n")
    // v1.0.165: NotifyChannel লাইনগুলো লম্বা আর সংখ্যায় অনেক —
    // রিপোর্ট ছোট রাখতে প্রথম ১০টি + মোট সংখ্যা (আগে: শেষ ১০টি)।
    sb.append("NotifyChannel: total " + notifyChannelAll.size + " lines - first 10 shown\n")
    if (notifyChannelAll.isNotEmpty()) sb.append(notifyChannelAll.take(10).joinToString("\n") + "\n")
    // v1.0.152: MQTT লাইভনেস — MqttServiceV2-র startService/
    // stopService (AMS স্তর) আর guest প্রসেসের ভেতরের create/
    // startCommand/destroy। create→destroy ব্যবধানই সার্ভিসটার
    // জীবনকাল; ঘন ঘন create = crash-loop।
    val mqttTraceAll = trace.lines().filter { it.contains("MqttTrace:") }
    sb.append("MqttTrace: total " + mqttTraceAll.size + " lines\n")
    if (mqttTraceAll.isNotEmpty()) sb.append(mqttTraceAll.takeLast(10).joinToString("\n") + "\n")
    // v1.0.159: নোটিফিকেশন-তদন্তের নতুন ধাপগুলো। GmsBind =
    // guest-এর bindService Google (gms/gsf) সার্ভিসের দিকে —
    // resolved/outcome সহ (virtual = guest GMS-এ পৌঁছেছে,
    // failed0 = caller নিঃশব্দে bind-ব্যর্থ পেয়েছে, real =
    // আসল AMS-এ ফলথ্রু)। FcmReg = c2dm ছাড়া অন্য action-এ
    // FCM রেজিস্ট্রেশনের broadcast চেষ্টা (target gms /
    // cloudmessaging / firebase)। GmsSvc = Google প্যাকেজের
    // সার্ভিসে startService — guest GMS নিজের checkin/GCM
    // সার্ভিস তোলে কিনা তার প্রমাণ। তিনটাই ০ মানে katana
    // FCM-এর দিকে কোনো দৃশ্যমান চেষ্টাই করেনি।
    val gmsBindAll = trace.lines().filter { it.contains("GmsBind:") }
    sb.append("GmsBind: total " + gmsBindAll.size + " lines\n")
    if (gmsBindAll.isNotEmpty()) sb.append(gmsBindAll.takeLast(10).joinToString("\n") + "\n")
    val fcmRegAll = trace.lines().filter { it.contains("FcmReg:") }
    sb.append("FcmReg: total " + fcmRegAll.size + " lines\n")
    if (fcmRegAll.isNotEmpty()) sb.append(fcmRegAll.takeLast(10).joinToString("\n") + "\n")
    val gmsSvcAll = trace.lines().filter { it.contains("GmsSvc:") }
    sb.append("GmsSvc: total " + gmsSvcAll.size + " lines\n")
    if (gmsSvcAll.isNotEmpty()) sb.append(gmsSvcAll.takeLast(10).joinToString("\n") + "\n")
    // v1.0.98: ফোরগ্রাউন্ড নোটিফিকেশন যাচাই — "CloneMe — Chrome
    // চলছে" নোটিফিকেশনটা আসল সিস্টেমে পোস্ট হয়েছে কিনা। ফলাফল
    // fgs_check.txt-এ থাকে (ক্লোন চালু করার পর ৩০ সেকেন্ড পোল করা হয়)।
    sb.append("\n--- Foreground notification check ---\n")
    val fgsFile = java.io.File(ctx.cacheDir, "fgs_check.txt")
    if (fgsFile.exists()) {
        sb.append(runCatching { fgsFile.readText() }.getOrDefault("could not be read").take(1000) + "\n")
    } else {
        sb.append("Not checked yet - the result is written within 30 seconds after a clone is launched।\n")
    }
    // v1.0.106: মৃত্যুর নজরদারি — ক্লোন চালু হওয়ার পর ১০ মিনিটের
    // মেমরি/oom নমুনা (death_watch.txt)।
    sb.append("\n--- Death watch ---\n")
    val watchFile = java.io.File(ctx.cacheDir, "death_watch.txt")
    // v1.0.130: এই স্ন্যাপশটটাই কাঁচা লগও ব্যবহার করবে — ফাইল
    // আবার পড়লে রিপোর্ট বানানোর মাঝখানে মরা নতুন pid ধরা পড়ে,
    // যার লাইন logcat ডাম্পে থাকে না (v1.0.129-এর ভুল)।
    var watchTextSnap = ""
    if (watchFile.exists()) {
        // v1.0.114: GONE লাইন (মৃত্যুর মুহূর্তের শেষ মাপসহ) + শেষ
        // নমুনাগুলো দেখাও — আগের take(4000) শুধু পুরনো অংশ দেখাতো।
        val watchText = runCatching { watchFile.readText() }.getOrDefault("could not be read")
        watchTextSnap = watchText
        val goneLines = watchText.lines().filter { it.contains("GONE") || it.contains("EXIT pid=") }.takeLast(10)
        if (goneLines.isEmpty()) sb.append("GONE No lines - no process disappeared during the watch।\n")
        else sb.append("GONE (death):\n" + goneLines.joinToString("\n") + "\n")
        // v1.0.165: রিপোর্ট ছোট রাখতে শেষ নমুনা 1500→1000 অক্ষর।
        sb.append("--- Last sample ---\n" + watchText.takeLast(1000) + "\n")
    } else {
        sb.append("No watch yet - launching a clone takes samples for 10 minutes।\n")
    }
    // v1.0.117: সিস্টেমের মৃত্যুর রেকর্ড — রিপোর্ট বানানোর সময়
    // (মৃত্যুর কয়েক মিনিট পরে) আবার জিজ্ঞেস করো। GONE-এর মুহূর্তে
    // (v1.0.116) রেকর্ড খালি ছিল — হয় সিস্টেম দেরিতে লেখে, নয়
    // রাখেই না; দেরিতে জিজ্ঞেস করলে দুটো আলাদা হবে।
    sb.append("\n--- Process death reasons (system records) ---\n")
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
        val exitInfos = runCatching {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            am.getHistoricalProcessExitReasons(ctx.packageName, 0, 10)
        }.getOrDefault(emptyList<android.app.ApplicationExitInfo>())
        if (exitInfos.isEmpty()) {
            sb.append("The system kept no death records (empty)।\n")
        } else {
            for (info in exitInfos) {
                sb.append("${java.util.Date(info.timestamp)} pid=${info.pid} ${info.processName} reason=${exitReasonName(info.reason)} importance=${info.importance} rss=${info.rss}kB desc=${info.description}\n")
            }
        }
    } else {
        sb.append("API 30-this record is not available below that API level।\n")
    }
    // v1.0.119: শাটডাউন হুক যাচাই — হুক আসলেই বসেছিল কিনা আর
    // কখনো জ্বলেছিল কিনা (hook_check.txt)। diag-এর grouping-এ
    // REGISTERED/FIRED লাইন চাপা পড়ে যায়, তাই আলাদা বিভাগ।
    sb.append("\n--- Shutdown hook check ---\n")
    val hookFile = java.io.File(ctx.cacheDir, "hook_check.txt")
    if (hookFile.exists()) {
        sb.append(runCatching { hookFile.readText() }.getOrDefault("could not be read").takeLast(1000) + "\n")
    } else {
        sb.append("No hook-check file - no process installed the hook।\n")
    }
    // v1.0.120: নেটিভ exit ট্রেস — exit() ডাকলে C++ backtrace
    // লেখে (exit_trace.txt)। খালি থাকলে মৃত্যু _exit/SIGKILL-ধরনের।
    sb.append("\n--- Native exit trace ---\n")
    val exitFile = java.io.File(ctx.cacheDir, "exit_trace.txt")
    if (exitFile.exists()) {
        // v1.0.125: ব্লক-সচেতন। v1.0.129: শেষ ২টি ব্লকই যথেষ্ট —
        // সব ব্লকের স্ট্যাক হুবহু এক, আর ৬টি ব্লক রিপোর্ট এত লম্বা
        // করে যে কাঁচা লগ বিভাগ মেসেজ-সীমায় কাটা পড়ে।
        val exitRaw = runCatching { exitFile.readText() }.getOrDefault("could not be read")
        val exitLines = exitRaw.lines()
        val blocks = mutableListOf<MutableList<String>>()
        var cur: MutableList<String>? = null
        for (ln in exitLines) {
            val isHead = ln.startsWith("===") && ln.contains("pid=")
            if (isHead && (cur == null || cur!!.lastOrNull()?.startsWith("=== END EXIT TRACE ===") == true)) {
                cur = mutableListOf(); blocks.add(cur)
            }
            cur?.add(ln)
            if (ln.startsWith("=== END EXIT TRACE ===")) cur = null
        }
        val tailLines = exitLines.filter { it.contains("TRACER INSTALLED") || it.contains("EXIT HOOKS") }.takeLast(6)
        val headLine = if (blocks.size > 2) listOf("total ${blocks.size} exit blocks - last 2 shown (all stacks look the same)") else emptyList()
        val exitShown = if (blocks.isNotEmpty()) (headLine + blocks.takeLast(2).flatten() + tailLines).joinToString("\n") else exitRaw.takeLast(2000)
        // v1.0.165: রিপোর্ট ছোট রাখতে 5000→2500 অক্ষর।
        sb.append(exitShown.takeLast(2500) + "\n")
    } else {
        sb.append("Native exit No trace file - no process exit() called it (or the tracer was not installed)।\n")
    }
    // ডায়াগনসিস মার্কার — Chromium renderer-এর মৃত্যু/ফিক্সের লাইন
    // (System linker, child process died, kept alive, RELRO) — ট্রেসের
    // শেষাংশে না থাকলেও এগুলো দেখা যাবে, যাতে রিপোর্ট পাঠালেই বোঝা যায়
    // ফিক্স চলেছিল কিনা আর renderer কখন মরল। বিরল লাইনগুলো (setup/
    // transact) পুরো ট্রেস থেকে নাও — শেষ ২০-এ চাপা পড়ে যায় বলে
    // v1.0.82-84-তে "relroInfo nulled"/"transact code=" কখনো দেখা যায়নি।
    val diagKeywords = listOf("SHUTDOWN HOOK", "System linker", "child process died", "kept alive", "RELRO disabled", "isolated rebind", "chromium child RELRO", "linker lookup", "LibraryLoader API", "Linker API", "sUseLinker", "splits:", "SplitCompat", "addDexPath", "probe", "dexElements", "ContextUtils", "loader hierarchy", "RELRO blocked", "relroInfo nulled", "binder wrapped", "setupConnection rewrite failed", "transact code=", "no-sandbox", "IChildProcessArgs fields", "relro null failed", "stopService chromium", "foreground promoted", "foreground promote failed", "fileDescriptorInfos", "in-process-gpu", "KeepChildProcessAfterIPCReset", "CrossClone", "ChromeArgs", "PMCheck", "LAUNCH MISMATCH", "launch assigned", "bindService orphan", "NotifyPost", "NotifyCancel", "MainStall", "MainStallStack", "PushRx", "PushBcast", "PushSvc", "NotifyChannel", "MqttTrace", "BlackWake", "BlackInit", "BlackInitFail", "UnbindSvc", "LaunchTime", "SlowLaunch", "BcastReg", "SvcWait", "HookInit", "GmsBind", "GmsSvc", "FcmReg", "PkgScan", "PmReady", "BlackStage", "PinShortcut", "StopSvcToken", "HostStall", "AnrExit", "BcastTimeout", "JobCap", "NotifyDrop", "NotifyFix", "GuestDeath", "ProxySvc", "ParkTrace", "BcastGate", "ChromeLibs188", "UnwrapFb189")
    val rareKeywords = listOf("transact code=", "relroInfo nulled", "RELRO blocked", "no-sandbox", "setupConnection rewrite failed", "IChildProcessArgs fields", "relro null failed", "stopService chromium", "foreground promoted", "foreground promote failed", "fileDescriptorInfos", "in-process-gpu", "KeepChildProcessAfterIPCReset", "CrossClone", "ChromeArgs", "PMCheck", "LAUNCH MISMATCH", "launch assigned", "bindService orphan", "NotifyPost", "NotifyCancel", "MainStall", "MainStallStack", "PushRx", "PushBcast", "PushSvc", "NotifyChannel", "MqttTrace", "BlackWake", "BlackInit", "BlackInitFail", "UnbindSvc", "LaunchTime", "SlowLaunch", "BcastReg", "SvcWait", "HookInit", "GmsBind", "GmsSvc", "FcmReg", "PkgScan", "PmReady", "BlackStage", "PinShortcut", "StopSvcToken", "HostStall", "AnrExit", "BcastTimeout", "JobCap", "NotifyDrop", "NotifyFix", "GuestDeath", "ProxySvc", "ParkTrace", "BcastGate", "ChromeLibs188", "UnwrapFb189")
    val rareLines = trace.lines().filter { line -> rareKeywords.any { k -> line.contains(k) } }.takeLast(30)
    // v1.0.96 রিপোর্ট-স্বাস্থ্য: একই লাইন বারবার আসে (যেমন
    // "foreground promoted" ২২ বার, শুধু সময়/PID আলাদা) — distinct()
    // তাতে কাজ হয় না, কারণ সময় আলাদা বলে লাইনগুলো আলাদা স্ট্রিং।
    // তাই "] "-এর পরের বার্তা দিয়ে গুছিয়ে এক লাইনে count দেখাও
    // (×N) — জায়গা বাঁচে, "child process died"-এর মতো বিরল লাইন
    // আর চাপা পড়ে না। শেষের ২০টি আলাদা বার্তা নাও।
    val diagCandidates = rareLines + trace.lines().filter { line -> diagKeywords.any { k -> line.contains(k) } }.takeLast(20)
    val diagGrouped = diagCandidates.groupBy { line ->
        val idx = line.indexOf("] ")
        if (idx >= 0) line.substring(idx + 2) else line
    }
    val diagLines = diagGrouped.entries.toList().takeLast(20).map { (_, lines) ->
        val first = lines.first()
        if (lines.size > 1) "$first (×${lines.size})" else first
    }
    sb.append("\n--- diagnosis lines (renderer) ---\n")
    sb.append(if (diagLines.isEmpty()) "No diagnosis lines\n" else diagLines.joinToString("\n") + "\n")
    // v1.0.145: ChromeArgs/CrossClone-এর জন্য আলাদা অংশ — ওপরের
    // ডায়াগনসিস অংশ শেষ-২০টি গ্রুপ করা বার্তা রাখে বলে এই লাইনগুলো
    // বারবার চাপা পড়ছিল (v1.0.144-এর তিনটি রিপোর্টের একটিতেও
    // একটাও ওঠেনি, যদিও setupConnection চলছিল)। এখানে পুরো ট্রেস
    // থেকে সরাসরি গুনে শেষ ১০টি করে দেখাও — মোট সংখ্যাই বলে দেবে
    // লাইনটা আদৌ লেখা হয়েছিল কিনা।
    val chromeArgsAll = trace.lines().filter { it.contains("ChromeArgs:") }
    val crossCloneAll = trace.lines().filter { it.contains("CrossClone:") }
    sb.append("\n--- ChromeArgs / CrossClone (separate section) ---\n")
    sb.append("ChromeArgs: total " + chromeArgsAll.size + " lines\n")
    if (chromeArgsAll.isNotEmpty()) sb.append(chromeArgsAll.takeLast(10).joinToString("\n") + "\n")
    sb.append("CrossClone: total " + crossCloneAll.size + " lines\n")
    if (crossCloneAll.isNotEmpty()) sb.append(crossCloneAll.takeLast(10).joinToString("\n") + "\n")
    // v1.0.150: নোটিফিকেশন ট্রেসের আলাদা অংশ — কোন clone আদৌ
    // notify() ডেকেছে কিনা তার প্রমাণ (বিশেষ করে katana:
    // মালিকের ভাষ্যে Facebook clone-এ নোটিফিকেশন একদমই আসে
    // না)। NotifyPost মোট ০ মানে ওই clone-এর প্রসেস post-ই
    // করেনি; লাইন থাকলে post হয়েছে কিন্তু surface হয়নি।
    val notifyPostAll = trace.lines().filter { it.contains("NotifyPost:") }
    val notifyCancelAll = trace.lines().filter { it.contains("NotifyCancel:") }
    sb.append("\n--- NotifyPost / NotifyCancel (separate section) ---\n")
    sb.append("NotifyPost: total " + notifyPostAll.size + " lines\n")
    if (notifyPostAll.isNotEmpty()) sb.append(notifyPostAll.takeLast(10).joinToString("\n") + "\n")
    sb.append("NotifyCancel: total " + notifyCancelAll.size + " lines\n")
    if (notifyCancelAll.isNotEmpty()) sb.append(notifyCancelAll.takeLast(10).joinToString("\n") + "\n")
    // v1.0.165: PinShortcut / StopSvcToken — .163/.164 পপআপ
    // ফিক্সের প্রমাণ এই লাইনগুলোতেই, কিন্তু আগে এরা শুধু
    // grouped ডায়াগনসিস অংশে চাপা পড়ত (আর রিপোর্ট লম্বা
    // বলে পেস্ট সেখানে পৌঁছাতই না)। এখন আলাদা অংশে মোট
    // সংখ্যা + শেষ ১০টি করে।
    val pinShortcutAll = trace.lines().filter { it.contains("PinShortcut:") }
    val stopSvcTokenAll = trace.lines().filter { it.contains("StopSvcToken:") }
    sb.append("\n--- PinShortcut / StopSvcToken (separate section) ---\n")
    sb.append("PinShortcut: total " + pinShortcutAll.size + " lines\n")
    if (pinShortcutAll.isNotEmpty()) sb.append(pinShortcutAll.takeLast(10).joinToString("\n") + "\n")
    sb.append("StopSvcToken: total " + stopSvcTokenAll.size + " lines\n")
    if (stopSvcTokenAll.isNotEmpty()) sb.append(stopSvcTokenAll.takeLast(10).joinToString("\n") + "\n")
    // টম্বস্টোন ফ্রেম: renderer SIGSEGV-র কল স্ট্যাক — কোন ফাংশনে
    // মরলো বোঝার একমাত্র সূত্র। লগ ভিউ ফ্রেমগুলো কেটে ফেলে, তাই
    // রিপোর্টেই ধরো (সংক্ষিপ্ত আকারে: ফ্রেম নম্বর, pc, লাইব্রেরি)।
    var deathLog = ""
    var exceptionLog = ""
    var rawWindow = ""
    var browserWindow = ""
    val tombstone = runCatching {
        // v1.0.92: সময়-সীমা logcat — v1.0.91-তে -t 5000 (লাইন-সীমা)
        // Chrome-এর verbose লগে মাত্র কয়েক সেকেন্ড ধরে; মৃত্যুর ৫১
        // সেকেন্ড পরের রিপোর্টে উইন্ডো পেরিয়ে গেছে, তাই "মৃত্যুর লগ"
        // একদম খালি ছিল। এখন রিপোর্টের ৩ মিনিট আগের সময় থেকে সব
        // লাইন নাও — যত লাইনই হোক, keyword ফিল্টার আউটপুট ছোট রাখবে।
        // Locale.US জরুরি — ডিফল্ট locale-এ সংখ্যা বাংলা হলে logcat
        // সময় পার্স করতে পারবে না। খালি এলে লাইন-সীমায় ফিরে যাও।
        val cal = java.util.Calendar.getInstance()
        cal.add(java.util.Calendar.MINUTE, -3)
        val since = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US).format(cal.time)
        val proc = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-t", since))
        var logOut = proc.inputStream.bufferedReader().readText()
        proc.waitFor()
        if (logOut.isBlank()) {
            val proc2 = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-t", "5000"))
            logOut = proc2.inputStream.bufferedReader().readText()
            proc2.waitFor()
        }
        // v1.0.91: মৃত্যুর লগ আরও চওড়া — v1.0.90-তে মৃত্যুর কোনো লাইন
        // আসেনি (VM exiting / has died / killed কিছুই না), অথচ ৫টি
        // child মরেছে। দুটি ফাঁক ধরা পড়েছে: (১) "Killing" (LMK/
        // ActivityManager-এর কিল) keyword-এ ছিল না — "killed" দিয়ে
        // "Killing" ধরা যায় না; (২) ব্রাউজারের নিজের চোখে মৃত্যুটা
        // ("Render process exited") ধরা হয়নি। তাই keyword বাড়ানো
        // হলো, উইন্ডো 3000→5000, লাইন 25→40।
        val deathKeys = listOf("VM exiting", "has died", "win death",
            "lowmemorykiller", "Force finishing", "stopService chromium",
            "onDestroy chromium", "ChildProcessService", "Aw, Snap",
            "fatal signal", "SIGSYS", "seccomp", "killed",
            "Render process", "exited with", "terminated", "crashed",
            "ChildProcessLauncher", "RenderProcessHost", "Killing",
            "low memory", "renderer process", "onServiceDisconnected",
            "child process died",
            "cr_LibraryLoader", "cr_ChildProcess", "cr_Mojo",
            "ChildProcessMain", "ContentMain", "FATAL:",
            "CHECK failed", "dlopen failed", "Failed to load native",
            "OnDisconnected", "setupConnection", "consumeRelroLibInfo",
            "SharedRelro", "ActivityManagerStub", "setPriority",
            "setProcessImportant", "Linker",
            "Mojo", "NodeChannel", "handshake", "BinderBox",
            "binderBox", "onConnectionError", "ConnectionError",
            "ERROR:", "mojo", "RendererMain", "RenderThread")
        // v1.0.96 রিপোর্ট-স্বাস্থ্য: "Creating new ChildProcessService"
        // লাইনটাই deathKeys-এ ("ChildProcessService") ধরা পড়ে —
        // v1.0.95-র রিপোর্টে ১৮টি একই লাইন মৃত্যুর লগ ভরে দিয়েছিল,
        // আসল খুনি দেখা যায়নি। এখন ওগুলো বাদ দিয়ে শুধু সংখ্যা দেখাও।
        val deathMatched = logOut.lines().filter { line ->
            deathKeys.any { line.contains(it, ignoreCase = true) }
        }
        val creatingCount = deathMatched.count { it.contains("Creating new ChildProcessService") }
        // v1.0.165: রিপোর্ট ছোট রাখতে মৃত্যুর লগ 40→20 লাইন।
        val deathLines = deathMatched.filterNot { it.contains("Creating new ChildProcessService") }.takeLast(20)
        val deathSummary = if (creatingCount > 0)
            listOf("ChildProcessService Newly created: ${creatingCount}  times - renderer being created again and again (churn); the real cause of death must be looked for in the lines above")
        else emptyList()
        deathLog = (deathSummary + deathLines).joinToString("\n")
        // v1.0.183: Guest exception log v3 — v2's broad keyword
        // filter filled its 120-line cap with other apps' warning
        // noise (Firebase/WorkManager spam from the Facebook
        // processes) and the Chrome crash's exception header line
        // was cut off (device report 2026-11-30 20:45). v3 pins the
        // crash itself: collect the pids whose lines mention the
        // Chromium linker / LinkerJni / cr_JniAndroid (the tombstone
        // and the exception reporter both print under the crashing
        // process's own pid), keep ALL of those pids' lines
        // unfiltered (cap 250), and pin any JniAndroid / Uncaught /
        // FATAL header lines at the very top so they cannot be cut.
        // Falls back to the v2 keyword filter when no crash pid is
        // found.
        exceptionLog = runCatching {
            val allLines = logOut.lines()
            val crashPids = allLines.filter { line ->
                line.contains("LinkerJni") || line.contains("libchromium_android_linker")
                    || line.contains("cr_JniAndroid")
            }.mapNotNull { line ->
                val parts = line.split(Regex("\\s+"))
                if (parts.size > 3) parts[2] else null
            }.toSet()
            val headerLines = allLines.filter { line ->
                line.contains("JniAndroid") || line.contains("Uncaught")
                    || line.contains("FATAL EXCEPTION")
            }.takeLast(30)
            val pidLines = if (crashPids.isEmpty()) emptyList() else allLines.filter { line ->
                val parts = line.split(Regex("\\s+"))
                parts.size > 3 && crashPids.contains(parts[2])
            }.takeLast(250)
            val body = if (pidLines.isNotEmpty()) pidLines else allLines.filter { line ->
                line.contains("cr_JniAndroid") || line.contains("JniAndroid")
                    || line.contains("cr_Linker") || line.contains("cr_LibraryLoader")
                    || line.contains("AndroidRuntime") || line.contains("chromium")
                    || line.contains("java.lang.") || line.contains("android.os.")
                    || line.contains("Exception") || line.contains("Caused by")
                    || line.contains("at org.chromium")
            }.takeLast(120)
            (listOf("crash pids: " + if (crashPids.isEmpty()) "none found" else crashPids.joinToString(",")) +
                headerLines + listOf("--- crash pid lines ---") + body).joinToString("\n")
        }.getOrDefault("")
        // v1.0.128: শেষ মৃত প্রসেসের কাঁচা লগ — keyword ফিল্টার
        // যা ধরতে পারে না (যেমন নেটিভ "chromium" ট্যাগের লাইন) তা
        // দেখতে, শেষ GONE pid-এর সব লাইন ফিল্টার ছাড়াই নাও।
        rawWindow = runCatching {
            val wText = watchTextSnap
            // v1.0.129: _exit ব্লক আছে এমন শেষ pid-কেই লক্ষ্য করো
            // (GONE pid অনেক সময় LOW_MEMORY-তে মরা প্রসেস হয়)।
            val xText = runCatching { java.io.File(ctx.cacheDir, "exit_trace.txt").readText() }.getOrDefault("")
            val exitPid = Regex("=== .*pid=(\\d+)").findAll(xText).lastOrNull()?.groupValues?.get(1)
            val gonePid = exitPid ?: Regex("GONE pid=(\\d+)").findAll(wText).lastOrNull()?.groupValues?.get(1)
            // v1.0.165: রিপোর্ট ছোট রাখতে কাঁচা লগ 40→20 লাইন।
            if (gonePid == null) "" else logOut.lines().filter { line ->
                val parts = line.split(Regex("\\s+"))
                parts.size > 3 && parts[2] == gonePid
            }.takeLast(20).joinToString("\n")
        }.getOrDefault("")
        // v1.0.139: ব্রাউজার প্রসেসের কাঁচা লগ — renderer মরার
        // মুহূর্তে ব্রাউজার কী বলেছে (RPH teardown? channel error?
        // কিছুই না?) — J.N.V মৃত্যুর কারণ নামার একমাত্র সূত্র।
        // ব্রাউজার pid: death-watch-এর শেষ browserPid; না থাকলে
        // /proc স্ক্যান (cmdline == "com.android.chrome")।
        browserWindow = runCatching {
            val wText = watchTextSnap
            val bPid = Regex("browserPid=(\\d+)").findAll(wText).lastOrNull()?.groupValues?.get(1)
                ?: runCatching {
                    java.io.File("/proc").listFiles()
                        ?.filter { it.name.all { c -> c.isDigit() } }
                        ?.firstOrNull { dir ->
                            val b = java.io.File(dir, "cmdline").readBytes()
                            val n = b.indexOf(0)
                            b.copyOf(if (n >= 0) n else b.size).toString(Charsets.UTF_8) == "com.android.chrome"
                        }?.name
                }.getOrNull()
            // v1.0.165: রিপোর্ট ছোট রাখতে ব্রাউজার লগ 30→20 লাইন।
            if (bPid == null) "" else logOut.lines().filter { line ->
                val parts = line.split(Regex("\\s+"))
                parts.size > 3 && parts[2] == bPid
            }.takeLast(20).joinToString("\n")
        }.getOrDefault("")
        val frameRe = Regex("#(\\d+) pc ([0-9a-f]+)")
        val offRe = Regex("\\(offset 0x[0-9a-f]+\\)")
        val allFrames = logOut.lines().filter { frameRe.containsMatchIn(it) }
        // সবচেয়ে সাম্প্রতিক টম্বস্টোনটাই নাও — আগের টম্বস্টোনের লেজ
        // (#96/#97) মিশে যাওয়া ঠেকাতে শেষ "#00 pc" লাইন থেকে শুরু করো।
        val lastZero = allFrames.indexOfLast { it.contains("#00 pc ") }
        val recent = if (lastZero >= 0) allFrames.subList(lastZero, allFrames.size) else allFrames
        val frames = recent.mapNotNull { line ->
            val m = frameRe.find(line) ?: return@mapNotNull null
            val lib = runCatching {
                val afterBang = line.substringAfterLast('!', "")
                if (afterBang.isNotEmpty()) afterBang.substringBefore(' ').substringBefore('(')
                else line.substringAfterLast('/').substringBefore(' ').substringBefore('(')
            }.getOrDefault("?")
            val off = offRe.find(line)?.value ?: ""
            "#${m.groupValues[1]} pc ${m.groupValues[2]} $lib $off".trim()
        }.takeLast(40)
        // BuildId: #00 ফ্রেমের লাইন থেকেই নাও (libchrome.so-র) — পুরো
        // logcat-এর শেষ BuildId লাইন অন্য লাইব্রেরির (যেমন libc.so-র) হয়।
        val buildId = recent.firstOrNull()
            ?.substringAfter("BuildId:", "")?.trim()?.substringBefore(")")?.take(40).orEmpty()
        // v1.0.136: SIGTRAP tombstone-এর Abort message লাইন — কোন CHECK
        // ফেল করেছে, সেটা নাম ধরে বলার একমাত্র সূত্র (সিম্বল ছাড়া)।
        // logcat-এ tombstone-এর "Abort message: '...'" লাইন থাকে।
        val abortMsg = logOut.lines().filter { it.contains("Abort message") }.lastOrNull()?.trim().orEmpty()
        if (frames.isEmpty() && abortMsg.isEmpty()) "" else (if (buildId.isEmpty()) "" else "BuildId: $buildId\n") + (if (abortMsg.isEmpty()) "" else "Abort: $abortMsg\n") + frames.joinToString("\n")
    }.getOrDefault("")
    sb.append("\n--- Tombstone frames (renderer tombstone) ---\n")
    sb.append(if (tombstone.isEmpty()) "No tombstone frames found\n" else tombstone + "\n")
    sb.append("\n--- Death log ---\n")
    sb.append(if (deathLog.isEmpty()) "No death log found\n" else deathLog + "\n")
    // v1.0.183: exceptionLog is computed inside the tombstone block
    // above, from the same logOut dump the death log uses (v3 —
    // crash-pid pinned; v2's keyword filter drowned in noise, and
    // v1.0.180's separate tag-filtered exec raced buffer rotation
    // and returned empty on device).
    sb.append("\n--- Guest exception log (v1.0.183) ---\n")
    sb.append(if (exceptionLog.isEmpty()) "No guest exception lines found\n" else exceptionLog + "\n")
    sb.append("\n--- Raw log of the last dead process ---\n")
    sb.append(if (rawWindow.isEmpty()) "No raw log\n" else rawWindow + "\n")
    sb.append("\n--- Browser process log ---\n")
    sb.append(if (browserWindow.isEmpty()) "Browser process log not found\n" else browserWindow + "\n")
    sb.append("\n--- Trace (tail) ---\n")
    sb.append(if (traceTail.isEmpty()) "No trace\n" else traceTail + "\n")
    // v1.0.153: কাটা পড়ার আসল কারণ ছিল এখানকার take(20000)
    // সীমা — রিপোর্ট ~২০ হাজার অক্ষর পেরোলেই PushTrace অংশের
    // মাঝখানে ("Pu"-তে) থেমে যেত (v1.0.152-এর ডিভাইস রিপোর্টে
    // প্রমাণিত)। এখন পুরো লেখাটাই ডায়ালগে যায়, আর একই লেখা
    // বাইরের ফোল্ডারে smart_report.txt হিসেবেও লেখা হয় —
    // ডায়ালগ/কপিতে কিছু কাটা পড়লেও ফাইলটা সবসময় পুরো থাকে।
    val fullReport = sb.toString()
    return fullReport
}
