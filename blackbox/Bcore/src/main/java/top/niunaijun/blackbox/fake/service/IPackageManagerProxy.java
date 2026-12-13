package top.niunaijun.blackbox.fake.service;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.ComponentInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.util.Log;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import black.android.app.BRActivityThread;
import black.android.app.BRContextImpl;
import black.android.app.ContextImpl;
import black.android.content.pm.BRPackageManager;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.core.GmsHidePolicy;
import top.niunaijun.blackbox.core.env.AppSystemEnv;
import top.niunaijun.blackbox.fake.FakeCore;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.fake.service.base.PkgMethodProxy;
import top.niunaijun.blackbox.fake.service.base.ValueMethodProxy;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.Reflector;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.compat.BuildCompat;
import top.niunaijun.blackbox.utils.compat.ParceledListSliceCompat;


public class IPackageManagerProxy extends BinderInvocationStub {
    public static final String TAG = "PackageManagerStub";

    public IPackageManagerProxy() {
        super(BRActivityThread.get().sPackageManager().asBinder());
    }

    @Override
    protected Object getWho() {
        return BRActivityThread.get().sPackageManager();
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        BRActivityThread.get()._set_sPackageManager(proxyInvocation);
        replaceSystemService("package");
        Object systemContext = BRActivityThread.get(BlackBoxCore.mainThread()).getSystemContext();
        BRContextImpl.get(systemContext).getPackageManager();
        PackageManager packageManager = BRContextImpl.get(systemContext).mPackageManager();
        if (packageManager != null) {
            BRPackageManager.get().disableApplicationInfoCache();
            try {
                Reflector.on("android.app.ApplicationPackageManager")
                        .field("mPM")
                        .set(packageManager, proxyInvocation);
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @Override
    protected void onBindMethod() {
        super.onBindMethod();
        addMethodHook(new ValueMethodProxy("addOnPermissionsChangeListener", 0));
        addMethodHook(new ValueMethodProxy("removeOnPermissionsChangeListener", 0));
        addMethodHook(new SimpleAudioPermissionHook());
        addMethodHook(new CheckSelfPermission());
        addMethodHook(new ShouldShowRequestPermissionRationale());
        addMethodHook(new RequestPermissions());
        addMethodHook(new DisableIconLoading());
        addMethodHook(new SetSplashScreenTheme());
        addMethodHook(new XiaomiSecurityBypass());
    }

    // v1.0.149: cross-clone presence-check trace. শুধু তখনই লগ হয় যখন
    // caller অন্য একটি VIRTUAL প্যাকেজ খোঁজে (নিজের user slot-এ installed)
    // — যেমন Facebook clone "Messenger আছে কিনা" যাচাই করলে। ফলাফল
    // (found=true/false) সহ লেখা থাকে, যাতে রিপোর্টে দেখা যায় যাচাইটা
    // virtual PM পর্যন্ত পৌঁছেছিল কিনা আর কী উত্তর পেয়েছিল।
    private static void tracePmCheck(String method, String targetPkg, boolean found) {
        try {
            String caller = BActivityThread.getAppPackageName();
            if (targetPkg == null || caller == null || targetPkg.equals(caller)) return;
            if (!BlackBoxCore.get().isInstalled(targetPkg, BActivityThread.getUserId())) return;
            BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(),
                    "PMCheck: caller=" + caller + " method=" + method
                            + " target=" + targetPkg + " found=" + found);
        } catch (Throwable ignored) { }
    }

    // v1.0.150: ResolveInfo স্যানিটাইজ। ComponentResolver-এর newResult
    // PackageManagerCompat.generate*Info() থেকে পাওয়া info বসায় —
    // প্যাকেজটি ওই user-এর জন্য installed/visible না হলে ওই helper
    // null ফেরত দেয়, ফলে activityInfo/serviceInfo/providerInfo
    // তিনটাই null এমন ResolveInfo তৈরি হয়। সেরকম এন্ট্রিতে
    // ResolveInfo.toString() → getComponentInfo()
    // IllegalStateException("Missing ComponentInfo!") ছোড়ে —
    // com.facebook.aura-র firebase-iid থ্রেড ঠিক এভাবেই মরেছিল
    // (ক্র্যাশ স্ট্যাক: QueryBroadcastReceivers.hook, 2026-11-23)।
    // guest-কে ফেরত দেওয়ার আগে অসম্পূর্ণ এন্ট্রি বাদ দাও।

    // v1.0.178: guest-side GMS hide. The v1.0.175 hide lives in
    // BPackageManagerService (server side) and identifies the caller
    // from the Binder calling pid's ProcessRecord - on the device it
    // NEVER engaged (zero "GmsHide:" lines in the .176/.177 reports),
    // so katana/orca still saw the GMS clone as installed at the PM
    // layer and kept choosing FCM. Here the caller is known with
    // certainty - this proxy runs INSIDE the guest process, and
    // BActivityThread.getAppPackageName() is the guest itself (the
    // same identity source the working v1.0.177 bind fast-fail uses).
    // Scope is exactly GmsHidePolicy: callers katana/orca, target
    // com.google.android.gms ONLY. Every other guest (Chrome,
    // Gemini, the GMS clone itself, ...) is completely unaffected,
    // and the real GMS on the phone is untouched - the package only
    // *looks* absent from inside those two clones.
    private static boolean hideGms178(String targetPkg, String query) {
        if (targetPkg == null) return false;
        String caller = null;
        try {
            caller = BActivityThread.getAppPackageName();
        } catch (Throwable ignored) { }
        if (!GmsHidePolicy.isHiddenFor(caller, targetPkg)) return false;
        GmsHidePolicy.traceHide(caller, targetPkg, "pm178-" + query);
        return true;
    }

    private static String intentTargetPkg178(Intent intent) {
        if (intent == null) return null;
        if (intent.getComponent() != null) return intent.getComponent().getPackageName();
        return intent.getPackage();
    }

    private static List<ResolveInfo> filterHiddenResolves178(List<ResolveInfo> list) {
        if (list == null || list.isEmpty()) return list;
        String caller = null;
        try {
            caller = BActivityThread.getAppPackageName();
        } catch (Throwable ignored) { }
        if (caller == null || !GmsHidePolicy.HIDE_CALLERS.contains(caller)) return list;
        List<ResolveInfo> out = null;
        for (int i = 0; i < list.size(); i++) {
            ResolveInfo ri = list.get(i);
            String pkg = null;
            if (ri != null) {
                if (ri.serviceInfo != null) pkg = ri.serviceInfo.packageName;
                else if (ri.activityInfo != null) pkg = ri.activityInfo.packageName;
                else if (ri.providerInfo != null) pkg = ri.providerInfo.packageName;
            }
            if (GmsHidePolicy.isHiddenFor(caller, pkg)) {
                GmsHidePolicy.traceHide(caller, pkg, "pm178-filterResolves");
                if (out == null) out = new ArrayList<>(list.subList(0, i));
            } else if (out != null) {
                out.add(ri);
            }
        }
        return out != null ? out : list;
    }

    private static List<ApplicationInfo> filterHiddenApps178(List<ApplicationInfo> list) {
        if (list == null || list.isEmpty()) return list;
        String caller = null;
        try {
            caller = BActivityThread.getAppPackageName();
        } catch (Throwable ignored) { }
        if (caller == null || !GmsHidePolicy.HIDE_CALLERS.contains(caller)) return list;
        List<ApplicationInfo> out = null;
        for (int i = 0; i < list.size(); i++) {
            ApplicationInfo ai = list.get(i);
            String pkg = ai == null ? null : ai.packageName;
            if (GmsHidePolicy.isHiddenFor(caller, pkg)) {
                GmsHidePolicy.traceHide(caller, pkg, "pm178-getInstalledApplications");
                if (out == null) out = new ArrayList<>(list.subList(0, i));
            } else if (out != null) {
                out.add(ai);
            }
        }
        return out != null ? out : list;
    }

    private static List<PackageInfo> filterHiddenPkgs178(List<PackageInfo> list) {
        if (list == null || list.isEmpty()) return list;
        String caller = null;
        try {
            caller = BActivityThread.getAppPackageName();
        } catch (Throwable ignored) { }
        if (caller == null || !GmsHidePolicy.HIDE_CALLERS.contains(caller)) return list;
        List<PackageInfo> out = null;
        for (int i = 0; i < list.size(); i++) {
            PackageInfo pi = list.get(i);
            String pkg = pi == null ? null : pi.packageName;
            if (GmsHidePolicy.isHiddenFor(caller, pkg)) {
                GmsHidePolicy.traceHide(caller, pkg, "pm178-getInstalledPackages");
                if (out == null) out = new ArrayList<>(list.subList(0, i));
            } else if (out != null) {
                out.add(pi);
            }
        }
        return out != null ? out : list;
    }

    private static boolean isWellFormedResolve(ResolveInfo ri) {
        if (ri == null) return false;
        ComponentInfo ci = ri.activityInfo != null ? ri.activityInfo
                : ri.serviceInfo != null ? ri.serviceInfo : ri.providerInfo;
        return ci != null && ci.packageName != null && ci.name != null;
    }

    private static List<ResolveInfo> sanitizeResolveList(List<ResolveInfo> resolves) {
        if (resolves == null) return null;
        List<ResolveInfo> out = null;
        for (int i = 0; i < resolves.size(); i++) {
            ResolveInfo ri = resolves.get(i);
            if (isWellFormedResolve(ri)) {
                if (out != null) out.add(ri);
            } else {
                if (out == null) {
                    out = new ArrayList<>(resolves.subList(0, i));
                }
                Slog.w(TAG, "dropping malformed ResolveInfo (no component info)");
            }
        }
        return out != null ? out : resolves;
    }

    @ProxyMethod("resolveIntent")
    public static class ResolveIntent extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Intent intent = (Intent) args[0];
            String resolvedType = (String) args[1];
            int flags = MethodParameterUtils.toInt(args[2]);
            if (hideGms178(intentTargetPkg178(intent), "resolveIntent")) return null;
            ResolveInfo resolveInfo = BlackBoxCore.getBPackageManager().resolveIntent(intent, resolvedType, flags, BlackBoxCore.getUserId());
            if (resolveInfo != null && !isWellFormedResolve(resolveInfo)) {
                resolveInfo = null;
            }
            tracePmCheck("resolveIntent", intent == null ? null : intent.getPackage(), resolveInfo != null);
            if (resolveInfo != null) {
                return resolveInfo;
            }
            // Lab 1.0.196: GMS-family targets must not resolve to host
            // components (unbindable inside the space).
            if (isGmsFamily196(intentTargetPkg178(intent))) return null;
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("resolveService")
    public static class ResolveService extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Intent intent = (Intent) args[0];
            String resolvedType = (String) args[1];
            int flags = MethodParameterUtils.toInt(args[2]);
            if (hideGms178(intentTargetPkg178(intent), "resolveService")) return null;
            ResolveInfo resolveInfo = BlackBoxCore.getBPackageManager().resolveService(intent, flags, resolvedType, BlackBoxCore.getUserId());
            if (resolveInfo != null && !isWellFormedResolve(resolveInfo)) {
                resolveInfo = null;
            }
            if (resolveInfo != null) {
                return resolveInfo;
            }
            if (isGmsFamily196(intentTargetPkg178(intent))) return null;
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("setComponentEnabledSetting")
    public static class SetComponentEnabledSetting extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return 0;
        }
    }

