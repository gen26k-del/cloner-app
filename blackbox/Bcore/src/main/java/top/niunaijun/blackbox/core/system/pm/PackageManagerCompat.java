package top.niunaijun.blackbox.core.system.pm;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.ConfigurationInfo;
import android.content.pm.FeatureInfo;
import android.content.pm.InstrumentationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PackageParser;
import android.content.pm.PermissionInfo;
import android.content.pm.ProviderInfo;
import android.content.pm.ServiceInfo;
import android.content.res.AssetManager;
import android.content.res.Resources;
import android.os.Build;

import java.util.HashSet;
import java.util.Set;

import black.android.content.pm.BRApplicationInfoL;
import black.android.content.pm.BRApplicationInfoN;
import black.android.content.pm.BRPackageParserSigningDetails;
import black.android.content.pm.BRSigningInfo;
import black.android.content.res.BRAssetManager;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.GmsCore;
import top.niunaijun.blackbox.core.env.AppSystemEnv;
import top.niunaijun.blackbox.core.env.BEnvironment;
import top.niunaijun.blackbox.entity.pm.InstallOption;
import top.niunaijun.blackbox.utils.ArrayUtils;
import top.niunaijun.blackbox.utils.FileUtils;
import top.niunaijun.blackbox.utils.compat.BuildCompat;


@SuppressLint({"SdCardPath", "NewApi"})
public class PackageManagerCompat {

    public static PackageInfo generatePackageInfo(BPackageSettings ps, int flags, BPackageUserState state, int userId) {
        if (ps == null) {
            return null;
        }
        BPackage p = ps.pkg;
        if (p != null) {
            PackageInfo packageInfo = null;
            try {
                packageInfo = generatePackageInfo(p, flags, 0, 0, state, userId);
            } catch (Throwable ignored) {
            }
            return packageInfo;
        }
        return null;
    }

