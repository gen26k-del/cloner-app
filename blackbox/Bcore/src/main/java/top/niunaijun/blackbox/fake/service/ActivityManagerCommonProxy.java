package top.niunaijun.blackbox.fake.service;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;

import java.io.File;
import java.lang.reflect.Method;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.fake.provider.FileProviderHandler;
import top.niunaijun.blackbox.utils.ComponentUtils;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.compat.BuildCompat;
import top.niunaijun.blackbox.utils.compat.StartActivityCompat;

import static android.content.pm.PackageManager.GET_META_DATA;


public class ActivityManagerCommonProxy {
    public static final String TAG = "CommonStub";

    @ProxyMethod("startActivity")
    public static class StartActivity extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceFirstAppPkg(args);
            Intent intent = getIntent(args);
            Slog.d(TAG, "Hook in : " + intent);
            assert intent != null;
            // v1.0.143: cross-clone trace — intent অন্য প্যাকেজের দিকে গেলে
            // ট্রেসে লিখে রাখো, যাতে স্মার্ট রিপোর্টে দেখা যায়
            // Facebook->Messenger হ্যান্ডঅফ ঠিক কোন পথে গেল।
            try {
                String callerPkg0 = BActivityThread.getAppPackageName();
                String targetPkg0 = intent.getPackage() != null ? intent.getPackage()
                        : (intent.getComponent() != null ? intent.getComponent().getPackageName() : null);
                if (targetPkg0 != null && !targetPkg0.equals(callerPkg0)) {
                    BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(),
                            "CrossClone: startActivity from=" + callerPkg0
                            + " target=" + targetPkg0
                            + " action=" + intent.getAction()
                            + " component=" + intent.getComponent()
                            + " data=" + intent.getDataString());
                }
            } catch (Throwable ignored) { }
            
            
            if (intent.getParcelableExtra("_B_|_target_") != null) {
                return method.invoke(who, args);
            }
            // v1.0.189: Facebook link-shim unwrap (owner's report
            // 2026-12-04 18:22 — a Telegram link tapped inside the
            // Facebook clone did not open at all, although the real
            // Telegram app IS installed on the phone and there is NO
            // Telegram clone). Root cause: katana never fires the
            // raw target URL — outbound links are wrapped by
            // Facebook's link shim, so the intent reaching this hook
            // carries data https://l.facebook.com/l.php?u=<urlencoded
            // target> and its host is l.facebook.com, not t.me. The
            // .184 block keys on the wrapper's host and misses; the
            // .186 block classifies the wrapper as a plain web link
            // and the virtual resolve hands it back to katana itself
            // (its in-app browser claims the shim hosts), so the tap
            // never leaves the clone — the l.php redirect then
            // happens inside the WebView as a page navigation and
            // never re-enters this hook as a t.me intent. Fix: when
            // the data host is a Facebook shim host (l.facebook.com
            // / lm.facebook.com), decode the `u` parameter and
            // re-evaluate THAT target under the .186 rule, using the
            // same host/scheme table. If the unwrapped target's app
            // is NOT cloned, escape to the real AMS — as a CHOOSER
            // intent, not a silent route (owner's order 2026-12-04
            // 18:27: two Telegrams live outside CloneMe, the main
            // app and the phone's HiOS twin, and he picks each
            // time). If the target IS cloned, rewrite the data to
            // the unwrapped URL and fall through, so the .184 block
            // below routes it into the clone as before. No `u`, or
            // an unwrapped target that maps to no known app, leaves
            // the intent completely untouched.
            try {
                if (Intent.ACTION_VIEW.equals(intent.getAction())
                        && intent.getData() != null
                        && ("http".equals(intent.getData().getScheme())
                                || "https".equals(intent.getData().getScheme()))) {
                    String shimHost189 = intent.getData().getHost();
                    if ("l.facebook.com".equals(shimHost189)
                            || "lm.facebook.com".equals(shimHost189)) {
                        String unwrapped189 = intent.getData().getQueryParameter("u");
                        if (unwrapped189 != null && unwrapped189.length() > 0) {
                            Uri targetUri189 = Uri.parse(unwrapped189);
                            String targetScheme189 = targetUri189.getScheme();
                            String targetHost189 = targetUri189.getHost();
                            String targetPkg189 = null;
                            if (targetHost189 != null) {
                                if (targetHost189.equals("t.me") || targetHost189.equals("telegram.me")
                                        || targetHost189.equals("telegram.dog")) {
                                    targetPkg189 = "org.telegram.messenger";
                                } else if (targetHost189.equals("wa.me") || targetHost189.equals("chat.whatsapp.com")
                                        || targetHost189.equals("api.whatsapp.com")) {
                                    targetPkg189 = "com.whatsapp";
                                }
                            }
                            if (targetPkg189 == null && "tg".equals(targetScheme189)) {
                                targetPkg189 = "org.telegram.messenger";
                            } else if (targetPkg189 == null && "whatsapp".equals(targetScheme189)) {
                                targetPkg189 = "com.whatsapp";
                            }
                            if (targetPkg189 != null) {
                                String caller189 = BActivityThread.getAppPackageName();
                                if (!targetPkg189.equals(caller189)
                                        && !isBrowserPkg186(targetPkg189)
                                        && !BlackBoxCore.get().isInstalled(targetPkg189, BActivityThread.getUserId())) {
                                    // Owner's order 2026-12-04 18:27: do
                                    // NOT silently pick one external app
                                    // — he has TWO Telegrams outside
                                    // CloneMe (the main app and the
                                    // phone's own HiOS twin) and wants
                                    // to choose each time. Hand the real
                                    // AMS a chooser intent (no package
                                    // forced) wrapping a fresh VIEW
                                    // intent for the unwrapped URL, so
                                    // the system picker lists every real
                                    // handler. The chooser replaces the
                                    // wrapper intent in the args slot
                                    // (found by identity — the same slot
                                    // this hook has always mutated).
                                    Intent target189 = new Intent(Intent.ACTION_VIEW, targetUri189);
                                    Intent chooser189 = Intent.createChooser(target189, "Open with");
                                    BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(),
                                            "UnwrapFb189: from=" + caller189
                                                    + " shim=" + shimHost189
                                                    + " target=" + targetPkg189
                                                    + " chooser=true data=" + unwrapped189);
                                    for (int i189 = 0; i189 < args.length; i189++) {
                                        if (args[i189] == intent) {
                                            args[i189] = chooser189;
                                            break;
                                        }
                                    }
                                    return method.invoke(who, args);
                                }
                                BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(),
                                        "UnwrapFb189: from=" + caller189
                                                + " shim=" + shimHost189
                                                + " target=" + targetPkg189
                                                + " cloned=true data=" + unwrapped189);
                                intent.setData(targetUri189);
                            }
                        }
                    }
                }
            } catch (Throwable ignored) { }
            // v1.0.184: link escape (owner's order 2026-11-30 22:34) —
            // Telegram / WhatsApp invite links tapped inside a clone
            // (e.g. a group link posted in the Facebook clone) must
            // open the REAL app, not the clone: the owner's real
            // account lives in the real app. When the link's target
            // app is cloned, the virtual resolve below would catch
            // it; pass the intent straight to the real AMS instead
            // (the real system then resolves it — including its own
            // app chooser when two real handlers exist). Only
            // ACTION_VIEW http(s) links with no foreign component,
            // and only while the target is actually cloned (when it
            // is not, the resolve below already falls through to the
            // real AMS on its own).
            try {
                if (Intent.ACTION_VIEW.equals(intent.getAction())
                        && intent.getData() != null
                        && ("http".equals(intent.getData().getScheme())
                                || "https".equals(intent.getData().getScheme()))) {
                    String host = intent.getData().getHost();
                    String escapePkg = null;
                    if (host != null) {
                        if (host.equals("t.me") || host.equals("telegram.me")
                                || host.equals("telegram.dog")) {
                            escapePkg = "org.telegram.messenger";
                        } else if (host.equals("wa.me") || host.equals("chat.whatsapp.com")
                                || host.equals("api.whatsapp.com")) {
                            escapePkg = "com.whatsapp";
                        }
                    }
                    ComponentName comp = intent.getComponent();
                    if (escapePkg != null
                            && (comp == null || escapePkg.equals(comp.getPackageName()))
                            && BlackBoxCore.get().isInstalled(escapePkg, BActivityThread.getUserId())) {
                        BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(),
                                "EscapeOut184: from=" + BActivityThread.getAppPackageName()
                                        + " host=" + host + " target=" + escapePkg
                                        + " data=" + intent.getDataString());
                        intent.setComponent(null);
                        intent.setPackage(escapePkg);
                        return method.invoke(who, args);
                    }
                }
            } catch (Throwable ignored) { }
            // v1.0.186: generalised link escape (owner's order
            // 2026-12-03) — the .184 escape above only covers
            // Telegram / WhatsApp hosts while their target IS
            // cloned. The general rule: when a guest fires an
            // ACTION_VIEW link intent, find the app the link is FOR
            // (an explicit package/component, a known deep-link
            // host or scheme, or — for a plain web link — the
            // handler the virtual resolve below would pick). If
            // that target app is NOT cloned inside, the intent
            // escapes to the real AMS unpinned, so the real app /
            // real browser on the host opens it. Today those links
            // silently die: the virtual resolve hands them to
            // whatever cloned handler claims the scheme (usually
            // the cloned Chrome, which never launches). A plain web
            // link whose only virtual handler is a cloned browser
            // escapes too — the link is not FOR the cloned browser,
            // and the owner wants web links to open in the real
            // external Chrome. If the target IS cloned, nothing
            // changes here: the .184 routing above and the normal
            // virtual flow below keep their behaviour. The caller's
            // own internal navigation (explicit component in its
            // own package, or a resolve landing back on the caller)
            // is never touched, and a guest browser's own
            // navigation stays inside as before.
            try {
                if (Intent.ACTION_VIEW.equals(intent.getAction())
                        && intent.getData() != null) {
                    String scheme186 = intent.getData().getScheme();
                    if ("http".equals(scheme186) || "https".equals(scheme186)
                            || "tg".equals(scheme186) || "whatsapp".equals(scheme186)) {
                        String caller186 = BActivityThread.getAppPackageName();
                        String target186 = null;
                        ComponentName comp186 = intent.getComponent();
                        if (intent.getPackage() != null) {
                            target186 = intent.getPackage();
                        } else if (comp186 != null) {
                            target186 = comp186.getPackageName();
                        }
                        if (target186 == null) {
                            String host186 = intent.getData().getHost();
                            if (host186 != null) {
                                if (host186.equals("t.me") || host186.equals("telegram.me")
                                        || host186.equals("telegram.dog")) {
                                    target186 = "org.telegram.messenger";
                                } else if (host186.equals("wa.me") || host186.equals("chat.whatsapp.com")
                                        || host186.equals("api.whatsapp.com")) {
                                    target186 = "com.whatsapp";
                                }
                            }
                            if (target186 == null && "tg".equals(scheme186)) {
                                target186 = "org.telegram.messenger";
                            } else if (target186 == null && "whatsapp".equals(scheme186)) {
                                target186 = "com.whatsapp";
                            }
                        }
                        boolean escape186 = false;
                        if (target186 != null) {
                            if (!target186.equals(caller186)
                                    && !isBrowserPkg186(target186)
                                    && !BlackBoxCore.get().isInstalled(target186, BActivityThread.getUserId())) {
                                escape186 = true;
                            }
                        } else if (!isBrowserPkg186(caller186)) {
                            // Plain web link: see where the virtual
                            // resolve would send it. A specific
                            // cloned app claiming the link keeps it
                            // inside, and so does the caller itself;
                            // a cloned browser (or no handler at
                            // all) means the link belongs to the
                            // real browser outside.
                            ResolveInfo ri186 = BlackBoxCore.getBPackageManager().resolveActivity(
                                    intent, GET_META_DATA,
                                    StartActivityCompat.getResolvedType(args),
                                    BActivityThread.getUserId());
                            if (ri186 == null || ri186.activityInfo == null
                                    || isBrowserPkg186(ri186.activityInfo.packageName)) {
                                escape186 = true;
                            }
                        }
                        if (escape186) {
                            BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(),
                                    "EscapeOut186: from=" + caller186
                                            + " target=" + target186
                                            + " data=" + intent.getDataString());
                            intent.setComponent(null);
                            intent.setPackage(null);
                            return method.invoke(who, args);
                        }
                    }
                }
            } catch (Throwable ignored) { }
            if (ComponentUtils.isRequestInstall(intent)) {
                File file = FileProviderHandler.convertFile(BActivityThread.getApplication(), intent.getData());
                
                
                if (file != null && file.exists()) {
                    try {
                        PackageInfo packageInfo = BlackBoxCore.getPackageManager().getPackageArchiveInfo(file.getAbsolutePath(), 0);
                        if (packageInfo != null) {
                            String packageName = packageInfo.packageName;
                            String hostPackageName = BlackBoxCore.getHostPkg();
                            if (packageName.equals(hostPackageName)) {
                                Slog.w(TAG, "Blocked attempt to install BlackBox app from within BlackBox: " + packageName);
                                
                                return 0;
                            }
                        }
                    } catch (Exception e) {
                        Slog.w(TAG, "Could not verify if this is BlackBox app: " + e.getMessage());
                    }
                }
                
                if (BlackBoxCore.get().requestInstallPackage(file, BActivityThread.getUserId())) {
                    return 0;
                }
                intent.setData(FileProviderHandler.convertFileUri(BActivityThread.getApplication(), intent.getData()));
                return method.invoke(who, args);
            }
            String dataString = intent.getDataString();
            if (dataString != null && dataString.equals("package:" + BActivityThread.getAppPackageName())) {
                intent.setData(Uri.parse("package:" + BlackBoxCore.getHostPkg()));
            }

            ResolveInfo resolveInfo = BlackBoxCore.getBPackageManager().resolveActivity(
                    intent,
                    GET_META_DATA,
                    StartActivityCompat.getResolvedType(args),
                    BActivityThread.getUserId());
            if (resolveInfo == null) {
                String origPackage = intent.getPackage();
                if (intent.getPackage() == null && intent.getComponent() == null) {
                    intent.setPackage(BActivityThread.getAppPackageName());
                } else {
                    origPackage = intent.getPackage();
                }
                resolveInfo = BlackBoxCore.getBPackageManager().resolveActivity(
                        intent,
                        GET_META_DATA,
                        StartActivityCompat.getResolvedType(args),
                        BActivityThread.getUserId());
                if (resolveInfo == null) {
                    // v1.0.142: cross-clone rescue — the intent targets ANOTHER
                    // cloned app (e.g. Facebook clone -> Messenger clone). The
                    // own-package retry above can never match it, and falling
                    // through to the real AMS drops it (the clone is not really
                    // installed). If the target package is a clone, resolve its
                    // launcher activity and let the normal path below launch it
                    // with the original intent's data/extras preserved.
                    String targetPkg = intent.getPackage() != null ? intent.getPackage()
                            : (intent.getComponent() != null
                                    ? intent.getComponent().getPackageName() : null);
                    if (targetPkg != null
                            && !targetPkg.equals(BActivityThread.getAppPackageName())
                            && BlackBoxCore.get().isInstalled(targetPkg, BActivityThread.getUserId())) {
                        Intent launcher = new Intent(Intent.ACTION_MAIN);
                        launcher.addCategory(Intent.CATEGORY_LAUNCHER);
                        launcher.setPackage(targetPkg);
                        ResolveInfo lr = BlackBoxCore.getBPackageManager().resolveActivity(
                                launcher, GET_META_DATA, null, BActivityThread.getUserId());
                        if (lr != null && lr.activityInfo != null) {
                            resolveInfo = lr;
                            Slog.d(TAG, "Cross-clone rescue: " + targetPkg + " -> " + lr.activityInfo.name);
                        }
                    }
                }
                if (resolveInfo == null) {
                    try {
                        String tp = intent.getPackage() != null ? intent.getPackage()
                                : (intent.getComponent() != null ? intent.getComponent().getPackageName() : null);
                        if (tp != null && !tp.equals(BActivityThread.getAppPackageName())) {
                            BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(),
                                    "CrossClone: FELL THROUGH to real AMS, target=" + tp);
                        }
                    } catch (Throwable ignored) { }
                    intent.setPackage(origPackage);
                    return method.invoke(who, args);
                }
            }


            try {
                String fp = resolveInfo.activityInfo.packageName;
                if (fp != null && !fp.equals(BActivityThread.getAppPackageName())) {
                    BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(),
                            "CrossClone: launching " + resolveInfo.activityInfo.packageName
                            + "/" + resolveInfo.activityInfo.name);
                }
            } catch (Throwable ignored) { }
            intent.setExtrasClassLoader(who.getClass().getClassLoader());
            intent.setComponent(new ComponentName(resolveInfo.activityInfo.packageName, resolveInfo.activityInfo.name));
            BlackBoxCore.getBActivityManager().startActivityAms(BActivityThread.getUserId(),
                    StartActivityCompat.getIntent(args),
                    StartActivityCompat.getResolvedType(args),
                    StartActivityCompat.getResultTo(args),
                    StartActivityCompat.getResultWho(args),
                    StartActivityCompat.getRequestCode(args),
                    StartActivityCompat.getFlags(args),
                    StartActivityCompat.getOptions(args));
            return 0;
        }

        // v1.0.186: known browser packages — a web link whose only
        // virtual handler is one of these is browser-bound, not
        // addressed to a specific cloned app.
        private static boolean isBrowserPkg186(String pkg) {
            if (pkg == null) {
                return false;
            }
            switch (pkg) {
                case "com.android.chrome":
                case "com.chrome.beta":
                case "com.chrome.dev":
                case "com.chrome.canary":
                case "org.mozilla.firefox":
                case "org.mozilla.firefox_beta":
                case "org.mozilla.fenix":
                case "com.opera.browser":
                case "com.opera.mini.native":
                case "com.microsoft.emmx":
                case "com.brave.browser":
                case "com.sec.android.app.sbrowser":
                case "com.UCMobile.intl":
                case "com.kiwibrowser.browser":
                case "com.vivaldi.browser":
                case "com.mi.globalbrowser":
                case "com.huawei.browser":
                case "com.yandex.browser":
                case "com.duckduckgo.mobile.android":
                    return true;
                default:
                    return false;
            }
        }

        private Intent getIntent(Object[] args) {
            int index;
            if (BuildCompat.isR()) {
                index = 3;
            } else {
                index = 2;
            }
            if (args[index] instanceof Intent) {
                return (Intent) args[index];
            }
            for (Object arg : args) {
                if (arg instanceof Intent) {
                    return (Intent) arg;
                }
            }
            return null;
        }
    }

    @ProxyMethod("startActivities")
    public static class StartActivities extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int index = getIntents();
            Intent[] intents = (Intent[]) args[index++];
            String[] resolvedTypes = (String[]) args[index++];
            IBinder resultTo = (IBinder) args[index++];
            Bundle options = (Bundle) args[index];
            
            if (!ComponentUtils.isSelf(intents)) {
                // v1.0.143: cross-clone trace — startActivities দিয়ে অন্য
                // ক্লোনে যাওয়ার চেষ্টা হলে সেটাও ট্রেসে থাকুক।
                try {
                    StringBuilder sb2 = new StringBuilder("CrossClone: startActivities forwarded to real AMS:");
                    for (Intent in : intents) {
                        sb2.append(" [pkg=").append(in.getPackage())
                           .append(" comp=").append(in.getComponent())
                           .append(" data=").append(in.getDataString()).append("]");
                    }
                    BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(), sb2.toString());
                } catch (Throwable ignored) { }
                return method.invoke(who, args);
            }

            for (Intent intent : intents) {
                intent.setExtrasClassLoader(who.getClass().getClassLoader());
            }
            return BlackBoxCore.getBActivityManager().startActivities(BActivityThread.getUserId(),
                    intents, resolvedTypes, resultTo, options);
        }

        public int getIntents() {
            if (BuildCompat.isR()) {
                return 3;
            }
            return 2;
        }
    }

    @ProxyMethod("startIntentSenderForResult")
    public static class StartIntentSenderForResult extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("activityResumed")
    public static class ActivityResumed extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            BlackBoxCore.getBActivityManager().onActivityResumed((IBinder) args[0]);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("activityDestroyed")
    public static class ActivityDestroyed extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            BlackBoxCore.getBActivityManager().onActivityDestroyed((IBinder) args[0]);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("finishActivity")
    public static class FinishActivity extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            BlackBoxCore.getBActivityManager().onFinishActivity((IBinder) args[0]);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getAppTasks")
    public static class GetAppTasks extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceFirstAppPkg(args);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getCallingPackage")
    public static class getCallingPackage extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return BlackBoxCore.getBActivityManager().getCallingPackage((IBinder) args[0], BActivityThread.getUserId());
        }
    }

    @ProxyMethod("getCallingActivity")
    public static class getCallingActivity extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return BlackBoxCore.getBActivityManager().getCallingActivity((IBinder) args[0], BActivityThread.getUserId());
        }
    }
}
