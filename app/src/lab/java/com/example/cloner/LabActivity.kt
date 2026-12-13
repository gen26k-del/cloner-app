package com.example.cloner

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.niunaijun.blackbox.BlackBoxCore
import java.io.File
import java.net.URL
import java.security.MessageDigest

/**
 * CloneMe Lab — separate test app (com.example.cloner.lab) for the
 * microG minimal test. Installs beside the real CloneMe and never
 * touches its data. microG is downloaded from the official microG
 * GitHub release and verified against a pinned SHA-256 before it is
 * installed into Lab's own virtual space (user 0 of THIS app).
 */
class LabActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    LabScreen()
                }
            }
        }
    }
}

private const val MICROG_PKG = "com.google.android.gms"
private const val MICROG_VERSION = "0.3.18.252432"
private const val MICROG_URL =
    "https://github.com/microg/GmsCore/releases/download/v0.3.18.252432/com.google.android.gms-252432036.apk"
private const val MICROG_SHA256 =
    "1094fa60ace2367ac52bd08d1bd4f33fa8144ba930e355121b28234b8ebbf382"
private const val MICROG_SIZE = 108520063L
private const val TEST_USER = 0

private fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

private fun microgStatus(): String {
    return try {
        val core = BlackBoxCore.get()
        val present = core.isInstalled(MICROG_PKG, TEST_USER)
        if (!present) {
            "microG: NOT installed in Lab space"
        } else {
            val vname = runCatching {
                BlackBoxCore.getBPackageManager()
                    .getPackageInfo(MICROG_PKG, 0, TEST_USER)?.versionName
            }.getOrNull()
            "microG: installed, version ${vname ?: "?"}"
        }
    } catch (e: Throwable) {
        "microG status check failed: ${e.message}"
    }
}