    public static PackageInfo generatePackageInfo(BPackage p, int flags, long firstInstallTime, long lastUpdateTime, BPackageUserState state, int userId) {
        if (!checkUseInstalledOrHidden(flags, state, p.applicationInfo)) {
            return null;
        }

        PackageInfo pi = new PackageInfo();
        pi.packageName = p.packageName;
        pi.versionCode = p.mVersionCode;
        // Lab 1.0.196: longVersionCode was never set, so every guest
        // saw getLongVersionCode()==0. Modern GoogleApiAvailability /
        // play-services-base version checks read the long code and
        // judged in-space GMS (microG 252432036) as version 0 =
        // unsupported/too old, regardless of signature presentation.
        if (BuildCompat.isPie()) {
            // PackageInfo.longVersionCode is not a public SDK field, so
            // set it reflectively: setLongVersionCode(long) first, then
            // the hidden field as fallback. pi.versionCode above stays
            // set for pre-Pie / legacy readers either way.
            long longVersionCode = p.mVersionCode & 0xffffffffL;
            try {
                PackageInfo.class.getMethod("setLongVersionCode", long.class)
                        .invoke(pi, longVersionCode);
            } catch (Throwable methodFailed) {
                try {
                    java.lang.reflect.Field field =
                            PackageInfo.class.getDeclaredField("longVersionCode");
                    field.setAccessible(true);
                    field.setLong(pi, longVersionCode);
                } catch (Throwable ignored) {
                }
            }
        }
        pi.versionName = p.mVersionName;
        pi.sharedUserId = p.mSharedUserId;
        pi.sharedUserLabel = p.mSharedUserLabel;
        pi.applicationInfo = generateApplicationInfo(p, flags, state, userId);

        // PackageInfo-লেভেল split ফিল্ডও null থাকে (new PackageInfo-তে ডিফল্ট null) —
        // Lite অ্যাপ getPackageInfo().splitNames পড়তে গিয়ে NPE দেয়।
        // ApplicationInfo-র ফিক্স (v1.0.38) যথেষ্ট ছিল না। খালি অ্যারে দিলে ক্র্যাশ এড়ানো যায়।
        // (PackageInfo-তে splitSourceDirs ফিল্ড নেই — সেটা শুধু ApplicationInfo-তে।)
        if (pi.splitNames == null) {
            pi.splitNames = new String[0];
        }

        pi.firstInstallTime = firstInstallTime;
        pi.lastUpdateTime = lastUpdateTime;
        if (!p.requestedPermissions.isEmpty()) {
            String[] requestedPermissions = new String[p.requestedPermissions.size()];
            p.requestedPermissions.toArray(requestedPermissions);
            pi.requestedPermissions = requestedPermissions;
        }

        if ((flags & PackageManager.GET_GIDS) != 0) {
            pi.gids = new int[]{};
        }
        if ((flags & PackageManager.GET_CONFIGURATIONS) != 0) {
            int N = p.configPreferences != null ? p.configPreferences.size() : 0;
            if (N > 0) {
                pi.configPreferences = new ConfigurationInfo[N];
                p.configPreferences.toArray(pi.configPreferences);
            }
            N = p.reqFeatures != null ? p.reqFeatures.size() : 0;
            if (N > 0) {
                pi.reqFeatures = new FeatureInfo[N];
                p.reqFeatures.toArray(pi.reqFeatures);
            }
        }
        if ((flags & PackageManager.GET_ACTIVITIES) != 0) {
            pi.activities = null;
            final int N = p.activities.size();
            if (N > 0) {
                int num = 0;
                final ActivityInfo[] res = new ActivityInfo[N];
                for (int i = 0; i < N; i++) {
                    final BPackage.Activity a = p.activities.get(i);
                    res[num++] = generateActivityInfo(a, flags, state, userId);
                }
                pi.activities = ArrayUtils.trimToSize(res, num);
            }
        }
        if ((flags & PackageManager.GET_RECEIVERS) != 0) {
            pi.receivers = null;
            final int N = p.receivers.size();
            if (N > 0) {
                int num = 0;
                final ActivityInfo[] res = new ActivityInfo[N];
                for (int i = 0; i < N; i++) {
                    final BPackage.Activity a = p.receivers.get(i);
                    res[num++] = generateActivityInfo(a, flags, state, userId);
                }
                pi.receivers = ArrayUtils.trimToSize(res, num);
            }
        }
        if ((flags & PackageManager.GET_SERVICES) != 0) {
            pi.services = null;
            final int N = p.services.size();
            if (N > 0) {
                int num = 0;
                final ServiceInfo[] res = new ServiceInfo[N];
                for (int i = 0; i < N; i++) {
                    final BPackage.Service s = p.services.get(i);
                    
                    ServiceInfo serviceInfo = generateServiceInfo(s, flags, state, userId);
                    if(serviceInfo == null) continue;
                    if ((flags & PackageManager.GET_META_DATA) != 0) {
                        if(serviceInfo.metaData != null){
                            res[num++] = serviceInfo;
                        }
                    }else{
                        res[num++] = serviceInfo;
                    }
                }
                pi.services = ArrayUtils.trimToSize(res, num);
            }
        }
        if ((flags & PackageManager.GET_PROVIDERS) != 0) {
            pi.providers = null;
            final int N = p.providers.size();
            if (N > 0) {
                int num = 0;
                final ProviderInfo[] res = new ProviderInfo[N];
                for (int i = 0; i < N; i++) {
                    final BPackage.Provider pr = p.providers.get(i);
                    ProviderInfo providerInfo = generateProviderInfo(pr, flags, state, userId);
                    if (providerInfo != null) {
                        res[num++] = providerInfo;
                    }
                }
                pi.providers = ArrayUtils.trimToSize(res, num);
            }
        }
        if ((flags & PackageManager.GET_INSTRUMENTATION) != 0) {
            pi.instrumentation = null;
            int N = p.instrumentation.size();
            if (N > 0) {
                pi.instrumentation = new InstrumentationInfo[N];
                for (int i = 0; i < N; i++) {
                    pi.instrumentation[i] = generateInstrumentationInfo(
                            p.instrumentation.get(i), flags);
                }
            }
        }
        if ((flags & PackageManager.GET_PERMISSIONS) != 0) {
            pi.permissions = null;
            int N = p.permissions.size();
            if (N > 0) {
                pi.permissions = new PermissionInfo[N];
                for (int i = 0; i < N; i++) {
                    pi.permissions[i] = generatePermissionInfo(p.permissions.get(i), flags);
                }
            }
            pi.requestedPermissions = null;
            N = p.requestedPermissions.size();
            if (N > 0) {
                pi.requestedPermissions = new String[N];
                pi.requestedPermissionsFlags = new int[N];
                for (int i = 0; i < N; i++) {
                    final String perm = p.requestedPermissions.get(i);
                    pi.requestedPermissions[i] = perm;
                    




                }
            }
        }
        // Targeted signature presentation (Lab 1.0.195): real APK signing
        // data for every package; ONLY the pinned in-space microG build
        // is presented with Google's GMS certificate. The old behaviour
        // (host PM signatures for any package also present on the host)
        // is removed: no host-signing fallback for arbitrary packages.
        // See SignaturePresentation.
        android.content.pm.Signature[] presented =
                SignaturePresentation.presentedSignatures(p);
        if ((flags & PackageManager.GET_SIGNATURES) != 0) {
            pi.signatures = presented;
        }
        if (BuildCompat.isPie()) {
            if ((flags & PackageManager.GET_SIGNING_CERTIFICATES) != 0) {
                PackageParser.SigningDetails signingDetails = PackageParser.SigningDetails.UNKNOWN;
                BRPackageParserSigningDetails.get(signingDetails)._set_signatures(presented);
                pi.signingInfo = BRSigningInfo.get()._new(signingDetails);
            }
        }
        // সব অ্যারে ফিল্ড null না রেখে খালি অ্যারে দাও — Lite অ্যাপসহ অনেক অ্যাপ
        // getPackageInfo().activities/services/receivers/providers/
        // requestedPermissions .length পড়তে গিয়ে NPE দেয়। ফ্ল্যাগ না দিলে বা
        // উপাদান না থাকলে এগুলো null-ই থাকত (v1.0.38/39-এর split ফিক্স যথেষ্ট ছিল না)।
        if (pi.activities == null) {
            pi.activities = new ActivityInfo[0];
        }
        if (pi.services == null) {
            pi.services = new ServiceInfo[0];
        }
        if (pi.receivers == null) {
            pi.receivers = new ActivityInfo[0];
        }
        if (pi.providers == null) {
            pi.providers = new ProviderInfo[0];
        }
        if (pi.requestedPermissions == null) {
            pi.requestedPermissions = new String[0];
        }
        if (pi.instrumentation == null) {
            pi.instrumentation = new InstrumentationInfo[0];
        }
        if (pi.permissions == null) {
            pi.permissions = new PermissionInfo[0];
        }
        return pi;
    }

