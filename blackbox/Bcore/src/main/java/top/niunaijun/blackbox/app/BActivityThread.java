package top.niunaijun.blackbox.app;

import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.app.Service;
import android.app.job.JobService;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentProvider;
import android.content.ContentProviderClient;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.ServiceInfo;
import android.content.res.Resources;
import android.os.Binder;
import android.os.Build;
import android.os.ConditionVariable;
import android.os.Handler;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Looper;
import android.os.RemoteException;
import android.os.StrictMode;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;
import android.webkit.WebView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.Security;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import black.android.app.ActivityThreadAppBindDataContext;
import black.android.app.BRActivity;
import black.android.app.BRActivityManagerNative;
import black.android.app.BRActivityThread;
import black.android.app.BRActivityThreadActivityClientRecord;
import black.android.app.BRActivityThreadAppBindData;
import black.android.app.BRActivityThreadNMR1;
import black.android.app.BRActivityThreadQ;
import black.android.app.BRContextImpl;
import black.android.app.BRLoadedApk;
import black.android.app.BRService;
import black.android.app.LoadedApk;
import black.android.content.BRBroadcastReceiver;
import black.android.content.BRContentProviderClient;
import black.android.graphics.BRCompatibility;
import black.android.security.net.config.BRNetworkSecurityConfigProvider;
import black.com.android.internal.content.BRReferrerIntent;
import black.dalvik.system.BRVMRuntime;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.configuration.AppLifecycleCallback;
import top.niunaijun.blackbox.app.dispatcher.AppServiceDispatcher;
import top.niunaijun.blackbox.core.CrashHandler;
import top.niunaijun.blackbox.core.IBActivityThread;
import top.niunaijun.blackbox.core.IOCore;
import top.niunaijun.blackbox.core.NativeCore;
import top.niunaijun.blackbox.core.env.BEnvironment;
import top.niunaijun.blackbox.core.env.VirtualRuntime;
import top.niunaijun.blackbox.core.system.user.BUserHandle;
import top.niunaijun.blackbox.entity.AppConfig;
import top.niunaijun.blackbox.entity.am.ReceiverData;

import top.niunaijun.blackbox.fake.delegate.AppInstrumentation;
import top.niunaijun.blackbox.fake.delegate.ContentProviderDelegate;

import top.niunaijun.blackbox.fake.hook.HookManager;
import top.niunaijun.blackbox.fake.service.HCallbackProxy;
import top.niunaijun.blackbox.utils.Reflector;
import top.niunaijun.blackbox.utils.SafeContextWrapper;
import top.niunaijun.blackbox.utils.GlobalContextWrapper;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.compat.ActivityManagerCompat;
import top.niunaijun.blackbox.utils.compat.BuildCompat;
import top.niunaijun.blackbox.utils.compat.ContextCompat;
import top.niunaijun.blackbox.utils.compat.StrictModeCompat;
import top.niunaijun.blackbox.core.system.JarManager;


public class BActivityThread extends IBActivityThread.Stub {
    public static final String TAG = "BActivityThread";

    private static BActivityThread sBActivityThread;
    private AppBindData mBoundApplication;
    private Application mInitialApplication;
    private AppConfig mAppConfig;
    private final List<ProviderInfo> mProviders = new ArrayList<>();
    private final Handler mH = BlackBoxCore.get().getHandler();
    private static final Object mConfigLock = new Object();

    public static boolean isThreadInit() {
        return sBActivityThread != null;
    }

    public static BActivityThread currentActivityThread() {
        if (sBActivityThread == null) {
            synchronized (BActivityThread.class) {
                if (sBActivityThread == null) {
                    sBActivityThread = new BActivityThread();
                }
            }
        }
        return sBActivityThread;
    }

    public static AppConfig getAppConfig() {
        synchronized (mConfigLock) {
            return currentActivityThread().mAppConfig;
        }
    }

    public static List<ProviderInfo> getProviders() {
        return currentActivityThread().mProviders;
    }

    public static String getAppProcessName() {
        if (getAppConfig() != null) {
            return getAppConfig().processName;
        } else if (currentActivityThread().mBoundApplication != null) {
            return currentActivityThread().mBoundApplication.processName;
        } else {
            return null;
        }
    }

    public static String getAppPackageName() {
        if (getAppConfig() != null) {
            return getAppConfig().packageName;
        } else if (currentActivityThread().mInitialApplication != null) {
            return currentActivityThread().mInitialApplication.getPackageName();
        } else {
            return null;
        }
    }

    // v1.0.155: launch-timing + foreground tracking (tracing only).
    // HCallbackProxy.handleLaunchActivity প্রতিটি launch transaction-এ
    // noteLaunchStart ডাকে; AppInstrumentation.callActivityOnResume সেই
    // launch-এর elapsed বের করে (takeLaunchElapsed) আর foreground activity
    // নোট করে (noteForegroundActivity)। ClonerApp-এর watchdog stall
    // স্যাম্পলে fg=<...> ট্যাগ হিসেবে getForegroundActivity() পড়ে।
    // একটাই pending launch রাখা হয় — guest প্রসেসে launch main thread-এ
    // serial, আর burst chain-এ সর্বশেষ launch-টাই অর্থবহ।
    private static volatile long sLaunchStartUptime155 = 0L;
    private static volatile String sLaunchClass155 = null;
    private static volatile String sForeground155 = null;

    public static void noteLaunchStart155(String className) {
        sLaunchClass155 = className;
        sLaunchStartUptime155 = SystemClock.uptimeMillis();
    }

    /** Resume হওয়া class-এর জন্য pending launch থাকলে elapsed (ms) ফেরত
     *  দিয়ে pending মুছে দেয়; না মিললে -1। */
    public static long takeLaunchElapsed155(String className) {
        String pending = sLaunchClass155;
        if (pending == null || className == null || !pending.equals(className)) {
            return -1L;
        }
        long start = sLaunchStartUptime155;
        sLaunchClass155 = null;
        sLaunchStartUptime155 = 0L;
        if (start <= 0L) return -1L;
        return SystemClock.uptimeMillis() - start;
    }

    public static String getPendingLaunch155() {
        return sLaunchClass155;
    }

    public static void noteForegroundActivity155(String pkgClass) {
        sForeground155 = pkgClass;
    }

    public static String getForegroundActivity155() {
        return sForeground155;
    }

    public static Application getApplication() {
        return currentActivityThread().mInitialApplication;
    }

    public static int getAppPid() {
        return getAppConfig() == null ? -1 : getAppConfig().bpid;
    }

    public static int getBUid() {
        return getAppConfig() == null ? BUserHandle.AID_APP_START : getAppConfig().buid;
    }

    public static int getBAppId() {
        return BUserHandle.getAppId(getBUid());
    }

    public static int getCallingBUid() {
        return getAppConfig() == null ? BlackBoxCore.getHostUid() : getAppConfig().callingBUid;
    }

    public static int getUid() {
        return getAppConfig() == null ? -1 : getAppConfig().uid;
    }

    public static int getUserId() {
        return getAppConfig() == null ? 0 : getAppConfig().userId;
    }

    public void initProcess(AppConfig appConfig) {
        synchronized (mConfigLock) {
            if (this.mAppConfig != null && !this.mAppConfig.packageName.equals(appConfig.packageName)) {
                
                throw new RuntimeException("reject init process: " + appConfig.processName + ", this process is : " + this.mAppConfig.processName);
            }
            this.mAppConfig = appConfig;
            IBinder iBinder = asBinder();
            try {
                iBinder.linkToDeath(new DeathRecipient() {
                    @Override
                    public void binderDied() {
                        synchronized (mConfigLock) {
                            try {
                                iBinder.linkToDeath(this, 0);
                            } catch (RemoteException ignored) {
                            }
                            mAppConfig = null;
                        }
                    }
                }, 0);
            } catch (RemoteException e) {
                e.printStackTrace();
            }
        }
    }

    public boolean isInit() {
        return mBoundApplication != null;
    }