@Composable
private fun LabScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("Checking...") }
    var log by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    fun append(line: String) {
        log = if (log.isEmpty()) line else "$log\n$line"
    }

    LaunchedEffect(Unit) {
        status = withContext(Dispatchers.IO) { microgStatus() }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp)
    ) {
        Text("CloneMe Lab", fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Text(
            "microG test app. This is separate from your real CloneMe — " +
                "your Facebook clone there is not touched.",
            fontSize = 14.sp
        )
        Spacer(Modifier.height(12.dp))
        Text(status, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(16.dp))

        Button(
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                busy = true
                scope.launch(Dispatchers.IO) {
                    try {
                        val apk = File(ctx.cacheDir, "microg.apk")
                        if (apk.exists() && apk.length() == MICROG_SIZE &&
                            sha256(apk) == MICROG_SHA256
                        ) {
                            withContext(Dispatchers.Main) {
                                append("microG file already downloaded and verified.")
                            }
                        } else {
                            withContext(Dispatchers.Main) {
                                append("Downloading microG $MICROG_VERSION (about 104 MB)...")
                            }
                            val tmp = File(ctx.cacheDir, "microg.apk.part")
                            URL(MICROG_URL).openStream().use { input ->
                                tmp.outputStream().use { output ->
                                    val buffer = ByteArray(64 * 1024)
                                    var total = 0L
                                    var lastPct = -1
                                    while (true) {
                                        val read = input.read(buffer)
                                        if (read < 0) break
                                        output.write(buffer, 0, read)
                                        total += read
                                        val pct = (total * 100 / MICROG_SIZE).toInt()
                                        if (pct != lastPct && pct % 10 == 0) {
                                            lastPct = pct
                                            withContext(Dispatchers.Main) {
                                                append("Downloaded $pct%")
                                            }
                                        }
                                    }
                                }
                            }
                            check(tmp.length() == MICROG_SIZE) {
                                "Download size mismatch: ${tmp.length()} bytes"
                            }
                            val hash = sha256(tmp)
                            check(hash == MICROG_SHA256) {
                                "SHA-256 mismatch — file refused. Got $hash"
                            }
                            check(tmp.renameTo(apk)) { "Could not save microG file" }
                            withContext(Dispatchers.Main) {
                                append("Download verified (SHA-256 OK).")
                            }
                        }
                        withContext(Dispatchers.Main) {
                            append("Installing microG into Lab space...")
                        }
                        val engine = BlackBoxCloneEngine()
                        val result = engine.installApk(apk, TEST_USER)
                        withContext(Dispatchers.Main) {
                            result.fold(
                                onSuccess = {
                                    append("microG installed. Now CLOSE Lab fully and open it again, then tap Open microG settings.")
                                },
                                onFailure = { append("Install failed: ${it.message}") }
                            )
                            status = microgStatus()
                            busy = false
                        }
                    } catch (e: Throwable) {
                        withContext(Dispatchers.Main) {
                            append("Failed: ${e.message}")
                            busy = false
                        }
                    }
                }
            }
        ) { Text("1. Download and install microG") }

        Spacer(Modifier.height(10.dp))
        Button(
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                scope.launch(Dispatchers.IO) {
                    val result = runCatching {
                        val intent = Intent(Intent.ACTION_MAIN).apply {
                            setPackage(MICROG_PKG)
                            setClassName(MICROG_PKG, "org.microg.gms.ui.SettingsActivity")
                            addCategory(Intent.CATEGORY_LAUNCHER)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        BlackBoxCore.get().startActivity(intent, TEST_USER)
                    }
                    withContext(Dispatchers.Main) {
                        result.fold(
                            onSuccess = { append("Opening microG settings... If nothing appears, check Diagnostics.") },
                            onFailure = { append("Could not open microG settings: ${it.message}") }
                        )
                    }
                }
            }
        ) { Text("2. Open microG settings") }

        Spacer(Modifier.height(10.dp))
        Button(
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                scope.launch(Dispatchers.IO) {
                    val result = runCatching {
                        val intent = Intent(Intent.ACTION_MAIN).apply {
                            setPackage(MICROG_PKG)
                            setClassName(MICROG_PKG, "org.microg.gms.ui.SelfCheckFragment\$AsActivity")
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        BlackBoxCore.get().startActivity(intent, TEST_USER)
                    }
                    withContext(Dispatchers.Main) {
                        result.fold(
                            onSuccess = { append("Opening microG self-check...") },
                            onFailure = { append("Could not open self-check: ${it.message}") }
                        )
                    }
                }
            }
        ) { Text("2b. Open microG self-check") }

        Spacer(Modifier.height(10.dp))
        Button(
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                ctx.startActivity(Intent(ctx, MainActivity::class.java))
            }
        ) { Text("3. Open clone home (clone a test app)") }

        Spacer(Modifier.height(10.dp))
        OutlinedButton(
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                busy = true
                scope.launch(Dispatchers.IO) {
                    val diag = buildString {
                        appendLine(microgStatus())
                        runCatching {
                            val pi = BlackBoxCore.getBPackageManager().getPackageInfo(
                                MICROG_PKG,
                                android.content.pm.PackageManager.GET_SIGNATURES,
                                TEST_USER
                            )
                            val sha1 = pi?.signatures?.firstOrNull()?.let {
                                java.security.MessageDigest.getInstance("SHA-1")
                                    .digest(it.toByteArray())
                                    .joinToString("") { b -> "%02x".format(b) }
                            }
                            appendLine(
                                "GMS presented signer SHA-1: ${sha1 ?: "none"}" +
                                    if (sha1 == "38918a453d07199354f8b19af05ec6562ced5788")
                                        " (Google)" else " (NOT Google)"
                            )
                        }
                        runCatching {
                            val pi = BlackBoxCore.getBPackageManager().getPackageInfo(
                                MICROG_PKG, 0, TEST_USER)
                            appendLine(
                                "GMS slot0: version=${pi?.versionName} code=${pi?.versionCode}" +
                                    " long=${pi?.longVersionCode} enabled=${pi?.applicationInfo?.enabled}")
                        }
                        runCatching {
                            val types = top.niunaijun.blackbox.core.system.accounts.BAccountManagerService.get()
                                .getAuthenticatorTypes(TEST_USER)
                            appendLine("Authenticator types: " +
                                if (types.isEmpty()) "NONE" else types.joinToString { it.type })
                        }
                        appendLine("Lab package: ${ctx.packageName}")
                        runCatching {
                            val clones = Engine.current.listClones()
                            appendLine("Clones in Lab: ${clones.size}")
                            clones.forEach {
                                appendLine(" - ${it.pkg} (user ${it.userId}, slot GMS: ${LabMicroG.slotVersion(it.userId) ?: "none"})")
                            }
                            appendLine("Last launches:")
                            LabMicroG.launchTrace(ctx).forEach { appendLine(" $it") }
                        }
                        // Lab 1.0.198: last crash + process-death
                        // reasons, so a guest crash (Gemini) leaves
                        // evidence rifa can screenshot.
                        runCatching {
                            appendLine("Last crash:")
                            val crashes = File(ctx.cacheDir, "lab_crashes.txt")
                            val newest = ctx.cacheDir.listFiles()
                                ?.filter { it.name.startsWith("last_crash_") }
                                ?.maxByOrNull { it.lastModified() }
                            when {
                                crashes.exists() && crashes.length() > 0 ->
                                    appendLine(crashes.readText().takeLast(3000))
                                newest != null ->
                                    appendLine(newest.readText().takeLast(3000))
                                else -> appendLine(" none captured yet")
                            }
                        }
                        runCatching {
                            appendLine("Process exits (host):")
                            if (android.os.Build.VERSION.SDK_INT >= 30) {
                                val am = ctx.getSystemService(android.app.ActivityManager::class.java)
                                val reasons = am?.getHistoricalProcessExitReasons(
                                    ctx.packageName, 0, 5) ?: emptyList()
                                if (reasons.isEmpty()) appendLine(" none")
                                reasons.forEach { r ->
                                    appendLine(
                                        " ${java.util.Date(r.timestamp)} proc=${r.processName}" +
                                            " reason=${r.reason} status=${r.status}" +
                                            " desc=${r.description ?: "-"}")
                                }
                            } else {
                                appendLine(" not available on this Android version")
                            }
                        }
                        // microG check-in/GCM: no exposed config API
                        // found in pinned build, so surface state
                        // instead of writing unknown prefs. List
                        // microG shared_prefs files in its virtual
                        // data dir + whether check-in/GCM keys exist.
                        runCatching {
                            val dataDir = BlackBoxCore.getBPackageManager()
                                .getPackageInfo(MICROG_PKG, 0, TEST_USER)
                                ?.applicationInfo?.dataDir
                            val prefsDir = dataDir?.let { File(it, "shared_prefs") }
                            val files = prefsDir?.listFiles()?.map { it.name } ?: emptyList()
                            appendLine("microG prefs files: " +
                                if (files.isEmpty()) "none (open microG settings/self-check once)"
                                else files.joinToString())
                            val joined = prefsDir?.listFiles()
                                ?.filter { it.name.endsWith(".xml") }
                                ?.joinToString { runCatching { it.readText() }.getOrDefault("") }
                                ?: ""
                            appendLine("microG check-in key present: " +
                                joined.contains("checkin", ignoreCase = true) +
                                ", GCM key present: " +
                                (joined.contains("gcm", ignoreCase = true) ||
                                    joined.contains("cloud", ignoreCase = true)))
                            appendLine("microG self-check: tap 2b and screenshot " +
                                "signature spoofing / device registration / cloud messaging rows")
                        }
                        runCatching {
                            val trace = File(ctx.cacheDir, "init_trace.txt")
                            if (trace.exists()) {
                                val lines = trace.readLines()
                                val push = lines.count { it.contains("PushRx") }
                                val notify = lines.count { it.contains("NotifyPost") }
                                val fcm = lines.count { it.contains("FcmReg") }
                                appendLine("PushRx=$push NotifyPost=$notify FcmReg=$fcm")
                            } else {
                                appendLine("No trace file yet")
                            }
                        }
                    }
                    withContext(Dispatchers.Main) {
                        append(diag.trim())
                        status = microgStatus()
                        busy = false
                    }
                }
            }
        ) { Text("Diagnostics") }

        Spacer(Modifier.height(10.dp))
        OutlinedButton(
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                busy = true
                scope.launch(Dispatchers.IO) {
                    val result = Engine.current.uninstallClone(MICROG_PKG, TEST_USER)
                    withContext(Dispatchers.Main) {
                        result.fold(
                            onSuccess = { append("microG removed from Lab space (rollback done).") },
                            onFailure = { append("Remove failed: ${it.message}") }
                        )
                        status = microgStatus()
                        busy = false
                    }
                }
            }
        ) { Text("Remove microG (rollback)") }

        Spacer(Modifier.height(16.dp))
        if (log.isNotEmpty()) {
            Text(log, fontSize = 13.sp)
        }
    }
}