    public static ActivityInfo generateActivityInfo(BPackage.Activity a, int flags, BPackageUserState state, int userId) {
        if (!checkUseInstalledOrHidden(flags, state, a.info.applicationInfo)) {
            return null;
        }
        
        ActivityInfo ai = new ActivityInfo(a.info);
        ai.metaData = a.metaData;
        ai.processName = BPackageManagerService.fixProcessName(ai.packageName, ai.processName);
        ai.applicationInfo = generateApplicationInfo(a.owner, flags, state, userId);
        return ai;
    }

    public static ServiceInfo generateServiceInfo(BPackage.Service s, int flags, BPackageUserState state, int userId) {
        if (!checkUseInstalledOrHidden(flags, state, s.info.applicationInfo)) {
            return null;
        }
        
        ServiceInfo si = new ServiceInfo(s.info);
        si.metaData = s.metaData;
        si.processName = BPackageManagerService.fixProcessName(si.packageName, si.processName);
        si.applicationInfo = generateApplicationInfo(s.owner, flags, state, userId);
        return si;
    }

    public static ProviderInfo generateProviderInfo(BPackage.Provider p, int flags, BPackageUserState state, int userId) {
        if (!checkUseInstalledOrHidden(flags, state, p.info.applicationInfo)) {
            return null;
        }
        
        ProviderInfo pi = new ProviderInfo(p.info);
        if (pi.authority == null)
            return null;
        pi.metaData = p.metaData;
        pi.processName = BPackageManagerService.fixProcessName(pi.packageName, pi.processName);
        if ((flags & PackageManager.GET_URI_PERMISSION_PATTERNS) == 0) {
            pi.uriPermissionPatterns = null;
        }
        pi.applicationInfo = generateApplicationInfo(p.owner, flags, state, userId);
        return pi;
    }