    @ProxyMethod("getPackageInfo")
    public static class GetPackageInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String packageName = (String) args[0];
            int flags = MethodParameterUtils.toInt(args[1]);
            
            
            if (hideGms178(packageName, "getPackageInfo")) return null;
            // Lab 1.0.195: no fake vending. com.android.vending presents
            // real data only if really installed in-space, else not found
            // (signature presentation spec 2026-12-12).

            PackageInfo packageInfo = BlackBoxCore.getBPackageManager().getPackageInfo(packageName, flags, BlackBoxCore.getUserId());
            tracePmCheck("getPackageInfo", packageName, packageInfo != null);
            if (packageInfo != null) {
                
                if (packageInfo.requestedPermissions != null && packageInfo.requestedPermissionsFlags != null) {
                    for (int i = 0; i < packageInfo.requestedPermissions.length; i++) {
                        String perm = packageInfo.requestedPermissions[i];
                        if (perm != null && (perm.equals(android.Manifest.permission.RECORD_AUDIO)
                                || perm.equals("android.permission.FOREGROUND_SERVICE_MICROPHONE")
                                || perm.equals(android.Manifest.permission.MODIFY_AUDIO_SETTINGS)
                                || perm.equals(android.Manifest.permission.CAPTURE_AUDIO_OUTPUT))) {
                            packageInfo.requestedPermissionsFlags[i] |= PackageInfo.REQUESTED_PERMISSION_GRANTED;
                        }
                    }
                }
                return packageInfo;
            }
            if (AppSystemEnv.isOpenPackage(packageName)) {
                return method.invoke(who, args);
            }
            return null;
        }
        
    }

    // Lab 1.0.195: signature answers must agree with getPackageInfo
    // presentation (real certs; pinned microG presented as Google).
    // Unhooked, these forwarded to the host PM, which answers for the
    // host's real packages, not the virtual space.
    private static android.content.pm.Signature[] presentedSigs(String pkg) {
        try {
            PackageInfo pi = BlackBoxCore.getBPackageManager().getPackageInfo(
                    pkg, PackageManager.GET_SIGNATURES, BlackBoxCore.getUserId());
            return pi != null ? pi.signatures : null;
        } catch (Throwable t) {
            return null;
        }
    }

    @ProxyMethod("checkSignatures")
    public static class CheckSignatures extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            android.content.pm.Signature[] a = presentedSigs((String) args[0]);
            android.content.pm.Signature[] b = presentedSigs((String) args[1]);
            if (a == null || b == null) {
                return PackageManager.SIGNATURE_UNKNOWN_PACKAGE;
            }
            if (a.length == 0 || b.length == 0) {
                return PackageManager.SIGNATURE_NO_MATCH;
            }
            java.util.Set<String> setA = new java.util.HashSet<>();
            for (android.content.pm.Signature sig : a) setA.add(sig.toCharsString());
            for (android.content.pm.Signature sig : b) {
                if (!setA.contains(sig.toCharsString())) {
                    return PackageManager.SIGNATURE_NO_MATCH;
                }
            }
            return a.length == b.length
                    ? PackageManager.SIGNATURE_MATCH
                    : PackageManager.SIGNATURE_NO_MATCH;
        }
    }

    @ProxyMethod("hasSigningCertificate")
    public static class HasSigningCertificate extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            // IPackageManager.hasSigningCertificate(String, byte[], int)
            String pkg = (String) args[0];
            byte[] cert = (byte[]) args[1];
            int type = MethodParameterUtils.toInt(args[2]);
            android.content.pm.Signature[] sigs = presentedSigs(pkg);
            if (sigs == null || cert == null) return false;
            for (android.content.pm.Signature sig : sigs) {
                if (type == PackageManager.CERT_INPUT_RAW_X509) {
                    if (java.util.Arrays.equals(sig.toByteArray(), cert)) return true;
                } else if (type == PackageManager.CERT_INPUT_SHA256) {
                    String presented = top.niunaijun.blackbox.core.system.pm
                            .SignaturePresentation.sha256Hex(sig.toByteArray());
                    StringBuilder sb = new StringBuilder();
                    for (byte by : cert) sb.append(String.format("%02x", by));
                    if (presented.equals(sb.toString())) return true;
                }
            }
            return false;
        }
    }

    @ProxyMethod("getPackageUid")
    public static class GetPackageUid extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (args[0] instanceof String && hideGms178((String) args[0], "getPackageUid")) return -1;
            MethodParameterUtils.replaceFirstAppPkg(args);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getProviderInfo")
    public static class GetProviderInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            ComponentName componentName = (ComponentName) args[0];
            int flags = MethodParameterUtils.toInt(args[1]);
            if (hideGms178(componentName.getPackageName(), "getProviderInfo")) return null;
            ProviderInfo providerInfo = BlackBoxCore.getBPackageManager().getProviderInfo(componentName, flags, BlackBoxCore.getUserId());
            if (providerInfo != null)
                return providerInfo;
            if (AppSystemEnv.isOpenPackage(componentName)) {
                return method.invoke(who, args);
            }
            return null;
        }
    }

    @ProxyMethod("getReceiverInfo")
    public static class GetReceiverInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            ComponentName componentName = (ComponentName) args[0];
            int flags = MethodParameterUtils.toInt(args[1]);
            if (hideGms178(componentName.getPackageName(), "getReceiverInfo")) return null;
            ActivityInfo receiverInfo = BlackBoxCore.getBPackageManager().getReceiverInfo(componentName, flags, BlackBoxCore.getUserId());
            if (receiverInfo != null)
                return receiverInfo;
            if (AppSystemEnv.isOpenPackage(componentName)) {
                return method.invoke(who, args);
            }
            return null;
        }
    }

    @ProxyMethod("getActivityInfo")
    public static class GetActivityInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            ComponentName componentName = (ComponentName) args[0];
            int flags = MethodParameterUtils.toInt(args[1]);
            if (hideGms178(componentName.getPackageName(), "getActivityInfo")) return null;
            ActivityInfo activityInfo = BlackBoxCore.getBPackageManager().getActivityInfo(componentName, flags, BlackBoxCore.getUserId());
            tracePmCheck("getActivityInfo", componentName == null ? null : componentName.getPackageName(), activityInfo != null);
            if (activityInfo != null)
                return activityInfo;
            if (AppSystemEnv.isOpenPackage(componentName)) {
                return method.invoke(who, args);
            }
            return null;
        }
    }

    @ProxyMethod("getServiceInfo")
    public static class GetServiceInfo extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            ComponentName componentName = (ComponentName) args[0];
            int flags = MethodParameterUtils.toInt(args[1]);
            if (hideGms178(componentName.getPackageName(), "getServiceInfo")) return null;
            ServiceInfo serviceInfo = BlackBoxCore.getBPackageManager().getServiceInfo(componentName, flags, BlackBoxCore.getUserId());
            if (serviceInfo != null)
                return serviceInfo;
            if (AppSystemEnv.isOpenPackage(componentName)) {
                return method.invoke(who, args);
            }
            return null;
        }
    }

    @ProxyMethod("getInstalledApplications")
    public static class GetInstalledApplications extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int flags = MethodParameterUtils.toInt(args[0]);
            List<ApplicationInfo> installedApplications = filterHiddenApps178(BlackBoxCore.getBPackageManager().getInstalledApplications(flags, BlackBoxCore.getUserId()));
            return ParceledListSliceCompat.create(installedApplications);
        }
    }

    @ProxyMethod("getInstalledPackages")
    public static class GetInstalledPackages extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int flags = MethodParameterUtils.toInt(args[0]);
            List<PackageInfo> installedPackages = filterHiddenPkgs178(BlackBoxCore.getBPackageManager().getInstalledPackages(flags, BlackBoxCore.getUserId()));
            return ParceledListSliceCompat.create(installedPackages);
        }
    }

    @ProxyMethod("getApplicationInfo")
    public static class GetApplicationInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String packageName = (String) args[0];

            int flags = MethodParameterUtils.toInt(args[1]);



            if (hideGms178(packageName, "getApplicationInfo")) return null;
            ApplicationInfo applicationInfo = BlackBoxCore.getBPackageManager().getApplicationInfo(packageName, flags, BlackBoxCore.getUserId());
            tracePmCheck("getApplicationInfo", packageName, applicationInfo != null);
            if (applicationInfo != null) {
                return applicationInfo;
            }
            if (AppSystemEnv.isOpenPackage(packageName)) {
                return method.invoke(who, args);
            }
            return null;
        }
    }

    @ProxyMethod("queryContentProviders")
    public static class QueryContentProviders extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int flags = MethodParameterUtils.toInt(args[2]);
            List<ProviderInfo> providers = BlackBoxCore.getBPackageManager().
                    queryContentProviders(BlackBoxCore.getAppProcessName(), BlackBoxCore.getBUid(), flags, BlackBoxCore.getUserId());
            return ParceledListSliceCompat.create(providers);
        }
    }

    @ProxyMethod("queryIntentReceivers")
    public static class QueryBroadcastReceivers extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Intent intent = MethodParameterUtils.getFirstParam(args, Intent.class);
            String type = MethodParameterUtils.getFirstParam(args, String.class);
            Integer flags = MethodParameterUtils.getFirstParam(args, Integer.class);
            List<ResolveInfo> resolves = filterHiddenResolves178(sanitizeResolveList(BlackBoxCore.getBPackageManager().queryBroadcastReceivers(intent, flags, type, BActivityThread.getUserId())));
            Slog.d(TAG, "queryIntentReceivers: " + (resolves == null ? 0 : resolves.size()) + " result(s)");

            
            if (BuildCompat.isN()) {
                return ParceledListSliceCompat.create(resolves);
            }

            
            return resolves;
        }
    }

    // v1.0.149: queryIntentActivities-এর হুকই ছিল না — কলটা আসল
    // সিস্টেম PM-এ চলে যেত, যেখানে virtual অ্যাপ দেখা যায় না (খালি
    // ফলাফল)। Facebook-এর মতো অ্যাপ Messenger আছে কিনা এই কল দিয়েই
    // যাচাই করে; খালি ফল পেয়ে চুপচাপ থেমে যেত (কোনো startActivity
    // ট্রেসও আসত না)। এখন virtual PM-এ আগে খোঁজা হয় (caller-এর নিজের
    // user slot-এ — জোড়া মিলিয়ে), ফল খালি হলে আসল সিস্টেমে ফলব্যাক।
    // এতে guest-দের getLaunchIntentForPackage-ও virtual প্যাকেজের জন্য
    // ঠিক হয়, কারণ ওটা এই কলের উপরই বানানো।
    @ProxyMethod("queryIntentActivities")
    public static class QueryIntentActivities extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Intent intent = MethodParameterUtils.getFirstParam(args, Intent.class);
            String type = MethodParameterUtils.getFirstParam(args, String.class);
            Integer flags = MethodParameterUtils.getFirstParam(args, Integer.class);
            List<ResolveInfo> resolves = filterHiddenResolves178(sanitizeResolveList(BlackBoxCore.getBPackageManager().queryIntentActivities(intent, flags, type, BActivityThread.getUserId())));
            tracePmCheck("queryIntentActivities", intent == null ? null : intent.getPackage(), resolves != null && !resolves.isEmpty());
            if (resolves != null && !resolves.isEmpty()) {
                if (BuildCompat.isN()) {
                    return ParceledListSliceCompat.create(resolves);
                }
                return resolves;
            }
            if (hideGms178(intentTargetPkg178(intent), "queryIntentActivities")) {
                if (BuildCompat.isN()) {
                    return ParceledListSliceCompat.create(new ArrayList<ResolveInfo>());
                }
                return new ArrayList<ResolveInfo>();
            }
            return method.invoke(who, args);
        }
    }

    // Lab 1.0.196: queryIntentServices had NO proxy hook, so guest
    // service discovery (GMS/Chimera/authenticator checks) went to
    // the HOST PackageManager and saw host GMS components that can
    // never bind inside the space. Virtual PM first; GMS/GSF/vending
    // targets never fall through to host.
    @ProxyMethod("queryIntentServices")
    public static class QueryIntentServices extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Intent intent = MethodParameterUtils.getFirstParam(args, Intent.class);
            String type = MethodParameterUtils.getFirstParam(args, String.class);
            Integer flags = MethodParameterUtils.getFirstParam(args, Integer.class);
            if (hideGms178(intentTargetPkg178(intent), "queryIntentServices")) {
                return BuildCompat.isN()
                        ? ParceledListSliceCompat.create(new ArrayList<ResolveInfo>())
                        : new ArrayList<ResolveInfo>();
            }
            List<ResolveInfo> resolves = filterHiddenResolves178(sanitizeResolveList(
                    BlackBoxCore.getBPackageManager().queryIntentServices(
                            intent, flags, BActivityThread.getUserId())));
            tracePmCheck("queryIntentServices",
                    intent == null ? null : intent.getPackage(),
                    resolves != null && !resolves.isEmpty());
            if (resolves != null && !resolves.isEmpty()) {
                return BuildCompat.isN()
                        ? ParceledListSliceCompat.create(resolves) : resolves;
            }
            String target = intentTargetPkg178(intent);
            if (isGmsFamily196(target)) {
                return BuildCompat.isN()
                        ? ParceledListSliceCompat.create(new ArrayList<ResolveInfo>())
                        : new ArrayList<ResolveInfo>();
            }
            return method.invoke(who, args);
        }
    }

    private static boolean isGmsFamily196(String pkg) {
        return "com.google.android.gms".equals(pkg)
                || "com.google.android.gsf".equals(pkg)
                || "com.android.vending".equals(pkg);
    }

    @ProxyMethod("resolveContentProvider")
    public static class ResolveContentProvider extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String authority = (String) args[0];
            int flags = MethodParameterUtils.toInt(args[1]);
            ProviderInfo providerInfo = BlackBoxCore.getBPackageManager().resolveContentProvider(authority, flags, BActivityThread.getUserId());
            if (providerInfo == null) {
                // Lab 1.0.192: never fall through to host GMS/GSF/Vending.
                if (authority != null && (authority.contains("com.google.android.gms")
                        || authority.contains("com.android.vending")
                        || authority.contains("com.google.android.gsf"))) {
                    return null;
                }
                return method.invoke(who, args);
            }
            return providerInfo;
        }
    }

    @ProxyMethod("canRequestPackageInstalls")
    public static class CanRequestPackageInstalls extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceFirstAppPkg(args);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getPackagesForUid")
    public static class GetPackagesForUid extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int uid = (Integer) args[0];
            if (uid == BlackBoxCore.getHostUid()) {
                args[0] = BActivityThread.getBUid();
                uid = (int) args[0];
            }
            String[] packagesForUid = BlackBoxCore.getBPackageManager().getPackagesForUid(uid);
            Slog.d(TAG, args[0] + " , " + BActivityThread.getAppProcessName() + " GetPackagesForUid: " + Arrays.toString(packagesForUid));
            return packagesForUid;
        }
    }

    @ProxyMethod("getInstallerPackageName")
    public static class GetInstallerPackageName extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            
            return "com.android.vending";
        }
    }

    @ProxyMethod("getSharedLibraries")
    public static class GetSharedLibraries extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            
            return ParceledListSliceCompat.create(new ArrayList<>());
        }
    }

    @ProxyMethod("getComponentEnabledSetting")
    public static class getComponentEnabledSetting extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            ComponentName componentName = (ComponentName) args[0];
            String packageName = componentName.getPackageName();
            ApplicationInfo applicationInfo = BlackBoxCore.getBPackageManager().getApplicationInfo(packageName,0, BActivityThread.getUserId());





            if(applicationInfo != null){
                return PackageManager.COMPONENT_ENABLED_STATE_DEFAULT;
            }
            if (AppSystemEnv.isOpenPackage(componentName)) {
                return method.invoke(who, args);
            }
            throw new IllegalArgumentException();
        }
    }





    @ProxyMethod("checkPermission")
    public static class SimpleAudioPermissionHook extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String permission = (String) args[0];
            String packageName = (String) args[1];
            
            
            if (isAudioPermission(permission)) {
                Slog.d(TAG, "SimpleAudioPermissionHook: Granting audio permission: " + permission + " to " + packageName);
                return PackageManager.PERMISSION_GRANTED;
            }

            
            if (isStorageOrMediaPermission(permission)) {
                Slog.d(TAG, "SimpleAudioPermissionHook: Granting storage/media permission: " + permission + " to " + packageName);
                return PackageManager.PERMISSION_GRANTED;
            }
            
            
            if (isNotificationOrXiaomiPermission(permission)) {
                Slog.d(TAG, "SimpleAudioPermissionHook: Granting notification/Xiaomi permission: " + permission + " to " + packageName);
                return PackageManager.PERMISSION_GRANTED;
            }
            
            
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("checkSelfPermission")
    public static class CheckSelfPermission extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String permission = (String) args[0];
            String packageName = (String) args[1];
            
            
            if (isAudioPermission(permission)) {
                Slog.d(TAG, "CheckSelfPermission: Granting audio permission: " + permission + " to " + packageName);
                return PackageManager.PERMISSION_GRANTED;
            }

            
            if (isStorageOrMediaPermission(permission)) {
                Slog.d(TAG, "CheckSelfPermission: Granting storage/media permission: " + permission + " to " + packageName);
                return PackageManager.PERMISSION_GRANTED;
            }
            
            
            if (isNotificationOrXiaomiPermission(permission)) {
                Slog.d(TAG, "CheckSelfPermission: Granting notification/Xiaomi permission: " + permission + " to " + packageName);
                return PackageManager.PERMISSION_GRANTED;
            }
            
            
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("shouldShowRequestPermissionRationale")
    public static class ShouldShowRequestPermissionRationale extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String permission = (String) args[0];
            String packageName = (String) args[1];
            
            
            if (isAudioPermission(permission)) {
                Slog.d(TAG, "ShouldShowRequestPermissionRationale: Not showing rationale for audio permission: " + permission);
                return false;
            }

            
            if (isStorageOrMediaPermission(permission)) {
                Slog.d(TAG, "ShouldShowRequestPermissionRationale: Not showing rationale for storage/media permission: " + permission);
                return false;
            }
            
            
            if (isNotificationOrXiaomiPermission(permission)) {
                Slog.d(TAG, "ShouldShowRequestPermissionRationale: Not showing rationale for notification/Xiaomi permission: " + permission);
                return false;
            }
            
            
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("requestPermissions")
    public static class RequestPermissions extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String[] permissions = (String[]) args[0];
            String packageName = (String) args[1];
            
            
            
            if (permissions != null) {
                Slog.d(TAG, "RequestPermissions: Allowing permission request flow for: " + java.util.Arrays.toString(permissions));
            }
            
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getDrawable")
    public static class DisableIconLoading extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            
            Slog.d(TAG, "Blocking icon loading to prevent resource errors");
            return null; 
        }
    }

    
    private static boolean isStorageOrMediaPermission(String permission) {
        if (permission == null) return false;
        
        if (permission.equals(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                || permission.equals(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
            return true;
        }
        
        if (permission.equals(android.Manifest.permission.READ_MEDIA_AUDIO)
                || permission.equals(android.Manifest.permission.READ_MEDIA_VIDEO)
                || permission.equals(android.Manifest.permission.READ_MEDIA_IMAGES)
                || permission.equals("android.permission.READ_MEDIA_VISUAL")
                || permission.equals("android.permission.READ_MEDIA_AURAL")
                || permission.equals(android.Manifest.permission.ACCESS_MEDIA_LOCATION)) {
            return true;
        }
        
        if (permission.equals("android.permission.READ_MEDIA_AUDIO_USER_SELECTED")
                || permission.equals("android.permission.READ_MEDIA_VIDEO_USER_SELECTED")
                || permission.equals("android.permission.READ_MEDIA_IMAGES_USER_SELECTED")
                || permission.equals("android.permission.READ_MEDIA_VISUAL_USER_SELECTED")
                || permission.equals("android.permission.READ_MEDIA_AURAL_USER_SELECTED")) {
            return true;
        }
        return false;
    }

    
    private static boolean isAudioPermission(String permission) {
        if (permission == null) return false;
        return permission.equals(android.Manifest.permission.RECORD_AUDIO)
                || permission.equals(android.Manifest.permission.CAPTURE_AUDIO_OUTPUT)
                || permission.equals(android.Manifest.permission.MODIFY_AUDIO_SETTINGS)
                || permission.equals("android.permission.FOREGROUND_SERVICE_MICROPHONE")
                || permission.equals("android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION")
                || permission.equals("android.permission.FOREGROUND_SERVICE_CAMERA")
                || permission.equals("android.permission.FOREGROUND_SERVICE_LOCATION")
                || permission.equals("android.permission.FOREGROUND_SERVICE_HEALTH")
                || permission.equals("android.permission.FOREGROUND_SERVICE_DATA_SYNC")
                || permission.equals("android.permission.FOREGROUND_SERVICE_SPECIAL_USE")
                || permission.equals("android.permission.FOREGROUND_SERVICE_SYSTEM_EXEMPTED")
                || permission.equals("android.permission.FOREGROUND_SERVICE_PHONE_CALL")
                || permission.equals("android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE");
    }
    
    
    private static boolean isNotificationOrXiaomiPermission(String permission) {
        if (permission == null) return false;
        
        
        if (permission.equals("android.permission.POST_NOTIFICATIONS")) {
            return true;
        }
        
        
        if (permission.equals("miui.permission.USE_INTERNAL_GENERAL_API") ||
            permission.equals("miui.permission.OPTIMIZE_POWER") ||
            permission.equals("miui.permission.RUN_IN_BACKGROUND") ||
            permission.equals("miui.permission.POST_NOTIFICATIONS") ||
            permission.equals("miui.permission.AUTO_START") ||
            permission.equals("miui.permission.BACKGROUND_POPUP_WINDOW") ||
            permission.equals("miui.permission.SHOW_WHEN_LOCKED") ||
            permission.equals("miui.permission.TURN_SCREEN_ON")) {
            return true;
        }
        
        return false;
    }

    @ProxyMethod("setSplashScreenTheme")
    public static class SetSplashScreenTheme extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            
            
            
            String packageName = args.length > 0 ? (String) args[0] : "unknown";
            Slog.d(TAG, "SetSplashScreenTheme: Bypassing UID check for package: " + packageName);
            
            
            boolean isXiaomi = BuildCompat.isMIUI() || 
                              Build.MANUFACTURER.toLowerCase().contains("xiaomi") ||
                              Build.BRAND.toLowerCase().contains("xiaomi") ||
                              Build.DISPLAY.toLowerCase().contains("hyperos");
                              
            if (isXiaomi) {
                Slog.d(TAG, "SetSplashScreenTheme: Detected Xiaomi/HyperOS, using enhanced bypass");
                
                return null;
            }
            
            
            try {
                return method.invoke(who, args);
            } catch (SecurityException e) {
                Slog.w(TAG, "SetSplashScreenTheme: SecurityException caught, bypassing: " + e.getMessage());
                return null;
            } catch (Exception e) {
                
                if (e.getCause() instanceof SecurityException) {
                    Slog.w(TAG, "SetSplashScreenTheme: SecurityException (wrapped) caught, bypassing: " + e.getCause().getMessage());
                    return null;
                }
                throw e; 
            }
        }
    }

    
    public static class XiaomiSecurityBypass extends MethodHook {
        private static final String[] XIAOMI_SECURITY_METHODS = {
            "setApplicationEnabledSetting",
            "setComponentEnabledSetting", 
            "setInstallLocation",
            "setInstallerPackageName",
            "setPackageStoppedState",
            "setSystemAppState",
            "setApplicationCategoryHint",
            "setApplicationHiddenSettingAsUser",
            "setBlockUninstallForUser",
            "setDefaultBrowserPackageNameAsUser",
            "setDistractingPackageRestrictionsAsUser",
            "setPackagesSuspendedAsUser",
            "setUpdateAvailable",
            "setRequiredForSystemUser",
            "setSystemAppHiddenUntilInstalled",
            "setHarmfulAppWarningEnabled",
            "setKeepUninstalledPackages",
            "verifyIntentFilter",
            "verifyPendingInstall",
            "extendVerificationTimeout",
            "setDefaultHomeActivity",
            "resetApplicationPreferences",
            "clearApplicationProfileData",
            "clearApplicationUserData",
            "deleteApplicationCacheFiles",
            "deleteApplicationCacheFilesAsUser",
            "freeStorageAndNotify",
            "freeStorage",
            "movePackage",
            "movePackageToSd",
            "movePrimaryStorage"
        };

        @Override
        public boolean isEnable() {
            
            return BuildCompat.isMIUI() || 
                   Build.MANUFACTURER.toLowerCase().contains("xiaomi") ||
                   Build.BRAND.toLowerCase().contains("xiaomi") ||
                   Build.DISPLAY.toLowerCase().contains("hyperos");
        }

        @Override
        public String getMethodName() {
            return null; 
        }

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String methodName = method.getName();
            
            
            for (String securityMethod : XIAOMI_SECURITY_METHODS) {
                if (securityMethod.equals(methodName)) {
                    Slog.d(TAG, "XiaomiSecurityBypass: Intercepting " + methodName + " on Xiaomi/HyperOS");
                    
                    
                    if (method.getReturnType() == void.class) {
                        return null;
                    }
                    
                    else if (method.getReturnType() == boolean.class) {
                        return true;
                    }
                    
                    else if (method.getReturnType() == int.class) {
                        return 0;
                    }
                    
                    else {
                        return null;
                    }
                }
            }
            
            
            try {
                return method.invoke(who, args);
            } catch (SecurityException e) {
                Slog.w(TAG, "XiaomiSecurityBypass: SecurityException in " + methodName + ", bypassing: " + e.getMessage());
                
                if (method.getReturnType() == boolean.class) {
                    return false;
                } else if (method.getReturnType() == int.class) {
                    return -1;
                } else {
                    return null;
                }
            } catch (Exception e) {
                if (e.getCause() instanceof SecurityException) {
                    Slog.w(TAG, "XiaomiSecurityBypass: SecurityException (wrapped) in " + methodName + ", bypassing: " + e.getCause().getMessage());
                    if (method.getReturnType() == boolean.class) {
                        return false;
                    } else if (method.getReturnType() == int.class) {
                        return -1;
                    } else {
                        return null;
                    }
                }
                throw e;
            }
        }
    }
}
