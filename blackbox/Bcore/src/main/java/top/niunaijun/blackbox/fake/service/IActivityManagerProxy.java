package top.niunaijun.blackbox.fake.service;

import android.Manifest;
import android.app.ActivityManager;
import android.app.IServiceConnection;
import android.content.ComponentName;
import android.content.Context;
import android.content.IIntentReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.ResolveInfo;
import android.os.IBinder;
import android.os.IInterface;
import android.util.Log;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Objects;

import black.android.app.BRActivityManagerNative;
import black.android.app.BRActivityManagerOreo;
import black.android.app.BRLoadedApkReceiverDispatcher;
import black.android.app.BRLoadedApkReceiverDispatcherInnerReceiver;
import black.android.app.BRLoadedApkServiceDispatcher;
import black.android.app.BRLoadedApkServiceDispatcherInnerConnection;
import black.android.content.BRContentProviderNative;
import black.android.content.pm.BRUserInfo;
import black.android.util.BRSingleton;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.core.GmsHidePolicy;
import top.niunaijun.blackbox.core.env.AppSystemEnv;
import top.niunaijun.blackbox.entity.AppConfig;
import top.niunaijun.blackbox.entity.am.RunningAppProcessInfo;
import top.niunaijun.blackbox.entity.am.RunningServiceInfo;
import top.niunaijun.blackbox.fake.delegate.ContentProviderDelegate;
import top.niunaijun.blackbox.fake.delegate.InnerReceiverDelegate;
import top.niunaijun.blackbox.fake.delegate.ServiceConnectionDelegate;
import top.niunaijun.blackbox.fake.frameworks.BActivityManager;
import top.niunaijun.blackbox.fake.frameworks.BPackageManager;
import top.niunaijun.blackbox.fake.hook.ClassInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.fake.hook.ScanClass;
import top.niunaijun.blackbox.fake.service.base.PkgMethodProxy;
import top.niunaijun.blackbox.fake.service.context.providers.ContentProviderStub;
import top.niunaijun.blackbox.proxy.ProxyManifest;
import top.niunaijun.blackbox.proxy.record.ProxyBroadcastRecord;
import top.niunaijun.blackbox.proxy.record.ProxyPendingRecord;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.Reflector;
import top.niunaijun.blackbox.utils.compat.ActivityManagerCompat;
import top.niunaijun.blackbox.utils.compat.BuildCompat;
import top.niunaijun.blackbox.utils.compat.ParceledListSliceCompat;
import top.niunaijun.blackbox.utils.compat.TaskDescriptionCompat;
import top.niunaijun.blackbox.utils.Slog;

import static android.content.Context.RECEIVER_EXPORTED;
import static android.content.Context.RECEIVER_NOT_EXPORTED;
import static android.content.pm.PackageManager.GET_META_DATA;
import static android.content.pm.PackageManager.PERMISSION_GRANTED;


@ScanClass(ActivityManagerCommonProxy.class)
public class IActivityManagerProxy extends ClassInvocationStub {
    public static final String TAG = "ActivityManagerStub";

    @Override
    protected Object getWho() {
        Object iActivityManager = null;
        if (BuildCompat.isOreo()) {
            iActivityManager = BRActivityManagerOreo.get().IActivityManagerSingleton();
        } else if (BuildCompat.isL()) {
            iActivityManager = BRActivityManagerNative.get().gDefault();
        }
        return BRSingleton.get(iActivityManager).get();
    }

    @Override
    protected void inject(Object base, Object proxy) {
        Object iActivityManager = null;
        if (BuildCompat.isOreo()) {
            iActivityManager = BRActivityManagerOreo.get().IActivityManagerSingleton();
        } else if (BuildCompat.isL()) {
            iActivityManager = BRActivityManagerNative.get().gDefault();
        }
        BRSingleton.get(iActivityManager)._set_mInstance(proxy);
    }

    @Override
    public boolean isBadEnv() {
        return getProxyInvocation() != getWho();
    }

    @Override
    protected void onBindMethod() {
        super.onBindMethod();
        addMethodHook(new PkgMethodProxy("getAppStartMode"));
        addMethodHook(new PkgMethodProxy("setAppLockedVerifying"));
        addMethodHook(new PkgMethodProxy("reportJunkFromApp"));
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        try {
            return super.invoke(proxy, method, args);
        } catch (SecurityException e) {
            
            String methodName = method.getName();
            Slog.w(TAG, "ActivityManager invoke: SecurityException in " + methodName + ", returning safe default", e);
            
            
            if (methodName.startsWith("set") || methodName.startsWith("update")) {
                return null; 
            } else if (methodName.startsWith("get") || methodName.startsWith("query")) {
                return null; 
            } else if (methodName.startsWith("start") || methodName.startsWith("bind")) {
                return false; 
            } else if (methodName.startsWith("stop") || methodName.startsWith("unbind")) {
                return true; 
            } else {
                return null; 
            }
        } catch (Exception e) {
            Slog.e(TAG, "ActivityManager invoke: Unexpected error in " + method.getName(), e);
            return super.invoke(proxy, method, args);
        }
    }

    @ProxyMethod("getContentProvider")
    public static class GetContentProvider extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int authIndex = getAuthIndex();
            Object auth = args[authIndex];
            Object content = null;

