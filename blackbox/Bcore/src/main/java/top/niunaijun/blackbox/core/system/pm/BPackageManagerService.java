package top.niunaijun.blackbox.core.system.pm;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PackageParser;
import android.content.pm.ProviderInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Binder;
import android.os.RemoteException;
import android.text.TextUtils;

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.GmsCore;
import top.niunaijun.blackbox.core.GmsHidePolicy;
import top.niunaijun.blackbox.core.env.BEnvironment;
import top.niunaijun.blackbox.core.system.BProcessManagerService;
import top.niunaijun.blackbox.core.system.ISystemService;
import top.niunaijun.blackbox.core.system.ProcessRecord;
import top.niunaijun.blackbox.core.system.notification.BNotificationManagerService;
import top.niunaijun.blackbox.core.system.user.BUserHandle;
import top.niunaijun.blackbox.core.system.user.BUserInfo;
import top.niunaijun.blackbox.core.system.user.BUserManagerService;
import top.niunaijun.blackbox.entity.pm.InstallOption;
import top.niunaijun.blackbox.entity.pm.InstallResult;
import top.niunaijun.blackbox.entity.pm.InstalledPackage;
import top.niunaijun.blackbox.utils.AbiUtils;
import top.niunaijun.blackbox.utils.FileUtils;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.compat.PackageParserCompat;


import static android.content.pm.PackageManager.MATCH_DIRECT_BOOT_UNAWARE;



public class BPackageManagerService extends IBPackageManagerService.Stub implements ISystemService {
    public static final String TAG = "BPackageManagerService";
    public static BPackageManagerService sService = new BPackageManagerService();
    private final Settings mSettings = new Settings();
    private final ComponentResolver mComponentResolver;
    private static final BUserManagerService sUserManager = BUserManagerService.get();
    private final List<PackageMonitor> mPackageMonitors = new ArrayList<>();

    final Map<String, BPackageSettings> mPackages = mSettings.mPackages;
    final Object mInstallLock = new Object();

    public static BPackageManagerService get() {
        return sService;
    }

