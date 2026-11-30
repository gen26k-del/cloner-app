package top.niunaijun.blackbox.core;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.os.Build;

import androidx.core.app.NotificationCompat;

/**
 * v1.0.176: the ONE persistent foreground notification of the host app.
 *
 * Before .176 the user saw THREE ongoing notifications in the shade
 * (KeepAliveService "CloneMe is running" text in Bengali, DaemonService
 * "BlackBox Core", and ProxyService's per-stub-process post), because
 * each service used its own channel and its own notification id.
 * Notifications are keyed per app by id, so when every foreground
 * service posts the SAME id with the SAME content on the SAME
 * IMPORTANCE_MIN channel, the system shows exactly one quiet entry -
 * the same end state as rival cloners ("Multiple App is running").
 *
 * The services themselves are unchanged; only their notifications merge.
 */
public final class HostForegroundNotification {
    public static final String CHANNEL_ID = "cloneme_running";
    public static final int NOTIFICATION_ID = 17601;
    public static final String TITLE = "CloneMe";
    public static final String TEXT = "CloneMe is running";

    private HostForegroundNotification() {
    }

    public static void ensureChannel(Context ctx) {
        if (ctx == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        try {
            NotificationManager nm =
                    (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "CloneMe", NotificationManager.IMPORTANCE_MIN);
            ch.setDescription(TEXT);
            ch.setShowBadge(false);
            ch.setSound(null, null);
            ch.enableVibration(false);
            ch.enableLights(false);
            nm.createNotificationChannel(ch);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Build the shared notification. {@code createChannel} must be false
     * in guest stub processes: channel creation there does not land
     * under the host package name (see the v1.0.95 note in ProxyService);
     * the channel is created by the main and :black processes instead.
     */
    public static Notification build(Context ctx, boolean createChannel) {
        if (createChannel) ensureChannel(ctx);
        // v1.0.182: notification small icons render as an alpha
        // silhouette — the full-colour launcher logo is a solid
        // square, so it showed as a blank white box in the shade
        // (owner, 2026-11-30). Use the dedicated silhouette mark
        // (the logo's overlapping-squares glyph, no background).
        int icon = top.niunaijun.blackbox.R.drawable.ic_stat_cloneme;
        return new NotificationCompat.Builder(ctx, CHANNEL_ID)
                .setContentTitle(TITLE)
                .setContentText(TEXT)
                .setSmallIcon(icon)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .build();
    }
}
