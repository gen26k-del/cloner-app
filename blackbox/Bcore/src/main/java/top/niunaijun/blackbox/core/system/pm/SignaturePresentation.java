package top.niunaijun.blackbox.core.system.pm;

import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;

import java.security.MessageDigest;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.GmsCore;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Targeted signature presentation (Lab 1.0.195, research spec
 * 2026-12-12-signature-presentation-integrity-nosikia).
 *
 * Principle: every package presents its REAL APK signing data, with ONE
 * narrow exception: the pinned in-space microG build installed as
 * com.google.android.gms is presented with Google's GMS certificate, so
 * GoogleApiAvailability / GoogleSignatureVerifier-style client checks
 * inside guest apps can pass. This is microG's standard signature
 * presentation model, scoped to virtual PackageManager answers inside
 * our own virtual space only. It is NOT Play Integrity / SafetyNet
 * attestation and touches no Google account security.
 *
 * Guard rails:
 * - The exception applies ONLY when the in-space package's real signer
 *   is the pinned microG signer (SHA-256 below, verified against the
 *   pinned microG 0.3.18.252432 APK with apksigner) AND its versionName
 *   is the pinned build. An arbitrary APK named com.google.android.gms
 *   gets its real signatures, never Google's.
 * - Google's certificate bytes are read at runtime from the host's real
 *   Google Play services package (public cert, already on the phone);
 *   nothing is forged or embedded. If the host has no real GMS, the
 *   exception does not apply and real microG signatures are presented.
 * - No host-signing fallback for arbitrary packages, no fake vending:
 *   com.android.vending presents real data only if really installed
 *   in-space, otherwise it is not found.
 */
public final class SignaturePresentation {

    private static final String TAG = "SigPresent";

    /** Pinned microG build presented as Google (LabMicroG / LabActivity). */
    public static final String PINNED_MICROG_VERSION = "0.3.18.252432";
    /** Signer SHA-256 of the pinned microG APK (apksigner-verified). */
    public static final String PINNED_MICROG_SIGNER_SHA256 =
            "9bd06727e62796c0130eb6dab39b73157451582cbd138e86c468acc395d14165";
    /** Google GMS signer SHA-1 (public, research spec 2026-12-12). */
    public static final String GOOGLE_GMS_SIGNER_SHA1 =
            "38918a453d07199354f8b19af05ec6562ced5788";

    private static volatile Signature[] sGoogleGmsSignatures;
    private static volatile boolean sGoogleLookupDone;

    private SignaturePresentation() {
    }

    /** True only for the pinned microG build installed in-space as GMS. */
    public static boolean isPinnedMicroG(BPackage p) {
        if (p == null || !GmsCore.GMS_PKG.equals(p.packageName)) {
            return false;
        }
        if (!PINNED_MICROG_VERSION.equals(p.mVersionName)) {
            return false;
        }
        Signature[] real = p.mSignatures;
        if (real == null || real.length != 1) {
            return false;
        }
        return PINNED_MICROG_SIGNER_SHA256.equals(sha256Hex(real[0].toByteArray()));
    }

    /**
     * Signatures to present for a package: Google's for pinned microG,
     * otherwise the package's real signing data. Never the host's.
     */
    public static Signature[] presentedSignatures(BPackage p) {
        if (isPinnedMicroG(p)) {
            Signature[] google = googleGmsSignatures();
            if (google != null && google.length > 0) {
                return google;
            }
            Slog.w(TAG, "pinned microG present but host Google cert unavailable;"
                    + " presenting real microG signatures");
        }
        return p != null ? p.mSignatures : null;
    }

    /** Google's real GMS signatures from the host PM, verified by SHA-1. */
    public static Signature[] googleGmsSignatures() {
        if (sGoogleLookupDone) {
            return sGoogleGmsSignatures;
        }
        synchronized (SignaturePresentation.class) {
            if (sGoogleLookupDone) {
                return sGoogleGmsSignatures;
            }
            try {
                PackageInfo host = BlackBoxCore.getPackageManager()
                        .getPackageInfo(GmsCore.GMS_PKG, PackageManager.GET_SIGNATURES);
                if (host != null && host.signatures != null && host.signatures.length > 0
                        && GOOGLE_GMS_SIGNER_SHA1.equals(
                                sha1Hex(host.signatures[0].toByteArray()))) {
                    sGoogleGmsSignatures = host.signatures;
                } else {
                    Slog.w(TAG, "host GMS signer does not match Google cert; not presenting");
                }
            } catch (Throwable t) {
                Slog.w(TAG, "host GMS lookup failed: " + t.getMessage());
            }
            sGoogleLookupDone = true;
            return sGoogleGmsSignatures;
        }
    }

    public static String sha1Hex(byte[] data) {
        return digestHex("SHA-1", data);
    }

    public static String sha256Hex(byte[] data) {
        return digestHex("SHA-256", data);
    }

    private static String digestHex(String algorithm, byte[] data) {
        try {
            byte[] digest = MessageDigest.getInstance(algorithm).digest(data);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }
}