    public static PermissionInfo generatePermissionInfo(
            BPackage.Permission p, int flags) {
        if (p == null) return null;
        if ((flags & PackageManager.GET_META_DATA) == 0) {
            return p.info;
        }
        PermissionInfo pi = new PermissionInfo(p.info);
        pi.metaData = p.metaData;
        return pi;
    }

    public static InstrumentationInfo generateInstrumentationInfo(
            BPackage.Instrumentation i, int flags) {
        if (i == null) return null;
        if ((flags & PackageManager.GET_META_DATA) == 0) {
            return i.info;
        }
        InstrumentationInfo ii = new InstrumentationInfo(i.info);
        ii.metaData = i.metaData;
        return ii;
    }

    public static ApplicationInfo generateApplicationInfo(BPackage p, int flags, BPackageUserState state, int userId) {
        if (!checkUseInstalledOrHidden(flags, state, p.applicationInfo)) {
            return null;
        }
        ApplicationInfo baseApplication;
        try {
            baseApplication = BlackBoxCore.getPackageManager().getApplicationInfo(BlackBoxCore.getHostPkg(), flags);
        } catch (Exception e) {
            return null;
        }
        String sourceDir = p.baseCodePath;
        if (p.applicationInfo == null) {
            p.applicationInfo = BlackBoxCore.getPackageManager()
                    .getPackageArchiveInfo(sourceDir, 0).applicationInfo;
        }
        ApplicationInfo ai = new ApplicationInfo(p.applicationInfo);
        if ((flags & PackageManager.GET_META_DATA) != 0) {
            ai.metaData = p.mAppMetaData;
        }
        ai.dataDir = BEnvironment.getDataDir(ai.packageName, userId).getAbsolutePath();
        // Chrome/Brave সিস্টেম অ্যাপ হলেও nativeLibraryDir ভার্চুয়াল lib dir-এ
        // পয়েন্ট করো — আসল Chrome lib dir-এ standalone libchrome.so নেই
        // (লাইব্রেরি APK-র ভেতরে), আর v1.0.76-এ সিস্টেম linker
        // System.loadLibrary("chrome") দিয়ে লোড করলে এখান থেকেই খুঁজবে।
        // অন্য সিস্টেম অ্যাপের জন্য আগের আচরণই থাকবে।
        boolean isChromiumPkg = ai.packageName != null
                && (ai.packageName.contains("chrome") || ai.packageName.contains("brave"));
        // v1.0.137: GMS প্যাকেজের nativeLibraryDir-ও ভার্চুয়াল lib dir-এ
        // পয়েন্ট করো — GMS installBySystem() দিয়ে হয় বলে আগের শর্তে redirect
        // হতো না, আর installGms native lib কপিও করতো না; ফলে GMS সার্ভিস
        // native কোড লোড করতে না পেরে চালু হতো না (Discover "Play services
        // isn't supported", Gemini gateway চুপচাপ থামে)।
        boolean isGmsPkg = ai.packageName != null
                && (ai.packageName.equals(GmsCore.GMS_PKG)
                || ai.packageName.equals(GmsCore.GSF_PKG)
                || ai.packageName.equals(GmsCore.VENDING_PKG));
        if (!p.installOption.isFlag(InstallOption.FLAG_SYSTEM) || isChromiumPkg || isGmsPkg) {
            ai.nativeLibraryDir = BEnvironment.getAppLibDir(ai.packageName).getAbsolutePath();
        }
        ai.processName = BPackageManagerService.fixProcessName(p.packageName, ai.packageName);
        ai.publicSourceDir = sourceDir;
        ai.sourceDir = sourceDir;
        ai.uid = p.mExtras.appId;

        // Split APK তথ্য না থাকলে Lite অ্যাপ (Instagram Lite / Facebook Lite) স্টার্টআপে
        // split-কনটেন্ট গণনা (AssetManager.list) করতে গিয়ে null অ্যারেতে NPE দেয়।
        // বেস APK পার্স করলে split ফিল্ডগুলো null থাকে। হোস্ট PM থেকে আসল split
        // তথ্য নাও (আসল split APK ফাইল ফোনে আছে, পড়া যায়) — না পেলে খালি অ্যারে।
        ApplicationInfo realAi = null;
        try {
            realAi = BlackBoxCore.getPackageManager().getApplicationInfo(p.packageName, 0);
        } catch (Throwable ignored) { }
        if (ai.splitSourceDirs == null || ai.splitSourceDirs.length == 0) {
            ai.splitSourceDirs = (realAi != null && realAi.splitSourceDirs != null)
                    ? realAi.splitSourceDirs : new String[0];
        }
        if (ai.splitPublicSourceDirs == null || ai.splitPublicSourceDirs.length == 0) {
            ai.splitPublicSourceDirs = (realAi != null && realAi.splitPublicSourceDirs != null)
                    ? realAi.splitPublicSourceDirs : new String[0];
        }
        if (ai.splitNames == null || ai.splitNames.length == 0) {
            ai.splitNames = (realAi != null && realAi.splitNames != null)
                    ? realAi.splitNames : new String[0];
        }
        if (ai.sharedLibraryFiles == null) {
            ai.sharedLibraryFiles = new String[0];
        }


        if (BuildCompat.isL()) {
            BRApplicationInfoL.get(ai)._set_primaryCpuAbi(Build.CPU_ABI);
            BRApplicationInfoL.get(ai)._set_scanPublicSourceDir(BRApplicationInfoL.get(baseApplication).scanPublicSourceDir());
            BRApplicationInfoL.get(ai)._set_scanSourceDir(BRApplicationInfoL.get(baseApplication).scanSourceDir());
        }
        if (BuildCompat.isN()) {
            ai.deviceProtectedDataDir = BEnvironment.getDeDataDir(p.packageName, userId).getAbsolutePath();

            if (BRApplicationInfoN.get(ai)._check_deviceEncryptedDataDir() != null) {
                BRApplicationInfoN.get(ai)._set_deviceEncryptedDataDir(ai.deviceProtectedDataDir);
            }
            if (BRApplicationInfoN.get(ai)._check_credentialEncryptedDataDir() != null) {
                BRApplicationInfoN.get(ai)._set_credentialEncryptedDataDir(ai.dataDir);
            }
            if (BRApplicationInfoN.get(ai)._check_deviceProtectedDataDir() != null) {
                BRApplicationInfoN.get(ai)._set_deviceProtectedDataDir(ai.deviceProtectedDataDir);
            }
            if (BRApplicationInfoN.get(ai)._check_credentialProtectedDataDir() != null) {
                BRApplicationInfoN.get(ai)._set_credentialProtectedDataDir(ai.dataDir);
            }
        }
        // v1.0.188: for Chromium guests, capture the REAL shared-library list
        // before fixJar() replaces sharedLibraryFiles below. Chrome's Java
        // JNI registration (the build-generated class J.N, read reflectively
        // by org.jni_zero.JniZero.crashIfMultiplexingMisaligned) and
        // libchrome.so are a matched pair delivered through the shared
        // library APK (on this device the Trichrome library APK — the real
        // Chrome lib dir holds no standalone libchrome.so, see the
        // nativeLibraryDir note above). fixJar() drops that APK from the
        // guest's ApplicationInfo, so the guest classloader pairs an
        // unmatched J.N with libchrome.so and Chrome aborts inside
        // LinkerJni.nativeLoadLibrary with "JNI Zero multiplexing hashes do
        // not align" (the Java exception finally named by the v1.0.183
        // capture; deterministic on every Chrome bind since). Prefer the
        // live host-PM list (the same source the split fields above are
        // restored from); fall back to the list the package carries.
        String[] chromiumSharedLibs188 = null;
        if (isChromiumPkg) {
            if (realAi != null && realAi.sharedLibraryFiles != null
                    && realAi.sharedLibraryFiles.length > 0) {
                chromiumSharedLibs188 = realAi.sharedLibraryFiles;
            } else if (ai.sharedLibraryFiles != null && ai.sharedLibraryFiles.length > 0) {
                chromiumSharedLibs188 = ai.sharedLibraryFiles;
            }
        }
        fixJar(ai);
        if (isChromiumPkg && chromiumSharedLibs188 != null) {
            // Restore the real shared libraries (real order first), keeping
            // the entry fixJar() added. Non-Chromium guests are unchanged.
            java.util.LinkedHashSet<String> merged188 = new java.util.LinkedHashSet<>();
            for (String s : chromiumSharedLibs188) {
                if (s != null) merged188.add(s);
            }
            if (ai.sharedLibraryFiles != null) {
                for (String s : ai.sharedLibraryFiles) {
                    if (s != null) merged188.add(s);
                }
            }
            ai.sharedLibraryFiles = merged188.toArray(new String[0]);
            try {
                BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(),
                        "ChromeLibs188: pkg=" + ai.packageName
                                + " sharedLibs=" + ai.sharedLibraryFiles.length
                                + " first=" + ai.sharedLibraryFiles[0]);
            } catch (Throwable ignored) {
            }
        }
        return ai;
    }

    private static boolean checkUseInstalledOrHidden(int flags, BPackageUserState state,
                                                     ApplicationInfo appInfo) {
        if (AppSystemEnv.isBlackPackage(appInfo.packageName))
            return false;
        
        if (!state.installed || state.hidden) {
            return false;
        }
        return true;
    }

    private static void fixJar(ApplicationInfo info) {
        String APACHE_LEGACY_JAR = "/system/framework/org.apache.http.legacy.boot.jar";
        String APACHE_LEGACY_JAR_Q = "/system/framework/org.apache.http.legacy.jar";
        Set<String> sharedLibraryFileList = new HashSet<>();
        if (BuildCompat.isQ()) {
            if (!FileUtils.isExist(APACHE_LEGACY_JAR_Q)) {
                sharedLibraryFileList.add(APACHE_LEGACY_JAR);
            } else {
                sharedLibraryFileList.add(APACHE_LEGACY_JAR_Q);
            }
        } else {
            sharedLibraryFileList.add(APACHE_LEGACY_JAR);
        }





        info.sharedLibraryFiles = sharedLibraryFileList.toArray(new String[]{});
    }

    public static Resources getResources(Context context, ApplicationInfo appInfo) {
        BPackageSettings ps = BPackageManagerService.get().getBPackageSetting(appInfo.packageName);
        if (ps != null) {
            AssetManager assets = BRAssetManager.get()._new();
            BRAssetManager.get(assets).addAssetPath(ps.pkg.baseCodePath);
            Resources hostRes = context.getResources();
            return new Resources(assets, hostRes.getDisplayMetrics(), hostRes.getConfiguration());
        }
        return null;
    }
}