    // v1.0.175: GMS-hide experiment - see GmsHidePolicy. The calling
    // guest is identified from the Binder calling pid's ProcessRecord
    // (the same lookup getPackagesForUid() already uses). In-process
    // engine calls (ActiveServices, BAMS) and host-UI calls have no
    // guest record -> caller null -> nothing is hidden, so the
    // engine's own resolution and the GMS clone itself are never
    // affected. isInstalled() is deliberately NOT filtered:
    // BindServiceCommon's unresolved-virtual path relies on it to
    // return a silent bind failure (0) instead of falling through
    // to the real AMS.
    private String getCallingGuestPackage175() {
        try {
            ProcessRecord record = BProcessManagerService.get()
                    .findProcessByPid(Binder.getCallingPid());
            if (record != null) {
                return record.getPackageName();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private boolean isHiddenForCaller175(String targetPkg, String query) {
        String caller = getCallingGuestPackage175();
        if (!GmsHidePolicy.isHiddenFor(caller, targetPkg)) {
            return false;
        }
        GmsHidePolicy.traceHide(caller, targetPkg, query);
        return true;
    }

    private List<ResolveInfo> filterHiddenResolves175(List<ResolveInfo> list, String query) {
        if (list == null || list.isEmpty()) {
            return list;
        }
        String caller = getCallingGuestPackage175();
        if (caller == null || !GmsHidePolicy.HIDE_CALLERS.contains(caller)) {
            return list;
        }
        List<ResolveInfo> out = null;
        for (int i = 0; i < list.size(); i++) {
            ResolveInfo ri = list.get(i);
            String pkg = null;
            if (ri != null) {
                if (ri.serviceInfo != null) {
                    pkg = ri.serviceInfo.packageName;
                } else if (ri.activityInfo != null) {
                    pkg = ri.activityInfo.packageName;
                } else if (ri.providerInfo != null) {
                    pkg = ri.providerInfo.packageName;
                }
            }
            if (GmsHidePolicy.isHiddenFor(caller, pkg)) {
                GmsHidePolicy.traceHide(caller, pkg, query);
                if (out == null) {
                    out = new ArrayList<>(list.subList(0, i));
                }
            } else if (out != null) {
                out.add(ri);
            }
        }
        return out != null ? out : list;
    }

    public BPackageManagerService() {
        mComponentResolver = new ComponentResolver();
        IntentFilter filter = new IntentFilter();
        filter.addAction("android.intent.action.PACKAGE_ADDED");
        filter.addAction("android.intent.action.PACKAGE_REMOVED");
        filter.addDataScheme("package");
        BlackBoxCore.getContext()
                .registerReceiver(mPackageChangedHandler, filter);
    }

    // v1.0.160: PACKAGE_ADDED/REMOVED broadcasts arrive on the main thread, and a full
    // scanPackage() there blocked it for 5-6.5s (see the .159 smart report MainStall
    // stacks through this receiver), producing the recurring "CloneMe isn't responding"
    // popup. The scan now runs on a dedicated daemon thread; bursts of broadcasts are
    // coalesced into at most one extra pass.
    private static final ExecutorService sPkgScanExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "PkgScan");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean mScanRunning = new AtomicBoolean(false);
    private volatile boolean mScanAgain = false;

    private void schedulePackageScan() {
        mScanAgain = true;
        if (mScanRunning.compareAndSet(false, true)) {
            sPkgScanExecutor.execute(() -> {
                try {
                    while (mScanAgain) {
                        mScanAgain = false;
                        long start = System.currentTimeMillis();
                        try {
                            mSettings.scanPackage();
                        } catch (Throwable e) {
                            e.printStackTrace();
                        }
                        BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(),
                                "PkgScan: off-main done elapsed=" + (System.currentTimeMillis() - start) + "ms");
                    }
                } finally {
                    mScanRunning.set(false);
                    if (mScanAgain) {
                        schedulePackageScan();
                    }
                }
            });
        }
    }

    private final BroadcastReceiver mPackageChangedHandler = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (!TextUtils.isEmpty(action)) {
                if ("android.intent.action.PACKAGE_ADDED".equals(action) || "android.intent.action.PACKAGE_REMOVED".equals(action)) {
                    schedulePackageScan();
                }
            }
        }
    };

    @Override
    public ApplicationInfo getApplicationInfo(String packageName, int flags, int userId) {
        if (!sUserManager.exists(userId)) return null;
        if (isHiddenForCaller175(packageName, "getApplicationInfo")) return null;
        if (Objects.equals(packageName, BlackBoxCore.getHostPkg())) {
            try {
                return BlackBoxCore.getPackageManager().getApplicationInfo(packageName, flags);
            } catch (PackageManager.NameNotFoundException e) {
                e.printStackTrace();
            }
            return null;
        }
        flags = updateFlags(flags, userId);
        
        synchronized (mPackages) {
            
            BPackageSettings ps = mPackages.get(packageName);
            if (ps != null) {
                BPackage p = ps.pkg;
                return PackageManagerCompat.generateApplicationInfo(p, flags, ps.readUserState(userId), userId);
            }
        }
        return null;
    }

    @Override
    public ResolveInfo resolveService(Intent intent, int flags, String resolvedType, int userId) {
        if (!sUserManager.exists(userId)) return null;
        String targetPkg175 = intent.getComponent() != null
                ? intent.getComponent().getPackageName() : intent.getPackage();
        if (isHiddenForCaller175(targetPkg175, "resolveService")) return null;
        List<ResolveInfo> query = queryIntentServicesInternal(
                intent, resolvedType, flags, userId);
        if (query != null) {
            if (query.size() >= 1) {
                
                
                return query.get(0);
            }
        }
        return null;
    }

    private List<ResolveInfo> queryIntentServicesInternal(Intent intent, String resolvedType, int flags, int userId) {
        ComponentName comp = intent.getComponent();
        if (comp == null) {
            if (intent.getSelector() != null) {
                intent = intent.getSelector();
                comp = intent.getComponent();
            }
        }
        if (comp != null) {
            final List<ResolveInfo> list = new ArrayList<>(1);
            final ServiceInfo si = getServiceInfo(comp, flags, userId);
            if (si != null) {
                
                
                
                
                final ResolveInfo ri = new ResolveInfo();
                ri.serviceInfo = si;
                list.add(ri);
            }
            return list;
        }

        
        synchronized (mPackages) {
            String pkgName = intent.getPackage();
            if (pkgName != null) {
                BPackageSettings bPackageSettings = mPackages.get(pkgName);
                if (bPackageSettings != null) {
                    final BPackage pkg = bPackageSettings.pkg;
                    return filterHiddenResolves175(mComponentResolver.queryServices(intent, resolvedType, flags, pkg.services,
                            userId), "queryIntentServices");
                }
            } else {
               return filterHiddenResolves175(mComponentResolver.queryServices(intent, resolvedType, flags, userId), "queryIntentServices");
            }
            return Collections.emptyList();
        }
    }

    @Override
    public ResolveInfo resolveActivity(Intent intent, int flags, String resolvedType, int userId) {
        if (!sUserManager.exists(userId)) return null;
        List<ResolveInfo> resolves = queryIntentActivities(intent, resolvedType, flags, userId);
        return chooseBestActivity(intent, resolvedType, flags, resolves);
    }

    @Override
    public ProviderInfo resolveContentProvider(String authority, int flags, int userId) {
        if (!sUserManager.exists(userId)) return null;
        ProviderInfo providerInfo = mComponentResolver.queryProvider(authority, flags, userId);
        if (providerInfo != null
                && isHiddenForCaller175(providerInfo.packageName, "resolveContentProvider")) {
            return null;
        }
        return providerInfo;
    }

    @Override
    public ResolveInfo resolveIntent(Intent intent, String resolvedType, int flags, int userId) {
        if (!sUserManager.exists(userId)) return null;
        List<ResolveInfo> resolves = queryIntentActivities(intent, resolvedType, flags, userId);
        return chooseBestActivity(intent, resolvedType, flags, resolves);
    }

    private ResolveInfo chooseBestActivity(Intent intent, String resolvedType,
                                           int flags, List<ResolveInfo> query) {
        if (query != null) {
            final int N = query.size();
            if (N == 1) {
                return query.get(0);
            } else if (N > 1) {
                
                
                ResolveInfo r0 = query.get(0);
                ResolveInfo r1 = query.get(1);
                
                
                if (r0.priority != r1.priority
                        || r0.preferredOrder != r1.preferredOrder
                        || r0.isDefault != r1.isDefault) {
                    return query.get(0);
                }
                // v1.0.142: tied multi-match (e.g. the Facebook -> Messenger
                // handoff intent) — AOSP would show a resolver, but this path
                // has none; returning null dropped the launch entirely.
                // Take the first match instead.
                return query.get(0);
            }
        }
        return null;
    }

    private List<ResolveInfo> queryIntentActivities(Intent intent,
                                                    String resolvedType, int flags, int userId) {
        ComponentName comp = intent.getComponent();
        if (comp == null) {
            if (intent.getSelector() != null) {
                intent = intent.getSelector();
                comp = intent.getComponent();
            }
        }

        if (comp != null) {
            final List<ResolveInfo> list = new ArrayList<>(1);
            final ActivityInfo ai = getActivity(comp, flags, userId);
            if (ai != null) {
                
                
                
                
                final ResolveInfo ri = new ResolveInfo();
                ri.activityInfo = ai;
                list.add(ri);
                return list;
            }
        }

        
        synchronized (mPackages) {
            return mComponentResolver.queryActivities(intent, resolvedType, flags, userId);
        }
    }

    @Override
    public List<ResolveInfo> queryIntentServices(
            Intent intent, int flags, int userId) {
        final String resolvedType = intent.resolveTypeIfNeeded(BlackBoxCore.getContext().getContentResolver());
        return this.queryIntentServicesInternal(intent, resolvedType, flags, userId);
    }

    private ActivityInfo getActivity(ComponentName component, int flags,
                                     int userId) {
        flags = updateFlags(flags, userId);
        synchronized (mPackages) {
            BPackage.Activity a = mComponentResolver.getActivity(component);

            if (a != null) {
                BPackageSettings ps = mSettings.mPackages.get(component.getPackageName());
                if (ps == null) return null;
                // activity-alias হলে টার্গেট অ্যাক্টিভিটিতে resolve করো — alias
                // নামে কোনো ক্লাস নেই, stub সেটা লোড করতে পারবে না।
                if (a.info != null && a.info.targetActivity != null) {
                    ComponentName target = new ComponentName(
                            component.getPackageName(), a.info.targetActivity);
                    BPackage.Activity targetAct = mComponentResolver.getActivity(target);
                    if (targetAct != null) a = targetAct;
                }
                return PackageManagerCompat.generateActivityInfo(a, flags, ps.readUserState(userId), userId);
            }
            // ভার্চুয়াল PM-এ কম্পোনেন্ট নেই — হোস্ট PM থেকে আসল ActivityInfo নাও।
            // Chromium অ্যাপের (Chrome/Brave) Main/Tabbed অ্যাক্টিভিটি ভার্চুয়াল
            // পার্সে অনেক সময় ওঠে না, কিন্তু ফোনে ইনস্টল করা আসল অ্যাপে আছেই।
            // না হলে explicit intent-ও resolve হয় না, আর ActivityStack
            // চুপচাপ 0 ফেরত দিয়ে লঞ্চ ফেলে দেয় (Chrome কখনো আসে না)।
            BPackageSettings ps = mSettings.mPackages.get(component.getPackageName());
            if (ps == null) return null;
            try {
                ActivityInfo hostAi = BlackBoxCore.getPackageManager()
                        .getActivityInfo(component, flags);
                if (hostAi == null) return null;
                // activity-alias হলে টার্গেট অ্যাক্টিভিটির তথ্য নাও — alias নামে
                // কোনো ক্লাস নেই, stub সেটা লোড করতে পারবে না।
                if (hostAi.targetActivity != null) {
                    ComponentName target = new ComponentName(
                            component.getPackageName(), hostAi.targetActivity);
                    ActivityInfo targetAi = BlackBoxCore.getPackageManager()
                            .getActivityInfo(target, flags);
                    if (targetAi != null) hostAi = targetAi;
                }
                // ভার্চুয়াল অ্যাপের ApplicationInfo বসাও — আসল পাথ নয়,
                // ভার্চুয়াল পাথ/প্রসেস ব্যবহার করতে হবে।
                ActivityInfo ai = new ActivityInfo(hostAi);
                ai.applicationInfo = PackageManagerCompat.generateApplicationInfo(
                        ps.pkg, flags, ps.readUserState(userId), userId);
                ai.processName = fixProcessName(ai.packageName, hostAi.processName);
                return ai;
            } catch (Exception e) {
                return null;
            }
        }
    }

    @Override
    public PackageInfo getPackageInfo(String packageName, int flags, int userId) {
        if (!sUserManager.exists(userId)) return null;
        if (isHiddenForCaller175(packageName, "getPackageInfo")) return null;
        if (Objects.equals(packageName, BlackBoxCore.getHostPkg())) {
            try {
                return BlackBoxCore.getPackageManager().getPackageInfo(packageName, flags);
            } catch (PackageManager.NameNotFoundException e) {
                e.printStackTrace();
            }
            return null;
        }

        flags = updateFlags(flags, userId);
        BPackageSettings ps = null;
        
        synchronized (mPackages) {
            
            ps = mPackages.get(packageName);
        }
        if (ps != null) {
            return PackageManagerCompat.generatePackageInfo(ps, flags, ps.readUserState(userId), userId);
        }
        return null;
    }

    @Override
    public ServiceInfo getServiceInfo(ComponentName component, int flags, int userId) {
        if (!sUserManager.exists(userId)) return null;
        if (isHiddenForCaller175(component.getPackageName(), "getServiceInfo")) return null;
        flags = updateFlags(flags, userId);
        synchronized (mPackages) {
            BPackage.Service s = mComponentResolver.getService(component);
            if (s != null) {
                BPackageSettings ps = mPackages.get(component.getPackageName());
                if (ps == null) return null;
                return PackageManagerCompat.generateServiceInfo(
                        s, flags, ps.readUserState(userId), userId);
            }
            // ভার্চুয়াল PM-এ সার্ভিস নেই — হোস্ট PM থেকে আসল ServiceInfo নাও।
            // Chromium-এর child প্রসেস (renderer/GPU: SandboxedProcessService /
            // PrivilegedProcessService) ভার্চুয়াল পার্সে ওঠে না; ফলব্যাক না
            // থাকলে bindService চুপচাপ ব্যর্থ হয় আর Chrome ব্ল্যাক স্ক্রিন থাকে
            // (v1.0.43-এ getActivity-তে একই ফলব্যাক যোগ করা হয়েছিল)।
            BPackageSettings ps = mPackages.get(component.getPackageName());
            if (ps == null) return null;
            try {
                ServiceInfo hostSi = BlackBoxCore.getPackageManager()
                        .getServiceInfo(component, flags);
                if (hostSi == null) return null;
                ServiceInfo si = new ServiceInfo(hostSi);
                si.applicationInfo = PackageManagerCompat.generateApplicationInfo(
                        ps.pkg, flags, ps.readUserState(userId), userId);
                si.processName = fixProcessName(si.packageName, hostSi.processName);
                return si;
            } catch (Exception e) {
                return null;
            }
        }
    }

    @Override
    public ActivityInfo getReceiverInfo(ComponentName component, int flags, int userId) {
        if (!sUserManager.exists(userId)) return null;
        if (isHiddenForCaller175(component.getPackageName(), "getReceiverInfo")) return null;
        synchronized (mPackages) {
            BPackage.Activity a = mComponentResolver.getReceiver(component);
            if (a != null) {
                BPackageSettings ps = mPackages.get(component.getPackageName());
                if (ps == null) return null;
                return PackageManagerCompat.generateActivityInfo(
                        a, flags, ps.readUserState(userId), userId);
            }
        }
        return null;
    }

    @Override
    public ActivityInfo getActivityInfo(ComponentName component, int flags, int userId) {
        if (!sUserManager.exists(userId)) return null;
        if (isHiddenForCaller175(component.getPackageName(), "getActivityInfo")) return null;
        synchronized (mPackages) {
            BPackage.Activity a = mComponentResolver.getActivity(component);

            if (a != null) {
                BPackageSettings ps = mPackages.get(component.getPackageName());
                if (ps == null) return null;
                return PackageManagerCompat.generateActivityInfo(
                        a, flags, ps.readUserState(userId), userId);
            }
        }
        return null;
    }

    @Override
    public ProviderInfo getProviderInfo(ComponentName component, int flags, int userId) {
        if (!sUserManager.exists(userId)) return null;
        if (isHiddenForCaller175(component.getPackageName(), "getProviderInfo")) return null;
        synchronized (mPackages) {
            BPackage.Provider p = mComponentResolver.getProvider(component);
            if (p != null) {
                BPackageSettings ps = mPackages.get(component.getPackageName());
                if (ps == null) return null;
                return PackageManagerCompat.generateProviderInfo(
                        p, flags, ps.readUserState(userId), userId);
            }
        }
        return null;
    }

    @Override
    public List<ApplicationInfo> getInstalledApplications(int flags, int userId) {
        return getInstalledApplicationsListInternal(flags, userId, Binder.getCallingUid());
    }

    @Override
    public List<PackageInfo> getInstalledPackages(int flags, int userId) {
        final int callingUid = Binder.getCallingUid();



        if (!sUserManager.exists(userId)) return Collections.emptyList();

        
        synchronized (mPackages) {
            ArrayList<PackageInfo> list;
            list = new ArrayList<>(mPackages.size());
            for (BPackageSettings ps : mPackages.values()) {






                PackageInfo pi = getPackageInfo(ps.pkg.packageName, flags, userId);
                if (pi != null) {
                    list.add(pi);
                }
            }
            return new ArrayList<>(list);
        }
    }

    private List<ApplicationInfo> getInstalledApplicationsListInternal(int flags, int userId,
                                                                       int callingUid) {
        if (!sUserManager.exists(userId)) return Collections.emptyList();
        final String caller175 = getCallingGuestPackage175();

        
        synchronized (mPackages) {
            ArrayList<ApplicationInfo> list;
            list = new ArrayList<>(mPackages.size());
            Collection<BPackageSettings> packageSettings = mPackages.values();
            for (BPackageSettings ps : packageSettings) {








                if (GmsHidePolicy.isHiddenFor(caller175, ps.pkg.packageName)) {
                    GmsHidePolicy.traceHide(caller175, ps.pkg.packageName, "getInstalledApplications");
                    continue;
                }
                ApplicationInfo ai = PackageManagerCompat.generateApplicationInfo(ps.pkg, flags,
                        ps.readUserState(userId), userId);
                if (ai != null) {
                    list.add(ai);
                }
            }
            return list;
        }
    }

    @Override
    public List<ResolveInfo> queryIntentActivities(Intent intent, int flags, String resolvedType, int userId) throws RemoteException {
        if (!sUserManager.exists(userId)) return Collections.emptyList();
        final String pkgName = intent.getPackage();
        ComponentName comp = intent.getComponent();
        if (comp == null) {
            if (intent.getSelector() != null) {
                intent = intent.getSelector();
                comp = intent.getComponent();
            }
        }

        if (comp != null) {
            final List<ResolveInfo> list = new ArrayList<>(1);
            final ActivityInfo ai = getActivityInfo(comp, flags, userId);
            if (ai != null) {
                
                
                
                
                final ResolveInfo ri = new ResolveInfo();
                ri.activityInfo = ai;
                list.add(ri);
            }
            return list;
        }

        
        List<ResolveInfo> result;
        synchronized (mPackages) {
            if (pkgName != null) {
                if (isHiddenForCaller175(pkgName, "queryIntentActivities")) {
                    return Collections.emptyList();
                }
                BPackageSettings bPackageSettings = mPackages.get(pkgName);
                result = null;
                if (bPackageSettings != null) {
                    final BPackage pkg = bPackageSettings.pkg;

                    result = mComponentResolver.queryActivities(
                            intent, resolvedType, flags, pkg.activities, userId);
                }
                if (result == null || result.size() == 0) {
                    
                    
                    if (result == null) {
                        result = new ArrayList<>();
                    }
                }
                return result;
            }
        }
        return Collections.emptyList();
    }

    @Override
    public List<ResolveInfo> queryBroadcastReceivers(Intent intent, int flags, String resolvedType, int userId) throws RemoteException {
        if (!sUserManager.exists(userId)) return Collections.emptyList();

        ComponentName comp = intent.getComponent();
        if (comp == null) {
            if (intent.getSelector() != null) {
                intent = intent.getSelector();
                comp = intent.getComponent();
            }
        }
        if (comp != null) {
            final List<ResolveInfo> list = new ArrayList<>(1);
            final ActivityInfo ai = getReceiverInfo(comp, flags, userId);
            if (ai != null) {
                
                
                
                
                ResolveInfo ri = new ResolveInfo();
                ri.activityInfo = ai;
                list.add(ri);
            }
            return list;
        }

        
        synchronized (mPackages) {
            String pkgName = intent.getPackage();
            BPackageSettings bPackageSettings = mPackages.get(pkgName);
            if (bPackageSettings != null) {
                final BPackage pkg = bPackageSettings.pkg;
                return filterHiddenResolves175(mComponentResolver.queryReceivers(
                        intent, resolvedType, flags, pkg.receivers, userId), "queryBroadcastReceivers");
            } else {
                return filterHiddenResolves175(mComponentResolver.queryReceivers(intent, resolvedType, flags, userId), "queryBroadcastReceivers");
            }
        }
    }

    @Override
    public List<ProviderInfo> queryContentProviders(String processName, int uid, int flags, int userId) throws RemoteException {
        if (!sUserManager.exists(userId)) return Collections.emptyList();

        List<ProviderInfo> providers = new ArrayList<>();
        if (TextUtils.isEmpty(processName))
            return providers;
        providers.addAll(mComponentResolver.queryProviders(processName, null, flags, userId));
        String caller175 = getCallingGuestPackage175();
        if (caller175 != null && GmsHidePolicy.HIDE_CALLERS.contains(caller175)) {
            for (int i = providers.size() - 1; i >= 0; i--) {
                String pkg = providers.get(i).packageName;
                if (GmsHidePolicy.isHiddenFor(caller175, pkg)) {
                    GmsHidePolicy.traceHide(caller175, pkg, "queryContentProviders");
                    providers.remove(i);
                }
            }
        }
        return providers;
    }

    @Override
    public InstallResult installPackageAsUser(String file, InstallOption option, int userId) {
        synchronized (mInstallLock) {
            return installPackageAsUserLocked(file, option, userId);
        }
    }

    @Override
    public void uninstallPackageAsUser(String packageName, int userId) throws RemoteException {
        synchronized (mInstallLock) {
            synchronized (mPackages) {
                BPackageSettings ps = mPackages.get(packageName);
                if (ps == null)
                    return;

                if (!isInstalled(packageName, userId)) {
                    return;
                }
                boolean removeApp = ps.getUserState().size() <= 1;
                BProcessManagerService.get().killPackageAsUser(packageName, userId);
                int i = BPackageInstallerService.get().uninstallPackageAsUser(ps, removeApp, userId);
                if (i < 0) {
                    
                }

                if (removeApp) {
                    mSettings.removePackage(packageName);
                    mComponentResolver.removeAllComponents(ps.pkg);
                } else {
                    ps.removeUser(userId);
                    ps.save();
                }
                onPackageUninstalled(packageName, removeApp, userId);
                // v1.0.167: notification cleanup lives here (uninstall),
                // not in process death - see BProcessManagerService.
                try {
                    BNotificationManagerService.get().deletePackageNotification(packageName, userId);
                } catch (Throwable ignored) { }
            }
        }
    }

    @Override
    public void uninstallPackage(String packageName) {
        synchronized (mInstallLock) {
            synchronized (mPackages) {
                BPackageSettings ps = mPackages.get(packageName);
                if (ps == null)
                    return;
                BProcessManagerService.get().killAllByPackageName(packageName);
                    for (Integer userId : ps.getUserIds()) {
                        int i = BPackageInstallerService.get().uninstallPackageAsUser(ps, true, userId);
                        if (i < 0) {
                            continue;
                        }
                        onPackageUninstalled(packageName, true, userId);
                        try {
                            BNotificationManagerService.get().deletePackageNotification(packageName, userId);
                        } catch (Throwable ignored) { }
                    }
                mSettings.removePackage(packageName);
                mComponentResolver.removeAllComponents(ps.pkg);
            }
        }
    }

    @Override
    public void clearPackage(String packageName, int userId) {
        if (!isInstalled(packageName, userId)) {
            return;
        }
        BProcessManagerService.get().killPackageAsUser(packageName, userId);
        BPackageSettings ps = mPackages.get(packageName);
        if (ps == null)
            return;
        int i = BPackageInstallerService.get().clearPackage(ps, userId);
    }

    @Override
    public void stopPackage(String packageName, int userId) {
        BProcessManagerService.get().killPackageAsUser(packageName, userId);
    }

    @Override
    public void deleteUser(int userId) throws RemoteException {
        synchronized (mPackages) {
            for (BPackageSettings ps : mPackages.values()) {
                uninstallPackageAsUser(ps.pkg.packageName, userId);
            }
        }
    }

    @Override
    public boolean isInstalled(String packageName, int userId) {
        if (!sUserManager.exists(userId)) return false;
        synchronized (mPackages) {
            BPackageSettings ps = mPackages.get(packageName);
            if (ps == null)
                return false;
            return ps.getInstalled(userId);
        }
    }

    @Override
    public List<InstalledPackage> getInstalledPackagesAsUser(int userId) {
        if (!sUserManager.exists(userId)) return Collections.emptyList();
        synchronized (mPackages) {
            List<InstalledPackage> installedPackages = new ArrayList<>();
            for (BPackageSettings ps : mPackages.values()) {
                if (ps.getInstalled(userId) && !GmsCore.isGoogleAppOrService(ps.pkg.packageName)) {
                    InstalledPackage installedPackage = new InstalledPackage();
                    installedPackage.userId = userId;
                    installedPackage.packageName = ps.pkg.packageName;
                    installedPackages.add(installedPackage);
                }
            }
            return installedPackages;
        }
    }

    @Override
    public String[] getPackagesForUid(int uid, int userId) throws RemoteException {
        if (!sUserManager.exists(userId)) return new String[]{};
        synchronized (mPackages) {
            List<String> packages = new ArrayList<>();
            for (BPackageSettings ps : mPackages.values()) {
                String packageName = ps.pkg.packageName;
                if (ps.getInstalled(userId) && getAppId(packageName) == uid) {
                    packages.add(packageName);
                }
            }
            if (packages.isEmpty()) {
                ProcessRecord processByPid = BProcessManagerService.get().findProcessByPid(getCallingPid());
                if (processByPid != null) {
                    packages.add(processByPid.getPackageName());
                }
            }
            return packages.toArray(new String[]{});
        }
    }

    private InstallResult installPackageAsUserLocked(String file, InstallOption option, int userId) {
        long l = System.currentTimeMillis();
        InstallResult result = new InstallResult();
        File apkFile = null;
        try {
            if (!sUserManager.exists(userId)) {
                sUserManager.createUser(userId);
            }
            if (option.isFlag(InstallOption.FLAG_URI_FILE)) {
                apkFile = new File(BEnvironment.getCacheDir(), UUID.randomUUID().toString() + ".apk");
                InputStream inputStream = BlackBoxCore.getContext().getContentResolver().openInputStream(Uri.parse(file));
                FileUtils.copyFile(inputStream, apkFile);
            } else {
                apkFile = new File(file);
            }



            PackageInfo packageArchiveInfo = BlackBoxCore.getPackageManager().getPackageArchiveInfo(apkFile.getAbsolutePath(), 0);
            if (packageArchiveInfo == null) {
                return result.installError("getPackageArchiveInfo error.Please check whether APK is normal.");
            }

            
            String packageName = packageArchiveInfo.packageName;
            String hostPackageName = BlackBoxCore.getHostPkg();
            if (packageName.equals(hostPackageName)) {
                return result.installError("Cannot clone BlackBox app from within BlackBox. This would create infinite recursion and is not allowed for security reasons.");
            }
            
            
            if (packageName.contains("blackbox") || packageName.contains("niunaijun") || 
                packageName.contains("vspace") || packageName.contains("virtual")) {
                
                Slog.w(TAG, "Installing potentially BlackBox-related app: " + packageName + ". Proceed with caution.");
            }

            boolean support = AbiUtils.isSupport(apkFile);
            if (!support) {
                String msg = packageArchiveInfo.applicationInfo.loadLabel(BlackBoxCore.getPackageManager()) + "[" + packageArchiveInfo.packageName + "]";
                return result.installError(packageArchiveInfo.packageName,
                        msg + "\n" + (BlackBoxCore.is64Bit() ? "The box does not support 32-bit Application" : "The box does not support 64-bit Application"));
            }
            PackageParser.Package aPackage = parserApk(apkFile.getAbsolutePath());
            if (aPackage == null) {
                return result.installError("parser apk error.");
            }
            result.packageName = aPackage.packageName;

            if (option.isFlag(InstallOption.FLAG_SYSTEM)) {
                aPackage.applicationInfo = BlackBoxCore.getPackageManager().getPackageInfo(aPackage.packageName, 0).applicationInfo;
            }
            BPackageSettings bPackageSettings = mSettings.getPackageLPw(aPackage.packageName, aPackage, option);

            
            BProcessManagerService.get().killPackageAsUser(aPackage.packageName, userId);

            int i = BPackageInstallerService.get().installPackageAsUser(bPackageSettings, userId);
            if (i < 0) {
                return result.installError("install apk error.");
            }
            synchronized (mPackages) {
                bPackageSettings.setInstalled(true, userId);
                bPackageSettings.save();
            }
            mComponentResolver.removeAllComponents(bPackageSettings.pkg);
            mComponentResolver.addAllComponents(bPackageSettings.pkg);
            mSettings.scanPackage(aPackage.packageName);
            onPackageInstalled(bPackageSettings.pkg.packageName, userId);
            return result;
        } catch (Throwable t) {
            t.printStackTrace();
        } finally {
            if (apkFile != null && option.isFlag(InstallOption.FLAG_URI_FILE)) {
                FileUtils.deleteDir(apkFile);
            }
            Slog.d(TAG, "install finish: " + (System.currentTimeMillis() - l) + "ms");
        }
        return result;
    }

    private PackageParser.Package parserApk(String file) {
        try {
            PackageParser parser = PackageParserCompat.createParser(new File(file));
            PackageParser.Package aPackage = PackageParserCompat.parsePackage(parser, new File(file), 0);
            PackageParserCompat.collectCertificates(parser, aPackage, 0);
            return aPackage;
        } catch (Throwable t) {
            t.printStackTrace();
        }
        return null;
    }

    static String fixProcessName(String defProcessName, String processName) {
        if (processName == null) {
            return defProcessName;
        }
        return processName;
    }

    
    private int updateFlags(int flags, int userId) {
        if ((flags & (PackageManager.MATCH_DIRECT_BOOT_UNAWARE
                | PackageManager.MATCH_DIRECT_BOOT_AWARE)) != 0) {
            
            
            
        } else {
            
            flags |= PackageManager.MATCH_DIRECT_BOOT_AWARE | MATCH_DIRECT_BOOT_UNAWARE;
        }
        return flags;
    }

    public int getAppId(String packageName) {
        BPackageSettings bPackageSettings = mPackages.get(packageName);
        if (bPackageSettings != null)
            return bPackageSettings.appId;
        return -1;
    }

    Settings getSettings() {
        return mSettings;
    }

    public void addPackageMonitor(PackageMonitor monitor) {
        mPackageMonitors.add(monitor);
    }

    public void removePackageMonitor(PackageMonitor monitor) {
        mPackageMonitors.remove(monitor);
    }

    void onPackageUninstalled(String packageName, boolean isRemove, int userId) {
        for (PackageMonitor packageMonitor : mPackageMonitors) {
            packageMonitor.onPackageUninstalled(packageName, isRemove, userId);
        }
        Slog.d(TAG, "onPackageUninstalled: " + packageName + ", userId: " + userId);
    }

    void onPackageInstalled(String packageName, int userId) {
        for (PackageMonitor packageMonitor : mPackageMonitors) {
            packageMonitor.onPackageInstalled(packageName, userId);
        }
        Slog.d(TAG, "onPackageInstalled: " + packageName + ", userId: " + userId);
    }

    public BPackageSettings getBPackageSetting(String packageName) {
        return mPackages.get(packageName);
    }

    public List<BPackageSettings> getBPackageSettings() {
        return new ArrayList<>(mPackages.values());
    }

    // v1.0.161: the full package scan + resolver rebuild used to run
    // synchronously here, on :black's main thread, inside
    // SystemCallProvider.onCreate (process binding). One scan pass
    // blocked 5.1s in the .159 report, and on SCREEN_ON/OFF wakes
    // :black kept dying INIT_FAILURE because binding never finished
    // inside the window (.160 report: deaths at 19:32 / 19:35 /
    // 19:38 / 20:10, all on screen wakes). The scan now runs on a
    // daemon "PmReady" thread; consumers that must see the full
    // package list (BroadcastManager's deferred registration,
    // BlackBoxSystem's pre-install pass) await the latch on their
    // own background threads.
    private final CountDownLatch mReadyLatch = new CountDownLatch(1);
    private volatile boolean mReady = false;

    public boolean awaitReady(long timeoutMs) {
        if (mReady) {
            return true;
        }
        try {
            return mReadyLatch.await(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return mReady;
        }
    }

    @Override
    public void systemReady() {
        Thread pmReadyThread = new Thread(() -> {
            long start = System.currentTimeMillis();
            // v1.0.162: BlackStage — PmReady thread-এর ভেতরের ধাপগুলো
            // (scan / resolver rebuild) আলাদা করে মাপা; wake-মৃত্যু এই
            // thread-এ আটকে থাকলে শেষ লাইনটাই তা দেখাবে।
            BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(),
                    "BlackStage: PmReady thread begin");
            try {
                mSettings.scanPackage();
                BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(),
                        "BlackStage: PmReady scan done elapsed="
                                + (System.currentTimeMillis() - start) + "ms");
                for (BPackageSettings value : mPackages.values()) {
                    mComponentResolver.removeAllComponents(value.pkg);
                    mComponentResolver.addAllComponents(value.pkg);
                }
                BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(),
                        "BlackStage: PmReady resolver done elapsed="
                                + (System.currentTimeMillis() - start) + "ms");
            } catch (Throwable e) {
                e.printStackTrace();
            } finally {
                mReady = true;
                mReadyLatch.countDown();
                BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(),
                        "PmReady: deferred done packages=" + mPackages.size()
                                + " elapsed=" + (System.currentTimeMillis() - start) + "ms");
            }
        }, "PmReady");
        pmReadyThread.setDaemon(true);
        pmReadyThread.start();
    }
}