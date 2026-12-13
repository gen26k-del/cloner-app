package com.example.cloner

import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.core.env.BEnvironment
import top.niunaijun.blackbox.utils.NativeUtils
import java.io.File

/**
 * BlackBox ইঞ্জিনকে CloneEngine ইন্টারফেসের সাথে যুক্ত করার অ্যাডাপ্টার।
 * API যাচাই করা হয়েছে ALEX5402/NewBlackbox ফর্কের BlackBoxCore.java থেকে।
 *
 * ইনস্টল পদ্ধতি: ইঞ্জিনের installPackageAsUser(String) — এটাই
 * পরীক্ষিতভাবে কাজ করে। split APK-এর native lib (.so) গুলো
 * ইঞ্জিনের নিজের NativeUtils দিয়ে lib ডিরেক্টরিতে কপি করা হয়
 * (ইঞ্জিন STORAGE-ইনস্টলে নিজেই এটা করে; SYSTEM-ইনস্টলে বাদ পড়ে)।
 */
class BlackBoxCloneEngine : CloneEngine {

    override val name: String = "BlackBox"

    /** এক অ্যাপের সর্বোচ্চ ক্লোন সংখ্যা (userId 0..MAX) */
    private val maxUserId: Int = 9

    private fun core(): BlackBoxCore = BlackBoxCore.get()

    override fun isReady(): Boolean = try {
        core() != null
    } catch (_: Exception) {
        false
    }

    /**
     * সিস্টেমে ইনস্টল থাকা অ্যাপ ক্লোন করে।
     * userId আলাদা হলে একই অ্যাপের আরেকটা কপি (আলাদা ডেটা) হয়।
     * ইনস্টলের পর split/base APK থেকে native lib কপি করা হয় (best-effort)।
     */
    override fun installClone(packageName: String, userId: Int): Result<Unit> = runCatching {
        ensureMicroGForSlot(packageName, userId)
        val result = core().installPackageAsUser(packageName, userId)
        if (!result.success) {
            throw IllegalStateException(result.msg ?: "Install failed")
        }
        copyNativeLibs(packageName)
        // যাচাই: লঞ্চ intent রেজোলভ হয় কিনা (Chrome-এর ক্ষেত্রে SYSTEM
        // ইনস্টলে হয় না)। না হলে STORAGE পদ্ধতিতে আবার ইনস্টল চেষ্টা করো —
        // ব্যর্থ হলে SYSTEM ক্লোনটাই থাকে, কিছু হারায় না।
        if (!isLaunchable(packageName, userId)) {
            try {
                val ctx = BlackBoxCore.getContext()
                val appInfo = ctx.packageManager.getApplicationInfo(packageName, 0)
                val r2 = core().installPackageAsUser(File(appInfo.sourceDir), userId)
                if (r2.success) copyNativeLibs(packageName)
            } catch (_: Exception) { }
        }
        Unit
    }

    /** লঞ্চ intent রেজোলভ হয় কিনা (ক্লোন চালুযোগ্য কিনা) */
    private fun isLaunchable(packageName: String, userId: Int): Boolean = try {
        BlackBoxCore.getBPackageManager()
            .getLaunchIntentForPackage(packageName, userId) != null
    } catch (_: Exception) {
        false
    }

    /**
     * base + সব split APK থেকে native lib (.so ফাইল) ইঞ্জিনের
     * অ্যাপ-lib ডিরেক্টরিতে কপি করে। ব্যর্থ হলে চুপচাপ এড়িয়ে যায় —
     * ইনস্টল ইতিমধ্যে সফল হয়েছে।
     */
    private fun copyNativeLibs(packageName: String) {
        try {
            val ctx = BlackBoxCore.getContext()
            val appInfo = ctx.packageManager.getApplicationInfo(packageName, 0)
            val libDir = BEnvironment.getAppLibDir(packageName)
            val apks = listOf(appInfo.sourceDir) + appInfo.splitSourceDirs.orEmpty()
            for (apkPath in apks) {
                try {
                    NativeUtils.copyNativeLib(File(apkPath), libDir)
                } catch (_: Exception) { }
            }
        } catch (_: Exception) { }
    }