    // v1.0.79: Chromium child service-এর নিজের classloader দিয়ে linker ফিক্স।
    // v1.0.78-এর ফিক্সও চলেনি (আবার ClassNotFoundException) — কারণ ফিক্সটা
    // packageContext.getClassLoader() দিয়ে খুঁজত, কিন্তু সার্ভিস
    // (SandboxedProcessService0) লোড হয়
    // BRLoadedApk.get(mBoundApplication.info).getClassLoader() দিয়ে
    // (createService)। এই দুটো আলাদা loader, তাই Chromium-এর ক্লাস প্রথমটায়
    // পাওয়া যায় না। সার্ভিসের নিজের loader-এ (আর কয়েকটা fallback-এ) খুঁজলে
    // LibraryLoader/Linker পাওয়া যাবে — সার্ভিস ক্লাস ওই loader-এই লোড হয়েছে।
    // createService-এ service.onCreate()-এর ঠিক আগে ডাকা হয় (loadNow-এর আগে)।
    private void trace(String msg) {
        try {
            BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(), msg);
        } catch (Throwable ignored) { }
    }

    private static String describeApi(Class<?> c) {
        StringBuilder sb = new StringBuilder();
        try {
            for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
                String n = m.getName().toLowerCase(java.util.Locale.ROOT);
                if (n.contains("linker") || n.contains("relro")) {
                    sb.append(" m:").append(m.getName()).append("(")
                            .append(m.getParameterTypes().length).append(")");
                }
            }
            for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                String n = f.getName().toLowerCase(java.util.Locale.ROOT);
                if (n.contains("linker") || n.contains("relro")) {
                    sb.append(" f:").append(f.getName());
                    if (java.lang.reflect.Modifier.isFinal(f.getModifiers())) sb.append("(final)");
                }
            }
        } catch (Throwable t) {
            sb.append(" describeErr:").append(t);
        }
        return sb.length() == 0 ? " (none)" : sb.toString();
    }

    // v1.0.80: Chrome-এর split dex classloader-এ ইনস্টল করো, তারপর খোঁজো।
    // v1.0.79-এ দেখা গেছে LibraryLoader/NativeLibraries/Linker কোনোটাই
    // classloader-এ নেই (সব false, loaders=1) — chrome split dex লোডই হয়নি।
    // SplitCompat.install() দিয়ে split ইনস্টল করার চেষ্টা করো; না হলে
    // DexPathList.addDexPath() দিয়ে split APK সরাসরি যোগ করো।
    // v1.0.81 যাচাই: DexPathList-এ কয়টা dex element আছে?
    private int dexElementsCount(ClassLoader cl) {
        try {
            java.lang.reflect.Field plField = null;
            Class<?> c = cl.getClass();
            while (c != null && plField == null) {
                try { plField = c.getDeclaredField("pathList"); } catch (NoSuchFieldException e) { c = c.getSuperclass(); }
            }
            if (plField == null) return -1;
            plField.setAccessible(true);
            Object pathList = plField.get(cl);
            if (pathList == null) return -1;
            java.lang.reflect.Field deField = pathList.getClass().getDeclaredField("dexElements");
            deField.setAccessible(true);
            Object dexElements = deField.get(pathList);
            if (dexElements == null) return -1;
            return java.lang.reflect.Array.getLength(dexElements);
        } catch (Throwable t) {
            return -1;
        }
    }

    // v1.0.81 যাচাই: loader-এর parent chain-টা কেমন?
    private void dumpLoaderHierarchy(ClassLoader cl) {
        try {
            StringBuilder sb = new StringBuilder("v1.0.81 loader hierarchy:");
            ClassLoader cur = cl;
            int depth = 0;
            while (cur != null && depth < 8) {
                sb.append(" [").append(depth).append("]=").append(cur.getClass().getName());
                sb.append(" dex=").append(dexElementsCount(cur));
                cur = cur.getParent();
                depth++;
            }
            trace(sb.toString());
        } catch (Throwable t) {
            trace("v1.0.81 loader hierarchy failed: " + t);
        }
    }

    private void tryInstallSplits(java.util.Set<ClassLoader> loaders, ServiceInfo si, Service service) {
        // split APK-র পাথ: ServiceInfo.applicationInfo থেকে (ভার্চুয়াল)।
        String[] splits = null;
        try {
            if (si != null && si.applicationInfo != null) splits = si.applicationInfo.splitSourceDirs;
        } catch (Throwable ignored) { }
        if ((splits == null || splits.length == 0) && mInitialApplication != null) {
            try { splits = mInitialApplication.getApplicationInfo().splitSourceDirs; } catch (Throwable ignored) { }
        }
        int splitCount = splits == null ? 0 : splits.length;
        trace("v1.0.80 splits: count=" + splitCount);
        // ১) SplitCompat.install() — অফিসিয়াল পথ।
        try {
            Class<?> scClass = null;
            for (ClassLoader cl : loaders) {
                try { scClass = Class.forName("com.google.android.play.core.splitcompat.SplitCompat", true, cl); break; } catch (Throwable ignored) { }
            }
            if (scClass != null) {
                android.content.Context ctx = service != null ? service : (mInitialApplication != null ? mInitialApplication : BlackBoxCore.getContext());
                scClass.getMethod("install", android.content.Context.class).invoke(null, ctx);
                trace("SplitCompat.install called");
            } else {
                trace("SplitCompat class not found");
            }
        } catch (Throwable t) {
            trace("SplitCompat.install failed: " + t);
        }
        // ২) DexPathList.addDexPath() — split APK সরাসরি যোগ করো।
        if (splits != null) {
            for (String splitPath : splits) {
                if (splitPath == null) continue;
                for (ClassLoader cl : loaders) {
                    try {
                        // pathList BaseDexClassLoader-এ থাকে; PathClassLoader ওইটার
                        // সাবক্লাস — সুপারক্লাসে উঠে খুঁজতে হবে।
                        java.lang.reflect.Field plField = null;
                        Class<?> c = cl.getClass();
                        while (c != null && plField == null) {
                            try { plField = c.getDeclaredField("pathList"); } catch (NoSuchFieldException e) { c = c.getSuperclass(); }
                        }
                        if (plField == null) continue;
                        plField.setAccessible(true);
                        Object pathList = plField.get(cl);
                        if (pathList == null) continue;
                        java.io.File optDir = BlackBoxCore.getContext().getCodeCacheDir();
                        int before = dexElementsCount(cl);
                        java.lang.reflect.Method addDex = pathList.getClass().getDeclaredMethod("addDexPath", String.class, java.io.File.class);
                        addDex.setAccessible(true);
                        addDex.invoke(pathList, splitPath, optDir);
                        int after = dexElementsCount(cl);
                        trace("addDexPath ok: " + splitPath + " dexElements " + before + " -> " + after);
                        break;
                    } catch (Throwable ignored) { }
                }
            }
        }
    }

    private void forceChromiumSystemLinker(ClassLoader serviceLoader, Service service, ServiceInfo si) {
        try {
            if (si == null || si.name == null || si.packageName == null) return;
            if (!si.name.contains("ProcessService")) return;
            if (!(si.packageName.contains("chrome") || si.packageName.contains("brave"))) return;

            java.util.LinkedHashSet<ClassLoader> loaders = new java.util.LinkedHashSet<>();
            if (service != null && service.getClass().getClassLoader() != null) {
                loaders.add(service.getClass().getClassLoader());
            }
            if (serviceLoader != null) loaders.add(serviceLoader);
            if (mInitialApplication != null && mInitialApplication.getClass().getClassLoader() != null) {
                loaders.add(mInitialApplication.getClass().getClassLoader());
            }
            ClassLoader ctxCl = Thread.currentThread().getContextClassLoader();
            if (ctxCl != null) loaders.add(ctxCl);

            // v1.0.80: আগে split dex ইনস্টল করো — না হলে LibraryLoader খুঁজে
            // পাওয়া যাবে না (v1.0.79-এ সব false এসেছে)।
            tryInstallSplits(loaders, si, service);

            // v1.0.81 যাচাই: split ক্লাস আসলে কোথায় আছে? initialize=false
            // দিয়ে খোঁজো (static init ফেইল করলেও ক্লাসের উপস্থিতি ধরা পড়বে)।
            // ContextUtils/ChromeTabbedActivity split-এর পরিচিত ক্লাস — এগুলো
            // পাওয়া গেলে dex যোগ হয়েছে, না পেলে addDexPath নীরবে ব্যর্থ।
            for (ClassLoader cl : loaders) {
                dumpLoaderHierarchy(cl);
            }
            String[] probeClasses = {
                "org.chromium.base.library_loader.LibraryLoader",
                "org.chromium.build.NativeLibraries",
                "org.chromium.base.library_loader.Linker",
                "org.chromium.base.ContextUtils",
                "org.chromium.chrome.browser.ChromeTabbedActivity"
            };
            for (String pc : probeClasses) {
                boolean found = false;
                for (ClassLoader cl : loaders) {
                    try {
                        Class.forName(pc, false, cl);
                        found = true;
                        break;
                    } catch (Throwable ignored) { }
                }
                trace("v1.0.81 probe: " + pc + " found=" + found);
            }

            Class<?> llClass = null;
            Class<?> nlClass = null;
            Class<?> linkerClass = null;
            for (ClassLoader cl : loaders) {
                if (llClass == null) {
                    try {
                        llClass = Class.forName("org.chromium.base.library_loader.LibraryLoader", true, cl);
                    } catch (Throwable ignored) { }
                }
                if (nlClass == null) {
                    try {
                        nlClass = Class.forName("org.chromium.build.NativeLibraries", true, cl);
                    } catch (Throwable ignored) { }
                }
                if (linkerClass == null) {
                    try {
                        linkerClass = Class.forName("org.chromium.base.library_loader.Linker", true, cl);
                    } catch (Throwable ignored) { }
                }
            }
            // প্রথম খোঁজে না পেলে আরেকবার split ইনস্টল করে আবার খোঁজো।
            if (llClass == null && nlClass == null && linkerClass == null) {
                tryInstallSplits(loaders, si, service);
                for (ClassLoader cl : loaders) {
                    if (llClass == null) {
                        try {
                            llClass = Class.forName("org.chromium.base.library_loader.LibraryLoader", true, cl);
                        } catch (Throwable ignored) { }
                    }
                    if (nlClass == null) {
                        try {
                            nlClass = Class.forName("org.chromium.build.NativeLibraries", true, cl);
                        } catch (Throwable ignored) { }
                    }
                    if (linkerClass == null) {
                        try {
                            linkerClass = Class.forName("org.chromium.base.library_loader.Linker", true, cl);
                        } catch (Throwable ignored) { }
                    }
                }
            }
            trace("v1.0.80 linker lookup for " + si.name + ": LibraryLoader="
                    + (llClass != null) + " NativeLibraries=" + (nlClass != null)
                    + " Linker=" + (linkerClass != null) + " loaders=" + loaders.size());

            if (nlClass != null) {
                try {
                    java.lang.reflect.Field f = nlClass.getDeclaredField("sUseLinker");
                    f.setAccessible(true);
                    boolean wasFinal = java.lang.reflect.Modifier.isFinal(f.getModifiers());
                    boolean before = f.getBoolean(null);
                    if (!wasFinal) {
                        f.setBoolean(null, false);
                        trace("NativeLibraries.sUseLinker " + before + " -> false");
                    } else {
                        trace("NativeLibraries.sUseLinker is final (value=" + before + "), not changed");
                    }
                } catch (Throwable t) {
                    trace("NativeLibraries.sUseLinker failed: " + t);
                }
            }

            if (llClass != null) {
                trace("LibraryLoader API:" + describeApi(llClass));
                try {
                    Object loader = llClass.getMethod("getInstance").invoke(null);
                    boolean done = false;
                    try {
                        llClass.getMethod("setLinkerImplementation", boolean.class).invoke(loader, false);
                        done = true;
                    } catch (Throwable ignored) { }
                    if (!done) {
                        try {
                            llClass.getMethod("setLinkerImplementation", boolean.class, boolean.class)
                                    .invoke(loader, false, false);
                            done = true;
                        } catch (Throwable ignored) { }
                    }
                    if (!done) {
                        try {
                            java.lang.reflect.Field f = llClass.getDeclaredField("mUseChromiumLinker");
                            f.setAccessible(true);
                            f.setBoolean(loader, false);
                            done = true;
                        } catch (Throwable ignored) { }
                    }
                    trace("System linker " + (done ? "forced" : "NOT forced") + " for " + si.name);
                } catch (Throwable t) {
                    trace("LibraryLoader.getInstance failed: " + t);
                }
            }

            if (linkerClass != null) {
                trace("Linker API:" + describeApi(linkerClass));
                try {
                    Object linker = linkerClass.getMethod("getInstance").invoke(null);
                    linkerClass.getMethod("disableSharedRelros").invoke(linker);
                    trace("Shared RELRO disabled for " + si.name);
                } catch (Throwable t) {
                    trace("Shared RELRO disable failed: " + t);
                }
            }
        } catch (Throwable t) {
            trace("forceChromiumSystemLinker error: " + t);
        }
    }

    public Service createService(ServiceInfo serviceInfo, IBinder token) {
        if (!BActivityThread.currentActivityThread().isInit()) {
            BActivityThread.currentActivityThread().bindApplication(serviceInfo.packageName, serviceInfo.processName);
        }
        ClassLoader classLoader = BRLoadedApk.get(mBoundApplication.info).getClassLoader();
        Service service;
        try {
            service = (Service) classLoader.loadClass(serviceInfo.name).newInstance();
        } catch (ClassNotFoundException e) {
            
            if (serviceInfo.name.contains("google.android.gms") || 
                serviceInfo.name.contains("google.android.location")) {
                Slog.w(TAG, "Google Play Services class not found, skipping: " + serviceInfo.name);
                return null;
            }
            e.printStackTrace();
            Slog.e(TAG, "Unable to instantiate service " + serviceInfo.name
                    + ": " + e.toString());
            return null;
        } catch (Exception e) {
            e.printStackTrace();
            Slog.e(TAG, "Unable to instantiate service " + serviceInfo.name
                    + ": " + e.toString());
            return null;
        }

        try {
            Context context = BlackBoxCore.getContext().createPackageContext(
                    serviceInfo.packageName,
                    Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY
            );
            BRContextImpl.get(context).setOuterContext(service);
            BRService.get(service).attach(
                    context,
                    BlackBoxCore.mainThread(),
                    serviceInfo.name,
                    token,
                    mInitialApplication,
                    BRActivityManagerNative.get().getDefault()
            );
            ContextCompat.fix(context);
            forceChromiumSystemLinker(classLoader, service, serviceInfo);
            service.onCreate();
            return service;
        } catch (Exception e) {
            
            if (serviceInfo.name.contains("google.android.gms") || 
                serviceInfo.name.contains("google.android.location")) {
                Slog.w(TAG, "Google Play Services service creation failed, skipping: " + serviceInfo.name);
                return null;
            }
            Slog.w(TAG, "Service creation failed, but continuing: " + serviceInfo.name + " - " + e.getMessage());
            return null;
        }
    }

    public JobService createJobService(ServiceInfo serviceInfo) {
        if (!BActivityThread.currentActivityThread().isInit()) {
            BActivityThread.currentActivityThread().bindApplication(serviceInfo.packageName, serviceInfo.processName);
        }
        ClassLoader classLoader = BRLoadedApk.get(mBoundApplication.info).getClassLoader();
        JobService service;
        try {
            service = (JobService) classLoader.loadClass(serviceInfo.name).newInstance();
        } catch (ClassNotFoundException e) {
            
            if (serviceInfo.name.contains("google.android.gms") || 
                serviceInfo.name.contains("google.android.location")) {
                Slog.w(TAG, "Google Play Services JobService class not found, skipping: " + serviceInfo.name);
                return null;
            }
            e.printStackTrace();
            Slog.e(TAG, "Unable to create JobService " + serviceInfo.name
                    + ": " + e.toString());
            return null;
        } catch (Exception e) {
            e.printStackTrace();
            Slog.e(TAG, "Unable to create JobService " + serviceInfo.name
                    + ": " + e.toString());
            return null;
        }

        try {
            Context context = BlackBoxCore.getContext().createPackageContext(
                    serviceInfo.packageName,
                    Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY
            );
            BRContextImpl.get(context).setOuterContext(service);
            BRService.get(service).attach(
                    context,
                    BlackBoxCore.mainThread(),
                    serviceInfo.name,
                    BActivityThread.currentActivityThread().getActivityThread(),
                    mInitialApplication,
                    BRActivityManagerNative.get().getDefault()
            );
            ContextCompat.fix(context);
            service.onCreate();
            service.onBind(null);
            return service;
        } catch (Exception e) {
            
            if (serviceInfo.name.contains("google.android.gms") || 
                serviceInfo.name.contains("google.android.location")) {
                Slog.w(TAG, "Google Play Services JobService creation failed, skipping: " + serviceInfo.name);
                return null;
            }
            Slog.w(TAG, "JobService creation failed, but continuing: " + serviceInfo.name + " - " + e.getMessage());
            return null;
        }
    }

    public void bindApplication(final String packageName, final String processName) {
        top.niunaijun.blackbox.utils.Slog.d(TAG, "bindApplication: " + packageName + "/" + processName);
        if (Looper.myLooper() != Looper.getMainLooper()) {
            final ConditionVariable conditionVariable = new ConditionVariable();
            BlackBoxCore.get().getHandler().post(() -> {
                
                Object bindData = createBindApplicationData(packageName, processName);
                try {
                    handleBindApplication(packageName, processName);
                } catch (Throwable e) {
                    traceBindFail(packageName, e);
                    throw e;
                }
                conditionVariable.open();
            });
            conditionVariable.block();
        } else {
            
            Object bindData = createBindApplicationData(packageName, processName);
            try {
                handleBindApplication(packageName, processName);
            } catch (Throwable e) {
                traceBindFail(packageName, e);
                throw e;
            }
        }
        startKeepAlive179(packageName, processName);
    }

    // v1.0.179: keep-alive for the priority guests (Facebook /
    // Messenger). Device evidence (.176-.178): background guest
    // processes die at importance=400 (cached) with LOW_MEMORY, and
    // every death tears down Facebook's own MQTT notification line.
    // ProxyService promotes a stub to foreground only when a guest
    // service is created in it; a stub hosting a backgrounded app
    // with no live guest service at that moment sits cached and is
    // killed first. Starting this process's own ProxyService as a
    // STARTED service at bind time keeps the stub foreground for the
    // process's whole life (its onCreate performs the shared
    // foreground promotion, .118/.176). Scoped to katana/orca - all
    // of their processes (main, :fbns, sandboxed), because
    // bindApplication runs per guest process. Experimental; the
    // outcome is traced either way.
    private static void startKeepAlive179(String packageName, String processName) {
        try {
            if (!"com.facebook.katana".equals(packageName)
                    && !"com.facebook.orca".equals(packageName)) return;
            int bpid = getAppPid();
            if (bpid < 0) return;
            android.content.Context ctx = BlackBoxCore.getContext();
            if (ctx == null) return;
            android.content.Intent intent = new android.content.Intent();
            intent.setComponent(new android.content.ComponentName(
                    BlackBoxCore.getHostPkg(),
                    top.niunaijun.blackbox.proxy.ProxyManifest.getProxyService(bpid)));
            ctx.startService(intent);
            BlackBoxCore.traceInitPublic(ctx,
                    "KeepAlive179: stub FGS started pkg=" + packageName
                            + " proc=" + processName + " bpid=" + bpid);
        } catch (Throwable t) {
            try {
                BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(),
                        "KeepAlive179: start failed pkg=" + packageName + " -> " + t);
            } catch (Throwable ignored) { }
        }
    }

    // v1.0.154: guest bind ব্যর্থ হলে ঠিক কোন throwable তা BlackInitFail
    // লাইনে ট্রেসে রাখো — আচরণ বদল নয়: throwable আগের মতোই propagate
    // হয়। swallow করা নিরাপদ নয়: handleBindApplication মাঝপথে
    // mBoundApplication বসিয়ে দেয় (isInit() তখন true হয়ে যায়), তাই
    // অর্ধেক-bind হওয়া প্রসেস বাঁচিয়ে রাখলে তা poisoned থেকে যেত।
    // ব্যর্থতার stage বোঝা যাবে "handleBindApplication start / got
    // packageInfo / done" marker গুলোর সঙ্গে মিলিয়ে।
    private static void traceBindFail(String packageName, Throwable e) {
        try {
            BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(),
                    "BlackInitFail: guest bind " + packageName
                            + " -> " + e.getClass().getName() + ": " + e.getMessage());
        } catch (Throwable ignored) { }
    }
    
    
    private Object createBindApplicationData(String packageName, String processName) {
        try {
            
            PackageInfo packageInfo = BlackBoxCore.getBPackageManager().getPackageInfo(packageName, PackageManager.GET_PROVIDERS, getUserId());
            ApplicationInfo applicationInfo = packageInfo.applicationInfo;
            
            
            
            return new Object() {
                public ApplicationInfo getInfo() { return applicationInfo; }
                public List<ProviderInfo> getProviders() { 
                    return packageInfo.providers != null ? Arrays.asList(packageInfo.providers) : new ArrayList<>();
                }
            };
        } catch (Exception e) {
            Slog.e(TAG, "Error creating bind application data", e);
            
            return new Object() {
                public ApplicationInfo getInfo() { return null; }
                public List<ProviderInfo> getProviders() { return new ArrayList<>(); }
            };
        }
    }

    public synchronized void handleBindApplication(String packageName, String processName) {
        if (isInit())
            return;
        try {
            top.niunaijun.blackbox.BlackBoxCore.traceInitPublic(
                top.niunaijun.blackbox.BlackBoxCore.getContext(),
                "BActivityThread.handleBindApplication start: " + packageName);
        } catch (Throwable ignored) { }
        try {
            CrashHandler.create();
        } catch (Throwable ignored) {
        }

        PackageInfo packageInfo = BlackBoxCore.getBPackageManager().getPackageInfo(packageName, PackageManager.GET_PROVIDERS, BActivityThread.getUserId());
        if (packageInfo == null) {
            // প্যাকেজ ভার্চুয়াল PM-এ নেই (আনইনস্টল / সিস্টেম প্যাকেজ / সার্ভিসের
            // প্যাকেজ খুঁজে পাওয়া যায়নি) — NPE দিয়ে পুরো stub প্রসেস না মেরে
            // চুপচাপ ফিরে যাও। সার্ভিসটা চালু হবে না, কিন্তু প্রসেস বাঁচবে।
            android.util.Log.w("BlackBox", "handleBindApplication: packageInfo null for " + packageName);
            return;
        }
        try {
            top.niunaijun.blackbox.BlackBoxCore.traceInitPublic(
                top.niunaijun.blackbox.BlackBoxCore.getContext(),
                "BActivityThread.handleBindApplication got packageInfo");
        } catch (Throwable ignored) { }
        ApplicationInfo applicationInfo = packageInfo.applicationInfo;
        if (packageInfo.providers == null) {
            packageInfo.providers = new ProviderInfo[]{};
        }
        // Lite অ্যাপ (Instagram/Facebook Lite) স্টার্টআপে lib ডিরেক্টরি list()
        // করে — ডিরেক্টরি না থাকলে list() null দেয় আর .length পড়তে গিয়ে NPE
        // হয় ("Attempt to get length of null array", X.0Kb.A00:75)।
        // অ্যাপের onCreate-এর আগেই ডিরেক্টরিগুলো তৈরি করে দাও।
        try {
            if (applicationInfo.dataDir != null) {
                File dataDir = new File(applicationInfo.dataDir);
                if (!dataDir.exists()) dataDir.mkdirs();
                File libCompressed = new File(dataDir, "lib-compressed");
                if (!libCompressed.exists()) libCompressed.mkdirs();
                // স্ট্যান্ডার্ড সাবডিরেক্টরিও তৈরি করো — কোনো File.list() তৈরি-না-হওয়া
                // সাবডিরেক্টরিতে পড়লে null দিয়ে NPE দিতে পারে (Lite-এর মতো অ্যাপ)।
                String[] subDirs = {"files", "cache", "code_cache", "databases",
                        "shared_prefs", "no_backup"};
                for (String sub : subDirs) {
                    File d = new File(dataDir, sub);
                    if (!d.exists()) d.mkdirs();
                }
            }
            if (applicationInfo.nativeLibraryDir != null) {
                File libDir = new File(applicationInfo.nativeLibraryDir);
                if (!libDir.exists()) libDir.mkdirs();
            }
        } catch (Throwable ignored) { }
        // Chromium (Chrome/Brave) first-run/onboarding বাইপাস: WelcomeOnboardingActivity
        // animation-end-এ ক্র্যাশ করে (v1.0.44)। Chrome `first_run_flow` pref true
        // দেখলে FirstRunActivity/WelcomeOnboardingActivity চালুই করে না, সরাসরি
        // ট্যাবে যায়। pref ফাইল: <pkg>_preferences.xml (Chrome.xml নয়)।
        // bind-এর সময় লেখা হয়, Chrome pref পড়ে তার পরে — timing ঠিক আছে।
        try {
            if (applicationInfo.dataDir != null) {
                if ("com.android.chrome".equals(packageName)) {
                    seedChromiumFirstRunSkipped(new File(applicationInfo.dataDir),
                            "com.android.chrome_preferences.xml");
                } else if ("com.brave.browser".equals(packageName)) {
                    seedChromiumFirstRunSkipped(new File(applicationInfo.dataDir),
                            "com.brave.browser_preferences.xml");
                }
            }
        } catch (Throwable ignored) { }
        // libchrome.so প্রিলোড সরানো হয়েছে (v1.0.66–69): System.load() দিয়ে
        // আগেই লোড করার চেষ্টা কাজ করেনি — v1.0.68-তে main thread-এ আটকে
        // গিয়ে bind শেষ হয়নি, v1.0.69-তে ব্যাকগ্রাউন্ড thread-এ চালালেও
        // "Preload START"-এর পর কোনো ফলাফল লাইন আসেনি আর `:p0` stub মরে
        // গিয়ে নতুন `:p0` শুরু হয়েছে — লোডটা নেটিভভাবে stub প্রসেসকে
        // মেরে দিচ্ছে। Chromium নিজের relroMode=0 fallback-এই লোড করুক।
        mProviders.addAll(Arrays.asList(packageInfo.providers));

        Object boundApplication = BRActivityThread.get(BlackBoxCore.mainThread()).mBoundApplication();

        Context packageContext = createPackageContext(applicationInfo);
        Object loadedApk = BRContextImpl.get(packageContext).mPackageInfo();
        BRLoadedApk.get(loadedApk)._set_mSecurityViolation(false);
        
        BRLoadedApk.get(loadedApk)._set_mApplicationInfo(applicationInfo);

        // v1.0.78: সিস্টেম-লিংকার ফিক্স এখানে আর নেই — এখানে (bind-এর শুরুতে)
        // চালালে ClassNotFoundException হয়, কারণ LibraryLoader ক্লাস Chrome-এর
        // chrome split dex-এ থাকে, আর split dex SplitCompat Application.onCreate-এ
        // ইনস্টল করে (v1.0.77-র ডায়াগনসিসে ৪ বার "System linker error:
        // ClassNotFoundException: LibraryLoader" এসেছে — ফিক্স একবারও চলেনি)।
        // তাই ফিক্সটা handleBindApplication-এর শেষে, Application.onCreate-এর
        // পরে বসানো হয়েছে (নিচে, "done" ট্রেসের আগে) — তখন classloader-এ
        // LibraryLoader থাকে, আর service onCreate (loadNow) এখনো শুরু হয়নি।

        int targetSdkVersion = applicationInfo.targetSdkVersion;
        if (targetSdkVersion < Build.VERSION_CODES.GINGERBREAD) {
            StrictMode.ThreadPolicy newPolicy = new StrictMode.ThreadPolicy.Builder(StrictMode.getThreadPolicy()).permitNetwork().build();
            StrictMode.setThreadPolicy(newPolicy);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            if (targetSdkVersion < Build.VERSION_CODES.N) {
                StrictModeCompat.disableDeathOnFileUriExposure();
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WebView.setDataDirectorySuffix(getUserId() + ":" + packageName + ":" + processName);
        }

        VirtualRuntime.setupRuntime(processName, applicationInfo);

        BRVMRuntime.get(BRVMRuntime.get().getRuntime()).setTargetSdkVersion(applicationInfo.targetSdkVersion);
        if (BuildCompat.isS()) {
            BRCompatibility.get().setTargetSdkVersion(applicationInfo.targetSdkVersion);
        }

        // NativeCore.init() সরাসরি কলে আটকে যেতে পারে — timeout সুরক্ষা
        boolean nativeOk = top.niunaijun.blackbox.BlackBoxCore.runNativeWithTimeout("init", 8000);
        top.niunaijun.blackbox.utils.Slog.d("BActivityThread", "NativeCore.init done: " + nativeOk);
        assert packageContext != null;
        IOCore.get().enableRedirect(packageContext);

        AppBindData bindData = new AppBindData();
        bindData.appInfo = applicationInfo;
        bindData.processName = processName;
        bindData.info = loadedApk;
        bindData.providers = mProviders;

        ActivityThreadAppBindDataContext activityThreadAppBindData = BRActivityThreadAppBindData.get(boundApplication);
        activityThreadAppBindData._set_instrumentationName(new ComponentName(bindData.appInfo.packageName, Instrumentation.class.getName()));
        activityThreadAppBindData._set_appInfo(bindData.appInfo);
        activityThreadAppBindData._set_info(bindData.info);
        activityThreadAppBindData._set_processName(bindData.processName);
        activityThreadAppBindData._set_providers(bindData.providers);

        mBoundApplication = bindData;

        
        if (BRNetworkSecurityConfigProvider.getRealClass() != null) {
            Security.removeProvider("AndroidNSSP");
            BRNetworkSecurityConfigProvider.get().install(packageContext);
        }
        Application application;
        try {
            onBeforeCreateApplication(packageName, processName, packageContext);
            
            
            try {
                application = BRLoadedApk.get(loadedApk).makeApplication(false, null);
            } catch (Exception makeAppException) {
                Slog.e(TAG, "Failed to makeApplication, trying fallback approach", makeAppException);
                application = null;
            }
            
            
            if (application == null) {
                Slog.w(TAG, "makeApplication returned null, attempting fallback creation");
                
                
                try {
                    application = BRLoadedApk.get(loadedApk).makeApplication(true, null);
                } catch (Exception e) {
                    Slog.e(TAG, "Fallback makeApplication also failed", e);
                }
                
                
                if (application == null) {
                    Slog.w(TAG, "Creating minimal application context as fallback");
                    try {
                        
                        application = (Application) packageContext;
                        if (application == null) {
                            Slog.e(TAG, "Even package context is null, this is critical");
                            throw new RuntimeException("Unable to create application context");
                        }
                    } catch (Exception contextException) {
                        Slog.e(TAG, "Failed to create fallback application context", contextException);
                        throw new RuntimeException("Unable to makeApplication - all fallback attempts failed", contextException);
                    }
                }
            }
            
            if (application == null) {
                Slog.e(TAG, "makeApplication application Error! All attempts failed");
                throw new RuntimeException("Unable to create application - all creation methods failed");
            }
            
            mInitialApplication = application;
            BRActivityThread.get(BlackBoxCore.mainThread())._set_mInitialApplication(mInitialApplication);
            ContextCompat.fix((Context) BRActivityThread.get(BlackBoxCore.mainThread()).getSystemContext());
            ContextCompat.fix(mInitialApplication);
            installProviders(mInitialApplication, bindData.processName, bindData.providers);

            onBeforeApplicationOnCreate(packageName, processName, application);
            AppInstrumentation.get().callApplicationOnCreate(application);
            onAfterApplicationOnCreate(packageName, processName, application);
            installLabCrashCapture(packageName, processName);

            // v1.0.79: পুরনো সিস্টেম-লিংকার ব্লক সরানো হয়েছে — এটা কখনো কাজ করে
            // না (packageContext.getClassLoader()-এ LibraryLoader পাওয়া যায় না),
            // শুধু ট্রেসে ভুয়া error লেখে। ফিক্স এখন createService-এ,
            // forceChromiumSystemLinker() দিয়ে (সার্ভিসের নিজের loader)।

            HookManager.get().checkEnv(HCallbackProxy.class);
            try {
                top.niunaijun.blackbox.BlackBoxCore.traceInitPublic(
                    top.niunaijun.blackbox.BlackBoxCore.getContext(),
                    "BActivityThread.handleBindApplication done: " + packageName);
            } catch (Throwable ignored) { }
        } catch (Exception e) {
            Slog.e(TAG, "Critical error in handleBindApplication", e);
            throw new RuntimeException("Unable to makeApplication", e);
        }
    }

    // Chromium first-run বাইপাস: <pkg>_preferences.xml-এ first_run_flow /
    // lightweight_first_run_flow / skip_welcome_page = true লিখে দাও।
    // ফাইল আগে থেকে থাকলে overwrite নয়, merge — key না থাকলে </map>-এর
    // আগে ঢোকাও। idempotent: key থাকলে আর লেখে না।
    private static void seedChromiumFirstRunSkipped(File dataDir, String prefFileName) {
        try {
            File prefsDir = new File(dataDir, "shared_prefs");
            if (!prefsDir.exists()) prefsDir.mkdirs();
            File prefFile = new File(prefsDir, prefFileName);
            String[] keys = {"first_run_flow", "lightweight_first_run_flow", "skip_welcome_page"};
            if (!prefFile.exists()) {
                StringBuilder sb = new StringBuilder();
                sb.append("<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n");
                for (String k : keys) {
                    sb.append("    <boolean name=\"").append(k).append("\" value=\"true\" />\n");
                }
                sb.append("</map>\n");
                FileOutputStream out = new FileOutputStream(prefFile);
                try {
                    out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                } finally {
                    out.close();
                }
                return;
            }
            FileInputStream in = new FileInputStream(prefFile);
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] tmp = new byte[4096];
            int n;
            while ((n = in.read(tmp)) != -1) buf.write(tmp, 0, n);
            in.close();
            String xml = new String(buf.toByteArray(), StandardCharsets.UTF_8);
            int mapEnd = xml.indexOf("</map>");
            if (mapEnd < 0) return;
            StringBuilder add = new StringBuilder();
            for (String k : keys) {
                if (xml.indexOf("name=\"" + k + "\"") < 0) {
                    add.append("    <boolean name=\"").append(k).append("\" value=\"true\" />\n");
                }
            }
            if (add.length() == 0) return;
            String merged = xml.substring(0, mapEnd) + add.toString() + xml.substring(mapEnd);
            FileOutputStream out = new FileOutputStream(prefFile);
            try {
                out.write(merged.getBytes(StandardCharsets.UTF_8));
            } finally {
                out.close();
            }
        } catch (Throwable ignored) { }
    }

    private void initializeJarEnvironment() {
        try {
            Slog.d(TAG, "Initializing JAR environment for DEX loading");
            
            
            JarManager jarManager = JarManager.getInstance();
            if (!jarManager.isReady()) {
                Slog.d(TAG, "JarManager not ready, initializing synchronously");
                jarManager.initializeSync();
            }
            
            
            File emptyJar = jarManager.getEmptyJar();
            if (emptyJar == null || !emptyJar.exists()) {
                Slog.w(TAG, "Empty JAR not available, attempting to recreate");
                jarManager.clearCache();
                jarManager.initializeSync();
                emptyJar = jarManager.getEmptyJar();
            }
            
            if (emptyJar != null && emptyJar.exists()) {
                Slog.d(TAG, "Empty JAR verified: " + emptyJar.getAbsolutePath());
            } else {
                Slog.w(TAG, "Empty JAR still not available after retry");
            }
            
        } catch (Exception e) {
            Slog.e(TAG, "Error initializing JAR environment", e);
        }
    }
    
    
    private Application createApplicationWithFallback(android.content.pm.ApplicationInfo appInfo) {
        try {
            
            Application application = createApplication(appInfo);
            if (application != null) {
                Slog.d(TAG, "Application created successfully: " + appInfo.className);
                return application;
            }
        } catch (Exception e) {
            Slog.w(TAG, "Failed to create application normally: " + e.getMessage());
        }
        
        try {
            
            Slog.d(TAG, "Attempting fallback application creation");
            ClassLoader classLoader = getClassLoader(appInfo);
            if (classLoader == null) {
                Slog.w(TAG, "ClassLoader is null, using system class loader");
                classLoader = ClassLoader.getSystemClassLoader();
            }
            
            Class<?> appClass = classLoader.loadClass(appInfo.className);
            Application application = (Application) appClass.newInstance();
            
            
            ensureApplicationBaseContext(application, appInfo);
            
            Slog.d(TAG, "Fallback application creation successful");
            return application;
            
        } catch (Exception e) {
            Slog.e(TAG, "Fallback application creation failed: " + e.getMessage());
            
            
            try {
                Slog.d(TAG, "Creating minimal application wrapper");
                Application wrapper = new Application() {
                    @Override
                    public void onCreate() {
                        super.onCreate();
                        Slog.d(TAG, "Minimal application wrapper onCreate called");
                    }
                };
                
                
                ensureApplicationBaseContext(wrapper, appInfo);
                
                return wrapper;
            } catch (Exception wrapperException) {
                Slog.e(TAG, "Failed to create minimal application wrapper", wrapperException);
                return null;
            }
        }
    }
    
    
    private void installContentProvidersWithFallback(Application application, Object data) {
        try {
            List<android.content.pm.ProviderInfo> providers = getProviderInfoList(data);
            if (providers == null || providers.isEmpty()) {
                Slog.d(TAG, "No content providers to install");
                return;
            }
            
            Slog.d(TAG, "Installing " + providers.size() + " content providers");
            
            for (android.content.pm.ProviderInfo providerInfo : providers) {
                try {
                    installContentProvider(application, providerInfo);
                    Slog.d(TAG, "Successfully installed provider: " + providerInfo.name);
                } catch (Exception e) {
                    Slog.w(TAG, "Failed to install provider " + providerInfo.name + ": " + e.getMessage());
                    
                }
            }
            
        } catch (Exception e) {
            Slog.e(TAG, "Error installing content providers", e);
        }
    }
    
    
    private android.content.pm.ApplicationInfo getApplicationInfo(Object data) {
        try {
            
            if (data != null) {
                try {
                    
                    Method getInfoMethod = data.getClass().getMethod("getInfo");
                    ApplicationInfo appInfo = (ApplicationInfo) getInfoMethod.invoke(data);
                    if (appInfo != null) {
                        return appInfo;
                    }
                } catch (Exception e) {
                    Slog.w(TAG, "Error getting info from custom data object: " + e.getMessage());
                }
            }
            
            
            String packageName = BlackBoxCore.getAppPackageName();
            if (packageName != null) {
                PackageInfo packageInfo = BlackBoxCore.getBPackageManager().getPackageInfo(packageName, 0, getUserId());
                return packageInfo.applicationInfo;
            }
            
            return null;
        } catch (Exception e) {
            Slog.e(TAG, "Error getting application info", e);
            return null;
        }
    }
    
    
    private ClassLoader getClassLoader(android.content.pm.ApplicationInfo appInfo) {
        try {
            
            String sourceDir = appInfo.sourceDir;
            if (sourceDir != null) {
                
                String libDir = BEnvironment.getAppLibDir(appInfo.packageName).getAbsolutePath();
                return new dalvik.system.PathClassLoader(sourceDir, libDir, ClassLoader.getSystemClassLoader());
            }
            
            
            return ClassLoader.getSystemClassLoader();
        } catch (Exception e) {
            Slog.w(TAG, "Error getting class loader: " + e.getMessage());
            return ClassLoader.getSystemClassLoader();
        }
    }

    
    private Application createApplication(android.content.pm.ApplicationInfo appInfo) {
        try {
            
            ClassLoader classLoader = getClassLoader(appInfo);
            Class<?> appClass = classLoader.loadClass(appInfo.className);
            Application application = (Application) appClass.newInstance();
            
            
            ensureApplicationBaseContext(application, appInfo);
            
            return application;
        } catch (Exception e) {
            Slog.e(TAG, "Error creating application: " + e.getMessage());
            return null;
        }
    }
    
    
    private void ensureApplicationBaseContext(Application application, android.content.pm.ApplicationInfo appInfo) {
        try {
            
            if (application.getBaseContext() != null) {
                Slog.d(TAG, "Application already has base context: " + appInfo.className);
                return;
            }
            
            
            Context packageContext = createPackageContext(appInfo);
            if (packageContext == null) {
                Slog.w(TAG, "Could not create package context for application: " + appInfo.className + ", using fallback");
                
                packageContext = createFallbackContext(appInfo.packageName);
            }
            
            
            if (packageContext == null) {
                Slog.e(TAG, "Failed to create any context for application: " + appInfo.className);
                return;
            }
            
            
            try {
                Method attachBaseContext = Application.class.getDeclaredMethod("attachBaseContext", Context.class);
                attachBaseContext.setAccessible(true);
                attachBaseContext.invoke(application, packageContext);
                Slog.d(TAG, "Successfully attached base context to application: " + appInfo.className);
            } catch (Exception e) {
                Slog.w(TAG, "Could not attach base context to application: " + e.getMessage());
            }
            
        } catch (Exception e) {
            Slog.e(TAG, "Error ensuring application base context: " + e.getMessage());
        }
    }
    
    
    private Context createFallbackContext(String packageName) {
        try {
            Context baseContext = BlackBoxCore.getContext();
            if (baseContext == null) {
                Slog.e(TAG, "BlackBoxCore.getContext() is null, cannot create fallback context");
                return null;
            }
            
            
            return new ContextWrapper(baseContext) {
                @Override
                public String getPackageName() {
                    return packageName;
                }
                
                @Override
                public android.content.pm.PackageManager getPackageManager() {
                    try {
                        return baseContext.getPackageManager();
                    } catch (Exception e) {
                        Slog.w(TAG, "Error getting package manager from base context: " + e.getMessage());
                        return null;
                    }
                }
                
                @Override
                public android.content.res.Resources getResources() {
                    try {
                        return baseContext.getResources();
                    } catch (Exception e) {
                        Slog.w(TAG, "Error getting resources from base context: " + e.getMessage());
                        try {
                            return android.content.res.Resources.getSystem();
                        } catch (Exception e2) {
                            Slog.e(TAG, "Error getting system resources: " + e2.getMessage());
                            return null;
                        }
                    }
                }
                
                @Override
                public ClassLoader getClassLoader() {
                    try {
                        return baseContext.getClassLoader();
                    } catch (Exception e) {
                        Slog.w(TAG, "Error getting class loader from base context: " + e.getMessage());
                        try {
                            return ClassLoader.getSystemClassLoader();
                        } catch (Exception e2) {
                            Slog.e(TAG, "Error getting system class loader: " + e2.getMessage());
                            return null;
                        }
                    }
                }
                
                @Override
                public Context getApplicationContext() {
                    try {
                        return baseContext.getApplicationContext();
                    } catch (Exception e) {
                        Slog.w(TAG, "Error getting application context from base context: " + e.getMessage());
                        return this;
                    }
                }
            };
        } catch (Exception e) {
            Slog.e(TAG, "Failed to create fallback context for " + packageName + ": " + e.getMessage());
            return null;
        }
    }
    
    
    private List<android.content.pm.ProviderInfo> getProviderInfoList(Object data) {
        try {
            
            if (data != null) {
                try {
                    
                    Method getProvidersMethod = data.getClass().getMethod("getProviders");
                    List<ProviderInfo> providers = (List<ProviderInfo>) getProvidersMethod.invoke(data);
                    if (providers != null) {
                        return providers;
                    }
                } catch (Exception e) {
                    Slog.w(TAG, "Error getting providers from custom data object: " + e.getMessage());
                }
            }
            
            
            return new ArrayList<>();
        } catch (Exception e) {
            Slog.e(TAG, "Error getting provider info list", e);
            return new ArrayList<>();
        }
    }
    
    
    private void installContentProvider(Application application, android.content.pm.ProviderInfo providerInfo) {
        try {

            if (application == null) {
                Slog.w(TAG, "Application is null, cannot install content provider: " + providerInfo.name);
                return;
            }

            // Skip known anti-virtual-environment detection providers.
            // These providers detect the sandbox and call System.exit() to kill the app.
            // By skipping them, the app continues to run normally.
            if (providerInfo.name != null && isAntiDetectProvider(providerInfo.name)) {
                Slog.w(TAG, "Skipping anti-detect ContentProvider: " + providerInfo.name);
                return;
            }

            ClassLoader classLoader = application.getClassLoader();
            if (classLoader == null) {
                Slog.w(TAG, "Application class loader is null, using system class loader for: " + providerInfo.name);
                classLoader = ClassLoader.getSystemClassLoader();
            }

            android.content.ContentProvider provider = (android.content.ContentProvider) classLoader
                .loadClass(providerInfo.name).newInstance();

            provider.attachInfo(application, providerInfo);

            Slog.d(TAG, "Content provider installed: " + providerInfo.name);

        } catch (Exception e) {
            Slog.e(TAG, "Error installing content provider " + providerInfo.name, e);
        }
    }

    /**
     * Check if a ContentProvider is a known anti-virtual-environment detector.
     * These providers detect sandboxed environments and force-kill the app.
     */
    private static boolean isAntiDetectProvider(String className) {
        String lower = className.toLowerCase();
        // Meituan Hades anti-cheat
        return lower.contains("hades")
                || lower.contains("ztuni")
                // Douyin/TikTok security
                || lower.contains("securityguard")
                || lower.contains("avdetector")
                // Common detection patterns
                || lower.contains("virtualdetect")
                || lower.contains("sandboxdetect")
                || lower.contains("emulatordetect")
                || lower.contains("fridadetect")
                || lower.contains("hookdetect")
                || lower.contains("xposeddetect")
                || lower.contains("magiskdetect");
    }
    
    
    private void setApplication(Application application) {
        try {
            mInitialApplication = application;
            BRActivityThread.get(BlackBoxCore.mainThread())._set_mInitialApplication(application);
            Slog.d(TAG, "Application set in ActivityThread successfully");
        } catch (Exception e) {
            Slog.e(TAG, "Error setting application in ActivityThread", e);
        }
    }

    private void handleSecurityException(SecurityException se, String packageName, String processName, Context packageContext) {
        Slog.w(TAG, "Handling SecurityException for " + packageName);
        
        
        try {
                            Application basicApp = createMinimalApplication(packageContext, packageName);
            if (basicApp != null) {
                mInitialApplication = basicApp;
                BRActivityThread.get(BlackBoxCore.mainThread())._set_mInitialApplication(mInitialApplication);
                ContextCompat.fix(mInitialApplication);
                
                
                Slog.w(TAG, "Created basic application, skipping problematic operations");
                return;
            }
        } catch (Exception e) {
            Slog.e(TAG, "Failed to create basic application after SecurityException: " + e.getMessage());
        }
        
        
        throw new RuntimeException("Unable to handle SecurityException", se);
    }

    private void installProvidersWithErrorHandling(Context context, String processName, List<ProviderInfo> providers) {
        long origId = Binder.clearCallingIdentity();
        try {
            for (ProviderInfo providerInfo : providers) {
                try {
                    if (processName.equals(providerInfo.processName) ||
                            providerInfo.processName.equals(context.getPackageName()) || providerInfo.multiprocess) {
                        installProvider(BlackBoxCore.mainThread(), context, providerInfo, null);
                    }
                } catch (SecurityException se) {
                    Slog.w(TAG, "SecurityException installing provider " + providerInfo.name + ": " + se.getMessage());
                    
                } catch (Throwable t) {
                    Slog.w(TAG, "Error installing provider " + providerInfo.name + ": " + t.getMessage());
                    
                }
            }
        } finally {
            Binder.restoreCallingIdentity(origId);
            try {
                ContentProviderDelegate.init();
            } catch (Exception e) {
                Slog.w(TAG, "Error initializing ContentProviderDelegate: " + e.getMessage());
            }
        }
    }

    public static Context createPackageContext(ApplicationInfo info) {
        try {
            return BlackBoxCore.getContext().createPackageContext(info.packageName,
                    Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
        } catch (Exception e) {
            e.printStackTrace();
        }
        return null;
    }

    
    private static Context createMinimalPackageContext(ApplicationInfo info) {
        try {
            
            Context baseContext = BlackBoxCore.getContext();
            
            
            try {
                Context packageContext = baseContext.createPackageContext(info.packageName, 0);
                if (packageContext != null) {
                    Slog.d(TAG, "Successfully created package context with minimal flags for " + info.packageName);
                    return packageContext;
                }
            } catch (Exception e) {
                Slog.w(TAG, "Failed to create package context with minimal flags for " + info.packageName + ": " + e.getMessage());
            }
            
            
            try {
                Context packageContext = baseContext.createPackageContext(info.packageName, Context.CONTEXT_IGNORE_SECURITY);
                if (packageContext != null) {
                    Slog.d(TAG, "Successfully created package context with ignore security for " + info.packageName);
                    return packageContext;
                }
            } catch (Exception e) {
                Slog.w(TAG, "Failed to create package context with ignore security for " + info.packageName + ": " + e.getMessage());
            }
            
            
            try {
                Context packageContext = baseContext.createPackageContext(info.packageName, Context.CONTEXT_INCLUDE_CODE);
                if (packageContext != null) {
                    Slog.d(TAG, "Successfully created package context with include code for " + info.packageName);
                    return packageContext;
                }
            } catch (Exception e) {
                Slog.w(TAG, "Failed to create package context with include code for " + info.packageName + ": " + e.getMessage());
            }
            
        } catch (Exception e) {
            Slog.e(TAG, "Failed to create minimal package context for " + info.packageName + ": " + e.getMessage());
        }
        
        
        Slog.w(TAG, "Using base context as fallback for " + info.packageName);
        return createWrappedBaseContext(info.packageName);
    }

    
    private static Context createWrappedBaseContext(String packageName) {
        try {
            Context baseContext = BlackBoxCore.getContext();
            
            
            return new ContextWrapper(baseContext) {
                @Override
                public String getPackageName() {
                    return packageName;
                }
                
                @Override
                public PackageManager getPackageManager() {
                    return baseContext.getPackageManager();
                }
                
                @Override
                public Resources getResources() {
                    return baseContext.getResources();
                }
                
                @Override
                public ClassLoader getClassLoader() {
                    return baseContext.getClassLoader();
                }
                
                @Override
                public Context getApplicationContext() {
                    return baseContext.getApplicationContext();
                }
            };
        } catch (Exception e) {
            Slog.e(TAG, "Failed to create wrapped base context for " + packageName + ": " + e.getMessage());
            
            return BlackBoxCore.getContext();
        }
    }

    private void installProviders(Context context, String processName, List<ProviderInfo> provider) {
        long origId = Binder.clearCallingIdentity();
        try {
            for (ProviderInfo providerInfo : provider) {
                try {
                    // Skip known anti-virtual-environment detection providers.
                    if (providerInfo.name != null && isAntiDetectProvider(providerInfo.name)) {
                        Slog.w(TAG, "Skipping anti-detect ContentProvider: " + providerInfo.name);
                        continue;
                    }
                    if (processName.equals(providerInfo.processName) ||
                            providerInfo.processName.equals(context.getPackageName()) || providerInfo.multiprocess) {
                        installProvider(BlackBoxCore.mainThread(), context, providerInfo, null);
                    }
                } catch (Throwable ignored) {
                }
            }
        } finally {
            Binder.restoreCallingIdentity(origId);
            ContentProviderDelegate.init();
        }
    }

    public Object getPackageInfo() {
        return mBoundApplication.info;
    }

    public static void installProvider(Object mainThread, Context context, ProviderInfo providerInfo, Object holder) throws Throwable {
        Method installProvider = Reflector.findMethodByFirstName(mainThread.getClass(), "installProvider");
        if (installProvider != null) {
            installProvider.setAccessible(true);
            installProvider.invoke(mainThread, context, holder, providerInfo, false, true, true);
        }
    }



    @Override
    public IBinder getActivityThread() {
        return BRActivityThread.get(BlackBoxCore.mainThread()).getApplicationThread();
    }

    @Override
    public void bindApplication() {
        if (!isInit()) {
            bindApplication(getAppPackageName(), getAppProcessName());
        }
    }

    @Override
    public void stopService(Intent intent) {
        AppServiceDispatcher.get().stopService(intent);
    }

    @Override
    public void restartJobService(String selfId) throws RemoteException {

    }

    @Override
    public IBinder acquireContentProviderClient(ProviderInfo providerInfo) throws RemoteException {
        if (!isInit()) {
            bindApplication(BActivityThread.getAppConfig().packageName, BActivityThread.getAppConfig().processName);
        }
        String[] split = providerInfo.authority.split(";");
        for (String auth : split) {
            ContentProviderClient contentProviderClient = BlackBoxCore.getContext()
                    .getContentResolver().acquireContentProviderClient(auth);
            IInterface iInterface = BRContentProviderClient.get(contentProviderClient).mContentProvider();
            if (iInterface == null)
                continue;
            return iInterface.asBinder();
        }
        return null;
    }

    @Override
    public IBinder peekService(Intent intent) {
        return AppServiceDispatcher.get().peekService(intent);
    }

    @Override
    public void finishActivity(final IBinder token) {
        mH.post(() -> {
            Map<IBinder, Object> activities = BRActivityThread.get(BlackBoxCore.mainThread()).mActivities();
            if (activities.isEmpty())
                return;
            Object clientRecord = activities.get(token);
            if (clientRecord == null)
                return;
            Activity activity = getActivityByToken(token);

            while (activity.getParent() != null) {
                activity = activity.getParent();
            }

            int resultCode = BRActivity.get(activity).mResultCode();
            Intent resultData = BRActivity.get(activity).mResultData();
            ActivityManagerCompat.finishActivity(token, resultCode, resultData);
            BRActivity.get(activity)._set_mFinished(true);
        });
    }

    @Override
    public void handleNewIntent(final IBinder token, final Intent intent) {
        mH.post(() -> {
            Intent newIntent;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                newIntent = BRReferrerIntent.get()._new(intent, BlackBoxCore.getHostPkg());
            } else {
                newIntent = intent;
            }
            Object mainThread = BlackBoxCore.mainThread();
            if (BRActivityThread.get(BlackBoxCore.mainThread())._check_performNewIntents(null, null) != null) {
                BRActivityThread.get(mainThread).performNewIntents(
                        token,
                        Collections.singletonList(newIntent)
                );
            } else if (BRActivityThreadNMR1.get(mainThread)._check_performNewIntents(null, null, false) != null) {
                BRActivityThreadNMR1.get(mainThread).performNewIntents(
                        token,
                        Collections.singletonList(newIntent),
                        true);
            } else if (BRActivityThreadQ.get(mainThread)._check_handleNewIntent(null, null) != null) {
                BRActivityThreadQ.get(mainThread).handleNewIntent(token, Collections.singletonList(newIntent));
            }
        });
    }

    @Override
    public void scheduleReceiver(ReceiverData data) throws RemoteException {
        // v1.0.170: BROADCAST GATE (guest প্রান্ত) — SCREEN_ON/OFF যদি
        // অন্য কোনো পথে এখানে পৌঁছেও যায়, guest receiver চালানো হয়
        // না, প্রসেস ঘুমন্ত থাকলে তাকে জাগানোও (bindApplication) হয়
        // না; chain সঙ্গে সঙ্গে finish হয়। কারণ উপরে
        // ProxyBroadcastReceiver-এর .170 নোটে। mH.post-এর ভেতরে গিয়ে
        // main thread-এর ব্যস্ততার ওপর finish নির্ভর করলে ঠিক সেই
        // ANR-টাই ফিরে আসে (.169 MainStallStack: guest main thread
        // নিজের কাজে 6–7s আটকে ছিল)।
        try {
            String gateAction = data.intent != null ? data.intent.getAction() : null;
            if (Intent.ACTION_SCREEN_ON.equals(gateAction)
                    || Intent.ACTION_SCREEN_OFF.equals(gateAction)) {
                BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(),
                        "BcastGate: dropped at guest action=" + gateAction
                                + " pkg=" + getAppPackageName() + " user=" + getUserId());
                try {
                    BroadcastReceiver.PendingResult gatePr = data.data.build();
                    if (gatePr != null) {
                        gatePr.finish();
                    }
                } catch (Throwable ignored) { }
                try {
                    BlackBoxCore.getBActivityManager().finishBroadcast(data.data);
                } catch (Throwable ignored) { }
                return;
            }
        } catch (Throwable ignored) { }
        if (!isInit()) {
            bindApplication();
        }
        // v1.0.162: FcmReg ডেলিভারি ট্রেস (শুধু প্রমাণ — আচরণে কোনো
        // বদল নয়)। C2DM REGISTRATION (রেজিস্ট্রেশনের ফলাফল) বা
        // RECEIVE (আসল FCM মেসেজ) intent guest প্রসেসে ডেলিভারির
        // জন্য এখানে পৌঁছালেই এই লাইন — এটাই শৃঙ্খলের শেষ ধাপ।
        // আগের জালগুলো অন্য ধাপ ধরে: PushRx = raw broadcast
        // :black-এর proxy receiver-এ আসা, PushBcast/FcmReg(.159) =
        // guest broadcast পাঠানো। এখানে লাইন না থাকলে REGISTRATION/
        // RECEIVE guest-এর দরজা পর্যন্তই পৌঁছায়নি; লাইন থাকলে
        // ডেলিভারি ঘটেছে এবং সমস্যা তার পরের ধাপে (receiver-এর
        // ভেতরে)। mH.post-এর আগেই লেখা হয়, যাতে onReceive-এর
        // মধ্যে প্রসেস মরলেও চেষ্টাটা রেকর্ডে থাকে।
        try {
            String action = data.intent != null ? data.intent.getAction() : null;
            if ("com.google.android.c2dm.intent.REGISTRATION".equals(action)
                    || "com.google.android.c2dm.intent.RECEIVE".equals(action)) {
                BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(),
                        "FcmReg: delivered to=" + getAppPackageName()
                                + " user=" + getUserId()
                                + " receiver=" + (data.activityInfo != null ? data.activityInfo.name : null)
                                + " action=" + action);
            }
        } catch (Throwable ignored) { }
        mH.post(() -> {
            BroadcastReceiver mReceiver = null;
            Intent intent = data.intent;
            ActivityInfo activityInfo = data.activityInfo;
            BroadcastReceiver.PendingResult pendingResult = data.data.build();

            try {
                Context baseContext = mInitialApplication.getBaseContext();
                ClassLoader classLoader = baseContext.getClassLoader();
                intent.setExtrasClassLoader(classLoader);

                mReceiver = (BroadcastReceiver) classLoader.loadClass(activityInfo.name).newInstance();
                BRBroadcastReceiver.get(mReceiver).setPendingResult(pendingResult);
                mReceiver.onReceive(baseContext, intent);
                BroadcastReceiver.PendingResult finish = BRBroadcastReceiver.get(mReceiver).getPendingResult();
                if (finish != null) {
                    finish.finish();
                }
                BlackBoxCore.getBActivityManager().finishBroadcast(data.data);
            } catch (Throwable throwable) {
                throwable.printStackTrace();
                Slog.e(TAG,
                        "Error receiving broadcast " + intent
                                + " in " + mReceiver);
                // v1.0.166: guest receiver exception ছুড়লে broadcast
                // খোলা থেকে যেত — PendingResult finish হতো না,
                // :black-এর record-ও ঝুলে থাকত; সিস্টেমের চোখে
                // broadcast শেষই হয়নি → ANR (.165 AnrExit-এর :p0/:p1
                // SCREEN_OFF রেকর্ড এই প্যাটার্নের)। DualSpaceLivre-এর
                // হুবহু সমাধান: catch-এও pendingResult.finish() +
                // finishBroadcast() — দুটোই guarded।
                try {
                    pendingResult.finish();
                } catch (Throwable ignored) {
                }
                try {
                    BlackBoxCore.getBActivityManager().finishBroadcast(data.data);
                } catch (Throwable ignored) {
                }
            }
        });
    }

    public static Activity getActivityByToken(IBinder token) {
        Map<IBinder, Object> iBinderObjectMap =
                BRActivityThread.get(BlackBoxCore.mainThread()).mActivities();
        return BRActivityThreadActivityClientRecord.get(iBinderObjectMap.get(token)).activity();
    }

    private void onBeforeCreateApplication(String packageName, String processName, Context context) {
        for (AppLifecycleCallback appLifecycleCallback : BlackBoxCore.get().getAppLifecycleCallbacks()) {
            appLifecycleCallback.beforeCreateApplication(packageName, processName, context, BActivityThread.getUserId());
        }
    }

    private void onBeforeApplicationOnCreate(String packageName, String processName, Application application) {
        for (AppLifecycleCallback appLifecycleCallback : BlackBoxCore.get().getAppLifecycleCallbacks()) {
            appLifecycleCallback.beforeApplicationOnCreate(packageName, processName, application, BActivityThread.getUserId());
        }
    }

    private void onAfterApplicationOnCreate(String packageName, String processName, Application application) {
        for (AppLifecycleCallback appLifecycleCallback : BlackBoxCore.get().getAppLifecycleCallbacks()) {
            appLifecycleCallback.afterApplicationOnCreate(packageName, processName, application, BActivityThread.getUserId());
        }
    }

    // Lab 1.0.198: guest crash capture. Phone verdict on 1.0.197:
    // Gemini "crashes", nothing visible. The host handler installed
    // in ClonerApp.onCreate runs BEFORE the guest Application, so a
    // guest that installs its own handler replaces it and the crash
    // is lost. Re-wrap AFTER guest onCreate (Lab host only): append
    // the stack to host cacheDir/lab_crashes.txt, which Lab
    // Diagnostics reads, then delegate to the previous handler so
    // guest/host crash behaviour is unchanged.
    private static volatile boolean sLabCrashCaptureInstalled = false;

    private void installLabCrashCapture(final String packageName, final String processName) {
        try {
            Context host = top.niunaijun.blackbox.BlackBoxCore.getContext();
            if (host == null || !host.getPackageName().endsWith(".lab")) return;
            if (sLabCrashCaptureInstalled) return;
            sLabCrashCaptureInstalled = true;
            final File crashFile = new File(host.getCacheDir(), "lab_crashes.txt");
            final Thread.UncaughtExceptionHandler previous =
                    Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
                try {
                    java.io.StringWriter sw = new java.io.StringWriter();
                    throwable.printStackTrace(new java.io.PrintWriter(sw));
                    String entry = "\n=== " + new java.util.Date()
                            + " guest=" + packageName + " process=" + processName
                            + " thread=" + thread.getName() + " ===\n" + sw;
                    synchronized (BActivityThread.class) {
                        String prev = "";
                        if (crashFile.exists() && crashFile.length() > 0) {
                            byte[] buf = new byte[(int) Math.min(crashFile.length(), 32768)];
                            try (FileInputStream in = new FileInputStream(crashFile)) {
                                long skip = crashFile.length() - buf.length;
                                if (skip > 0) in.skip(skip);
                                int read = in.read(buf);
                                if (read > 0) prev = new String(buf, 0, read, StandardCharsets.UTF_8);
                            }
                        }
                        try (FileOutputStream out = new FileOutputStream(crashFile, false)) {
                            out.write((prev + entry).getBytes(StandardCharsets.UTF_8));
                        }
                    }
                } catch (Throwable ignored) { }
                if (previous != null) previous.uncaughtException(thread, throwable);
            });
        } catch (Throwable ignored) { }
    }

    
    public static void ensureActivityContext(Activity activity) {
        if (activity == null) {
            return;
        }
        
        try {
            
            Context currentContext = activity.getBaseContext();
            if (currentContext != null) {
                Slog.d(TAG, "Activity already has context: " + activity.getClass().getName());
                return;
            }
            
            Slog.w(TAG, "Activity has null context, ensuring valid context: " + activity.getClass().getName());
            
            
            Context validContext = null;
            try {
                validContext = getApplication();
                if (validContext == null) {
                    validContext = BlackBoxCore.getContext();
                }
            } catch (Exception e) {
                Slog.w(TAG, "Could not get application context: " + e.getMessage());
                validContext = BlackBoxCore.getContext();
            }
            
            if (validContext != null) {
                
                try {
                    Context packageContext = validContext.createPackageContext(
                        activity.getPackageName(),
                        Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY
                    );
                    
                    
                    java.lang.reflect.Method attachBaseContext = Activity.class.getDeclaredMethod("attachBaseContext", Context.class);
                    attachBaseContext.setAccessible(true);
                    attachBaseContext.invoke(activity, packageContext);
                    Slog.d(TAG, "Successfully attached package context to activity: " + activity.getClass().getName());
                } catch (Exception e) {
                    Slog.w(TAG, "Could not attach base context to activity: " + e.getMessage());
                }
            }
        } catch (Exception e) {
            Slog.e(TAG, "Error ensuring activity context: " + e.getMessage());
        }
    }

    
    public static void hookActivityThread() {
        try {
            
            Object activityThread = BlackBoxCore.mainThread();
            if (activityThread != null) {
                
                Instrumentation instrumentation = BRActivityThread.get(activityThread).mInstrumentation();
                if (instrumentation != null) {
                    Slog.d(TAG, "Found ActivityThread instrumentation, ensuring it's our AppInstrumentation");
                    
                    
                    if (!(instrumentation instanceof AppInstrumentation)) {
                        Slog.w(TAG, "ActivityThread instrumentation is not our AppInstrumentation, attempting to replace");
                        
                        
                        try {
                            AppInstrumentation appInstrumentation = AppInstrumentation.get();
                            appInstrumentation.injectHook();
                            Slog.d(TAG, "Successfully replaced ActivityThread instrumentation with AppInstrumentation");
                        } catch (Exception e) {
                            Slog.w(TAG, "Could not replace ActivityThread instrumentation: " + e.getMessage());
                        }
                    } else {
                        Slog.d(TAG, "ActivityThread instrumentation is already our AppInstrumentation");
                    }
                } else {
                    Slog.w(TAG, "ActivityThread instrumentation is null");
                }
            } else {
                Slog.w(TAG, "ActivityThread is null");
            }
        } catch (Exception e) {
            Slog.e(TAG, "Error hooking ActivityThread: " + e.getMessage());
        }
    }

    
    private Application createMinimalApplication(Context packageContext, String packageName) {
        try {
            Slog.d(TAG, "Creating minimal application for " + packageName);
            
            
            Application app = new Application() {
                @Override
                public void onCreate() {
                    super.onCreate();
                    Slog.d(TAG, "Minimal application onCreate called for " + packageName);
                }
                
                @Override
                public String getPackageName() {
                    return packageName;
                }
                
                @Override
                public Context getApplicationContext() {
                    return this;
                }
            };
            
            
            if (packageContext != null) {
                try {
                    Method attachBaseContext = Application.class.getDeclaredMethod("attachBaseContext", Context.class);
                    attachBaseContext.setAccessible(true);
                    attachBaseContext.invoke(app, packageContext);
                    Slog.d(TAG, "Successfully attached base context to minimal application for " + packageName);
                } catch (Exception e) {
                    Slog.w(TAG, "Could not attach base context to minimal application: " + e.getMessage());
                }
            } else {
                Slog.w(TAG, "Package context is null, cannot attach base context to minimal application");
            }
            
            Slog.d(TAG, "Minimal application created successfully for " + packageName);
            return app;
        } catch (Exception e) {
            Slog.e(TAG, "Error creating minimal application for " + packageName, e);
            return null;
        }
    }

    public static class AppBindData {
        String processName;
        ApplicationInfo appInfo;
        List<ProviderInfo> providers;
        Object info;
    }
}
