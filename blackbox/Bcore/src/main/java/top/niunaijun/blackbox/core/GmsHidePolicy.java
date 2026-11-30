package top.niunaijun.blackbox.core;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import top.niunaijun.blackbox.BlackBoxCore;

// v1.0.175: GMS-hide experiment (notification investigation).
// Evidence (.174 device report): katana/orca keep binding to the GMS
// clone's c2dm PushMessagingRegistrarProxy (GmsBind x350, FcmReg 0) -
// because GMS *appears* installed inside the clone, fbns picks FCM,
// the registration never completes, and the MQTT fallback never
// engages. On GMS-less phones Facebook uses its own MQTT channel.
// This policy makes com.google.android.gms look NOT INSTALLED to the
// Facebook (katana) and Messenger (orca) guests only, so fbns falls
// back to MQTT. Every other guest (the GMS clone itself, Chrome,
// WhatsApp, Telegram, ...) is completely unaffected.
//
// The whole experiment lives in these two sets: empty HIDE_CALLERS
// (or HIDDEN_PACKAGES) and the experiment is off; add a package or a
// caller here and it extends - nowhere else needs to change.
//
// GSF is deliberately NOT hidden: the .174 report contains zero gsf
// binds (the whole loop targets gms), and the Play-services
// availability verdict (GoogleApiAvailability) keys on the gms
// package alone. com.android.vending is not hidden either (the guest
// PM proxy already fakes a vending PackageInfo, and nothing in the
// evidence implicates it).
public final class GmsHidePolicy {
    public static final Set<String> HIDE_CALLERS = new HashSet<>(Arrays.asList(
            "com.facebook.katana",
            "com.facebook.orca"));

    public static final Set<String> HIDDEN_PACKAGES = new HashSet<>(Arrays.asList(
            "com.google.android.gms"));

    // Trace dedupe: one GmsHide line per (caller|target|query) combo
    // per process, so the device report proves the mechanism engages
    // without flooding (Facebook probes GMS in loops).
    private static final Set<String> sTraced = new HashSet<>();

    private GmsHidePolicy() {
    }

    public static boolean isHiddenFor(String callerPkg, String targetPkg) {
        return callerPkg != null && targetPkg != null
                && HIDE_CALLERS.contains(callerPkg)
                && HIDDEN_PACKAGES.contains(targetPkg);
    }

    public static void traceHide(String callerPkg, String targetPkg, String query) {
        String key = callerPkg + "|" + targetPkg + "|" + query;
        synchronized (sTraced) {
            if (!sTraced.add(key)) {
                return;
            }
        }
        try {
            BlackBoxCore.traceInitPublic(BlackBoxCore.getContext(),
                    "GmsHide: caller=" + callerPkg + " hidden=" + targetPkg
                            + " query=" + query);
        } catch (Throwable ignored) {
        }
    }
}