    /** ডাউনলোড করা APK ফাইল থেকে ভার্চুয়াল অ্যাপ ইনস্টল করে */
    fun installApk(apkFile: File, userId: Int = 0): Result<Unit> = runCatching {
        require(apkFile.exists()) { "APK file not found: ${apkFile.path}" }
        val result = core().installPackageAsUser(apkFile, userId)
        if (!result.success) {
            throw IllegalStateException(result.msg ?: "Install failed")
        }
        Unit
    }

    // Lab 1.0.192/193: per-slot microG. 192 silently returned when
    // the microG file had not been downloaded yet (fresh install),
    // so guests launched GMS-less and nagged. 193: installClone
    // kicks the automatic download; launchClone is GATED by
    // LabMicroG.launchGate until microG is in the slot.
    private fun ensureMicroGForSlot(packageName: String, userId: Int) {
        try {
            val ctx = BlackBoxCore.getContext()
            if (!LabMicroG.isLab(ctx)) return
            if (packageName == LabMicroG.PKG) return
            LabMicroG.startBootstrap(ctx)
            if (LabMicroG.isInSlot(userId)) return
            // Install now only if the verified file is already here;
            // never block clone install on a 104 MB download.
            runCatching {
                val apk = File(ctx.cacheDir, "microg.apk")
                if (apk.exists() && apk.length() == 108520063L) {
                    LabMicroG.ensureInSlot(ctx, userId)
                }
            }
        } catch (_: Exception) { }
    }

