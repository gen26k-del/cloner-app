package top.niunaijun.blackbox.core;

import android.content.Context;

import java.io.File;
import java.io.FileWriter;

/**
 * v1.0.176: Bcore side of the health-marker event log used by the
 * host app's automatic report upload. Appends one line
 * ("millis|category|detail") to cacheDir/health_events.log of the
 * HOST app - the same channel the init trace uses (BlackBoxCore
 * .getContext().getCacheDir()), so it also works from guest stub
 * processes. The host main process folds the log into its marker
 * state; see HealthMarkers.kt in the app module. Best effort only:
 * a failed append must never disturb the caller.
 */
public final class HealthEvents {

    private static final Object LOCK = new Object();

    private HealthEvents() {
    }

    public static void append(Context ctx, String category, String detail) {
        if (ctx == null || category == null) return;
        synchronized (LOCK) {
            try {
                File f = new File(ctx.getCacheDir(), "health_events.log");
                FileWriter w = new FileWriter(f, true);
                w.write(System.currentTimeMillis() + "|" + category + "|"
                        + (detail == null ? "" : detail) + "\n");
                w.close();
            } catch (Throwable ignored) {
            }
        }
    }
}