            if (auth instanceof String) {
                if (ProxyManifest.isProxy((String) auth)) {
                    return method.invoke(who, args);
                }

                if (BuildCompat.isQ()) {
                    args[1] = BlackBoxCore.getHostPkg();
                }

                // v1.0.138: appdoctor প্রোভাইডার forward কোরো না — আসল GMS
                // INTERNAL_BROADCAST সিগনেচার পারমিশন চেয়ে ভার্চুয়াল কলারকে
                // ফিরিয়ে দেয় (SecurityException), আর Google app-এর init
                // সেখানেই আটকায়; ভার্চুয়াল GMS-এর নিজের AppDoctorProvider
                // আছে, নিচের virtual resolve-ই ঠিক পথ।
                // Lab 1.0.192: default-deny host GMS/GSF/Vending providers.
                // Guest must use the in-space microG provider (virtual
                // resolve below) or get null - never the phone's real GMS.
                // (Phone verdict 2026-12-13: guest believed GMS missing and
                // nagged "Install Google Play services", tap escaped to
                // host Play Store.)
                if (auth.equals("settings")
                        || auth.equals("media")
                        || auth.equals("telephony")
                        || auth.equals("com.huawei.android.launcher.settings")
                        || auth.equals("com.hihonor.android.launcher.settings")) {
                    content = method.invoke(who, args);
                    ContentProviderDelegate.update(content, (String) auth);
                    return content;
                } else {
                    

                    ProviderInfo providerInfo = BlackBoxCore.getBPackageManager()
                            .resolveContentProvider(
                                    (String) auth, GET_META_DATA, BActivityThread.getUserId());
                    if (providerInfo == null) {
                        
                        return null;
                    }

                    
                    IBinder providerBinder = null;
                    if (BActivityThread.getAppPid() != -1) {
                        AppConfig appConfig = BlackBoxCore.getBActivityManager()
                                .initProcess(
                                        providerInfo.packageName,
                                        providerInfo.processName,
                                        BActivityThread.getUserId());
                        if (appConfig == null) {
                            // v1.0.134: initProcess প্রসেস চালু করতে না পারলে null দেয় —
                            // bpid পড়তে গিয়ে NPE হতো। প্রোভাইডার নেই জানিয়ে ফিরে যাও।
                            Slog.w(TAG, "GetContentProvider: initProcess returned null for " + providerInfo.packageName);
                            return null;
                        }
                        if (appConfig.bpid != BActivityThread.getAppPid()) {
                            providerBinder = BlackBoxCore.getBActivityManager()
                                    .acquireContentProviderClient(providerInfo);
                        }
                        args[authIndex] = ProxyManifest.getProxyAuthorities(appConfig.bpid);
                        args[getUserIndex()] = BlackBoxCore.getHostUserId();
                    }
                    if (providerBinder == null)
                        return null;

                    content = method.invoke(who, args);
                    Reflector.with(content).field("info").set(providerInfo);
                    Reflector.with(content)
                            .field("provider")
                            .set(
                                    new ContentProviderStub()
                                            .wrapper(
                                                    BRContentProviderNative.get().asInterface(providerBinder),
                                                    providerInfo.packageName));
                }

                return content;
            }
            return method.invoke(who, args);
        }

        protected int getAuthIndex() {
            
            if (BuildCompat.isQ()) {
                return 2;
            } else {
                return 1;
            }
        }

        protected int getUserIndex() {
            return getAuthIndex() + 1;
        }
    }

    @ProxyMethod("startService")
    public static class StartService extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Intent intent = (Intent) args[1];
            String resolvedType = (String) args[2];
            ResolveInfo resolveInfo = BlackBoxCore.getBPackageManager().resolveService(intent, 0, resolvedType, BActivityThread.getUserId());
            tracePushService(intent, resolveInfo);
            traceGmsService(intent, resolveInfo);
            if (resolveInfo == null) {
                // v1.0.175: GMS-hide - a GMS-target startService from
                // katana/orca must fail as "package absent" (null),
                // not fall through to the real AMS, where the real
                // GMS on the phone would answer it.
                String targetPkg175 = intent.getComponent() != null
                        ? intent.getComponent().getPackageName() : intent.getPackage();
                String caller175 = BActivityThread.getAppPackageName();
                if (GmsHidePolicy.isHiddenFor(caller175, targetPkg175)) {
                    GmsHidePolicy.traceHide(caller175, targetPkg175, "startService");
                    return null;
                }
                return method.invoke(who, args);
            }

            int requireForegroundIndex = getRequireForeground();
            boolean requireForeground = false;
            if (requireForegroundIndex != -1) {
                requireForeground = (boolean) args[requireForegroundIndex];
            }
            ComponentName started = BlackBoxCore.getBActivityManager().startService(intent, resolvedType, requireForeground, BActivityThread.getUserId());
            traceMqttStartOutcome(intent, resolveInfo, started);
            return started;
        }

        public int getRequireForeground() {
            if (BuildCompat.isOreo()) {
                return 3;
            }
            return -1;
        }

        // v1.0.151: পুশ-তদন্তের ট্রেস (আচরণে কোনো বদল নয়)।
        // FirebaseMessagingService চালু হওয়া মানেই MESSAGING_EVENT
        // action-এ startService — PushSvc: লাইন থাকলে FCM ডেলিভারি
        // guest-এর দরজা পর্যন্ত পৌঁছেছে; resolved=false হলে ভার্চুয়াল
        // PM-এ সার্ভিসটাই মেলেনি। Facebook-এর নিজের MQTT পুশ
        // সার্ভিসের ক্লাস নামে mqtt থাকলেও একই লাইনে ধরা পড়বে।
        private static void tracePushService(Intent intent, ResolveInfo resolveInfo) {
            try {
                String action = intent.getAction();
                String cls = null;
                if (intent.getComponent() != null) {
                    cls = intent.getComponent().getClassName();
                } else if (resolveInfo != null && resolveInfo.serviceInfo != null) {
                    cls = resolveInfo.serviceInfo.name;
                }
                boolean push = "com.google.firebase.MESSAGING_EVENT".equals(action)
                        || "com.google.firebase.INSTANCE_ID_EVENT".equals(action)
                        || (cls != null && (cls.contains("firebase") || cls.contains("Firebase")
                                || cls.contains("Mqtt") || cls.contains("mqtt")));
                if (!push) {
                    return;
                }
                BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(),
                        "PushSvc: from=" + BActivityThread.getAppPackageName()
                                + " action=" + action + " class=" + cls
                                + " resolved=" + (resolveInfo != null));
                // v1.0.152: MQTT লাইভনেস — katana-র MqttServiceV2
                // resolve+start হয় (PushSvc ×14, 2026-11-23), কিন্তু
                // connection সত্যিই ওঠে/টেকে কিনা অজানা। MQTT ক্লাসের
                // start/stop আলাদা MqttTrace ট্যাগে রাখো; guest
                // প্রসেসের ভেতরের create/destroy/startCommand
                // AppServiceDispatcher একই ট্যাগে লেখে — দুটো মিলিয়ে
                // সার্ভিসটার জীবনকাল (কখন উঠল, কখন মরল) মাপা যাবে।
                if (cls != null && (cls.contains("Mqtt") || cls.contains("mqtt"))) {
                    BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(),
                            "MqttTrace: startService from=" + BActivityThread.getAppPackageName()
                                    + " class=" + cls
                                    + " resolved=" + (resolveInfo != null));
                }
            } catch (Throwable ignored) { }
        }

        // v1.0.159: নোটিফিকেশন-তদন্ত (আচরণে কোনো বদল নয়)। Google
        // প্যাকেজের (gms/gsf/vending) সার্ভিসে startService — যেকোনো
        // caller থেকে, guest GMS নিজে হলেও। guest GMS-এর checkin /
        // GCM / scheduler সার্ভিসগুলো সত্যিই চালু হয় কিনা এটাই তার
        // একমাত্র AMS-স্তরের প্রমাণ: GmsSvc লাইন from=
        // com.google.android.gms মানে guest GMS নিজের সার্ভিস চালু
        // করছে (জীবিত থাকার লক্ষণ); একদম লাইন না থাকলে GMS clone
        // কখনো নিজের push/checkin সার্ভিসই তোলেনি। resolved=false
        // হলে এই hook আসল AMS-এ ফলথ্রু করে (host পরিচয়ে) — সেটাও
        // লাইনে ধরা থাকে।
        private static void traceGmsService(Intent intent, ResolveInfo resolveInfo) {
            try {
                String targetPkg = null;
                if (intent.getComponent() != null) {
                    targetPkg = intent.getComponent().getPackageName();
                } else if (intent.getPackage() != null) {
                    targetPkg = intent.getPackage();
                } else if (resolveInfo != null && resolveInfo.serviceInfo != null) {
                    targetPkg = resolveInfo.serviceInfo.packageName;
                }
                if (!"com.google.android.gms".equals(targetPkg)
                        && !"com.google.android.gsf".equals(targetPkg)
                        && !"com.android.vending".equals(targetPkg)) {
                    return;
                }
                String cls = null;
                if (intent.getComponent() != null) {
                    cls = intent.getComponent().getClassName();
                } else if (resolveInfo != null && resolveInfo.serviceInfo != null) {
                    cls = resolveInfo.serviceInfo.name;
                }
                BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(),
                        "GmsSvc: from=" + BActivityThread.getAppPackageName()
                                + " action=" + intent.getAction()
                                + " class=" + cls
                                + " target=" + targetPkg
                                + " resolved=" + (resolveInfo != null));
            } catch (Throwable ignored) { }
        }

        // v1.0.162: MQTT start-এর ফলাফল (শুধু প্রমাণ — আচরণে কোনো
        // বদল নয়)। tracePushService চেষ্টাটা লেখে (resolved= সহ),
        // কিন্তু virtual AMS-এর আসল start ব্যর্থ হলে (BActivityManager
        // .startService retries শেষে null ফেরত দেয় — যেমন :black
        // মৃত/ধীর হলে) এতদিন কোনো লাইন থাকত না; .161-এর রিপোর্টে
        // তাই শুধু resolved=true লাইনই দেখা গেছে। এখন MQTT ক্লাসের
        // start null ফিরলেই FAILED লাইন থাকে। সফল start-এ কোনো
        // বাড়তি লাইন নয় (PushSvc-তেই তা ধরা আছে)।
        private static void traceMqttStartOutcome(Intent intent, ResolveInfo resolveInfo, ComponentName started) {
            try {
                if (started != null) {
                    return;
                }
                String cls = null;
                if (intent.getComponent() != null) {
                    cls = intent.getComponent().getClassName();
                } else if (resolveInfo != null && resolveInfo.serviceInfo != null) {
                    cls = resolveInfo.serviceInfo.name;
                }
                if (cls == null || !(cls.contains("Mqtt") || cls.contains("mqtt"))) {
                    return;
                }
                BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(),
                        "MqttTrace: startService FAILED from=" + BActivityThread.getAppPackageName()
                                + " class=" + cls
                                + " resolved=" + (resolveInfo != null)
                                + " result=null");
            } catch (Throwable ignored) { }
        }
    }

    @ProxyMethod("stopService")
    public static class StopService extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                Intent intent = (Intent) args[1];
                String resolvedType = (String) args[2];

                // v1.0.152: MQTT লাইভনেস (উপরের StartService দেখো) —
                // MQTT সার্ভিসের stop-ও একই ট্যাগে ধরো।
                try {
                    if (intent != null && intent.getComponent() != null) {
                        String stopCls = intent.getComponent().getClassName();
                        if (stopCls != null && (stopCls.contains("Mqtt") || stopCls.contains("mqtt"))) {
                            BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(),
                                    "MqttTrace: stopService from=" + BActivityThread.getAppPackageName()
                                            + " class=" + stopCls);
                        }
                    }
                } catch (Throwable ignored) { }

                        if (intent != null && intent.getComponent() != null) {
                            String servicePackage = intent.getComponent().getPackageName();
                            String currentPackage = BActivityThread.getAppPackageName();

                            
                            if (!servicePackage.equals(currentPackage)) {
                                Slog.w(TAG, "StopService: Attempting to stop service from different package: " +
                                        servicePackage + " (current: " + currentPackage + "), returning false");
                                return false;
                            }
                        }
                
                return BlackBoxCore.getBActivityManager().stopService(intent, resolvedType, BActivityThread.getUserId());
            } catch (SecurityException e) {
                Slog.w(TAG, "StopService: SecurityException caught, returning false", e);
                return false;
            } catch (Exception e) {
                Slog.e(TAG, "StopService: Error stopping service", e);
                return false;
            }
        }
    }

    @ProxyMethod("stopServiceToken")
    public static class StopServiceToken extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                ComponentName componentName = (ComponentName) args[0];
                IBinder token = (IBinder) args[1];
                
                                        
                        if (componentName != null) {
                            String servicePackage = componentName.getPackageName();
                            String currentPackage = BActivityThread.getAppPackageName();

                            
                            if (!servicePackage.equals(currentPackage)) {
                                Slog.w(TAG, "StopServiceToken: Attempting to stop service from different package: " +
                                        servicePackage + " (current: " + currentPackage + "), returning true");
                                return true;
                            }
                        }
                
                BlackBoxCore.getBActivityManager().stopServiceToken(componentName, token, BActivityThread.getUserId());
                return true;
            } catch (SecurityException e) {
                Slog.w(TAG, "StopServiceToken: SecurityException caught, returning true", e);
                return true;
            } catch (Exception e) {
                Slog.e(TAG, "StopServiceToken: Error stopping service token", e);
                return true;
            }
        }
    }

    @ProxyMethod("setActivityLocusContext")
    public static class SetActivityLocusContext extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                                        
                        if (args != null && args.length >= 2) {
                            String targetPackage = (String) args[1];
                            String currentPackage = BActivityThread.getAppPackageName();

                            
                            if (targetPackage != null && !targetPackage.equals(currentPackage)) {
                                Slog.w(TAG, "SetActivityLocusContext: Attempting to set locus context for different package: " +
                                        targetPackage + " (current: " + currentPackage + "), returning success");
                                return null; 
                            }
                        }
                
                
                return method.invoke(who, args);
            } catch (SecurityException e) {
                Slog.w(TAG, "SetActivityLocusContext: SecurityException caught, returning success", e);
                return null; 
            } catch (Exception e) {
                Slog.e(TAG, "SetActivityLocusContext: Error setting locus context", e);
                return null; 
            }
        }
    }

    public static Object BindServiceCommon(Object who, Method method, Object[] args,int callingPackageIndex) throws Throwable {
        Intent intent = (Intent) args[2];
        String resolvedType = (String) args[3];
        IServiceConnection connection = (IServiceConnection) args[4];

        if (intent == null) {
            Slog.w(TAG, "BindServiceCommon: Intent is null, proceeding with original call");
            return method.invoke(who, args);
        }

        int userId = intent.getIntExtra("_B_|_UserId", -1);
        userId = userId == -1 ? BActivityThread.getUserId() : userId;
        // ভার্চুয়াল (ক্লোন করা) প্যাকেজের সার্ভিস কিনা। এমন intent আসল AM-এ
        // গেলে UID না মেলায় AM ঋণাত্মক কোড ফেরত দেয় আর LoadedApk
        // SecurityException ("Not allowed to bind to service") ছোড়ে — Chrome
        // FATAL ক্র্যাশ করে (v1.0.59-এ SandboxedProcessService0-তেই হয়েছে)।
        // redirect ব্যর্থ হলে আসল কলে ফলব্যাক নয় — bind ব্যর্থ (0) ফেরত দাও।
        // bindService/bindServiceInstance/bindIsolatedService int ফেরত দেয়,
        // 0 মানে "bind হয়নি" (LoadedApk false দেয়, exception নয়) — Chrome
        // সেটা সামলে child প্রসেস আবার চালানোর চেষ্টা করতে পারে।
        boolean isVirtual = isVirtualServiceIntent(intent, userId);
        // v1.0.159: নোটিফিকেশন-তদন্তের bind ট্রেস (আচরণে কোনো বদল নয়)।
        // FCM রেজিস্ট্রেশন app প্রসেস ছাড়ে bindService দিয়ে —
        // com.google.android.gms/gsf প্যাকেজের সার্ভিসে bind (GoogleApi /
        // CloudMessaging Rpc transport) — অথবা app-এর নিজের MQTT
        // সার্ভিসে bind দিয়ে। এতদিন এই bind-গুলোর ফলাফল কোথাও লেখা
        // হতো না: virtual resolve হলো কিনা, redirect সফল হলো কিনা,
        // নাকি নিঃশব্দে 0 (bind ব্যর্থ) ফিরল — PushBcast/PushSvc
        // কোনোটাই তা বলে না। নিচের প্রতিটি return-এর আগে
        // traceBindOutcome159 ফলাফলটা লিখে রাখে (GmsBind: /
        // MqttTrace: bindService)।
        final String bindTargetPkg159 = intent.getComponent() != null
                ? intent.getComponent().getPackageName() : intent.getPackage();
        final boolean gmsTarget159 = "com.google.android.gms".equals(bindTargetPkg159)
                || "com.google.android.gsf".equals(bindTargetPkg159);
        String bindCls159 = intent.getComponent() != null
                ? intent.getComponent().getClassName() : null;
        try {
            // v1.0.177: notification fast-fail. Facebook/Messenger
            // register for FCM by binding the GMS clone's
            // PushMessagingRegistrarProxy; that bind currently
            // RESOLVES into the clone, whose registrar never returns
            // a token and never returns an error, so fbns retries the
            // bind forever and its own MQTT fallback never engages
            // (device reports: the same GmsBind REGISTER line every
            // ~11-20 s, FcmReg 0, PushRx 0). On GMS-less phones - and
            // in the rival cloner, which ships no GMS clone - the
            // same bind fails fast, Facebook reads it as "Play
            // services unavailable" and falls back to FBNS/MQTT.
            // Reproduce that failure here, BEFORE resolution: caller
            // in GmsHidePolicy.HIDE_CALLERS (katana/orca) and the
            // intent is the c2dm REGISTER surface (the REGISTER
            // action, or the registrar component itself) -> trace
            // with outcome fastfail177 and return 0, this method's
            // established "bind failed" answer. Nothing else is
            // touched: the GMS clone's own binds (caller = gms),
            // other apps, and all other Facebook binds pass through.
            String caller177 = BActivityThread.getAppPackageName();
            if (caller177 != null && GmsHidePolicy.HIDE_CALLERS.contains(caller177)) {
                boolean registerAction177 =
                        "com.google.android.c2dm.intent.REGISTER".equals(intent.getAction());
                ComponentName comp177 = intent.getComponent();
                boolean registrar177 = comp177 != null
                        && "com.google.android.gms".equals(comp177.getPackageName())
                        && "com.google.android.gms.gcm.PushMessagingRegistrarProxy"
                                .equals(comp177.getClassName());
                if (registerAction177 || registrar177) {
                    traceBindOutcome159(intent, bindTargetPkg159, true, bindCls159, false, "fastfail177");
                    return 0;
                }
            }
            ResolveInfo resolveInfo = BlackBoxCore.getBPackageManager().resolveService(intent, 0, resolvedType, userId);
            if (bindCls159 == null && resolveInfo != null && resolveInfo.serviceInfo != null) {
                bindCls159 = resolveInfo.serviceInfo.name;
            }
            if (resolveInfo != null || AppSystemEnv.isOpenPackage(intent.getComponent())) {
                Intent proxyIntent = BlackBoxCore.getBActivityManager().bindService(intent,
                        connection == null ? null : connection.asBinder(),
                        resolvedType,
                        userId);
                if (connection != null) {
                    if (intent.getComponent() == null && resolveInfo != null) {
                        intent.setComponent(new ComponentName(resolveInfo.serviceInfo.packageName, resolveInfo.serviceInfo.name));
                    }
                    IServiceConnection proxy = ServiceConnectionDelegate.createProxy(connection, intent);
                    args[4] = proxy;

                    WeakReference<?> weakReference = BRLoadedApkServiceDispatcherInnerConnection.get(connection).mDispatcher();
                    if (weakReference != null) {
                        BRLoadedApkServiceDispatcher.get(weakReference.get())._set_mConnection(proxy);
                    }
                }

                if (proxyIntent != null && proxyIntent.getComponent() != null &&
                    proxyIntent.getComponent().getPackageName().equals(BlackBoxCore.getHostPkg())){
                    int flagsIndex = getFlagsIndex(args);
                    if (flagsIndex >= 0) {
                        int flags = MethodParameterUtils.toInt(args[flagsIndex]);
                        flags &= ~Context.BIND_EXTERNAL_SERVICE;
                        args[flagsIndex] = flags;
                    }
                }
                args[callingPackageIndex] = BlackBoxCore.getHostPkg();

                if (proxyIntent != null && proxyIntent != intent) {
                    args[2] = proxyIntent;
                    try {
                        traceBindOutcome159(intent, bindTargetPkg159, gmsTarget159, bindCls159, resolveInfo != null, "virtual");
                        return method.invoke(who, args);
                    } catch (Exception e) {
                        Slog.e(TAG, "BindServiceCommon: proxy bind failed", e);
                        traceBindOutcome159(intent, bindTargetPkg159, gmsTarget159, bindCls159, resolveInfo != null, "failed0");
                        return 0;
                    }
                }
                // redirect হয়নি (proxyIntent null বা original intent ফেরত
                // এসেছে — যেমন stub প্রসেস চালু হতে দেরি হলে startProcessLocked
                // null দেয়)। ভার্চুয়াল intent আসল AM-এ পাঠিও না।
                Slog.w(TAG, "BindServiceCommon: redirect failed for " + intent.getComponent());
                traceBindOutcome159(intent, bindTargetPkg159, gmsTarget159, bindCls159, resolveInfo != null, "failed0");
                return 0;
            }
            if (isVirtual) {
                Slog.w(TAG, "BindServiceCommon: unresolved virtual service " + intent.getComponent());
                traceBindOutcome159(intent, bindTargetPkg159, gmsTarget159, bindCls159, false, "failed0");
                return 0;
            }
            // v1.0.175: GMS-hide - a GMS-target bind from katana/orca
            // that reached here unresolved (e.g. no component on the
            // intent, so isVirtual could not catch it) must still
            // fail as "package absent" (0), never fall through to
            // the real AMS / real GMS.
            String bindCaller175 = BActivityThread.getAppPackageName();
            if (GmsHidePolicy.isHiddenFor(bindCaller175, bindTargetPkg159)) {
                GmsHidePolicy.traceHide(bindCaller175, bindTargetPkg159, "bindService");
                traceBindOutcome159(intent, bindTargetPkg159, gmsTarget159, bindCls159, false, "failed0");
                return 0;
            }
            traceBindOutcome159(intent, bindTargetPkg159, gmsTarget159, bindCls159, resolveInfo != null, "real");
            return method.invoke(who, args);
        } catch (Exception e) {
            Slog.e(TAG, "BindServiceCommon: Unexpected error", e);
            if (isVirtual) {
                traceBindOutcome159(intent, bindTargetPkg159, gmsTarget159, bindCls159, false, "failed0");
                return 0;
            }
            traceBindOutcome159(intent, bindTargetPkg159, gmsTarget159, bindCls159, false, "real");
            return method.invoke(who, args);
        }
    }

    // v1.0.159: BindServiceCommon-এর ফলাফল ট্রেস (উপরে দেখো)। শুধু
    // Google প্যাকেজের (gms/gsf) সার্ভিসে bind আর MQTT ক্লাসের
    // সার্ভিসে bind-এই লেখে — বাকি bind-এ কোনো খরচ নেই। outcome:
    // virtual = virtual AMS দিয়ে stub প্রসেসে bind গেছে; failed0 =
    // caller নিঃশব্দে bind-ব্যর্থ (0) পেয়েছে; real = আসল AMS-এ
    // ফলথ্রু হয়েছে (host পরিচয়ে আসল GMS-এ পৌঁছাতে পারে)।
    private static void traceBindOutcome159(Intent intent, String targetPkg,
            boolean gmsTarget, String cls, boolean resolved, String outcome) {
        try {
            String from = BActivityThread.getAppPackageName();
            if (gmsTarget) {
                BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(),
                        "GmsBind: from=" + from
                                + " target=" + targetPkg
                                + " action=" + intent.getAction()
                                + " component=" + intent.getComponent()
                                + " resolved=" + resolved
                                + " outcome=" + outcome);
            }
            if (cls != null && cls.toLowerCase(java.util.Locale.US).contains("mqtt")) {
                BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(),
                        "MqttTrace: bindService from=" + from
                                + " class=" + cls
                                + " outcome=" + outcome);
            }
        } catch (Throwable ignored) { }
    }

    private static boolean isVirtualServiceIntent(Intent intent, int userId) {
        try {
            ComponentName comp = intent.getComponent();
            if (comp == null) return false;
            return BlackBoxCore.getBPackageManager().isInstalled(comp.getPackageName(), userId);
        } catch (Exception e) {
            return false;
        }
    }

    private static int getFlagsIndex(Object[] args) {
        
        for (int i = 5; i < args.length; i++) {
            Object arg = args[i];
            if (arg instanceof Integer || arg instanceof Long) {
                return i;
            }
        }
        return -1;
    }
    @ProxyMethod("bindService")
    public static class BindService extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return BindServiceCommon(who,method,args,6);
        }

        @Override
        protected boolean isEnable() {
            return BlackBoxCore.get().isBlackProcess() || BlackBoxCore.get().isServerProcess();
        }
    }

    
    @ProxyMethod("bindServiceInstance")
    public static class bindServiceInstance extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            // Chromium bindIsolatedService দিয়ে child প্রসেস (renderer/GPU) চালায়,
            // যা AM-এ bindServiceInstance হয়। BindServiceCommon proxy সার্ভিসে
            // (ProxyService$PN, non-isolated) বদলে দেয়, কিন্তু instanceName
            // ('0') থাকলে আসল AM বাতিল করে: "Can't use instance name with
            // non-isolated non-sdk sandbox service"। instanceName null করলে
            // সাধারণ bind হয় — proxy সার্ভিসে bind সফল হয়।
            // কিন্তু instanceName-ই প্রতিটি renderer-এর আলাদা পরিচয় ('0','1',...)।
            // শুধু null করলে সব instance একই processName-এ মিশে যায় আর
            // startProcessLocked আগের renderer-ই ফেরত দেয় — নেভিগেশনের নতুন
            // renderer কখনো শুরু হয় না, পেজ ফ্রিজ থাকে। তাই আসল AM-কে null
            // দেওয়ার আগে instanceName intent-এ extra হিসেবে রেখে দাও, যাতে
            // ActiveServices.bindService প্রতিটি instance-কে আলাদা প্রসেসে চালায়।
            Object instanceName = args[6];
            if (instanceName instanceof String && args[2] instanceof Intent) {
                ((Intent) args[2]).putExtra("_B_instanceName", (String) instanceName);
            }
            args[6] = null;
            return BindServiceCommon(who,method,args,7);
        }

        @Override
        protected boolean isEnable() {
            return BlackBoxCore.get().isBlackProcess() || BlackBoxCore.get().isServerProcess();
        }
    }

    
    @ProxyMethod("bindIsolatedService")
    public static class BindIsolatedService extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            // bindServiceInstance-এর মতো: আসল AM-কে null দাও, কিন্তু instanceName
            // intent-এ রেখে দাও যাতে প্রতিটি isolated instance আলাদা প্রসেস পায়।
            Object instanceName = args[6];
            if (instanceName instanceof String && args[2] instanceof Intent) {
                ((Intent) args[2]).putExtra("_B_instanceName", (String) instanceName);
            }
            args[6] = null;
            return BindServiceCommon(who,method,args,7);
        }

        @Override
        protected boolean isEnable() {
            return BlackBoxCore.get().isBlackProcess() || BlackBoxCore.get().isServerProcess();
        }
    }

    @ProxyMethod("unbindService")
    public static class UnbindService extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            IServiceConnection iServiceConnection = (IServiceConnection) args[0];
            if (iServiceConnection == null) {
                return method.invoke(who, args);
            }
            BlackBoxCore.getBActivityManager().unbindService(iServiceConnection.asBinder(), BActivityThread.getUserId());
            ServiceConnectionDelegate delegate = ServiceConnectionDelegate.getDelegate(iServiceConnection.asBinder());
            if (delegate != null) {
                args[0] = delegate;
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getRunningAppProcesses")
    public static class GetRunningAppProcesses extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            RunningAppProcessInfo runningAppProcesses = BActivityManager.get().getRunningAppProcesses(BActivityThread.getAppPackageName(), BActivityThread.getUserId());
            java.util.List<ActivityManager.RunningAppProcessInfo> list;
            if (runningAppProcesses == null || runningAppProcesses.mAppProcessInfoList == null) {
                list = new ArrayList<>();
            } else {
                list = runningAppProcesses.mAppProcessInfoList;
            }
            // v1.0.166: নিজের entry সবসময় নিশ্চিত করো (DualSpaceLivre-
            // এর পর্যবেক্ষণ: Meta অ্যাপগুলো শুরুতেই getRunningAppProcesses
            // যাচাই করে — নিজের প্রসেস তালিকায় না পেলে আচরণ ভেঙে
            // যায়)। :black-পক্ষের তালিকা caller-এর ProcessRecord বা
            // আসল সিস্টেম-তালিকার pid মিলের ওপর নির্ভর করে — দুটোর
            // যেকোনো একটা ফাঁকা থাকলেই নিজের entry হারিয়ে যায়।
            // এখানে (guest পক্ষে, BAMS সম্পাদনা ছাড়াই) ঘাটতি পূরণ হয়।
            try {
                int myPid = android.os.Process.myPid();
                boolean hasSelf = false;
                for (ActivityManager.RunningAppProcessInfo info : list) {
                    if (info != null && info.pid == myPid) {
                        hasSelf = true;
                        break;
                    }
                }
                if (!hasSelf) {
                    ActivityManager.RunningAppProcessInfo self =
                            new ActivityManager.RunningAppProcessInfo(
                                    BActivityThread.getAppProcessName(),
                                    myPid,
                                    new String[]{BActivityThread.getAppPackageName()});
                    self.uid = android.os.Process.myUid();
                    self.importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND;
                    list.add(self);
                }
            } catch (Throwable ignored) {
            }
            return list;
        }
    }

    @ProxyMethod("getServices")
    public static class GetServices extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            RunningServiceInfo runningServices = BActivityManager.get().getRunningServices(BActivityThread.getAppPackageName(), BActivityThread.getUserId());
            if (runningServices == null) {
                return new ArrayList<>();
            }
            return runningServices.mRunningServiceInfoList;
        }
    }

    @ProxyMethod("getIntentSender")
    public static class GetIntentSender extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int type = (int) args[0];
            Intent[] intents = (Intent[]) args[getIntentsIndex(args)];
            MethodParameterUtils.replaceFirstAppPkg(args);

            for (int i = 0; i < intents.length; i++) {
                Intent intent = intents[i];
                switch (type) {
                    case ActivityManagerCompat.INTENT_SENDER_ACTIVITY:
                        Intent shadow = new Intent();
                        shadow.setComponent(new ComponentName(BlackBoxCore.getHostPkg(), ProxyManifest.getProxyPendingActivity(BActivityThread.getAppPid())));
                        ProxyPendingRecord.saveStub(shadow, intent, BActivityThread.getUserId());
                        intents[i] = shadow;
                        break;
                }
            }
            IInterface invoke = (IInterface) method.invoke(who, args);
            if (invoke != null) {
                String[] packagesForUid = BPackageManager.get().getPackagesForUid(BActivityThread.getCallingBUid());
                if (packagesForUid.length < 1) {
                    packagesForUid = new String[]{BlackBoxCore.getHostPkg()};
                }
                BlackBoxCore.getBActivityManager().getIntentSender(invoke.asBinder(), packagesForUid[0], BActivityThread.getCallingBUid());
            }
            return invoke;
        }

        private int getIntentsIndex(Object[] args) {
            for (int i = 0; i < args.length; i++) {
                if (args[i] instanceof Intent[]) {
                    return i;
                }
            }
            if (BuildCompat.isR()) {
                return 6;
            } else {
                return 5;
            }
        }
    }

    @ProxyMethod("getPackageForIntentSender")
    public static class getPackageForIntentSender extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            IInterface invoke = (IInterface) args[0];
            return BlackBoxCore.getBActivityManager().getPackageForIntentSender(invoke.asBinder());
        }
    }

    @ProxyMethod("getUidForIntentSender")
    public static class getUidForIntentSender extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            IInterface invoke = (IInterface) args[0];
            return BlackBoxCore.getBActivityManager().getUidForIntentSender(invoke.asBinder());
        }
    }

    @ProxyMethod("getIntentSenderWithSourceToken")
    public static class GetIntentSenderWithSourceToken extends GetIntentSender {
    }

    @ProxyMethod("getIntentSenderWithFeature")
    public static class GetIntentSenderWithFeature extends GetIntentSender {
    }

    @ProxyMethod("broadcastIntentWithFeature")
    public static class BroadcastIntentWithFeature extends BroadcastIntent {
    }

    @ProxyMethod("broadcastIntent")
    public static class BroadcastIntent extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int intentIndex = getIntentIndex(args);
            Intent intent = (Intent) args[intentIndex];
            String resolvedType = (String) args[intentIndex + 1];
            tracePushBroadcast(intent);
            traceFcmReg(intent);
            // v1.0.156: FIX 1 — virtual AM-এর broadcast কল কোনোভাবেই
            // guest thread মারতে পারবে না। BActivityManager.
            // sendBroadcast এখন নিজে RuntimeException গিলে null
            // দেয়; এখানেও belt-and-braces Throwable guard — কিছু
            // ছিটকে এলে proxyIntent=null ধরে আগের service-null পথেই
            // এগোও (আসল AM-এ মূল intent যাবে)। প্রমাণ: v1.0.155
            // রিপোর্ট 2026-11-24 13:34:50 — নতুন Facebook ক্লোনের
            // firebase-iid thread এই পথে uncaught NPE-তে মরেছিল।
            Intent proxyIntent;
            try {
                proxyIntent = BlackBoxCore.getBActivityManager().sendBroadcast(intent, resolvedType, BActivityThread.getUserId());
            } catch (Throwable t) {
                proxyIntent = null;
                try {
                    BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(),
                            "BcastGuard: hook action=" + intent.getAction()
                                    + " pkg=" + intent.getPackage()
                                    + " err=" + t.getClass().getSimpleName());
                } catch (Throwable ignored) { }
            }
            if (proxyIntent != null) {
                proxyIntent.setExtrasClassLoader(BActivityThread.getApplication().getClassLoader());
                ProxyBroadcastRecord.saveStub(proxyIntent, intent, BActivityThread.getUserId());
                args[intentIndex] = proxyIntent;
            }
            
            for (int i = 0; i < args.length; i++) {
                Object o = args[i];
                if (o instanceof String[]) {
                    args[i] = null;
                }
            }
            // শেষ আর্গুমেন্ট userId — USER_ALL (-1) বা USER_CURRENT (-2) হলে আসল AM
            // পারমিশন দিয়ে বাতিল করে (CloneMe-র INTERACT_ACROSS_USERS নেই) আর অ্যাপ
            // মরে (GMS ক্র্যাশ)। বর্তমান ভার্চুয়াল ইউজারে বদলে দাও।
            if (args.length > 0 && args[args.length - 1] instanceof Integer) {
                int uid = (Integer) args[args.length - 1];
                if (uid == -1 || uid == -2) {
                    args[args.length - 1] = BActivityThread.getUserId();
                }
            }
            try {
                return method.invoke(who, args);
            } catch (java.lang.reflect.InvocationTargetException e) {
                // আসল AM ব্রডকাস্ট বাতিল করলেও অ্যাপ না মেরে চুপচাপ সফল ধরো —
                // ভার্চুয়াল AM-এ ব্রডকাস্ট আগেই গেছে।
                if (e.getCause() instanceof SecurityException) {
                    return 0;
                }
                throw e;
            }
        }

        int getIntentIndex(Object[] args) {
            for (int i = 0; i < args.length; i++) {
                Object arg = args[i];
                if (arg instanceof Intent) {
                    return i;
                }
            }
            return 1;
        }

        // v1.0.151: পুশ-তদন্তের ট্রেস (আচরণে কোনো বদল নয়)। কোনো
        // guest C2DM/FCM broadcast পাঠালে PushBcast: লাইন থাকে —
        // বিশেষ করে guest GMS (clone) যদি FCM মেসেজ ভেতরে বিলি করে,
        // তার RECEIVE broadcast এই hook দিয়েই যাবে; লাইন না থাকলে
        // ভার্চুয়াল পরিবেশের ভেতরে পুশ broadcast ঘটেইনি।
        private static void tracePushBroadcast(Intent intent) {
            try {
                String action = intent.getAction();
                if (!"com.google.android.c2dm.intent.RECEIVE".equals(action)
                        && !"com.google.android.c2dm.intent.REGISTRATION".equals(action)
                        && !"com.google.android.c2dm.intent.REGISTER".equals(action)) {
                    return;
                }
                BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(),
                        "PushBcast: from=" + BActivityThread.getAppPackageName()
                                + " action=" + action
                                + " targetPkg=" + intent.getPackage()
                                + " component=" + intent.getComponent());
            } catch (Throwable ignored) { }
        }

        // v1.0.159: FCM রেজিস্ট্রেশনের দ্বিতীয় জাল (আচরণে কোনো বদল
        // নয়)। tracePushBroadcast শুধু c2dm action তিনটে ধরে, কিন্তু
        // v1.0.156-এর ক্র্যাশ প্রমাণ করে katana-র firebase-iid থ্রেড
        // প্রথম রেজিস্ট্রেশনে broadcast পাঠায়ই — সেটা c2dm action
        // না হলে (যেমন cloud-messaging transport) পুরনো জালে ধরা
        // পড়ে না, আর PushBcast=0 ভুল সিদ্ধান্ত দেয়। এখানে ধরা
        // হয়: target প্যাকেজ সরাসরি com.google.android.gms এমন
        // যেকোনো broadcast, আর action-এ cloudmessaging/firebase
        // থাকা broadcast (c2dm actionগুলো বাদে — ওগুলো PushBcast-এই
        // থাকে, double নয়)। FcmReg লাইন থাকলে katana কোন
        // transport-এ রেজিস্ট্রেশনের চেষ্টা করছে তা দেখা যাবে;
        // GmsBind-এর সঙ্গে মিলিয়ে পড়তে হবে।
        private static void traceFcmReg(Intent intent) {
            try {
                String action = intent.getAction();
                if ("com.google.android.c2dm.intent.RECEIVE".equals(action)
                        || "com.google.android.c2dm.intent.REGISTRATION".equals(action)
                        || "com.google.android.c2dm.intent.REGISTER".equals(action)) {
                    return;
                }
                String targetPkg = intent.getPackage();
                if (targetPkg == null && intent.getComponent() != null) {
                    targetPkg = intent.getComponent().getPackageName();
                }
                String a = action == null ? "" : action.toLowerCase(java.util.Locale.US);
                if (!"com.google.android.gms".equals(targetPkg)
                        && !a.contains("cloudmessaging")
                        && !a.contains("firebase")) {
                    return;
                }
                BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(),
                        "FcmReg: from=" + BActivityThread.getAppPackageName()
                                + " action=" + action
                                + " targetPkg=" + targetPkg
                                + " component=" + intent.getComponent());
            } catch (Throwable ignored) { }
        }
    }

    @ProxyMethod("unregisterReceiver")
    public static class unregisterReceiver extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("finishReceiver")
    public static class finishReceiver extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("publishService")
    public static class PublishService extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("peekService")
    public static class PeekService extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceLastAppPkg(args);
            Intent intent = (Intent) args[0];
            String resolvedType = (String) args[1];
            IBinder peek = BlackBoxCore.getBActivityManager().peekService(intent, resolvedType, BActivityThread.getUserId());
            return peek;
        }
    }

    
    @ProxyMethod("sendIntentSender")
    public static class SendIntentSender extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return 0;
        }
    }

    
    // v1.0.172: BROADCAST GATE v2 — আসল choke point। .171 রিপোর্টের
    // AnrExit প্রমাণ করেছে: ANR খাওয়া SCREEN_ON/OFF broadcast
    // ভার্চুয়াল chain (ProxyBroadcastReceiver → BAMS →
    // scheduleReceiver, যেখানে .170-র gate বসে) দিয়ে আসেই না।
    // guest কোড dynamically registerReceiver করলে নিচের দুই হুক সেই
    // registration আসল AMS-এর কাছে হুবহু পাঠিয়ে দেয় — আসল
    // IntentFilter-সহ। ফলে সিস্টেম SCREEN_ON/OFF সরাসরি guest
    // প্রসেসের main thread-এ ডেলিভারি দেয় (AMS রেকর্ডে
    // cmp=com.example.cloner/<guest class>), আর main thread ব্যস্ত
    // থাকলেই broadcast ANR। সমাধান: registration আসল AMS-এ পৌঁছানোর
    // আগেই filter থেকে SCREEN_ON/OFF খুলে ফেলা — ওই দুই action-এর
    // জন্য guest প্রসেসে কোনো ডেলিভারিই আসবে না। বাকি action,
    // category, data, priority হুবহু থাকে; filter-এ আর কিছু না
    // থাকলে registration-টাই বাদ (null ফেরত — sticky intent নেই
    // বোঝায়, caller-এর জন্য নিরাপদ)।
    private static boolean isScreenAction(String action) {
        return Intent.ACTION_SCREEN_ON.equals(action)
                || Intent.ACTION_SCREEN_OFF.equals(action);
    }

    private static boolean filterHasScreenAction(IntentFilter filter) {
        if (filter == null) {
            return false;
        }
        for (int i = 0; i < filter.countActions(); i++) {
            if (isScreenAction(filter.getAction(i))) {
                return true;
            }
        }
        return false;
    }

    private static IntentFilter filterWithoutScreenActions(IntentFilter filter) {
        IntentFilter copy = new IntentFilter();
        for (int i = 0; i < filter.countActions(); i++) {
            String action = filter.getAction(i);
            if (!isScreenAction(action)) {
                copy.addAction(action);
            }
        }
        for (int i = 0; i < filter.countCategories(); i++) {
            copy.addCategory(filter.getCategory(i));
        }
        for (int i = 0; i < filter.countDataSchemes(); i++) {
            copy.addDataScheme(filter.getDataScheme(i));
        }
        for (int i = 0; i < filter.countDataTypes(); i++) {
            try {
                copy.addDataType(filter.getDataType(i));
            } catch (Throwable ignored) { }
        }
        for (int i = 0; i < filter.countDataAuthorities(); i++) {
            IntentFilter.AuthorityEntry authority = filter.getDataAuthority(i);
            copy.addDataAuthority(authority.getHost(), String.valueOf(authority.getPort()));
        }
        for (int i = 0; i < filter.countDataPaths(); i++) {
            android.os.PatternMatcher path = filter.getDataPath(i);
            copy.addDataPath(path.getPath(), path.getType());
        }
        copy.setPriority(filter.getPriority());
        return copy;
    }

    // true ফেরত দিলে registration-টাই বাদ দিতে হবে (filter-এ
    // SCREEN_ON/OFF ছাড়া আর কিছু ছিল না)।
    private static boolean gateScreenFilter(Object[] args, int filterIndex) {
        try {
            if (filterIndex < 0 || filterIndex >= args.length
                    || !(args[filterIndex] instanceof IntentFilter)) {
                return false;
            }
            IntentFilter filter = (IntentFilter) args[filterIndex];
            if (!filterHasScreenAction(filter)) {
                return false;
            }
            IntentFilter copy = filterWithoutScreenActions(filter);
            boolean drop = copy.countActions() == 0
                    && copy.countCategories() == 0
                    && copy.countDataSchemes() == 0
                    && copy.countDataTypes() == 0;
            try {
                BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(),
                        "BcastGate: stripped screen actions from dynamic registration"
                                + " result=" + (drop ? "dropped" : "kept-rest"));
            } catch (Throwable ignored) { }
            if (drop) {
                return true;
            }
            args[filterIndex] = copy;
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @ProxyMethod("registerReceiverWithFeature")
    public static class RegisterReceiverWithFeature extends MethodHook{
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            // v1.0.172: gate v2 (উপরে gateScreenFilter দেখো) —
            // এই signature-এ filter index = permission index - 1।
            if (gateScreenFilter(args, getPermissionIndex() - 1)) {
                return null;
            }
            MethodParameterUtils.replaceFirstAppPkg(args);
            int receiverIndex = getReceiverIndex();
            if (args[receiverIndex] != null) {
                IIntentReceiver intentReceiver = (IIntentReceiver) args[receiverIndex];
                IIntentReceiver proxy = InnerReceiverDelegate.createProxy(intentReceiver);

                WeakReference<?> weakReference = BRLoadedApkReceiverDispatcherInnerReceiver.get(intentReceiver).mDispatcher();
                if (weakReference != null) {
                    BRLoadedApkReceiverDispatcher.get(weakReference.get())._set_mIIntentReceiver(proxy);
                }

                args[receiverIndex] = proxy;
            }
            
            if (args[getPermissionIndex()] != null) {
                args[getPermissionIndex()] = null;
            }

            if (BuildCompat.isU()) {
                int flagsIndex = args.length - 1;
                int flags = (int)args[flagsIndex];
                if((flags & RECEIVER_NOT_EXPORTED) == 0 && (flags & RECEIVER_EXPORTED) == 0){
                    flags |= RECEIVER_NOT_EXPORTED;
                }
                args[flagsIndex] = flags;
            }

            return method.invoke(who, args);
        }

        public int getReceiverIndex() {
            if (BuildCompat.isS()) {
                return 4;
            }
            return 3;
        }

        public int getPermissionIndex() {
            if (BuildCompat.isS()) {
                return 6;
            }
            return 5;
        }
    }

    
    @ProxyMethod("registerReceiver")
    public static class RegisterReceiver extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            // v1.0.172: gate v2 — এই signature-এ filter index 3।
            if (gateScreenFilter(args, 3)) {
                return null;
            }
            MethodParameterUtils.replaceFirstAppPkg(args);
            int receiverIndex = 2;
            if (args[receiverIndex] != null) {
                IIntentReceiver intentReceiver = (IIntentReceiver) args[receiverIndex];
                IIntentReceiver proxy = InnerReceiverDelegate.createProxy(intentReceiver);

                WeakReference<?> weakReference = BRLoadedApkReceiverDispatcherInnerReceiver.get(intentReceiver).mDispatcher();
                if (weakReference != null) {
                    BRLoadedApkReceiverDispatcher.get(weakReference.get())._set_mIIntentReceiver(proxy);
                }

                args[receiverIndex] = proxy;
            }
            int permissionIndex = 4;
            
            if (args[permissionIndex] != null) {
                args[permissionIndex] = null;
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("grantUriPermission")
    public static class GrantUriPermission extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceLastUid(args);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("setServiceForeground")
    public static class setServiceForeground extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            
            
            for (int i = args.length - 1; i >= 0; i--) {
                if (args[i] instanceof Integer) {
                    args[i] = 0; 
                    break;
                }
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("setProcessImportant")
    public static class SetProcessImportant extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            // v1.0.125: Chromium-এর ChildProcessLauncherHelperImpl.setPriority
            // এই AIDL ডাকে (token, pid, isForeground, reason)। আসল AM
            // SecurityException দেয় — ভার্চুয়াল pid/token তার চেনা নয়।
            // ClassInvocationStub.invoke কারণসহ rethrow করে, তাই
            // এক্সেপশন Chromium-এর launch-flow-এ পৌঁছায়। ফরওয়ার্ড না
            // করে চুপচাপ সফল ফেরত দাও (void মেথড — null-ই ঠিক)।
            // আজও কলটি ব্যর্থ হয়, তাই গিলে ফেলা নিরাপদ — শুধু
            // এক্সেপশনটি আর launch-flow-এ পৌঁছাবে না।
            return null;
        }
    }

    @ProxyMethod("updateServiceGroup")
    public static class UpdateServiceGroup extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            // v1.0.150: উপরের SetProcessImportant-এর যমজ কেস। Chromium-এর
            // ChildProcessLauncher service-group আপডেটে এই AIDL ডাকে
            // (connection, group, processState)। connectionটি guest-এর
            // proxy connection — আসল AM তা কখনো দেখেনি, তাই ফরওয়ার্ড
            // করলেই IllegalArgumentException ("Could not find connection
            // for BinderProxy") ফেরত আসে, আর সেটা ঘটে ঠিক Chrome child
            // মরার মুহূর্তে (2026-11-23 04:08 রিপোর্ট)। v1.0.125-এ
            // setProcessImportant গেলা হয়েছিল, এটি আচ্ছাদিত ছিল না।
            // ফরওয়ার্ড না করে চুপচাপ সফল ফেরত দাও (void মেথড — null)।
            return null;
        }
    }

    @ProxyMethod("getHistoricalProcessExitReasons")
    public static class getHistoricalProcessExitReasons extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return ParceledListSliceCompat.create(new ArrayList<>());
        }
    }

    @ProxyMethod("getCurrentUser")
    public static class getCurrentUser extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object blackBox = BRUserInfo.get()._new(BActivityThread.getUserId(), "BlackBox", BRUserInfo.get().FLAG_PRIMARY());
            return blackBox;
        }
    }

    @ProxyMethod("checkPermission")
    public static class checkPermission extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceLastUid(args);
            String permission = (String) args[0];
            if (permission.equals(Manifest.permission.ACCOUNT_MANAGER)
                    || permission.equals(Manifest.permission.SEND_SMS)) {
                return PackageManager.PERMISSION_GRANTED;
            }
            
            
            if (isAudioPermission(permission)) {
                Slog.d(TAG, "ActivityManager checkPermission: Granting audio permission: " + permission);
                return PackageManager.PERMISSION_GRANTED;
            }

            
            if (isStorageOrMediaPermission(permission)) {
                Slog.d(TAG, "ActivityManager checkPermission: Granting storage/media permission: " + permission);
                return PackageManager.PERMISSION_GRANTED;
            }
            
            return method.invoke(who, args);
        }
    }

    
    private static boolean isAudioPermission(String permission) {
        if (permission == null) return false;
        return permission.equals(Manifest.permission.RECORD_AUDIO)
                || permission.equals(Manifest.permission.CAPTURE_AUDIO_OUTPUT)
                || permission.equals(Manifest.permission.MODIFY_AUDIO_SETTINGS)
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

    @ProxyMethod("checkUriPermission")
    public static class checkUriPermission extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return PERMISSION_GRANTED;
        }
    }

    
    private static boolean isStorageOrMediaPermission(String permission) {
        if (permission == null) return false;
        if (permission.equals(Manifest.permission.READ_EXTERNAL_STORAGE)
                || permission.equals(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
            return true;
        }
        if (permission.equals(Manifest.permission.READ_MEDIA_AUDIO)
                || permission.equals(Manifest.permission.READ_MEDIA_VIDEO)
                || permission.equals(Manifest.permission.READ_MEDIA_IMAGES)
                || permission.equals("android.permission.READ_MEDIA_VISUAL")
                || permission.equals("android.permission.READ_MEDIA_AURAL")
                || permission.equals(Manifest.permission.ACCESS_MEDIA_LOCATION)) {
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

    
    @ProxyMethod("setTaskDescription")
    public static class SetTaskDescription extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            ActivityManager.TaskDescription td = (ActivityManager.TaskDescription) args[1];
            args[1] = TaskDescriptionCompat.fix(td);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("setRequestedOrientation")
    public static class setRequestedOrientation extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                return method.invoke(who, args);
            } catch (Throwable e) {
                e.printStackTrace();
            }
            return 0;
        }
    }

    @ProxyMethod("registerUidObserver")
    public static class registerUidObserver extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return 0;
        }
    }

    @ProxyMethod("unregisterUidObserver")
    public static class unregisterUidObserver extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return 0;
        }
    }

    @ProxyMethod("updateConfiguration")
    public static class updateConfiguration extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return 0;
        }
    }
}