    override fun launchClone(packageName: String, userId: Int): Result<Unit> = runCatching {
        // Lab 1.0.193 launch gate: no GMS-less guest launches.
        LabMicroG.launchGate(BlackBoxCore.getContext(), packageName, userId)
            ?.let {
                LabMicroG.traceLaunch(BlackBoxCore.getContext(),
                    "GATE $packageName slot$userId: $it")
                throw IllegalStateException(it)
            }
        LabMicroG.traceLaunch(BlackBoxCore.getContext(),
            "LAUNCH $packageName slot$userId microG=${LabMicroG.isInSlot(userId)}")
        if (!isCloneInstalled(packageName, userId)) {
            throw IllegalStateException("Clone is not installed - clone it first")
        }
        // v1.0.58-এ লঞ্চের আগে stopPackage (SIGKILL) যোগ করা হয়েছিল
        // আটকে-থাকা প্রসেস reuse ঠেকাতে। কিন্তু relaunch ক্র্যাশ v1.0.58/
        // 59/60 তিনটাতেই রয়ে গেছে — stopPackage সেটা ঠিক করেনি। উল্টো
        // প্রতিবার লঞ্চে Chrome-কে মাঝ-লেখায় SIGKILL করলে প্রোফাইল
        // (Preferences/Singleton) নষ্ট হওয়ার ঝুঁকি থাকে — "একবার চলে,
        // আবার ঢুকলে ক্র্যাশ, তারপর আর চালুই হয় না" এই প্যাটার্নের সাথে
        // মেলে। তাছাড়া killPackageAsUser এমনিতেই mProcessMap থেকে
        // রেকর্ড সরিয়ে দেয়, আর মরা binder reuse v1.0.57-র isBinderAlive
        // যাচাই ঠেকায়। তাই আর SIGKILL নয় — আগের সেশন বেঁচে থাকলে
        // সেটাই resume হবে, মরে গেলে নতুন প্রসেস শুরু হবে।
        val pm = BlackBoxCore.getBPackageManager()
        val intent = try {
            pm.getLaunchIntentForPackage(packageName, userId)
        } catch (_: Exception) {
            null
        }
        if (intent != null) {
            val ok = core().launchApk(packageName, userId)
            LabMicroG.traceLaunch(BlackBoxCore.getContext(),
                "launchApk $packageName slot$userId -> $ok")
            if (!ok) throw IllegalStateException(
                "intent exists (${intent.component?.className}) but launchApk false"
            )
            return@runCatching Unit
        }
        // ফলব্যাক: লঞ্চ intent না মিললে (Chrome-এর ক্ষেত্রে) প্যাকেজের
        // অ্যাক্টিভিটি তালিকা থেকে সরাসরি মূল অ্যাক্টিভিটি চালু করো।
        // enabled ফিল্টার দেওয়া হয়নি — disabled Main-ও চেষ্টা করতে হবে।
        val pkgInfo = try {
            pm.getPackageInfo(
                packageName,
                android.content.pm.PackageManager.GET_ACTIVITIES,
                userId
            )
        } catch (_: Exception) {
            null
        }
        val allActs = pkgInfo?.activities?.toList() ?: emptyList()
        val exported = allActs.filter { it.exported }
        // অগ্রাধিকার: (১) exported + নিজের প্যাকেজের লঞ্চার-ধাঁচের,
        // (২) সব (non-exported সহ) + নিজের প্যাকেজের, (৩) exported যেকোনো,
        // (৪) সব যেকোনো। Brave-এ ChromeTabbedActivity exported=false
        // হতে পারে বলে শুধু exported দেখলে AppDetailsActivity-ই মেলে।
        // প্রথমে সব পুলে লঞ্চার-ধাঁচের নাম খুঁজো — এক পুলে বিলিং/
        // সিস্টেম অ্যাক্টিভিটি থাকলেই অন্য পুল খোঁজা বন্ধ করো না।
        val ownExp = exported.filter { !it.name.startsWith("android.") }
        val ownAll = allActs.filter { !it.name.startsWith("android.") }
        fun pickLike(list: List<android.content.pm.ActivityInfo>) =
            list.firstOrNull { it.name.endsWith(".Main") }
                ?: list.firstOrNull {
                    // Shortcut অ্যাক্টিভিটি (LauncherShortcutActivity) বাদ — ওটা মূল
                    // অ্যাক্টিভিটি নয়, শর্টকাট ধরার হ্যান্ডলার।
                    !it.name.contains("Shortcut") && (
                        it.name.contains("Main") || it.name.contains("Launcher") ||
                        it.name.contains("Splash") || it.name.contains("Tabbed") ||
                        it.name.contains("Home")
                    )
                }
        val target = pickLike(ownExp) ?: pickLike(ownAll) ?: pickLike(exported) ?: pickLike(allActs)
            ?: ownExp.firstOrNull() ?: ownAll.firstOrNull()
            ?: exported.firstOrNull() ?: allActs.firstOrNull()
            ?: throw IllegalStateException("No activity found (intent null)")
        val clsName = if (target.name.startsWith(".")) packageName + target.name else target.name
        // চূড়ান্ত ডায়াগনস্টিক: এই কম্পোনেন্ট রেজোলভারে আছে কিনা
        val comp = android.content.ComponentName(packageName, clsName)
        val ai = try {
            pm.getActivityInfo(comp, 0, userId)
        } catch (_: Exception) {
            null
        }
        if (ai == null) {
            throw IllegalStateException("Not in component resolver: $clsName")
        }
        val explicit = android.content.Intent(android.content.Intent.ACTION_MAIN).apply {
            addCategory(android.content.Intent.CATEGORY_LAUNCHER)
            setClassName(packageName, clsName)
            flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK
        }
        core().startActivity(explicit, userId)
        Unit
    }

    /** sandbox থেকে ক্লোন মুছে ফেলে */
    override fun uninstallClone(packageName: String, userId: Int): Result<Unit> = runCatching {
        core().uninstallPackageAsUser(packageName, userId)
        Unit
    }

    override fun listClones(): List<CloneId> = try {
        val out = mutableListOf<CloneId>()
        for (uid in 0..maxUserId) {
            try {
                core().getInstalledApplications(0, uid)
                    .filter { !isGmsSystemPackage(it.packageName) }
                    .mapTo(out) { CloneId(it.packageName, uid) }
            } catch (_: Exception) { }
        }
        out
    } catch (_: Exception) {
        emptyList()
    }

    override fun nextUserId(packageName: String): Int {
        for (uid in 0..maxUserId) {
            if (!isCloneInstalled(packageName, uid)) return uid
        }
        return -1
    }

    fun isCloneInstalled(packageName: String, userId: Int = 0): Boolean = try {
        core().isInstalled(packageName, userId)
    } catch (_: Exception) {
        false
    }
}
