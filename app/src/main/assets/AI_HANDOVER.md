# CloneMe — AI Handover Guide

> For any AI assistant or developer picking up this project cold. Read this first.
> Last updated: 2026-12-04, at version **1.0.189** (versionCode 174).

> ⭐ **KEEP THIS FILE CURRENT — standing rule from the owner.**
> This document is the project's memory. **Every release MUST update it in the
> same round of work**, before the build is delivered:
> 1. Update the "Last updated / version" line above.
> 2. Add the new version's entry to §6 (what changed, what the device test
>    proved — and if a fix did NOT work, write that too).
> 3. Refresh §7 so the open-problems list matches reality (remove solved
>    items, add new ones, update the "first evidence to check").
> 4. **Sync the embedded copy** at `app/src/main/assets/AI_HANDOVER.md` —
>    this guide ships INSIDE every APK (see §3), so whoever is handed just
>    the APK file can unzip it and read this guide. The two copies must
>    never drift apart.
> The file lives in the repo root, so the latest commit always carries the
> matching guide: whoever receives the newest source (or this file from the
> newest version) can understand the app as it exists *now* and produce the
> next update. A release whose handover update is missing is unfinished.
>
> **Source code:** https://github.com/gen26k-del/cloner-app (branch `main`).
> If you received only the APK, the full source is there; this guide is in
> the repo root and also inside the APK at `assets/AI_HANDOVER.md`.

## 1. What this app is

**CloneMe** (package `com.example.cloner`) is an Android **app cloner**: it runs
copies ("clones") of installed apps inside its own virtual environment, so the
user can run e.g. two Facebook / Messenger / WhatsApp accounts on one phone.
It is a fork of the open-source **BlackBox** engine (upstream: ALEX5402/NewBlackbox).

The owner (rifa) tests on a **Tecno Camon 20 Pro, Android 14**. His target apps,
in priority order: **Facebook, Messenger, Chrome** first, then WhatsApp, Gemini,
Google app, Instagram, TikTok, ChatGPT, Claude.

## 2. Repository layout

| Path | What |
|---|---|
| `app/` | The host app (Kotlin + Compose UI, clone list, smart report). Namespace `com.example.cloner`. |
| `blackbox/Bcore/` | The BlackBox virtual engine (Java). All virtualization lives here. |
| `blackbox/black-reflection/`, `blackbox/compiler/` | Support modules of the engine. |
| `ci/debug.keystore.b64` | **The fixed signing key (base64). See §4 — do not touch.** |
| `.github/workflows/build.yml` | CI: builds the APK on every push. See §3. |
| `VERSIONS.md` | The previous developer's changelog (stops at v1.0.100; later versions are in git log + §6 of this file). |

There is **no Gradle wrapper** in the repo. CI uses Gradle **8.14.5**, JDK **21**,
NDK **29.0.13846066**. `targetSdk` is intentionally **28** (engine hooks break on
newer target behaviour) — do not "modernize" it casually.

## 3. How to build

Push to `main` → GitHub Actions workflow **"Build APK"** runs `gradle assembleDebug`
→ artifact **`app-debug`** (a zip containing `app-debug.apk`) on the run page.
That is the only supported build path. (Local Gradle builds are possible in
principle with the same Gradle/JDK/NDK versions, but CI is the reference.)

**This guide is embedded in the APK itself**: the copy at
`app/src/main/assets/AI_HANDOVER.md` is packaged into every build at
`assets/AI_HANDOVER.md`. Unzipping any shipped APK yields the guide that
matches that version. (Verify after building: `unzip -l app-debug.apk | grep AI_HANDOVER`.)

Every build MUST bump `versionCode` (+1) and `versionName` in
`app/build.gradle.kts`. Version names are Bengali feature labels, e.g.
`"1.0.144 স্থায়ী-সাইন"`.

## 4. ⭐ Signing — the one thing you must never break

Android only installs an update over an installed app if **both APKs carry the
same signing certificate**. A different signature forces a full uninstall, which
**wipes all clones and all logged-in accounts** (the user then has to log in to
Facebook etc. again and gets verification challenges — a real harm to him).

Therefore this project signs every build with **one fixed debug keystore**:

- The keystore is stored base64-encoded at `ci/debug.keystore.b64`
  (alias `androiddebugkey`, passwords `android` — standard debug values).
- `app/build.gradle.kts` decodes it at configuration time to
  `build/fixed-debug.keystore` and pins the `debug` signingConfig to it.
- Expected signer certificate SHA-256 of every shipped APK:
  **`D3:EF:90:54:82:FF:17:3A:96:0F:48:E3:31:48:5E:EF:87:02:3D:25:45:34:5D:6C:77:32:B9:75:F9:79:81:87`**
- Before delivering any build, verify: zip SHA-256 matches the digest GitHub
  shows for the artifact, `aapt dump badging` shows the expected
  versionCode/versionName, and `apksigner verify --print-certs` shows the
  fingerprint above. If the fingerprint differs, **do not deliver** — users
  would lose their logins.

**Never** regenerate, replace, or delete the keystore, and never remove the
signing block. (Builds up to v1.0.143 were signed with per-run ephemeral CI
keys — that is why users had to uninstall for those. v1.0.144 is the first
fixed-signature build and needs one last uninstall; every build after it
updates in place.)

## 5. How the engine works (the short tour)

- The host app asks the engine to launch a clone; the engine
  (`BlackBoxCore`, `core/system/BActivityManagerService`,
  `core/system/BProcessManagerService`) starts a **stub process**
  (`com.example.cloner:p0…pN`), then binds the guest app into it:
  `BActivityThread.handleBindApplication` creates the guest `Application`,
  installs its providers, and only then activities launch.
- Guest system calls are intercepted by **hook/proxy classes** in
  `fake/service/` (e.g. `IActivityManagerProxy`, `IActivityTaskManagerProxy`,
  `IPackageManagerProxy`). Shared activity-start logic lives in
  `fake/service/ActivityManagerCommonProxy.java`; the three proxies pick it up
  via `@ScanClass`.
- Virtual package resolution is in `core/system/pm/BPackageManagerService.java`.
  It dereferences **activity aliases** correctly (returns the real target).
- Guest content providers are wrapped by
  `fake/service/context/providers/ContentProviderStub.java`.
- Chromium-based guests (Chrome) get special handling in
  `app/dispatcher/AppServiceDispatcher.java` (binder wrapping of
  `IChildProcessService`, RELRO nulling, `--no-sandbox` append,
  `--enable-features` rewriting).

### The smart report (your main diagnostic tool)

The host app can generate a **smart report** (English since v1.0.176; the
builder lives in `SmartReport.kt`). Since v1.0.176 the app also uploads it
automatically to the owner's Google Drive — see §6 v1.0.176 for the
trigger rules and the AUTO-REPORT header format; the manual
share/copy flow still exists as a fallback. It reads a trace file
(`cacheDir/init_trace.txt`) that engine code writes via
`BlackBoxCore.traceInitPublic(...)`. Markers that matter:

- `handleBindApplication start/done: <pkg>` — bind began / completed.
- `AppInstrumentation.callActivityOnCreate start/done: <real class>` and
  `callActivityOnResume: <real class>` — activity lifecycle. **Markers always
  carry the REAL class name, never an alias.**
- `CrossClone: ...` — (v1.0.143+) every activity start whose target package
  differs from the caller's: the intent, whether it launched virtually, or
  whether it **fell through to the real AMS** (i.e. was dropped).
- `ChromeArgs: final enable-features=... noSandbox=...` — (v1.0.143+) the exact
  command line a Chrome child process received.
- Diagnosis section also surfaces lines matching keywords in `MainActivity.kt`
  (`diagKeywords` / `rareKeywords`, around the report builder).

⚠️ **Trust the user's on-screen experience over the report.** The report's
verdict logic once misread alias-launched apps (Facebook/Messenger) as
"bind done, activity never started" while they ran fine — see §6, v1.0.142.
When they disagree, the user is right and the report is lying.

## 6. What was fixed, version by version (2026-11-22)

- **v1.0.140** — Host startup hang: `ContentProviderCompat.call()` bounded the
  call but not the provider *acquire* (could park forever in
  `ActivityThread.acquireProvider` during `doCreate`). Acquire now has a 5 s
  timeout on the same executor. Plus: `BProcessManagerService.startProcessLocked`
  no longer leaves a poisoned process record when init throws (cleanup + one
  bounded waiter retry). Plus a three-way bind verdict in the report
  (not launched / died during bind / bind done).
- **v1.0.141** — Meta apps' background provider calls (`ContentProvider.delete`
  on Facebook's push-dedup provider) threw `SecurityException` ("Component
  access not allowed" — the check is calling-UID based, and in-process calls
  carry the host's UID). `ContentProviderStub.invoke` now returns a safe
  default for `SecurityException` instead of crashing the guest.
  (Note: Facebook/Messenger themselves opened fine before and after; this
  removed a crash file and a background-thread death.)
- **v1.0.142** — (a) **Report verdict fix**: `resolveTraceActivityClass` in
  `MainActivity.kt` resolved launcher aliases via the host PackageManager with
  flags `0`; Meta's aliases are manifest-disabled, so resolution failed and the
  verdict searched the trace for the alias name, which never appears. Now uses
  `MATCH_DISABLED_COMPONENTS`, plus a package-level proof-of-life
  (`callActivityOnResume: <pkg>.`). (b) **Cross-clone handoff attempt**:
  `BPackageManagerService.chooseBestActivity` returned `null` on a tied
  multi-match (AOSP resolver semantics, but there is no resolver on this path);
  it now returns the first match. And `ActivityManagerCommonProxy.StartActivity`
  gained a **cross-clone rescue**: when virtual resolution fails but the
  intent's target package is itself a clone, it resolves that clone's launcher
  activity and routes the launch virtually instead of falling through to the
  real AMS. **Result: the Facebook→Messenger handoff STILL did not work on the
  user's phone** — the rescue path was not the one the tap takes. Kept in place
  (harmless), superseded by the tracing below.
- **v1.0.143** — Instrumentation: `CrossClone:` trace lines in the
  StartActivity / StartActivities hooks (intent target, virtual launch,
  fall-through), and the `ChromeArgs:` one-line summary in
  `AppServiceDispatcher.forwardSetupConnectionNulled`. Both keywords added to
  the report's keyword lists.
- **v1.0.144** — Fixed signing (§4). First build that updates in place from
  now on. **Device test (2026-11-22, three smart reports):** installed fine;
  Facebook/Messenger/WhatsApp clones all reach onResume; the user still
  experiences WhatsApp as "doesn't open" (opens but not usable/stable — his
  word stands over the trace). Chrome's tab renderer still died during video
  (15:15:34, `primaryMainFrameRenderProcessGone` status 0 + VideoPersist
  dismiss) — the §7.1 problem is unchanged. No `CrossClone:` or `ChromeArgs:`
  line appeared in ANY of the three reports — root cause found in the report
  builder itself (see v1.0.145).
- **v1.0.145** — (a) **Report fix**: the diagnosis section keeps only the
  last 20 *grouped* messages (`diagGrouped.takeLast(20)` in
  `MainActivity.kt`), so `ChromeArgs:`/`CrossClone:` lines were crowded out
  by "foreground promoted"/"child process died" floods even when written.
  The report now has a dedicated section ("ChromeArgs / CrossClone (আলাদা
  অংশ)") that counts ALL such lines in the full trace and prints the last
  10 of each — a count of 0 in the next report PROVES the line was never
  written; a non-zero count finally shows the values. (b) **App icon**:
  an adaptive icon was added — but with a NEW design (white squares on a
  deep-blue grid) that the owner REJECTED the same day; see v1.0.146.
- **v1.0.146** — **Original logo restored** (built but NOT shipped —
  superseded by v1.0.147 before delivery). The v1.0.145 redesign was a
  mistake: the app already HAD a logo (the mipmap PNGs: light-blue back
  square + blue front square + white glyph on white), and the owner never
  asked for a redesign — he had only asked why the installer showed no
  proper logo. The adaptive drawables now recreate the ORIGINAL design as
  vectors (geometry/colours measured from the xxxhdpi PNG).
- **v1.0.147** — **The robot image traced and replaced.** The blue-grid
  ANDROID ROBOT picture on HiOS's install/security-scan screen is NOT a
  HiOS placeholder after all: it is an unreferenced PNG inside the Bcore
  library (`blackbox/Bcore/src/main/res/drawable/ic_launcher.png`, the
  old Android Studio default) that gets packaged into the APK, and the
  HiOS scan screen displays it. Nothing in the code references
  `@drawable/ic_launcher`. Fix: an app-module vector drawable of the same
  type+name (`app/src/main/res/drawable/ic_launcher.xml`, original-logo
  design) — app resources override library resources at merge time, so
  the APK's `res/drawable/ic_launcher` is now the real logo.
  **Device verdict (2026-11-22): the HiOS scan screen STILL shows the
  robot** even though the shipped APK contains no robot image anywhere
  (full listing checked) — so that screen's picture is HiOS-side
  (its own placeholder/cache for sideloaded apps) and CANNOT be changed
  from inside the app. The override is still correct hygiene (the APK no
  longer carries the robot), but do not promise the scan screen again.
- **v1.0.148** — **Exact original logo, no redraw.** The owner rejected
  the vector recreation too ("আসল লোগো আগেরটা আসেনি" — the recreation
  looked bigger than the original because adaptive-icon layers are
  centre-cropped/zoomed by launchers). Final approach: the ORIGINAL
  xxxhdpi PNG travels as base64 at `ci/logo-xxxhdpi.b64`;
  `app/build.gradle.kts` decodes it at configuration time into
  `build/generated/logoRes/drawable-nodpi/ic_launcher_orig.png` and
  registers that dir as a main res srcDir. `mipmap-anydpi-v26/
  ic_launcher{,_round}.xml` and `drawable/ic_launcher.xml` are now plain
  `<bitmap>` aliases to `@drawable/ic_launcher_orig` — no adaptive icon,
  no vectors, the exact original pixels. The 146/147 vector drawables
  (`ic_launcher_{background,foreground}.xml`) remain in the tree but are
  unreferenced. **Lesson: never recreate an existing asset by eye when
  the original file is available — ship the original.** Owner confirmed
  on device 2026-11-22: "লোগো ঠিক আছে এবার" — icon saga closed.
- **v1.0.149** — **Handoff fix + launch guard + launcher behaviour**
  (diagnosis: `cloner-app-diagnosis3.md` in the workspace, code-proven).
  (a) **FB→Messenger**: `IPackageManagerProxy` had NO
  `queryIntentActivities` hook — the call fell through to the real
  system PM, where virtual apps are invisible, so Facebook's Messenger
  presence check returned empty and it silently gave up (also broke
  guest `getLaunchIntentForPackage`). Added the hook forwarding to
  `BPackageManagerService.queryIntentActivities` with the CALLER's own
  userId (clone pairs stay matched per user slot: FB #1 → Messenger #1;
  a slot without a Messenger clone correctly finds nothing), falling
  back to the real PM only when the virtual result is empty. PMCheck
  traces added (cross-package, virtual targets only) in getPackageInfo /
  getApplicationInfo / getActivityInfo / resolveIntent /
  queryIntentActivities. (b) **Wrong-process launch guard**:
  `HCallbackProxy.handleLaunchActivity` never compared the incoming
  activity's package with the process's bound package when already
  initialised — the 2026-11-22 16:12:34 crash (FbMainTabActivity
  instantiated in a Chrome-bound process, "fbApp has not been
  initialized"; crash files are named from /proc/self/cmdline, so the
  Chrome binding is proven). Now a mismatch routes through the unbound
  recovery (restartProcess + launch rewrite) and every assignment is
  traced (`launch assigned:` guest-side, `launch assigned(server):` in
  ActivityStack). (c) **Launcher behaviour (owner's requirement)**:
  MainActivity is now `singleTask` — the launcher icon always brings
  CloneMe's home/list forward; per-clone home shortcuts still open the
  clone directly via ShortcutLaunchActivity (unchanged). (d) Chrome:
  `bindService orphan:` traces name each process displaced by an
  isolated rebind (orphans are NOT killed — v1.0.62/67/74 history in
  ActiveServices.java shows killing live children is worse), plus a
  `bindService:` correlation line (service → chosenProcess/bpid).
  Report keywords extended (PMCheck, LAUNCH MISMATCH, launch assigned,
  bindService orphan). **First evidence to check in the next report:**
  PMCheck lines with caller=com.facebook.katana target=com.facebook.orca
  (found=true expected), whether the Messages tap now opens Messenger,
  any LAUNCH MISMATCH lines, orphan counts during Chrome use.
  **Device verdict (2026-11-23): the handoff WORKS** — PMCheck found=true
  in both directions, `CrossClone:` fired on the Messages tap (13:09:59,
  fb-messenger://threads → IntentHandlerActivity), and the owner confirms
  Messenger opens. It opens SLOWLY on a cold start (the Messenger process
  had just been through a LOW_MEMORY kill wave); warm taps are the
  remaining check. See §7.2 — this item is closed.
- **v1.0.150** — **Crash guard + diagnostics** (device evidence:
  2026-11-23 smart reports). (a) **Aura "Missing ComponentInfo!" crash
  FIXED.** Root cause: `ComponentResolver.newResult` copies
  `PackageManagerCompat.generate*Info()` output into a ResolveInfo, and
  those helpers return null when the package is not installed/visible
  for that user — leaving a ResolveInfo with activityInfo, serviceInfo
  AND providerInfo all null, whose `toString()` → `getComponentInfo()`
  throws `IllegalStateException`. It killed com.facebook.aura's
  firebase-iid thread through `IPackageManagerProxy`'s
  QueryBroadcastReceivers hook (the hook's own log line stringified the
  poisoned list). The PM proxy now drops malformed ResolveInfo entries
  before returning lists (`queryBroadcastReceivers`,
  `queryIntentActivities`) and treats a malformed single result
  (`resolveIntent`/`resolveService`) as no result; the hook logs a count
  instead of the raw list. (There is NO `queryIntentServices` hook in
  the proxy — that call falls through to the real PM — so nothing to
  fix there.) (b) **updateServiceGroup swallowed.**
  `IActivityManagerProxy` had no `updateServiceGroup` hook, so
  Chromium's service-group updates hit the real AM, which rejects the
  guest's proxy connection ("Could not find connection for
  BinderProxy") — logged at exactly the moment a Chrome child dies
  (2026-11-23 04:08 report). Now a quiet no-op, mirroring the v1.0.125
  `setProcessImportant` guard. This removes an error path; it is NOT
  claimed to stop renderer deaths. (c) **ANR evidence — tracing only,
  NOT a cure.** The host main process ANRs ("CloneMe isn't
  responding") during mass clone restarts under memory pressure
  (device: 2026-11-23 03:47 and ~13:12), but the 13:12 ANR left NO
  crash file: the system dialog (~5 s input timeout) can fire before
  the watchdog's 8 s threshold writes one. The watchdog now also writes
  a `MainStall:` line into the init trace, once per stall episode,
  when the main thread is blocked >4 s. The launch path itself already
  runs off the main thread (Dispatchers.IO + 20 s timeout, v1.0.131) —
  no speculative rewrite was attempted, and the LOW_MEMORY stub deaths
  behind the pressure are Android-normal (see §7 note), not promised
  fixable. (d) **Notification trace — diagnosis only, no behaviour
  change.** The owner reports the **Facebook clone receives NO
  notifications at all** (2026-11-23; total absence, not delay or
  misattribution). `INotificationManagerProxy` now writes
  `NotifyPost:`/`NotifyCancel:` trace lines (clone package from the
  guest's bound package, userId, id, tag) at the enqueue/cancel hooks,
  and the smart report gained a dedicated "NotifyPost / NotifyCancel"
  section with totals + last 10. **First evidence to check in the next
  report:** NotifyPost lines for com.facebook.katana (zero lines =
  katana's process never posts inside the clone; lines present = posts
  happen but never surface — the two cases need different fixes),
  MainStall lines around any ANR, and the aura crash file staying gone.
  **Device verdict (2026-11-23, two v1.0.150 reports):** NotifyPost =
  0 across ALL clones in both windows while NotifyCancel fired
  normally (katana id=6/10004/103773363, whatsapp id=2) — katana
  never posts inside the clone. The clone's FB shows 6 unread on its
  in-app bell badge (server fetch works when opened); the original
  FB app on the same phone notifies normally. See §7.6 / v1.0.151.
- **v1.0.151** — **Push investigation + one broadcast fix** (device
  evidence above; code investigation this round). What the code
  actually shows: (a) The guest notification POST path is sound —
  `INotificationManagerProxy.EnqueueNotificationWithTag` forwards
  to `BNotificationManagerService`, which remaps the id, rewrites
  the channel to `<id>@black-<userId>` and calls the real
  NotificationManager under the host package; the v1.0.150
  NotifyPost trace sits at the first hop of that path, and the same
  apps' cancels pass through the same proxy, so "katana never calls
  notify() inside the clone" is a sound conclusion, not a trace
  blind spot (short of an app posting through an unproxied binder,
  for which there is no evidence). (b) Real-GMS FCM delivery is
  **structurally unreachable** for a clone: GMS dispatches FCM as a
  package-targeted broadcast (`com.google.android.c2dm.intent.
  RECEIVE`, setPackage = the app's package), and AMS delivers
  package-targeted broadcasts only to that package — the REAL
  Facebook app, which is exactly why the original notifies and the
  clone cannot. No host-side receiver can intercept another
  package's FCM. The only in-environment route is the guest GMS
  clone's own MCS connection → guest GMS sends the C2DM broadcast
  through the hooked `broadcastIntent` → BAMS shadow → guest
  FirebaseInstanceIdReceiver → FirebaseMessagingService → notify();
  every in-env hop exists in code, but whether the guest GMS's
  checkin/MCS connection is alive on the device is NOT provable
  from static code. (c) **FIXED — a real break in the broadcast
  chain:** `ProxyBroadcastReceiver.onReceive` silently dropped
  every broadcast without the `_B_|_target_` stub extra.
  `BroadcastManager.registerPackage` registers these receivers in
  :black with every guest manifest receiver's raw intent-filter —
  precisely to catch system broadcasts for guest manifest
  receivers — so the drop made that whole registration a no-op:
  guest MANIFEST receivers never received system broadcasts at
  all (guest RUNTIME receivers were unaffected — they go through
  the RegisterReceiver hook + InnerReceiverDelegate). Raw
  broadcasts are now forwarded into virtual dispatch for all
  existing users: ProxyBroadcastReceiver itself fans out using
  only pre-existing AIDL client calls (`BlackBoxCore.getUsers()`
  + `getBPackageManager().queryBroadcastReceivers(...)` per user,
  then the existing `scheduleBroadcastReceiver(...)` for each
  user with a matching manifest receiver; delivery only to
  already-running processes, same rule as the stub path), with
  a 2 s dedupe window in the receiver (several :black proxy
  receivers can match one action; key includes google.message_id
  so distinct FCM messages are never deduped). **Build note —
  do not repeat:** the first v1.0.151 attempt put this fan-out
  in a new `BActivityManagerService` helper method instead.
  Every CI build containing that BAMS change failed at
  `gradle assembleDebug` (5 runs, bisected to that file alone —
  even a pure method-extraction refactor of it), while the exact
  same code compiles clean under javac with the full classpath
  and annotation processing. The CI log could not be retrieved
  (API rate limits / auth), so the Gradle-level cause is
  UNDETERMINED; the BAMS helper was dropped and the fan-out
  moved into ProxyBroadcastReceiver as above. Do not add methods
  to BActivityManagerService without first securing a CI log. This fix is a prerequisite for
  any broadcast-driven wakeup of manifest receivers; it does NOT
  by itself admit real-GMS FCM (see (b)) and is not claimed to fix
  notifications. (d) **Push tracing — diagnosis only, no behaviour
  change:** `PushRx:` (raw C2DM broadcast arrives at a :black
  proxy receiver), `PushBcast:` (a guest — e.g. guest GMS — sends
  a C2DM broadcast inside the env), `PushSvc:` (startService for
  MESSAGING_EVENT / INSTANCE_ID_EVENT or a firebase/mqtt service
  class, with resolved=), `NotifyChannel:` (a guest creates its
  notification channels — pkg + ids). The smart report gained a
  dedicated "PushTrace" section (totals + last 10 of each) and the
  four prefixes joined the diagnosis keyword lists. (e) Facebook's
  own MQTT channel: no proxy-level block was found (services
  resolve and start virtually; setServiceForeground is hooked) —
  but katana's processes die repeatedly under LOW_MEMORY on this
  phone (device evidence), which kills any MQTT connection, and
  FCM is precisely the wakeup path that never fires. **First
  evidence to check in the next report:** the PushTrace section —
  any PushBcast with from=com.google.android.gms (guest GMS is
  dispatching FCM inside the env) or PushSvc for katana (delivery
  reached the guest's messaging service); NotifyChannel lines for
  katana (did its notification subsystem ever initialize?); and
  whether system broadcasts now reach guest manifest receivers of
  running clones (the (c) fix).
- **v1.0.152** — **Trace depth + one init guard** (device evidence:
  the v1.0.151 smart report, 2026-11-23 18:58). What that report
  proved: PushRx=0 and PushBcast=0 (guest GMS never dispatches FCM
  inside the env — the v1.0.151 structural verdict stands),
  NotifyPost still 0, NotifyCancel=19, NotifyChannel=21 (katana's
  notification subsystem IS initialized), PushSvc=14 — katana's
  `MqttServiceV2` resolves and starts repeatedly (15:26–15:57) but
  nothing showed whether the connection lives. Host main-process
  MainStall: ~6,004–6,009 ms blocks at 17:07 / 17:17 / 17:28 /
  17:38 (a ~10-minute cadence — the recurring "CloneMe isn't
  responding"), plus one 5,690 ms stall in :p3. And :black died
  with INIT_FAILURE on SCREEN_OFF (18:38:47) and SCREEN_ON
  (18:58:06) broadcast wakes, amid repeated SIGNALED deaths of
  main/:black between 18:13–18:51. Changes: (a) **MainStall stack
  capture** — the ClonerApp watchdog now appends the main thread's
  top 12 stack frames (`MainStallStack:` lines) in the same stall
  episode, sampled once per episode from
  `Looper.getMainLooper().thread` (deliberately NOT
  getAllStackTraces, which the watchdog avoids for hang risk);
  zero cost when there is no stall. (b) **MqttTrace** — a new tag
  in the report's PushTrace section: AMS-level startService/
  stopService for mqtt classes (IActivityManagerProxy, beside
  PushSvc) plus guest-process create / startCommand / destroy
  for mqtt services (AppServiceDispatcher, all destroy paths:
  whole-process onDestroy, stopService, unbind). Create→destroy
  spacing is the service's lifetime — the framework-visible
  proxy for whether MQTT can carry pushes while alive. Socket-
  level connects are NOT hooked (OsStub hooks only getuid/stat;
  a connect hook sits on the hot path of ALL guest traffic and
  is neither minimal nor safe) — do not expect socket proof
  from this tag. (c) **:black cold-wake guard + tracing** — the
  exact INIT_FAILURE mechanism is NOT provable from static code
  (candidates: an Error escaping the Exception-only init catches
  under memory pressure, or the system killing the process
  mid-init during a broadcast wake). Two small moves: the
  process-survival catches in ClonerApp (attachBaseContext /
  doCreate) and BlackBoxCore.doCreate now catch **Throwable**
  and write a `BlackInit:` trace line, so an init Error degrades
  to fallback/NoEngine instead of killing the process; and
  ProxyBroadcastReceiver writes `BlackWake:` for SCREEN_ON/OFF
  so the next report can line up wake → init markers
  (doCreate start/completed, BlackInit) → death record. No
  BActivityManagerService changes (per the v1.0.151 build note).
  **First evidence to check in the next report:** MainStallStack
  frames under a ~6 s stall (the 10-minute cadence suggests a
  periodic job — the frames should name it), MqttTrace
  create→destroy lifetimes for MqttServiceV2, BlackWake lines
  vs :black deaths, and any BlackInit line naming a throwable.
- **v1.0.153** — **Smart-report completeness ONLY** (device
  evidence: the owner's screenshot, 2026-11-23 19:24 — the
  v1.0.152 report **ends mid-word inside the app's own report
  dialog**, at "--- PushTrace (আলাদা অংশ) ---\nPu"). Root
  cause found in `MainActivity.generateReport`: the finished
  report string was hard-capped — `reportText =
  sb.toString().take(20000)` — and by the time the builder
  reached the PushTrace section the text was already ~20,000
  chars, so everything from "Pu…" on (PushTrace details,
  MqttTrace, tombstone, death logs, trace tail) was silently
  cut. NOT a capped file read: the trace is read in full and
  every section IS assembled into the StringBuilder; only the
  final hand-off to the dialog truncated it. Changes (report
  builder only, no behaviour changes anywhere else): (a) the
  20,000-char cap is **removed** — the dialog now receives the
  complete report; (b) every generated report is also written
  in full to **`smart_report.txt`** in the app's external
  files dir (`/storage/emulated/0/Android/data/com.example.
  cloner/files/`, the path the report header already prints),
  and when that write succeeds the dialog text gets one
  Bengali note line at the top saying so — the file is the
  reliable way to share a complete report; (c) the PushTrace
  section (incl. the MqttTrace block) moved to **right after
  the per-clone summary (সারাংশ)**, before the crash/death
  sections, and a dedicated **MainStall / MainStallStack**
  section (totals + last 10 each) now sits just before it —
  previously MainStall lines only surfaced inside the grouped
  diagnosis section. All other sections and their relative
  order are unchanged. **First evidence to check:** a
  v1.0.153 report (or its smart_report.txt) that runs to the
  true end ("--- ট্রেস (শেষাংশ) ---" last), with the early
  PushTrace/MqttTrace and MainStallStack sections present —
  that report finally carries the v1.0.152 evidence §7 items
  5 and 6 are waiting on.
- **v1.0.154** — **ANR fix (root-caused) + broadcast-wake failure
  capture** (device evidence: the v1.0.153 smart report,
  2026-11-23 20:47 — the first complete report since the
  take(20000) fix). What that report proved: (A) **ANR root
  cause, stack-proven.** MainStallStack under the ~6 s stalls
  (6,003–6,009 ms at the usual ~10-min cadence, plus 6,546 ms
  in :p3): `FutureTask.awaitDone → FutureTask.get →
  ContentProviderCompat.call → ProviderCall.callSafely →
  BlackBoxCore.getServiceInternal (BlackBoxCore.java:393) →
  BlackBoxCore.getService → BlackManager.getService →
  BActivityManager.onServiceUnbind (BActivityManager.java:270)
  → AppServiceDispatcher.onUnbind`. On a guest service unbind,
  the main thread made a SYNCHRONOUS provider call to :black
  and parked on FutureTask.get until timeout whenever :black
  was slow/dead/restarting. (B) **Broadcast-wake INIT_FAILURE
  deaths are broader than the v1.0.152 guard:** 20:25:48
  :black via ProxyBroadcastReceiver (SCREEN_OFF), 20:25:56
  :p0 via guest receiver X.1Dt (SCREEN_OFF), 20:26:05 :p1 via
  com.google.android.gms.scheduler.DeviceStateReceiver
  (SCREEN_OFF), 20:25:28 :p2 via X.0Agj (SCREEN_OFF),
  20:36:34 :p0 via com.google.android.gms.gcm.
  DozeChangeReceiver (LIGHT_DEVICE_IDLE_MODE_CHANGED) — all
  "user request after error". The .152 Throwable catches
  cover ClonerApp attachBaseContext/onCreate and
  BlackBoxCore.doCreate — and ClonerApp IS the Application
  class for every host process (main, :black and the :p0…:pN
  stubs all run it), so Application-stage init was already
  guarded; the fatal stage sits AFTER that: in receiver
  dispatch (ProxyBroadcastReceiver.onReceive's stub path
  caught only RemoteException, and ProxyBroadcastRecord.
  create was unguarded) or in guest bind (BActivityThread.
  bindApplication's call sites were unguarded). (C) **MQTT:**
  MqttTrace shows katana + orca MqttServiceV2 create/
  startCommand firing in bursts (19:24–19:28; PushSvc=48
  cumulative), but PushRx/PushBcast still 0 and NotifyPost
  still 0 (owner confirms: no clone notifications) — the
  services start, but the host processes keep dying per (B),
  so no connection survives. No MQTT code changes this
  build; (B) is the lever. Changes: (1) **ANR fix** — new
  `BlackBoxCore.getServiceCachedOnly(name)` (service-map hit
  + isBinderAlive only; no provider call, no wait) and
  `BlackManager.getServiceCachedOnly()` (own live cache
  first, then the core cache; builds the AIDL interface from
  the cached binder). `BActivityManager.onServiceUnbind`
  (client-side fake.frameworks — NOT the server-side
  BActivityManagerService) now uses the cached-only lookup
  and traces `UnbindSvc: cached=true/false`. Null was
  already tolerated on this exact path (onServiceUnbind
  returned null and AppServiceDispatcher.onUnbind returned
  false early — the same end state the old code reached
  after its ~6 s block when :black was dead), and when the
  binder IS cached (the common case) the remote unbind
  proceeds exactly as before. `getService()` semantics for
  all other callers are UNCHANGED. No BActivityManagerService
  changes anywhere. (2) **Wake-death capture + one safe
  swallow** — `ProxyBroadcastReceiver.onReceive`'s whole
  body now sits inside a Throwable guard: any throwable is
  written to the init trace as `BlackInitFail: receiver
  wake action=<action> -> <class>: <message>` and SWALLOWED
  (a broadcast receiver must never crash its host process;
  dropping one wake broadcast is recoverable — the next
  broadcast or launch re-triggers delivery — and a taken
  PendingResult is finished in the catch so the broadcast
  cannot time out either). `BActivityThread.bindApplication`
  (both the handler-posted and the direct call site) now
  traces `BlackInitFail: guest bind <pkg> -> <class>:
  <message>` and RETHROWS — swallowing there is NOT safe:
  handleBindApplication sets mBoundApplication mid-way
  (isInit() flips true), so a half-bound process kept alive
  would be poisoned; the failure stage can be read off the
  existing start / got packageInfo / done markers beside
  the BlackInitFail line. (3) Report: `UnbindSvc` and
  `BlackInitFail` added to the diagnosis + rare keyword
  lists in MainActivity.kt. **First evidence to check in
  the next report:** UnbindSvc lines (cached=true expected
  in normal use; cached=false lines are the former ANR
  moments, now free), the MainStall/MainStallStack totals
  (the ~6 s / ~10-min cadence should be gone or sharply
  reduced — any remaining stall's stack names the next
  path), BlackInitFail lines (receiver-wake lines name the
  exact throwable that used to kill :black; guest-bind
  lines name the bind failure), and the death records
  (INIT_FAILURE on SCREEN_ON/OFF wakes should drop if the
  receiver guard is the operative fix).
- **v1.0.155** — **Guest stall capture + launch timing
  (tracing only — NO ANR cure claimed)** (device evidence:
  the v1.0.154 smart report, 2026-11-24 01:38, plus the
  owner's verdict 01:45–01:51). What that round proved:
  (A) The v1.0.154 unbind fix worked exactly as designed —
  `UnbindSvc: cached=true` ×14, zero `cached=false`, and
  the old ~6 s unbind stack is GONE from MainStallStack.
  (B) But the owner still got "CloneMe isn't responding"
  MANY times on .154, returning after Wait — **his verdict
  outranks the trace** (§5 rule), so the ANR is NOT cured;
  the remaining stalls live somewhere the old watchdog
  could not see. The whole .154 window produced ONE
  captured stall: a guest process (:p3) blocked 4,938 ms
  in `ZipFile.<init>`/initCEN — just over the 4 s
  threshold. (C) The owner's refined symptom: after
  tapping a shared-post link in the Messenger clone, the
  Facebook clone opened and then HEAVY actions stalled —
  feed/photo posts scrolled fine, but tapping Reels
  videos did nothing and other heavy actions failed to
  respond (partial responsiveness). The trace shows a
  4-activity deep-link launch burst inside katana at
  01:37:08–09 (IntentUriHandler →
  StoryDeepLinkLoadingActivity →
  NotificationsLandToFeedDeepLinkLoadingActivity ×2 →
  TopOfFeedHighlightLaunchActivity ×2). Prime suspect
  now: guest-process main-thread stalls of ~2–4 s on
  heavy launches — under the old 4 s capture threshold,
  and invisible after the single first sample. Changes
  (tracing only): (1) **Watchdog** (ClonerApp, runs in
  every host process): in guest stub processes (:pN) the
  stall threshold drops to 2 s (ticker 500 ms, watchdog
  1 s; host main/:black unchanged at 4 s/2 s/3 s), each
  stall episode now records up to SIX stack samples
  (first = the `MainStall:` line, repeats =
  `MainStallStack: == sample N ==` headers), and every
  sample is tagged `fg=<pkg>/<class>` (last resumed
  activity in that process) or `launching=<class>` (a
  launch is pending) from new BActivityThread statics.
  The 8 s ANR crash-file logic is unchanged. (2)
  **Launch timing**: `HCallbackProxy.handleLaunchActivity`
  records the launch start
  (`BActivityThread.noteLaunchStart155`);
  `AppInstrumentation.callActivityOnResume` computes
  start→resume elapsed and writes `LaunchTime: pkg=…
  activity=… elapsed=…ms`, plus `SlowLaunch:` when
  elapsed > 2,500 ms. The report gains a dedicated
  "LaunchTime / SlowLaunch" section right after MainStall
  (totals + last 10 each), both keywords join the
  diagnosis/rare lists, the MainStallStack print window
  widens to the last 30 lines so repeat samples survive,
  and everything flows into smart_report.txt as before.
  (3) The launch path was re-read for another .154-class
  block (a synchronous binder/provider wait on a main
  thread): the only synchronous wait there is
  `bindApplication` itself — the framework-mandated bind
  the launch cannot proceed without, NOT a tolerated-null
  path like onServiceUnbind — so no fix was attempted;
  tracing only, per the one-hypothesis rule. No
  BActivityManagerService changes. **First evidence to
  check in the next report:** guest (:pN) MainStall
  episodes with repeat samples + fg tags (do the stacks
  sit in launch/video paths?), SlowLaunch lines naming
  the Reels/video activities and their elapsed times,
  and whether the owner's popup count changes at all —
  his count is the verdict, not the trace totals.
- **v1.0.156** — **Startup-ANR chain + fresh-clone
  broadcast crash + guest unbind stall (three fixes)**
  (device evidence: the second v1.0.154 report,
  2026-11-24 13:12 — a REAL captured ANR with full
  stacks — plus the v1.0.155 report, 2026-11-24
  13:34:53, and the owner's answers 13:35–13:37).
  (1) **Fresh-clone broadcast crash** (the owner's
  "second Facebook clone opens then closes
  immediately"): katana user-1 launched to its login
  screen twice, fast (LaunchTime 1,624 ms / 836 ms,
  SlowLaunch 0), then died at 13:34:50 — NPE reading
  `PackageItemInfo.packageName` on a null object inside
  `BActivityManagerService.sendBroadcast`, rethrown
  through the Parcel into the guest's
  `firebase-iid-executor` thread via
  `BActivityManager.sendBroadcast` ←
  `IActivityManagerProxy$BroadcastIntent.hook`;
  uncaught there, the whole guest process died. The
  IID broadcast path fires on a FRESH clone's first
  registration, which is why the long-registered
  user-0 katana never hits it. Fix is CLIENT-side only
  (BActivityManagerService stays untouched — §8 rule):
  `BActivityManager.sendBroadcast` now also catches
  RuntimeException (the AIDL-rethrown server exception
  is NOT a RemoteException, so the old catch missed
  it), traces `BcastGuard: svc …` and returns null —
  the pre-existing service-null flow; the
  BroadcastIntent hook additionally wraps the call in
  a Throwable guard tracing `BcastGuard: hook …`.
  Broadcasts are fire-and-forget, so a swallowed
  failure is benign. (2) **Startup ANR chain**
  (captured ANR 2026-11-24 04:46:08 on .154):
  (a) host main thread blocked 6,003 ms in
  `ClonerApp.onCreate → BlackBoxCore.doCreate →
  ensureBlackProcessInitialized →
  isBlackProcessRunning → ProviderCall →
  FutureTask.get`. `ensureBlackProcessInitialized`
  (sole caller: doCreate) no longer waits on the main
  thread: a new `isBlackProcessRunningCached()`
  answers from memory only (a volatile seen-running
  flag, set by isBlackProcessRunning on success, or
  any live cached service binder); on a cold start it
  calls startBlackProcess() and runs the SAME bounded
  verification (≤5 checks, 500 ms apart) on a daemon
  background thread, tracing
  `BlackInitAsync: running=…`. Init semantics are
  preserved because the lazy path (getServiceInternal
  / areServicesAvailable) still does its own bounded
  provider fetch at first real use — only the startup
  wait moved off the main thread. (b) :black main
  thread blocked 6,006 ms in `Settings.scanPackage →
  updatePackageLP → FileUtils.toByteArray →
  Linux.readBytes`: the stream reader used a
  **100-byte buffer**, so reading each multi-MB
  package-conf parcel took tens of thousands of
  native reads. The buffer is now 8,192 bytes —
  identical bytes out, ~80× fewer reads. The scan
  itself stays synchronous ON PURPOSE:
  `BlackBoxSystem.startup()` consumes `mPackages`
  immediately after systemReady() (the pre-install
  check), so deferring the scan would race a real
  consumer. (3) **Guest unbind stall** (:p3, 4,282 ms,
  11:45:18 on .154): the guest-side
  `IActivityManagerProxy$UnbindService.hook →
  BActivityManager.unbindService` made a synchronous
  binder call into :black on the guest main thread.
  unbindService is void and result-free, so
  `BActivityManager.unbindService` now dispatches the
  remote call to a background executor (trace
  `UnbindAsync: queued`); the v1.0.154
  server-callback cached fix is untouched. **First
  evidence to check in the next report:** BcastGuard
  lines + whether a fresh clone survives its first
  open; BlackInitAsync lines and whether the ~6 s
  startup MainStall entries stop; UnbindAsync lines
  vs. any remaining :pN unbind stacks. The owner's
  verdict governs, as always.
- **v1.0.157** — **Startup receiver-registration deferred
  (the :black cold-wake / ANR-loop fix)** (device evidence:
  the v1.0.156 smart report, 2026-11-25 10:31, plus the
  owner's verdict 10:32 — **the popup is NOT fixed on
  .156**: "CloneMe isn't responding" keeps returning even
  after he closes it). What that report proved: (A) The
  .156 fixes are all live (BlackInitAsync running=true,
  UnbindSvc cached=true ×12, 8 KB scan buffer) and there
  is NO new crash file — the only crash is the old
  .155-era katana IID NPE (24 Nov 13:37), so the fresh-
  clone broadcast crash did not recur. (B) But :black
  still died with **INIT_FAILURE on SCREEN_OFF
  (09:48:54) and SCREEN_ON (10:04:05) broadcast wakes**
  — "user request after error: Broadcast of Intent …
  cmp=…ProxyBroadcastReceiver" — amid repeated SIGNALED
  deaths of main+:black pairs (09:50 / 10:08 / 10:18 /
  10:29): the restart loop behind the returning popup.
  (C) MainStall 09:09–09:14: main thread blocked
  2,005–6,011 ms across main, :p0–:p6 and :black; the
  :black stack is the smoking gun —
  `SystemCallProvider.onCreate → BlackBoxSystem.startup
  → BActivityManagerService.systemReady →
  BroadcastManager.startup (line 77) → registerPackage
  (line 89) → ContextImpl.registerReceiver →
  registerReceiverWithFeature` binder wait, 6,011 ms.
  Root cause: `BActivityManagerService.systemReady()`
  does exactly one thing — `BroadcastManager.startup()`
  — and that method synchronously registered a
  ProxyBroadcastReceiver with the real AMS for EVERY
  intent filter of EVERY guest manifest receiver, on
  :black's main thread, inside process initialization
  (SystemCallProvider.onCreate). A broadcast-wake cold
  start therefore had to finish that whole binder loop
  (plus the PMS package scan) before init could
  complete; under memory pressure it blew the init
  window and AMS killed :black with INIT_FAILURE, and
  every death re-triggered the same slow startup across
  the stub pool — the loop the owner experiences as the
  endlessly returning popup. The screen wakes themselves
  are legitimate (guest manifest receivers — e.g. GMS —
  declare SCREEN_ON/OFF; the v1.0.151 fan-out delivers
  them to running guests), so the registrations are
  KEPT; only their timing moves. **Change (one file,
  `core/system/am/BroadcastManager.java`; NO
  BActivityManagerService changes):** `startup()` now
  snapshots the package list (already a copy) and runs
  the registerPackage loop on a daemon background
  thread ("BcastReg"), tracing `BcastReg: deferred done
  packages=N elapsed=Mms` at completion; `startup()`
  itself returns immediately, so :black's init no longer
  waits on the AMS registration loop. A duplicate guard
  (`mRegisteredPackages`, held under the existing
  mReceivers lock, maintained by onPackageInstalled /
  onPackageUninstalled) keeps the deferred sweep and
  the install path from ever registering a package
  twice; the sweep skips packages uninstalled after the
  snapshot, and one package's failure no longer aborts
  the rest (the old synchronous throw would have broken
  all of BlackBoxSystem.startup). Behaviour is
  equivalent in steady state: every receiver still ends
  up registered, just moments after startup instead of
  during it. Deliberately NOT changed: the PMS package
  scan stays synchronous (BlackBoxSystem.startup's
  pre-install check consumes it — see the v1.0.156
  note), and no screen-broadcast registration is
  dropped. Companion change: `BcastReg` added to the
  smart report's diagnosis/rare keyword lists
  (MainActivity.kt). **First evidence to check in the
  next report:** a `BcastReg: deferred done` line per
  :black start (registration completed, short elapsed),
  NO new ~6 s :black MainStall with the BroadcastManager
  stack, INIT_FAILURE deaths on SCREEN_ON/OFF wakes
  gone or sharply reduced, and — the verdict that
  counts — the owner's popup count.
- **v1.0.158** — **Guest-process wake budgets cut
  (popup fix round 2: the :pN cold-start init window)**
  (device evidence: the v1.0.157 smart report,
  2026-11-25 17:31, session 17:03–17:31, plus the
  owner's verdict 17:37 — **the popup STILL came on
  .157**). What .157 proved: the BroadcastManager
  stall is gone (no registerReceiver stack), :black
  now SURVIVES SCREEN_OFF (17:31:25) and SCREEN_ON
  (17:31:40) wakes (BlackWake lines, no :black death),
  no Java crashes, katana launches in 80–152 ms. What
  remains: **:p0 died INIT_FAILURE at 17:31:38 on the
  SCREEN_OFF wake** ("user request after error:
  Broadcast of Intent { act=SCREEN_OFF …
  cmp=com.example.cloner/X.0Agj }", rss ~1,041,096
  kB), amid LOW_MEMORY kills of :p3/:p5 in the same
  minutes — and the only two MainStalls (~2 s, both in
  :p2) name the guest startup path itself: (a)
  `ClonerApp.attachBaseContext → BlackBoxCore.
  doAttachBaseContext (1067) → HookManager.init (228)
  → injectAll (257) → ClassInvocationStub.injectHook
  (58) → initAnnotation (71) → Class.getAnnotation →
  AnnotationMember.<init>`; (b) `ClonerApp.onCreate →
  BlackBoxCore.doCreate (1089) →
  ensureProperInitialization (1955) →
  ServiceManager.initBlackManager (71) →
  BlackBoxCore.areServicesAvailable (304) →
  CountDownLatch.await` — the main thread PARKED.
  Root cause: a guest stub process cold-started by
  AMS (here, for a broadcast delivery) must finish
  the FULL client init on its main thread before it
  can answer: two native waits with 8 s caps in
  setEssentialProperties, the ~90-stub hook injection
  (in this fork `isBlackProcess()` means BAppClient —
  BlackBoxCore:1367 — so guests take the full list),
  NativeCore.init waited up to 8 s in
  ensureProperInitialization, and the 8-service fetch
  parking the main thread up to 6 s on the latch. The
  caps alone sum to ~30 s; under memory pressure the
  real cost blows the init window, AMS kills the
  process (INIT_FAILURE), and a main thread parked
  for seconds during a broadcast-triggered start is
  what raises the package's "isn't responding"
  dialog. The virtual broadcast path itself never
  cold-starts a guest (BActivityManagerService.
  scheduleBroadcastReceiver only delivers to
  processes with a live bActivityThread), so nothing
  engine-side needs a guest's full init before it can
  *start* — and both waits already degrade by design
  (latch timeout → proceed, missing binders lazy-load
  later via getServiceInternal; native timeout →
  "skipped/timed out, continuing", the native work
  keeps running on its daemon thread). **Changes
  (NO BActivityManagerService changes; the .157
  BroadcastManager fix untouched):** (1)
  `BlackBoxCore.areServicesAvailable()` — for guest
  (BAppClient) processes the service-latch budget is
  1500 ms instead of 6000 ms (Main/Server unchanged);
  a `SvcWait:` trace records proc type, budget,
  elapsed, done, and cached count (n/8). (2)
  `BlackBoxCore.ensureProperInitialization()` — for
  guest processes the NativeCore.init wait is
  3000 ms instead of 8000 ms (others unchanged). (3)
  `HookManager.injectAll()` — timing trace only
  (`HookInit: stubs=N elapsed=Mms`); injection
  semantics deliberately NOT changed this round (no
  compiler to verify a restructure, and every guest
  entry point depends on the hooks being complete) —
  the trace exists so the next report shows whether
  injection is now the dominant remaining cost. (4)
  `SvcWait` + `HookInit` added to the smart report's
  diagnosis/rare keyword lists (MainActivity.kt).
  When :black is healthy the 8 parallel service calls
  return in well under 1.5 s, so normal launches are
  unchanged; the budgets only bite when :black is
  cold/slow — exactly the wake-under-pressure case
  that was dying. **First evidence to check in the
  next report:** SvcWait lines for client processes
  (budget=1500ms; done=true with a healthy :black;
  done=false + low cached count = the budget fired
  and lazy-load took over), HookInit elapsed for :pN
  processes, NO new :pN INIT_FAILURE on SCREEN_ON/OFF
  wakes, and — the verdict that counts — the owner's
  popup count. **Honest limits:** .158 does not
  reduce hook-injection cost, does not touch the
  attach-path native waits in setEssentialProperties
  (8 s caps ×2), and cannot fix LOW_MEMORY reaping
  itself; if the popup persists and HookInit shows
  injection dominating, that is the .159 target. Also
  unidentified: the exit record's component
  `com.example.cloner/X.0Agj` is an R8-obfuscated
  name and no mapping file ships in the repo, so the
  exact AMS-side component that started :p0 cannot be
  named from source — the fix does not depend on it,
  since EVERY guest cold start pays the same init
  path.
- **v1.0.159** — **Notifications: connection-level
  tracing (NO behaviour change — an investigation
  build, deliberately)** (owner's order 2026-11-25
  18:31: "নোটিফিকেশন ঠিক কর", right after the
  v1.0.158 delivery; the .158 popup verdict is still
  his to give). The push chain was re-traced in code
  this round; what is now PROVEN vs still unknown:
  (a) **How a guest perceives GMS:**
  `IPackageManagerProxy.GetPackageInfo` answers for
  com.google.android.gms from the VIRTUAL PM only
  (GMS is not in AppSystemEnv's open-package list, so
  there is no real-PM fallthrough; not cloned →
  null). The `PMCheck` trace only prints when the
  target is virtually installed (tracePmCheck), and
  the .157 report HAS PMCheck lines for
  target=com.google.android.gms found=true — so
  **GMS is installed as a clone in katana's user
  slot**, with its real versionCode: every
  GMS-availability check inside katana passes
  against the GUEST GMS. Katana therefore registers
  for FCM and has no reason to take a no-GMS
  fallback. (b) **Where registration traffic goes:**
  Firebase's registration leaves the app via
  bindService to a com.google.android.gms component,
  a c2dm REGISTER broadcast, or startService.
  bindService lands in
  `IActivityManagerProxy.BindServiceCommon`:
  virtual resolution is plain manifest resolution
  (`BPackageManagerService.resolveService` — no
  permission checks anywhere in the service path);
  resolved → virtual bind into the stub process
  hosting guest GMS; unresolved-but-virtual →
  **silently returns 0** (the caller sees a plain
  bind failure and Firebase retries with backoff
  forever). Until this build NONE of those outcomes
  was traced for GMS targets. The c2dm broadcast
  net (PushBcast) covers only the three c2dm
  actions, yet the v1.0.156 crash proves katana's
  firebase-iid thread DOES send a broadcast on
  first registration — if that broadcast uses a
  cloud-messaging action, the old net misses it
  and PushBcast=0 overstates "nothing attempted".
  (c) **Provider entanglement:** the
  GetContentProvider hook forwards every authority
  containing com.google.android.gms /
  com.google.android.gsf to the REAL GMS/GSF
  providers (host package as caller on Q+) — so
  the guest GMS reads the REAL GMS's provider
  state (gservices etc.); whether its own
  checkin/MCS can authenticate independently of
  the real GMS's identity is NOT provable from
  static code. (d) **MQTT:** the dispatcher
  already traces create/startCommand/destroy for
  MqttServiceV2, but katana's BINDS to its own
  MQTT service were invisible — the ~5 s-apart
  startService/startCommand pairs in the .157
  report cannot be separated into "cold-process
  start latency" vs "bind failing and retrying"
  without them. (e) The guest GMS clone exists
  and its manifest receivers wake stub processes
  (v1.0.154 report: gms.scheduler.DeviceState
  Receiver, gms.gcm.DozeChangeReceiver), but
  whether its checkin/GCM services ever START is
  unobserved — GMS service starts were not
  traced. **Changes (one engine file,
  `fake/service/IActivityManagerProxy.java`, plus
  report plumbing in MainActivity.kt; NO
  BActivityManagerService changes; the .157/.158
  fixes untouched):** (1) `GmsBind:` —
  BindServiceCommon now traces every bind whose
  target package is com.google.android.gms/gsf,
  at every return point: from / target / action /
  component / resolved / outcome (virtual =
  reached the guest GMS through the virtual AMS;
  failed0 = caller silently got bind-failure 0;
  real = fell through to the real AMS under the
  host identity). (2) The same return points trace
  MQTT-class binds as `MqttTrace: bindService
  from=… class=… outcome=…`. (3) `GmsSvc:` — the
  StartService hook traces every startService
  whose target is a Google package (gms/gsf/
  vending), from any caller including guest GMS
  itself, with resolved=. (4) `FcmReg:` — the
  BroadcastIntent hook additionally traces
  broadcasts targeted at com.google.android.gms
  or carrying cloudmessaging/firebase actions
  (c2dm actions excluded — they stay in
  PushBcast). (5) Report: GmsBind/GmsSvc/FcmReg
  added to both keyword lists and as totals +
  last-10 blocks in the PushTrace section.
  **Why no fix in this build:** every candidate
  was weighed and none is provable — lying in the
  PM ("GMS not installed" for katana) to force an
  MQTT fallback is speculative (current FB builds'
  fallback behaviour is not in our code) and would
  break katana's other GMS consumers; a
  keep-alive for the MQTT process has no
  engine-side kill to defend against (its deaths
  are LMK + the wake failures .157/.158 attack);
  c2dm routing has nothing arriving to route
  (the .151 fan-out stands). Shipping a guess
  here risks the working FB/Messenger clones.
  **First evidence to check in the next report:**
  GmsBind lines for katana (present+virtual =
  registration reaches guest GMS → the guest
  GMS's liveness is the problem; present+failed0
  = the bind itself is the break, with the exact
  component named; absent = katana never even
  binds → read with FcmReg); FcmReg lines (the
  firebase-iid broadcast's real action); GmsSvc
  lines with from=com.google.android.gms (guest
  GMS starting its own services — pair with the
  existing "handleBindApplication start/done:
  com.google.android.gms" markers); MqttTrace
  bindService outcomes for MqttServiceV2; and
  NotifyPost, still the bottom line.
- **v1.0.160** — **Popup fix round 3: the package-scan path**
  (device evidence: the .159 smart_report.txt of 2026-11-26
  16:21, pasted in full by the owner; owner ordered this
  build directly: "তাড়াতাড়ি ঠিক করে দাও"). What that report
  proved: (A) the notification traces are STILL empty
  (GmsBind/FcmReg/GmsSvc/MqttTrace all 0) because the report
  contains NO clone activity at all — it even prints "কোনো
  ক্লোন নেই" — so the .159 evidence is still outstanding;
  do not treat .160 as a notifications build. (B) The popup
  path is now stack-proven end to end: 11 MainStalls of
  4.6–6.5 s across the day in main and :black, and BOTH
  stacks name the package-scan path —
  BPackageManagerService.mPackageChangedHandler.onReceive
  (PACKAGE_ADDED/REMOVED, delivered on the main thread) →
  Settings.scanPackage → updatePackageLP, blocking once in
  FileUtils.toByteArray (whole conf read) and once in
  BPackageSettings.save → BPackage.writeToParcel (whole
  package parcel). Every host app install/update fires that
  broadcast, so the freeze recurs all day; :black also died
  INIT_FAILURE on 9 SCREEN_ON/OFF wakes the same day.
  Changes (BPackageManagerService + Settings ONLY —
  BActivityManagerService untouched, per the standing rule):
  (1) the receiver no longer scans inline: schedulePackageScan()
  runs scanPackage() on a dedicated daemon "PkgScan"
  single-thread executor, coalescing bursts into at most one
  extra pass, with a `PkgScan: off-main done elapsed=` trace
  (keyword added to the smart report's diag lists in
  MainActivity.kt); (2) Settings.updatePackageLP no longer
  calls save() on every load — the conf was just read from
  disk unchanged and save() parcels the whole package — it
  now saves ONLY when the system-app reinstall branch
  actually replaced the pkg (pkgChanged). systemReady()'s
  own scan stays synchronous (startup ordering) but is now
  read-only and much cheaper. **First evidence to check:**
  PkgScan lines present, NO new MainStall stacks through
  onReceive/scanPackage/save, :black INIT_FAILURE wake
  deaths gone or sharply reduced, and — decisive as always —
  the owner's popup count.
- **v1.0.161** — **Popup fix round 4: :black init no longer
  runs the package scan** (device evidence: the .160
  smart_report.txt of 2026-11-26 20:10 + the owner's verdict
  the same evening — **the popup STILL comes on .160**; the
  owner ordered this build directly). What the .160 report
  proved: (A) all 8 clones exist (katana ×2, orca, WhatsApp,
  Chrome, Telegram, aura ×2) — the .159 report #2 "কোনো
  ক্লোন নেই" line was a misread; (B) NO new MainStall after
  the 17:13 install — the 11 listed stalls are all .159-era
  (03:08–12:57), so the .160 scan-off-main fix holds in the
  trace; (C) BUT :black still died INIT_FAILURE on screen
  wakes on .160 (19:32 SCREEN_OFF, 19:35 SCREEN_ON, 19:38
  SCREEN_ON, 20:10 SCREEN_OFF, plus main-process SIGNALED
  deaths 19:37 / 20:08) — the wake-death/restart churn is
  the remaining popup suspect; (D) no clone was opened after
  the install, so the PushTrace/GmsBind evidence is STILL
  empty — notifications remain unanswered, and no PkgScan
  line appeared (the PACKAGE_ADDED receiver never fired in
  the window). Root cause chased in code: :black binding
  runs SystemCallProvider.onCreate →
  BlackBoxSystem.startup() → every service's systemReady()
  synchronously on the main thread, and
  BPackageManagerService.systemReady() still ran the FULL
  package scan + component-resolver rebuild inline (the
  .160 entry above kept it synchronous "for startup
  ordering") — so on wakes the process could not finish
  binding inside the window. Changes
  (BActivityManagerService untouched, per the standing
  rule): (1) BPackageManagerService.systemReady() now
  starts a daemon "PmReady" thread that runs the exact
  same scan + resolver rebuild, then counts down a ready
  latch and traces `PmReady: deferred done packages=N
  elapsed=Xms` (keyword added to the smart report's diag
  lists); a new public awaitReady(timeoutMs) exposes the
  latch. (2) BroadcastManager.startup()'s deferred BcastReg
  thread now awaits PM ready (20 s) BEFORE snapshotting
  the package list — otherwise it would snapshot an empty
  list and register no guest receivers. (3) BlackBoxSystem
  .startup()'s pre-install pass (which reads isInstalled)
  now runs on a "PreInstall" daemon thread that awaits
  the same latch, instead of blocking onCreate. **First
  evidence to check:** PmReady lines present; BcastReg
  still completes with packages=15; :black INIT_FAILURE
  wake deaths gone or sharply reduced across a full
  evening of screen on/off; and — decisive as always —
  the owner's popup count on .161.
- **v1.0.162** — **Tracing only: :black startup stages +
  the notification chain's last hops (NO behaviour
  change)** (device evidence: the .161 smart report,
  2026-11-27 09:18 — the first report with clones
  actually opened — plus the owner's verdict the same
  morning: **the popup STILL comes on .161, exactly as
  before, and notifications still never arrive**).
  What the .161 report proved: (A) MainStall = 0 lines
  in the window and katana launches fast (142–401 ms),
  yet **:black STILL died INIT_FAILURE on SCREEN_OFF
  (09:16:11) and SCREEN_ON (09:18:24)**, with guest
  :p0/:p1/:p2 INIT_FAILURE on the same SCREEN_OFF —
  the .161 PmReady deferral did NOT cure the
  wake-death, and no trace says WHICH init stage the
  process died in. (B) The notification chain finally
  has data: GmsBind outcome=virtual (katana's c2dm
  REGISTER binds reach the GUEST GMS clone), guest
  GMS alive (GmsSvc lines), MqttServiceV2 starts
  repeatedly, 27 NotifyChannels created — but FcmReg
  0, PushRx 0, and **NotifyPost still 0**: no
  registration result and no message ever reaches a
  guest, and no notification is ever posted. (C)
  WhatsApp again: bind completes, activity never
  starts. Changes (tracing only; BActivityManager
  Service untouched; all .161 fixes untouched):
  (1) **`BlackStage:`** — stage tracing of the whole
  :black init path through the existing traceInit
  file (one flushed line per stage): SystemCall
  Provider.onCreate enter/exit; BlackBoxSystem
  .startup() begin, env load, services collected,
  and a begin/done pair with elapsed around EVERY
  service's systemReady(); inside the deferred
  threads — PmReady thread begin / scan done /
  resolver done (in BPackageManagerService
  .systemReady), BcastReg begin + pmReady waited
  result (BroadcastManager.startup), PreInstall
  begin (with the await outcome) / done. A mid-init
  death leaves the last completed stage on record:
  the stage with a begin but no done is the death
  stage. The report gains a dedicated BlackStage
  section (total + last 40) and the keyword joins
  both diag lists. (2) **`FcmReg: delivered`** —
  BActivityThread.scheduleReceiver (the guest-side
  final hop, where a broadcast is actually handed
  to a guest receiver) now traces delivery attempts
  of c2dm REGISTRATION and RECEIVE intents: to=
  guest pkg, user, receiver class, action. This
  hop was previously invisible: PushRx covers raw
  arrival at :black's proxy receivers, PushBcast /
  the .159 FcmReg cover guests SENDING broadcasts —
  neither proves delivery INTO a guest. (3)
  **`MqttTrace: startService FAILED`** — the
  StartService hook now captures the virtual start
  result for MQTT classes; a null result (virtual
  AMS start failed after retries, e.g. :black dead
  or slow) writes a FAILED line. Successful starts
  add no line (PushSvc already logs them with
  resolved=). MQTT bind outcomes were already
  traced in .159 (virtual/failed0/real). NOT
  changed, deliberately: the NotifyPost hook
  already exists (v1.0.150, at INotificationManager
  Proxy's enqueue hook — pkg/user/id/tag; it has
  simply never fired for katana), and PushRx
  already covers raw RECEIVE/REGISTRATION arrivals,
  so neither was duplicated. **First evidence to
  check in the next report:** the BlackStage
  section read against the death records — which
  stage lacks its done line at a wake death;
  FcmReg delivered lines (any = the registration
  result/message reaches a guest and the break is
  inside the receiver; none = the break is
  upstream, in the guest GMS's dispatch); MqttTrace
  FAILED lines; NotifyPost, still the bottom line;
  and — decisive as always — the owner's popup
  count on .162.
- **v1.0.163** — **Popup fix round 5: the guest
  pin-shortcut wait** (device evidence: the .162
  smart report, 2026-11-27 10:46, plus the owner's
  verdict the same morning — **the popup STILL
  comes repeatedly on .162**, "not responding —
  Close or Wait"; the owner ordered the popup
  fixed, scope = popup only). What the .162 report
  added: BlackStage shows two CLEAN :black startups
  (done 1559 ms / 1770 ms, every systemReady stage
  1–8 ms) — no init stage hangs in that window —
  and **NotifyPost fired for the first time ever**
  (10:39:57, katana user 0; whether it reached the
  shade is the owner's call, still open). The popup
  evidence: a REAL ANR captured 10:39:58 in :p1,
  MainStall 7 (2–3 s blocks), and MainStallStack
  naming the blocker — katana's main thread parked
  4011–7014 ms in `ShortcutManager.requestPin
  Shortcut (ShortcutManager.java:604) →
  getFutureOrThrow (799) → CompletableFuture.get()
  → LockSupport.park`, triggered by a tap
  (X.0JOe.onClick). Root cause, code-proven at both
  ends: on Android 13/14 the framework's
  requestPinShortcut does not finish on the AIDL
  boolean — it parks on a CompletableFuture that
  only the service's `IShortcutCallback.onResult`
  completes. A guest's call is intercepted by
  `IShortcutManagerProxy.RequestPinShortcut`, whose
  hook swallowed the request and returned true
  WITHOUT ever invoking that callback (there is no
  server-side shortcut service in :black — this
  proxy is the whole guest shortcut plumbing), so
  nobody ever completed the future and the guest
  main thread parked indefinitely → the ANR dialog.
  Change (ONE engine file,
  `fake/service/IShortcutManagerProxy.java`;
  BActivityManagerService untouched; all .161/.162
  fixes and tracing untouched): the hook now finds
  the IShortcutCallback argument by type name and
  invokes `onResult(false)` immediately, on the
  calling thread, before the framework reaches
  future.get() — pinning is genuinely not performed
  in the virtual environment, so the request fails
  fast instead of hanging. A `PinShortcut:` trace
  (pkg / callback found / completed) proves the
  path on device; the keyword joins the smart
  report's diag/rare lists (MainActivity.kt). NOT
  touched, deliberately: CloneMe's OWN per-clone
  home-screen shortcuts — `MainActivity.pinClone
  Shortcut` runs in the host main process, which
  never installs these guest proxies (HookManager
  injects only into guest/server processes), and
  calls the real ShortcutService; that path is
  unchanged. **First evidence to check:**
  PinShortcut lines with completed=true in the
  next report, no new requestPinShortcut
  MainStallStack episodes, no :p1 ANR of that
  signature, and — decisive as always — the
  owner's popup count on .163. Honest limit: this
  kills the pin-shortcut park only; the 2–3 s
  katana camera/tab stalls in the same report and
  the :black wake deaths are separate items — if
  the popup persists, the next report's stacks
  name the next path.
- **v1.0.164** — **Popup fix round 6: the guest
  stopServiceToken wait** (device evidence: the .163
  smart report, 2026-11-27 11:34, plus the owner's
  verdict the same morning — **the popup STILL comes
  on .163**; the owner ordered this build). What the
  .163 report proved: (A) the .163 pin-shortcut fix
  works — the requestPinShortcut stack is GONE from
  the .163-era MainStall samples and there is NO new
  crash file (the only crash is the old .162 ANR,
  10:39:58); (B) the remaining samples are 2–2.5 s
  blocks, plus one MainStallStack sample blocked
  **4697 ms** in the service-stop path: Chromium's
  ChildProcessService.onBind → Service.stopSelf →
  IActivityManagerProxy$StopServiceToken.hook →
  BActivityManager.stopServiceToken → synchronous
  AIDL transact into :black, parked in
  BinderProxy.transact. Root cause, code-proven:
  the server-side work itself is trivial
  (BActivityManagerService.stopServiceToken →
  ActiveServices token lookup + stopService), but
  it runs under :black's shared mActiveServices
  monitor on a :black binder thread — the same lock
  the bind/start service paths take — so whenever
  :black is busy, the guest's main thread parks on
  the transact, at the ANR edge. The wait is binder
  contention, not server cost, so the fix is
  guest-side, mirroring the v1.0.156 async-unbind
  fix. Change (ONE engine file,
  `fake/frameworks/BActivityManager.java`;
  BActivityManagerService untouched; all .161–.163
  fixes and tracing untouched):
  `BActivityManager.stopServiceToken` now dispatches
  the remote call to a dedicated single-thread
  background executor and returns immediately.
  Fire-and-forget is semantically safe here,
  verified against the code: the framework's
  Service.stopSelf() ignores the AIDL return value
  (and the proxy hook already returns true on every
  path); real destruction is delivered by the server
  as a separate async callback
  (ActiveServices.stopService →
  bActivityThread.stopService), never as part of
  this call's completion; and a delayed stop cannot
  kill the wrong instance — the server looks the
  record up BY TOKEN (a stale token matches nothing)
  and refuses to stop while bindCount > 0. The
  single-thread executor keeps stop-token calls in
  order among themselves. A `StopSvcToken:` trace
  (queued line with pkg/user; done line with the
  remote call's elapsed + ok) proves the path on
  device; the keyword joins the smart report's
  diag/rare lists (MainActivity.kt). **First
  evidence to check:** StopSvcToken queued/done
  pairs in the next report, no new stopServiceToken
  MainStallStack episodes, and — decisive as always —
  the owner's popup count on .164. Honest limits:
  the 2–2.5 s katana stalls and the :black
  wake-death question remain separate items; if the
  popup persists, the next report's stacks name the
  next path.
- **v1.0.165** — **Popup fix round 7: catch the ANR
  where it happens + a one-paste smart report**
  (device evidence: the .164 smart report,
  2026-11-27 12:50, plus the owner's verdict minutes
  later — **the popup STILL comes repeatedly on
  .164**; the owner approved this build 12:52 with
  both parts). The mismatch that defines this round:
  the .164 report recorded ZERO new MainStall lines
  during the very window the owner watched the popup
  recur, and across recent reports every MainStall
  sample is from a :pN guest or :black process.
  Investigation this round (code, not trace):
  (a) The existing watchdog DOES run in the host
  main process — ClonerApp.attachBaseContext starts
  it unconditionally for every process of the app,
  and it captured host-main stalls in the .152 era —
  but its host settings are coarse (4 s threshold,
  2 s ticker, 3 s check cycle, only 12 stack frames,
  crash file only at >8 s blocked, and its fg tag
  reads BActivityThread guest statics, which are
  meaningless in the UI process). An owner who taps
  Wait/Close at the ~5 s system dialog can free or
  kill the process before the watchdog ever writes —
  a dialog with no trace line is fully consistent
  with this code. (b) The ANR dialog shows the
  PACKAGE label ("CloneMe") for every process of
  this app — main, :black and :pN alike — so the
  dialog's name never identified the ANR'ing
  process in the first place. (c) The host UI layer
  was re-read for a synchronous main-thread blocker:
  loadApps (PM query + icon decode for every
  launcher app), launch, report generation, death
  watch, FGS check and log/trace capture ALL run on
  Dispatchers.IO (the launch path itself moved
  off-main in v1.0.131) — NO provable host blocker
  was found, so this build ships the agreed capture
  instrumentation, not a guessed fix. Changes:
  (1) **HostStall** (ClonerApp.kt) — a dedicated
  watchdog for the HOST MAIN process only
  (procName == packageName; :black/:pN skip it):
  2 s threshold, 1 s ticker/check, up to 4 samples
  per episode, each with the main thread's stack
  (up to 50 frames) and the host's foreground
  activity, tracked via ActivityLifecycleCallbacks
  into a ClonerApp companion field. Lines go to the
  same init trace; the report gains a dedicated
  HostStall section (total + last 60) and the
  keyword joins both diag lists. The existing
  all-process MainStall watchdog is untouched.
  (2) **AnrExit** — the report now asks the system
  directly WHICH process ANR'd: a dedicated section
  right after HostStall filters
  getHistoricalProcessExitReasons (last 50 records)
  to REASON_ANR and prints process name / pid /
  timestamp / importance / rss / description for
  each, plus a bounded excerpt (first 30 lines) of
  the newest ANR's system trace via
  getTraceInputStream() when the system kept one.
  (The v1.0.117 all-reasons section further down
  the report is unchanged.) (3) **One-paste report**
  (owner's explicit request — his pastes kept
  truncating mid-NotifyChannel, so the
  PinShortcut/StopSvcToken evidence never arrived):
  BlackStage prints only the LAST 2 startups
  (block-aligned at "startup begin"; total count
  stated in the report); NotifyChannel prints the
  FIRST 10 lines + total; MainStallStack prints
  the most recent 6 samples (sample-aligned;
  counts stated); PinShortcut and StopSvcToken
  gain dedicated sections (totals + last 10)
  instead of living only in the grouped diagnosis;
  the logcat tail sections are trimmed (tombstone
  frames 100→40, death log 40→20, raw window
  40→20, browser window 30→20, native exit trace
  5000→2500 chars, death-watch tail 1500→1000).
  Clone verdicts, crash files, LaunchTime and the
  PushSvc totals stay complete. The report stays
  ONE plain-text block in one file
  (smart_report.txt): the dialog's existing Copy
  button already copies the ENTIRE text (and the
  same text is written to the file) — after this
  trim, one Copy + one paste carries the whole
  report. Estimated size for a .164-like window:
  ~30–35k characters (was ~50k+). NO
  BActivityManagerService changes; all .161–.164
  fixes and tracing untouched. **First evidence to
  check:** the AnrExit section of the first .165
  report — the processName on ANR records from a
  popup window names the ANR'ing process outright
  (main vs :black vs :pN); HostStall lines if the
  host main thread is the blocker; and — decisive
  as always — the owner's popup count on .165.
- **v1.0.167** — **Notification round 1: stop losing the
  notifications guests DO post** (owner ordered the
  notification work 2026-11-27 17:03, ahead of his
  .166 popup verdict, which is still pending). Built
  on the GitHub study (Part 1 Problem 2 + Part 2):
  real FCM is architecturally unavailable to guests
  in every engine of this family, so this round fixes
  the attainable chain - the local posts a guest
  makes once its own MQTT/socket delivers. Three
  code-proven defects fixed in
  `BNotificationManagerService`,
  `BProcessManagerService`,
  `BPackageManagerService` and
  `INotificationManagerProxy` (BAMS untouched):
  (1) **Silent drop removed.**
  `enqueueNotificationWithTag` (and the
  channel/cancel methods) began with
  `findProcessByPid(callingPid); if (null) return;` -
  a post from a guest process :black had no record
  for vanished with no log. Resolution is now
  layered: process record -> last-poster pid cache
  -> owner of the notification's channel -> post
  anyway under "unknown"; every fallback logs
  `NotifyDrop:`. (2) **VA-style icon fixer**
  (VirtualApp's NotificationFixer, in essence): a
  resource small/large icon pointing at the guest
  package is loaded from the guest's resources
  (createPackageContext, AssetManager-on-sourceDir
  fallback) and converted to a self-contained
  bitmap icon; the notification is rebuilt via
  `Notification.Builder.recoverBuilder`. Any
  failure posts the original object unchanged;
  `NotifyFix:` traces the outcome. (3) **Process
  death no longer wipes notifications.**
  `BProcessManagerService.onProcessDie` called
  `deletePackageNotification` - its ONLY caller -
  so every guest death (LMK included) cancelled
  that guest's notifications and deleted its
  channels, which real Android never does. The
  cleanup moved to the two uninstall paths in
  `BPackageManagerService`, its proper home. Plus
  DualSpaceLivre's `getActiveNotifications` rule
  (space-local empty result instead of a cross-user
  query) in the guest proxy, and a `GuestDeath:`
  trace on every guest process death - the
  residency evidence for the next round, since
  notification delivery IS guest liveness. Report
  keywords added: NotifyDrop, NotifyFix, GuestDeath.
  **First evidence to check:** the owner sends the
  Facebook clone a message while the clone is alive
  (recently opened) - does a notification appear? -
  plus NotifyPost/NotifyFix/NotifyDrop/GuestDeath
  lines in the .167 report. NOT claimed: real FCM
  (impossible for clones), the shortcut badge
  (separate, later), or that katana's MQTT stays
  connected (liveness - the GuestDeath data decides
  the next step).
- **v1.0.166** — **Popup fix round 8: the broadcast
  ANR, fixed at its proven seams** (device evidence:
  the FULL .165 smart report, 2026-11-27 ~15:00,
  received complete via a Google Doc after chat
  pastes kept truncating; owner's .165 verdict
  14:52 — **the popup STILL comes**). The .165
  attribution paid off outright. **AnrExit named
  the ANR'ing processes — 5 system ANR records,
  ALL of them broadcast ANRs on screen on/off:**
  14:50:33 :black SCREEN_ON →
  ProxyBroadcastReceiver; 14:49:51 :p1 SCREEN_OFF
  → guest GMS DeviceStateReceiver; 14:49:44 :black
  SCREEN_OFF → ProxyBroadcastReceiver; 14:49:34
  :p0 SCREEN_OFF → a Facebook guest receiver;
  13:40:52 :black SCREEN_ON →
  ProxyBroadcastReceiver (.164 era — same pattern
  across builds). HostStall caught one 2001 ms
  host-main block at 14:47:10 —
  ClonerApp.onCreate → BlackBoxCore.doCreate →
  areServicesAvailable → isBlackProcessRunning →
  ProviderCall → FutureTask.get() — inside the
  existing 5 s+5 s bounds (.140) and the parallel
  fetch (.158); NOT an ANR record, so this round
  deliberately leaves startup alone (already
  bounded; all 5 ANRs are broadcasts). At the
  owner's direction the round was preceded by a
  full GitHub mining pass (NewBlackbox 93 issues,
  FBlackBox 182 issues, DualSpaceLivre code +
  release notes, VirtualApp lineage; study +
  Part 2 in the goal's hidden_files/
  github-virtualization-study.md). The proven
  holes, and this build's fixes — NONE of them in
  BActivityManagerService (their fix's BAMS part
  is substituted at the editable ends):
  (1) **BroadcastManager timeout moved off the
  main looper** — the 9000 ms PendingResult
  timeout ran on a :black MAIN-LOOPER Handler, so
  a blocked :black main thread disabled its own
  safety net and the finish never fired.
  DualSpaceLivre's verbatim machinery replaces
  it: a dedicated single-thread
  ScheduledExecutorService ("BcastTimeout",
  daemon) + a per-token ScheduledFuture map;
  sendBroadcast cancels any stale future and
  schedules a finish that ALWAYS runs;
  finishBroadcast now also removes the record
  (before, it only removed the looper message).
  Timeout firings trace as `BcastTimeout:` (new
  report keyword). Our .157 deferred registration
  in startup() is KEPT (ahead of both upstream
  and DualSpaceLivre — do not port their
  startup()).
  (2) **ProxyBroadcastReceiver fan-out moved off
  the receiver thread** — onReceive (main thread)
  parked on queryBroadcastReceivers +
  scheduleBroadcastReceiver binder calls into a
  busy :black. Both paths (raw fan-out and stub
  dispatch) now run on a static 2-thread daemon
  executor ("BcastFanout"); goAsync's
  PendingResult is finished from the executor,
  and every failure path finishes it too
  (BlackInitFail traces kept). onReceive returns
  immediately.
  (3) **BActivityThread.scheduleReceiver catch
  now finishes** (DualSpaceLivre verbatim): a
  throwing guest receiver left the broadcast open
  forever — our catch only logged. It now calls
  pendingResult.finish() +
  BActivityManager.finishBroadcast(data.data),
  both guarded — the :p0/:p1 SCREEN_OFF pattern.
  (4) **Proxy job cap 64** (DualSpaceLivre port):
  all guests share the host UID against Android's
  100-jobs-per-UID limit — uncapped proxy jobs
  crash-looped their host and ANR'd the engine.
  BJobManagerService: MAX_PROXY_JOBS=64, records
  keyed userId+processName+jobId (LinkedHashMap,
  synchronized), scheduleJob returns null at cap
  (`JobCap:` trace, new keyword), cancel/cancelAll
  now actually remove records (ours were stubs),
  systemReady() cancels stale ProxyJobService
  pending jobs + clears records. Guest side
  (IJobServiceProxy Schedule/Enqueue): a null
  from the job manager now returns RESULT_FAILURE
  immediately instead of falling through to a
  doomed real-scheduler attempt.
  (5) **getRunningAppProcesses self-entry
  guarantee** (guest-side hook
  IActivityManagerProxy, no BAMS contact): if
  the returned list lacks the caller's own pid
  (ProcessRecord/system-list gap), a synthetic
  entry (virtual process name, myPid, host uid,
  IMPORTANCE_FOREGROUND) is appended — Meta apps
  validate this list early (DualSpaceLivre).
  Audits that came back NO-OP: ServiceConnection
  Delegate is byte-identical to upstream +
  DualSpaceLivre (the NewBlackbox #60 Android-14
  signature problem is not in our copy); the host
  startup provider wait is already bounded
  (.140/.158). **First evidence to check:** the
  .166 report's AnrExit section after screen
  on/off cycles — new broadcast ANR records
  should be ABSENT; `BcastTimeout:` lines are
  acceptable proof the net now fires (they mean a
  guest was slow, not that the system ANR'd);
  and — decisive as always — the owner's popup
  verdict on .166.

- **v1.0.179** — **Katana/orca keep-alive
  (residency round) + manual report send +
  trace-popup removal** (owner's go-ahead
  2026-11-30 13:49; owner's stated priority:
  Facebook + Messenger notifications and
  smooth running, everything else parked).
  Three changes.

  **Why the aim changed:** the .178 launch
  report (13:36) plus a corrected re-read of
  older traces (the PMCheck prefix is
  `PMCheck:`, case-sensitive greps had missed
  it) proved the detection flip is DONE and
  was never the remaining problem: `PMCheck:
  caller=com.facebook.katana
  target=com.google.android.gms found=false`
  already on .177 — the virtual PMS returns
  null for gms to katana, and katana itself
  posts the "Google Play services missing"
  warning (owner screenshots 13:05 and 13:48;
  the Muse clone posts it too). The .175
  server hide and the .178 guest hide are
  therefore redundant for getPackageInfo
  (zero `GmsHide:` lines ever; katana simply
  did not re-query PM for gms in the .178
  window). What still fails is DELIVERY: the
  owner's .178 message test produced no
  notification, and the traces show why it
  cannot work while processes keep dying —
  guest_death=31, ExitInfo lines show stub
  processes dying `reason=LOW_MEMORY
  importance=400` (cached). Every death tears
  down Facebook's MQTT line; FBNS has no
  store-and-forward at arrival time.

  **(A) Keep-alive (EXPERIMENT).**
  `BActivityThread.startKeepAlive179`, called
  at the end of every successful guest
  `bindApplication` for katana/orca (all their
  processes: main, :fbns, sandboxed): starts
  that process's own ProxyService
  (`ProxyManifest.getProxyService(bpid)`) as a
  STARTED service, so the stub stays
  foreground for its whole life via the
  existing .118/.176 shared promotion instead
  of only while a guest service happens to be
  bound. Traced `KeepAlive179: stub FGS
  started ...` / `start failed ...`.
  **Evidence to check:** KeepAlive179 lines;
  katana/orca stub deaths and their
  importance in ExitInfo lines (400 = the
  promotion is not holding; ~125 or absent
  deaths = it is); then the owner's repeat
  message test with the clone backgrounded.

  **(B) "Send report now"** in the ⋮ menu
  (owner's request): `ReportUploader.sendNow`
  uploads the current state immediately
  (header trigger `manual`), bypassing due
  rules/debounce/ceiling, with a sent/failed
  toast. Failures lose nothing — the
  automatic rules still apply afterwards.

  **(C) Trace auto-popup removed.** The
  pre-.176 behaviour in `MainActivity.doLaunch`
  (5 s after a launch, if no stub process was
  alive: toast + auto-open the trace card)
  startled the owner on a Chrome launch
  (2026-11-30 13:33); auto-reports make it
  redundant. The launch_ok/launch_fail health
  markers are unchanged.

- **v1.0.189** — **Facebook-wrapped Telegram
  links escape — through a chooser** (owner's
  report 2026-12-04 18:22: a Telegram link
  tapped inside the Facebook clone did not
  open at all; the real Telegram app IS
  installed and there is NO Telegram clone,
  so the v1.0.186 escape should have fired —
  it never could). **Root cause (code
  evidence):** katana never fires the raw
  target URL. Outbound links are wrapped by
  Facebook's link shim, so the intent that
  reaches `StartActivity.hook` carries data
  `https://l.facebook.com/l.php?u=<urlencoded
  target>` — host `l.facebook.com`, not
  `t.me`. The .184 block keys on the
  wrapper's host and misses; the .186 block
  classifies the wrapper as a plain web
  link, and the virtual resolve hands it
  back to katana itself (its in-app browser
  claims the shim hosts), so the tap never
  leaves the clone; the l.php redirect then
  happens inside the WebView as a page
  navigation and never re-enters the hook
  as a t.me intent. **Change (one file,
  `ActivityManagerCommonProxy.java`; BAMS
  untouched):** a new block BEFORE the .184
  block — when an ACTION_VIEW http(s)
  intent's data host is `l.facebook.com` or
  `lm.facebook.com`, decode the `u` query
  parameter and re-evaluate THAT target
  under the .186 rule with the same
  host/scheme table (t.me family →
  org.telegram.messenger, wa.me family →
  com.whatsapp, tg / whatsapp schemes). If
  the unwrapped target's app is NOT cloned,
  the intent handed to the real AMS is a
  **chooser** (`Intent.createChooser`,
  title "Open with", no package forced)
  wrapping a fresh VIEW intent for the
  unwrapped URL — owner's order 2026-12-04
  18:27: TWO Telegrams live outside CloneMe
  (the main app and the phone's own HiOS
  twin) and he wants to pick each time, not
  be silently routed to one. If the target
  IS cloned, the data is rewritten to the
  unwrapped URL and the intent falls
  through, so the .184 block routes it into
  the clone as before. No `u`, or an
  unwrapped target mapping to no known app,
  leaves the intent completely untouched.
  Traced `UnwrapFb189:` (`chooser=true` on
  the escape path, `cloned=true` on the
  fall-through). Companion (same pattern as
  v1.0.188): `UnwrapFb189` added to the
  smart report's diagnosis/rare keyword
  lists (SmartReport.kt) — note the .186
  entry's expected `EscapeOut186:` report
  lines could never surface for the same
  reason: that keyword was never added to
  the lists. NOT in this build: the .186
  block's own escape for RAW (unwrapped)
  links is unchanged (still passes unpinned
  to the real AMS, no chooser); the Chrome
  fix, notifications and the watchdog are
  untouched. **First evidence to check:**
  the owner taps a Telegram link inside the
  Facebook clone — expect the system "Open
  with" picker listing BOTH Telegrams
  (main + HiOS twin); an `UnwrapFb189:
  ... chooser=true` line in the next
  auto-report; a wrapped WhatsApp link
  (WhatsApp IS cloned) still opening inside
  the WhatsApp clone.

- **v1.0.188** — **Chrome clone opens:
  restore the real shared-library list for
  Chromium guests** (owner's direct order
  2026-12-04 — "Chrome browser তো open হয়
  না এখনো"). **Root cause (evidence chain
  complete):** the v1.0.183 capture finally
  named the Java exception behind the
  native abort — `java.lang.RuntimeException:
  JNI Zero multiplexing hashes do not align.
  Native: 3028169598330465074 or 0 Java:
  -1342368867978202775 or 0`, thrown by
  `org.jni_zero.JniZero.
  crashIfMultiplexingMisaligned` from
  `LinkerJni.nativeLoadLibrary`, called in
  `SplitChromeApplication.attachBaseContext`
  during guest bind — so the Chrome clone
  died in the middle of EVERY bind and
  never opened at all. Per Chromium's
  jni_zero source, that check reflectively
  reads the hashes from the build-generated
  class `J.N`; the Java `J.N` and
  libchrome.so are a matched pair delivered
  through Chrome's **shared library APK**
  (on this device the Trichrome library
  APK — this codebase already knew the
  real Chrome lib dir holds no standalone
  libchrome.so, "লাইব্রেরি APK-র ভেতরে",
  see the nativeLibraryDir redirect in the
  same function). But `PackageManagerCompat.
  generateApplicationInfo` let `fixJar()`
  REPLACE `ApplicationInfo.sharedLibraryFiles`
  with only the Apache legacy jar — for
  every guest — so the guest's LoadedApk
  classloader was built WITHOUT the shared
  library APK and paired an unmatched `J.N`
  with libchrome.so. (The split fields are
  restored from the real ApplicationInfo in
  the same function; sharedLibraryFiles
  never was.) **Change (one file,
  `PackageManagerCompat.java`; BAMS
  untouched; no native hooks):** for
  Chromium packages only (the existing
  `isChromiumPkg` test — name contains
  chrome/brave), capture the real
  sharedLibraryFiles before `fixJar()` runs
  (live host-PM `realAi` first — the same
  source as the split restoration — else
  the package's own list), and after
  `fixJar()` restore them merged ahead of
  fixJar's entry, traced `ChromeLibs188:`.
  Non-Chromium guests' ApplicationInfo is
  byte-identical to before. Companion:
  `ChromeLibs188` added to the smart
  report's diagnosis/rare keyword lists
  (SmartReport.kt). NOT in this build: the
  renderer deaths of §7 item 1 (Chrome
  child processes) — if Chrome now opens
  but tabs later die while browsing, that
  is that separate, older problem; the
  .185 task fix, the .186 EscapeOut186
  block and the .187 PR #75 port are all
  untouched. **First evidence to check:**
  a `ChromeLibs188:` line naming the
  Trichrome APK path, NO new
  `last_crash_com.android.chrome.txt` /
  JniAndroid abort on a Chrome tap, the
  report's Chrome trace reaching
  onResume — and the owner's verdict:
  the Chrome clone opens and loads a page.

- **v1.0.187** — **Dead-clone recovery:
  port of NewBlackbox PR #75** (owner's
  direct order 2026-12-03 ~22:07, after the
  day's auto-reports showed the 19th and
  20th mass SIGNALED kills at 21:05 and
  21:16 — both while the phone was idle /
  in Doze — with guest_death at 225, plus a
  GMS-guest ANR on a Doze broadcast).
  PR #75 (rsanjuan87, open, unmerged, NO
  device evidence) hardens exactly the
  dead-process seams. Ported, three pieces:
  (1) **Bounded init wait** —
  `BProcessManagerService`: the waiter path
  waited on `initLock.block()` with NO
  timeout; if the initiating thread is
  killed mid-init (LMK) without opening the
  lock or running the failure cleanup,
  every later launch of that process hangs
  forever. Now `block(5000)`; the existing
  binder-alive check and one-shot retry
  decide the outcome. (CloneMe's
  startProcessLocked was already reworked
  in .135–.140 — dead-binder records are
  discarded under the lock, init failure
  cleans up — so PR #75's discard hunk is
  NOT re-applied; the timeout was the
  missing piece.)
  (2) **`ProcessRecord.kill()` pid
  resolution** — kill() silently did
  nothing when pid was never resolved at
  start (pid = -1); it now resolves the pid
  from the process name via
  `BProcessManagerService.getPid` before
  killing (PR verbatim).
  (3) **Dead-task pruning** —
  `ActivityStack.synchronizeTasks()` now
  drops ActivityRecords whose guest process
  is dead and removes tasks left empty by
  that, finishing the system task
  (`finishAndRemoveTask`) — a stale task
  whose process was LMK-killed otherwise
  comes to the front on relaunch as a
  black/loading screen. This prunes only
  dead-process records; it does NOT touch
  task creation or the v1.0.185
  MULTIPLE_TASK removal, which stays
  exactly as-is.
  NOT ported: PR #76 (duplicate-launch
  guard + launch-timeout raise — the
  duplicate-task symptom is already fixed
  by .185) and PR #78 (AM / AppOps proxy
  return-type crash fixes — a different
  problem family). The Chrome-clone crash
  fix (JniAndroid nativeLoadLibrary) is
  also NOT in this build. BAMS untouched;
  no native hooks. This build does not
  claim to stop LMK itself — it targets the
  aftermath: launches hanging on dead
  records, unkilled dead processes, and
  stale empty tasks.
  **First evidence:** .187 auto-reports —
  guest_death growth rate across idle
  periods, no launch hanging on a
  black/loading screen after a mass kill —
  and the owner's verdict on clones
  reopening after the phone has sat idle.

- **v1.0.186** — **Generalised link escape:
  links whose target app is not cloned open
  OUTSIDE, in the real app / real browser**
  (owner's problem report + direct order
  2026-12-03 ~19:02). The owner reported
  that links tapped inside the Facebook
  clone did nothing at all, and ordered the
  general rule: a link whose target is not
  cloned inside CloneMe must open directly
  in the external (real) app/browser. The
  .184 escape only covered Telegram /
  WhatsApp hosts while their target WAS
  cloned; every other link went through
  the virtual resolve, which hands it to
  whatever cloned handler claims the
  scheme — usually the cloned Chrome,
  which never launches (see §7 item 1's
  family) — so the tap silently died.
  **Change (one file,
  `ActivityManagerCommonProxy.java` —
  BAMS untouched):** in
  `StartActivity.hook`, right after the
  untouched .184 block, a new block handles
  ACTION_VIEW intents with http / https /
  tg / whatsapp data. It finds the app the
  link is FOR: an explicit package /
  component, the .184 deep-link hosts
  (t.me family → org.telegram.messenger,
  wa.me family → com.whatsapp), the tg /
  whatsapp schemes, or — for a plain web
  link — the handler the virtual resolve
  would pick. If that target is NOT
  installed inside the virtual space, the
  intent is passed to the real AMS
  unpinned (component and package cleared),
  so the host's real app or real browser
  opens it — traced `EscapeOut186:`. A
  plain web link whose only virtual handler
  is a known cloned browser (package list
  in `isBrowserPkg186`) escapes the same
  way: the link is not FOR the cloned
  browser, and the owner explicitly wants
  web links to use the real external
  Chrome. If the target IS cloned, nothing
  changes — .184 routing and the normal
  virtual flow keep their behaviour. The
  caller's own internal navigation
  (explicit component in its own package,
  or a resolve landing back on the caller)
  is never touched, and a guest browser's
  own navigation stays inside. NOT in this
  build: the queued Chrome-clone crash fix
  (JniAndroid nativeLoadLibrary at
  attachBaseContext) — that is a separate
  later build, so this verdict is
  attributable to the link rule alone.
  **First evidence:** owner taps links
  inside the Facebook clone — a Telegram /
  WhatsApp link whose target is not cloned,
  a YouTube or news link, a plain website
  link — expect the REAL app or the REAL
  Chrome to open; `EscapeOut186:` lines in
  the next auto-report. Links to cloned
  targets (e.g. Messenger clone) must still
  open inside as before.

- **v1.0.185** — **Task proliferation fix:
  one Recents task per clone** (owner's
  report + screenshots + direct order
  2026-12-02 21:02–21:04). Opening only the
  Facebook and Messenger clones filled
  Recents with many separate "CloneMe"
  cards (FB feed, an FB page/search, the
  Messenger chat list — each its own
  task/process), filling RAM; that evening
  LMK mass-killed 8 guest processes at
  20:45 and the WhatsApp guest died
  LOW_MEMORY at 20:49, and the owner
  reported the Facebook clone hanging /
  very slow. **Root cause (code-proven):**
  `ActivityStack.startActivityInNewTaskLocked`
  built every virtual "new task" shadow
  intent with `FLAG_ACTIVITY_MULTIPLE_TASK`
  | `FLAG_ACTIVITY_NEW_DOCUMENT` |
  `FLAG_ACTIVITY_NEW_TASK`. MULTIPLE_TASK
  orders the real AMS to create a brand-new
  document task every time, ignoring any
  existing one — so each guest
  task-affinity (Facebook's manifest
  declares several) and each relaunch after
  the virtual TaskRecord was pruned spawned
  another real task/card. All 200 stub
  activities share one manifest
  taskAffinity (`top.niunaijun.blackbox.
  task_affinity`) and standard launchMode,
  so nothing else separates the tasks.
  **Change (one line, `ActivityStack.java`
  only — BAMS untouched):** the
  `FLAG_ACTIVITY_MULTIPLE_TASK` addFlags
  call is removed; NEW_DOCUMENT +
  NEW_TASK stay. Without MULTIPLE_TASK,
  Android reuses the existing document task
  whose root intent matches the shadow
  component — and each guest process owns
  exactly one stub component — so each
  clone instance now keeps ONE task with
  its activities stacked inside, like a
  real install. Known residue: a guest
  process that is killed and restarted may
  be assigned a different stub, whose first
  launch then forms its own task while the
  dead process's card can linger in Recents
  (the same is true of real apps' tasks).
  Nothing else changed — the planned
  Chrome nativeLoadLibrary fix is NOT in
  this build, so the verdict is
  attributable to this change alone.
  **First evidence:** owner opens the
  Facebook and Messenger clones and
  several in-app screens, then checks
  Recents — expect one CloneMe card per
  clone instead of a card per screen; the
  next auto-report's process-death section
  should show fewer LOW_MEMORY /
  mass-SIGNALED kills.

- **v1.0.184** — **Link escape: Telegram /
  WhatsApp invite links open the REAL app**
  (owner's problem report + direct order
  2026-11-30 22:31–22:34). Inside the
  Facebook clone, a t.me / WhatsApp group
  link someone sent could not reach his
  real account: the clone world caught it.
  In `ActivityManagerCommonProxy.
  StartActivity.hook`, before virtual
  resolution: an ACTION_VIEW http(s)
  intent whose host is t.me / telegram.me
  / telegram.dog (→ org.telegram.messenger)
  or wa.me / chat.whatsapp.com /
  api.whatsapp.com (→ com.whatsapp), with
  no foreign component, while that target
  IS cloned, is passed straight to the
  real AMS (component cleared, package set
  to the target) — traced `EscapeOut184:`.
  The real system then resolves it,
  including its own chooser when two real
  handlers exist (owner asked and accepted
  this). When the target is NOT cloned,
  nothing changes: the existing resolve
  already falls through to the real AMS.
  Carries .183's capture v3 unchanged.
  **First evidence:** owner taps a
  Telegram/WhatsApp group link inside the
  Facebook clone → the real app (or the
  system chooser) opens; `EscapeOut184:`
  lines in the next report.

- **v1.0.183** — **Exception capture v3:
  crash-pid pinned** (owner's go-ahead
  2026-11-30 21:30). Report layer only. The
  .182 device report (20:45) proved v2 works
  but drowns: its broad keyword filter hit
  the 120-line cap on other apps' warning
  noise (Firebase/WorkManager spam from the
  Facebook processes) and the Chrome
  crash's exception header line was cut.
  What v2 DID capture: two Chrome crashes
  (20:42:37/41), frames showing the abort
  inside `SplitChromeApplication.
  attachBaseContext` → `LinkerJni.
  nativeLoadLibrary`, through a
  `java.lang.reflect.Proxy.invoke` frame.
  v3: collect pids whose lines mention
  LinkerJni / libchromium_android_linker /
  cr_JniAndroid (tombstone + exception
  reporter print under the crashing pid),
  keep ALL those pids' lines unfiltered
  (cap 250), pin JniAndroid / Uncaught /
  FATAL header lines (≤30) at the top;
  falls back to the v2 filter when no
  crash pid is found. **First evidence:**
  the first report after a Chrome tap on
  .183 — the Guest exception log (v1.0.183)
  section should open with "crash pids:"
  and the pinned header lines should
  finally NAME the Java exception; the
  build after that targets it.

- **v1.0.182** — **Notification silhouette
  icon** (owner's ask 2026-11-30 19:12–19:15:
  fix it together with .181 — so .181 was
  never offered to the owner; update.json
  jumps .180 → .182). Notification small
  icons render as an alpha silhouette; the
  full-colour launcher logo is a solid
  square, so CloneMe's persistent
  notification showed a blank white box in
  the shade while rival Multiple App showed
  its logo shape. New vector
  `ic_stat_cloneme` (the logo's
  overlapping-squares glyph, transparent
  background; copies in Bcore res and app
  res) is now the small icon for
  HostForegroundNotification (the shared
  "CloneMe is running" notification) and
  for UpdateChecker's update notification.
  The launcher logo itself is UNCHANGED.
  Carries everything in .181 (capture v2 +
  nag drop). **First evidence:** the shade
  after install — the persistent
  notification should show the
  overlapping-squares mark.

- **v1.0.181** — **Exception capture v2 +
  Play-services nag drop** (owner's go-ahead
  2026-11-30 19:07). Two changes.

  **(A) Capture v2.** The .180 device reports
  proved the diagnosis (Chrome loads
  libchrome.so from within the REAL base.apk,
  relroMode=2, abort in nativeLoadLibrary)
  but the .180 Guest exception log came back
  EMPTY: its separate tag-filtered logcat
  exec raced logcat buffer rotation — the
  death log, built from the first dump
  (logOut), DID contain the cr_JniAndroid /
  chromium lines (19:03:45 crash), including
  the single frame line, but every filter
  dropped the exception header line.
  Fix: exceptionLog is now computed inside
  the tombstone block from logOut itself,
  keeping cr_JniAndroid / JniAndroid /
  cr_Linker / cr_LibraryLoader /
  AndroidRuntime / chromium / java.lang. /
  android.os. / Exception / Caused by /
  at org.chromium lines (≤120). The separate
  exec is removed.

  **(B) Nag drop.** `EnqueueNotificationWithTag`
  in INotificationManagerProxy now drops the
  "Get Google Play services" nag for
  katana/orca (id 10436, or title/text
  containing "Google Play services"), traced
  as `NotifyNagDrop181:`. The nag is a side
  effect of the deliberate GMS hide
  (.177/.178); the owner kept reading it as
  "Facebook cannot notify because Play
  services is missing" (2026-11-30 19:09).
  It is not a message notification. Real
  message notifications remain the open
  residency/MQTT problem (§7).

  **First evidence to check:** the first
  report after a Chrome crash on .181 — the
  Guest exception log should finally name
  the Java exception; .182 targets it. Also
  `NotifyNagDrop181:` lines and the nag's
  absence from the shade.

- **v1.0.180** — **Chrome crash: capture the
  Java exception behind the native abort**
  (owner's go-ahead 2026-11-30 18:41 — "ঠিক
  করা শুরু করো"; Chrome must be fixed, and
  Facebook-clone downloads hand off to the
  Chrome clone and die with it). Report-layer
  only; no guest-behaviour change.

  **Diagnosis (from the owner's own .179
  auto-reports, 18:00 + 18:31, GMT+06:00):**
  the Chrome clone dies deterministically in
  `LinkerJni.nativeLoadLibrary+544`
  (`libchromium_android_linker.so`) with
  SIGTRAP/TRAP_BRKPT; the tombstone Abort
  message is Chromium's jni_android.cc:220
  FATAL — "Uncaught Java exception in native
  code". So a Java exception is thrown inside
  Chromium's library-load path and Chromium
  aborts; the tombstone names no Java
  exception, and the report's logcat filters
  (death keys / tombstone frames / abort
  message) never kept the AndroidRuntime /
  exception-reporter lines that carry the
  stack — the defect was invisible. Ruled out
  by code read: guest `nativeLibraryDir`
  already points at the virtual lib dir
  (PackageManagerCompat, since ~.137), and
  the linker .so itself loads from that dir.

  **Change:** `SmartReport.kt` gains a
  "Guest exception log" section — a separate
  tag-filtered logcat dump (AndroidRuntime /
  chromium / JavaExceptionReporter /
  System.err, 30-minute window; tag filters
  keep it cheap) keeping only exception and
  stack lines (≤150). Applies to every guest,
  not just Chrome.

  **First evidence to check:** the first
  report after a Chrome crash on .180 — the
  Guest exception log should name the exact
  Java exception in the load path; .181 then
  targets that defect directly. NOTE: two
  .179-era reports (16:04/16:09) came from a
  stranger's phone in India (GMT+05:30) via
  the public release — only GMT+06:00 reports
  are the owner's.

- **v1.0.178** — **Guest-side GMS hide (the
  .175 experiment moved to the layer that can
  see the caller) + session reports** (owner's
  go-ahead 2026-11-30 13:19). Two changes only.

  **(A) Guest-side PM hide (EXPERIMENT).**
  Why: the .177 verdict is split. The fast-fail
  DID flip Facebook's availability detection —
  the owner's screenshot (2026-11-30 13:05)
  shows the katana clone itself posting "Get
  Google Play services / Facebook won't run
  without Google Play services, which are
  missing from your device"; the REGISTER bind
  loop vanished from the traces (0 GmsBind
  REGISTER lines in the .177 13:14 launch
  report vs 384 in .176); the :fbns process
  runs and MqttServiceV2 starts. Yet a real
  message sent from another account to the
  background-resident Facebook clone produced
  NO notification (owner's verdict 13:12-13:15;
  the shade showed only "CloneMe is running").
  And the .175 server-side hide has NEVER
  engaged: zero `GmsHide:` lines in every
  report (.176/.177) — its caller
  identification (Binder calling pid ->
  ProcessRecord, in BPackageManagerService)
  does not resolve for these calls, so at the
  package-manager layer katana/orca still see
  the GMS clone as installed.
  The change: the SAME GmsHidePolicy, now
  enforced in the guest-side
  `IPackageManagerProxy`, which runs inside
  the guest process where
  `BActivityThread.getAppPackageName()` is the
  caller with certainty (the identity source
  the working .177 fast-fail uses). For
  callers katana/orca and target
  com.google.android.gms ONLY:
  getPackageInfo / getApplicationInfo return
  null (-> NameNotFoundException in the
  guest), getPackageUid returns -1,
  getServiceInfo / getActivityInfo /
  getReceiverInfo / getProviderInfo return
  null, resolveService / resolveIntent return
  null with NO fall-through to the real PM,
  queryIntentActivities returns an empty list
  for GMS-targeted intents (no real-PM
  fall-through), query result lists are
  filtered of GMS entries, and
  getInstalledApplications /
  getInstalledPackages are filtered likewise.
  Every hide traces through the existing
  `GmsHidePolicy.traceHide` with query names
  prefixed `pm178-` (report lines read
  `GmsHide: caller=... hidden=com.google.android.gms query=pm178-...`).
  Scope safety: the policy sets are unchanged
  — Chrome, Gemini, WhatsApp, the GMS clone
  itself and every other guest see GMS exactly
  as before; the phone's real GMS is
  untouched; the .175 server-side hide and the
  .177 fast-fail stay in place.
  **First evidence to check:** `GmsHide:`
  lines with `pm178-` queries in the next
  report (the engagement proof the .175 round
  never produced); then the owner's repeat
  message test. If pm178 lines appear AND
  notifications still fail, the remaining seam
  is FBNS/MQTT connection survival
  (guest_death stood at 23 in the .177 13:14
  report) — residency, not detection.

  **(B) Session reports.** Why: during the
  .177 notification test (~15 min) NO report
  arrived — by design: restoring a clone from
  recents is not a "launch", no new category
  fired, and "a notification did not arrive"
  is not an event the health system can see.
  New rule in ReportUploader: if any health
  activity has accumulated since the last
  successful upload (any category count
  differs from its countAtLastUpload;
  HealthMarkers.fold now returns this as
  `anyActivity`) and that upload is over 30
  minutes old, upload once with header trigger
  `session`. Identical state is still never
  re-sent (no activity -> no session upload);
  the 30/hour safety ceiling and all other
  triggers are unchanged.

- **v1.0.177** — **Notification fast-fail for
  Facebook/Messenger + reporting rules v2
  ("testing mode")** (owner's go-ahead
  2026-11-30 12:31, on the .177 study's
  evidence). Two changes only; no other
  behaviour is intended to change.

  **(A) Notification fast-fail (EXPERIMENT).**
  Why: the study (goal notes, "Notification
  fix research for .177") proved the rival
  cloner (Multiple App / Polestar) does
  NOTHING for push — it ships no GMS clone, so
  Messenger's c2dm REGISTER bind falls through
  to the real GMS, is rejected, and Facebook
  falls back to its own FBNS/MQTT channel.
  CloneMe has the opposite failure mode:
  because GMS is installed as a guest clone,
  the REGISTER bind RESOLVES into the clone
  (the .176 baseline report shows the same
  `GmsBind:` line every ~11-20 s, 384 lines,
  `resolved=true outcome=virtual`), whose
  PushMessagingRegistrarProxy never returns a
  token and never returns an error — fbns
  retries forever and the fallback never
  engages. That is also why .175 could never
  work: its hide sat behind the resolution
  call, and resolution succeeds first.
  The change: in
  `IActivityManagerProxy.BindServiceCommon`,
  immediately BEFORE the `resolveService(...)`
  call, a guard checks the guest caller
  (`BActivityThread.getAppPackageName()`,
  reliable in the guest process): if the
  caller is in the existing
  `GmsHidePolicy.HIDE_CALLERS` set
  (`com.facebook.katana`, `com.facebook.orca`)
  AND the intent is the registration surface —
  action `com.google.android.c2dm.intent.REGISTER`
  OR component
  `com.google.android.gms/com.google.android.gms.gcm.PushMessagingRegistrarProxy`
  — it writes the usual `GmsBind:` trace via
  `traceBindOutcome159(...)` with the new
  outcome marker `fastfail177` and returns 0,
  this method's established "bind failed"
  answer (the same answer unresolved virtual
  services already get). Nothing else moves:
  `BActivityManagerService` untouched, the
  .175 GmsHidePolicy left in place, the GMS
  clone's own binds (caller = gms), all other
  apps, and all other katana/orca binds pass
  through exactly as before.
  **First evidence to check (in order):**
  (1) `GmsBind:` REGISTER lines flip from
  `outcome=virtual` to `outcome=fastfail177`
  and then STOP (the growth ends); (2)
  `MqttTrace:` shows MqttServiceV2 for
  orca/katana without a following REGISTER
  burst, the `:fbns` process resident;
  (3) the first real `NotifyPost:` lines from
  orca/katana beyond the five stale ones;
  (4) the owner's verdict — a Messenger clone
  notification in the shade. PushRx/FcmReg
  stay 0 by design (they measure the FCM path
  this change deliberately abandons).
  **If it fails:** the runner-up is the
  availability verdict — throw
  NameNotFoundException for
  `com.google.android.gms` at the GUEST-side
  PM proxy for katana/orca (the layer .175
  aimed at but placed server-side). Do not
  widen the fast-fail match instead.

  **(B) Reporting rules v2 — "testing mode"**
  (owner's final spec 2026-11-30 12:24-12:31:
  report on CHANGE, promptly; identical state
  is never re-sent; while testing, frequency
  beats restraint). `ReportUploader` /
  `HealthMarkers` rework; the receiver
  endpoint and POST flow are unchanged.
  - **Per-app launch reports.** A new
    `launch_fail` health event joins
    `launch_ok` (both launch sites:
    MainActivity `doLaunch` failure branch and
    ShortcutLaunchActivity). At fold time the
    first launch of each clone in the running
    build earns ONE pending verdict —
    `opened` / `did_not_open` /
    `opened_then_died` — from the batch's
    launch signals plus the `guest_crash:pkg` /
    `guest_death:pkg` categories (a death
    landing while the verdict is still unsent
    upgrades it to `opened_then_died`). A pkg
    failure landing AFTER a reported clean
    open earns ONE follow-up. Launch state is
    scoped per build (`launchVc` in the state
    file; `HealthMarkers.syncLaunchBuild`
    resets it when the versionCode changes).
    Header gains one line per verdict:
    `launch: <pkg> verdict=<v>`, and
    `launch-followup: <pkg> failed_after_open`.
  - **Change-only problem reports.** Uploads
    fire on a category's first occurrence, a
    recovery, a significant escalation (as
    .176), and now also a material REDUCTION:
    an open category whose event rate in the
    current period is at most half the
    previous period's rate (previous period
    >= 3 events, judged >= 3 h after the last
    successful upload, once per period per
    category; fresh activity resets it).
    Period counters rotate at each successful
    upload (`countPrevPeriod` / `prevPeriodMs`
    per category). Header gains a
    `reduced: [...]` list. The .176
    `update_first_run` baseline (the per-build
    "still broken?" verdict) and the ~20 h
    backstop are unchanged.
  - **Throttling.** The 30-minute global cap
    is GONE (it blocked exactly the launch /
    change news the owner wants promptly).
    Launch/change uploads ride only the
    existing ~3-minute debounce marker (a
    burst of launches batches into one
    upload). The only ceiling left is a safety
    limit: at most 30 upload attempts per
    rolling hour (`uploadHour` timestamps in
    the state file), against pathological
    loops.
  - **Header triggers** are now
    `update_first_run`, `launch`, `change`,
    `backstop`, "+"-joined when combined (the
    .176 name `event` is retired in favour of
    `change`). The OPEN ledger format is
    unchanged.

- **v1.0.176** — **Automatic report upload,
  one quiet running notification, self-update
  check, and English-only host text** (owner's
  design, 2026-11-30: "the app itself should
  send its problem reports; I only install
  updates"). Three host-side features; no
  guest-behaviour change is intended.

  **(A) Automatic smart-report upload.**
  The report builder was extracted unchanged
  from MainActivity's `generateReport()` into
  `SmartReport.kt` (`buildSmartReportText(ctx,
  cloneList, gms)`) so the UI and the uploader
  produce the identical text. `ReportUploader`
  POSTs header + full report as `text/plain`
  to the owner's Apps Script receiver
  (`https://script.google.com/macros/s/AKfycbxWVTxy3N8SgBRMn4WfdZWO9JocT0dZl6q--dPfTCWNeOV9obiu_RqbLlWQS49I4cze/exec?k=cmr-x7k9-2026`),
  which stores it as a file in his Google
  Drive folder "CloneMe Reports" (script runs
  under rsmpro26@gmail.com; the folder is
  shared to the Drive account Muse reads).
  Transport: Apps Script answers the POST with
  a 302 and does the work on that first
  request; `HttpURLConnection` does not follow
  POST redirects, so the uploader POSTs with
  redirects off, then GETs the `Location`;
  success iff the final body trimmed is "ok"
  (verified end-to-end by curl before the
  build). Uploads run only in the host main
  process, on background threads, silent on
  failure.

  **Health markers** (`HealthMarkers.kt`):
  any process may append `millis|category|detail`
  lines to `cacheDir/health_events.log` (Bcore
  side: `HealthEvents.append`, hooked into
  `INotificationManagerProxy.traceNotify` for
  the positive `notify_ok` signal). Only the
  main process folds the log into
  `filesDir/health_state.txt`. Categories:
  `host_crash`, `guest_crash[:pkg]` (crash
  handler in ClonerApp; pkg via
  `BActivityThread.getAppPackageName()`),
  `anr` (ANR watchdog), `engine_error`
  (BlackInit catches), `guest_death[:pkg]`
  and pkg-less crash/ANR counts from an
  ApplicationExitInfo scan at fold time, and
  the synthetic `notifications_silent`
  (clones exist + engine ready >24 h + zero
  NotifyPost ever). Positive signals:
  `notify_ok`, `launch_ok` (MainActivity
  doLaunch success + ShortcutLaunchActivity).

  **Trigger timings (owner's spec).**
  Every upload's header says why it fired
  (`trigger:` line):
  - `update_first_run` — the stored
    versionCode differs from the running one:
    the first start after an update uploads a
    baseline report soon after startup.
  - `event` — event-driven: a problem event
    arms a ~3-minute debounce marker
    (`cacheDir/health_upload_due`); the main
    process kicks at startup and polls every
    ~2 minutes. An upload fires only when the
    fold judges the change trigger-worthy: a
    category's FIRST occurrence, a RECOVERY,
    or a significant ESCALATION (count since
    the last upload at least doubled with
    >=2 new events, or a recurrence after
    >=6 quiet hours). Plain recurrences never
    trigger — the category rides in the OPEN
    section instead (anti-flood balance).
  - `backstop` — at least one upload per
    ~20 hours; the definitive ledger.
  Global cap: at most one upload per
  30 minutes (all reasons).
  **Recovery (proving window):** a category
  closes when (a) for `guest_crash:pkg` /
  `guest_death:pkg`, a successful launch of
  that pkg after the last failure is followed
  by 30 failure-free minutes (a clean guest
  session), or (b) any category sees ~60
  minutes of engine uptime with zero new
  events in it, or (c) `notifications_silent`
  sees the first `notify_ok`. Closures are
  announced once in the next header's
  `recovered:` list and themselves trigger
  an `event` upload.

  **Header format** (top of every uploaded
  report, before the usual report text):
  ```
  AUTO-REPORT version=1.0.176 vc=161 time=2026-11-30 12:00
  trigger: event
  new: [guest_crash com.facebook.katana]
  recovered: [notifications_silent]
  OPEN: guest_crash com.facebook.katana first=2026-11-30 count=14
  OPEN: anr first=2026-11-29 count=3
  ```
  `new:` / `recovered:` list the changes
  since the previous successful upload (the
  lists are cleared on success). `OPEN:`
  lines list every category still failing,
  with the date first seen and its total
  count; a category leaves OPEN only when
  its recovery condition fires, so the daily
  backstop header alone tells the reader
  which problems are still unsolved.
  `OPEN: none` when nothing is open.

  **(B) One persistent notification.** Before
  .176 the shade showed up to three ongoing
  CloneMe entries: KeepAliveService (id 1001,
  channel `cloneme_keepalive` IMPORTANCE_MIN,
  Bengali title/text), DaemonService (id =
  host package hashCode, channel
  `blackbox_daemon_channel` IMPORTANCE_LOW,
  "BlackBox Core / Core services are
  running"), and ProxyService per stub process
  (id = hashCode+1, channel `cloneme_keepalive`,
  Bengali title/text) — ProxyVpnService had a
  fourth (`BlackBoxVPN`, id 1001). All four
  now post the single shared notification from
  `HostForegroundNotification` (Bcore core):
  channel `cloneme_running` IMPORTANCE_MIN
  (no sound/vibration/lights/badge), fixed id
  **17601**, English title "CloneMe", text
  "CloneMe is running", onlyAlertOnce — one
  quiet entry, like the rival "Multiple App
  is running". Services themselves unchanged.
  Two deliberate details: ProxyService builds
  with `createChannel=false` (the v1.0.95
  rule — channel creation from a stub process
  does not land under the host package), and
  `DaemonInnerService` no longer cancels the
  notification id (it is the shared one now;
  cancelling would remove everyone's entry).
  ClonerApp deletes the three pre-.176
  channels at startup in the main process.

  **(C) Self-update check.** `UpdateChecker`
  GETs `https://raw.githubusercontent.com/gen26k-del/cloner-app/main/update.json`
  at app start (throttled to ~20 h via
  SharedPreferences) and from the home ⋮
  menu's new "Check for updates" item. If
  `versionCode` there is newer, one
  notification (channel `cloneme_update`,
  IMPORTANCE_DEFAULT, id 17602) — "CloneMe
  update available" / "Version X is ready" —
  opens `UpdateActivity`, which shows the
  version + notes and an Update button that
  downloads the APK (manual redirect
  following, progress bar) to
  `cacheDir/updates/cloneme-update.apk` and
  launches the system installer via the
  existing FileProvider. `update.json` at
  the repo root describes the newest build;
  its `apkUrl` points at the matching GitHub
  Release asset, which must be created with
  the built APK after CI (release tag
  `v<versionName>`). Manifest gained the
  INTERNET permission (it was absent) and
  the UpdateActivity entry;
  REQUEST_INSTALL_PACKAGES and the
  FileProvider already existed.

  **English-only host text.** On the owner's
  instruction, every user-visible Bengali
  string in the host app was replaced with
  English: the smart-report prose (now
  English — headers, labels, verdicts), the
  checkup/death-watch strings, engine error
  messages (CloneEngine / BlackBoxCloneEngine),
  the ANR report file text, the home header
  ("Two accounts on one phone", "Clones"),
  the Launch button, content descriptions,
  and all notification text. Bengali remains
  only in code comments and log tags (not
  user-visible). **First evidence to check:**
  a `cloneme-report-*.txt` file appearing in
  the Drive "CloneMe Reports" folder shortly
  after .176 first runs (trigger
  `update_first_run`), its header's OPEN
  lines vs the known problems; exactly ONE
  persistent notification in the shade; the
  update notification after the v1.0.176
  release + update.json exist (note: .176
  itself ships update.json describing .176,
  so no update prompt should appear until a
  NEWER versionCode is published).

- **v1.0.175** — **GMS hidden from the Facebook
  and Messenger clones — fbns forced onto its
  MQTT fallback** (EXPERIMENT; owner's
  go-ahead 2026-11-30 11:17, after the .174
  verdict "still no notifications"). Evidence:
  the .174 device report shows katana (incl.
  its :fbns process) and orca in a c2dm
  REGISTER bind loop against the GMS clone
  (GmsBind x350, all outcome=virtual,
  FcmReg = 0), PushRx = 0, NotifyPost
  unchanged (only the same 5 old posts), and
  NO `ProxySvc: applicationInfo uid` lines —
  the .174 uid mismatch never occurs on this
  device, so .174 Change 1 was inert here and
  the service-creation seam is exhausted.
  Diagnosis: because GMS *appears* installed
  inside the clone, fbns chooses FCM; the
  registration disappears into the guest GMS
  and never completes, so the MQTT fallback
  never engages. On GMS-less phones Facebook
  notifies over its own MQTT channel — this
  build makes the clone look GMS-less to
  those two guests. Mechanism: new
  `GmsHidePolicy` (core) holds the whole
  experiment in two sets — HIDE_CALLERS =
  {com.facebook.katana, com.facebook.orca},
  HIDDEN_PACKAGES = {com.google.android.gms}
  (empty a set and the experiment is off).
  `BPackageManagerService` identifies the
  calling guest from the Binder calling pid's
  ProcessRecord (the lookup getPackagesForUid
  already uses; in-process engine/host calls
  have no guest record and are never
  filtered) and, for those callers only,
  answers GMS lookups as not-found:
  getPackageInfo, getApplicationInfo,
  getServiceInfo, getActivityInfo,
  getReceiverInfo, getProviderInfo,
  resolveService (null), resolveContentProvider
  (null), queryIntentServices /
  queryBroadcastReceivers (GMS entries
  filtered), queryIntentActivities (empty
  for the GMS package), getInstalledApplications
  (GMS omitted; getInstalledPackages follows
  via getPackageInfo). isInstalled() is
  deliberately NOT filtered — BindServiceCommon
  relies on it, so an unresolved GMS bind
  fails silently (0) instead of falling
  through to the real AMS. Two guest-side
  guards in `IActivityManagerProxy` close
  the remaining fall-throughs: a GMS-target
  startService from katana/orca whose
  resolution is null now returns null instead
  of invoking the real AMS (which would reach
  the phone's real GMS), and BindServiceCommon
  returns 0 for a hidden-target bind that
  reaches its real-AMS fall-through.
  BActivityManagerService untouched (§8
  rule). GSF is NOT hidden: zero gsf binds
  in the .174 report (the loop is gms-only)
  and GoogleApiAvailability's verdict keys
  on the gms package alone; vending is NOT
  hidden (the PM proxy already fakes its
  PackageInfo, and no evidence implicates
  it). Known uncovered seam (pre-existing,
  all packages): guest `queryIntentServices()`
  has no IPackageManagerProxy hook and falls
  through to the host PM —
  GoogleApiAvailability does not use it (it
  keys on getPackageInfo). Trace: `GmsHide:
  caller=.. hidden=.. query=..`, first
  occurrence per combo per process.
  Accepted risk (owner agreed): Facebook /
  Messenger may show "Google Play services
  missing" warnings or degrade GMS-dependent
  features inside those two clones.
  **First evidence to check:** install .175,
  open the Facebook clone — note any
  Play-services warning; trigger a
  notification from another account while
  the clone is open. In the .175 report:
  `GmsHide:` lines present (mechanism
  engaged); the katana/orca GmsBind REGISTER
  loop STOPPED; MqttService activity
  continues; PushRx > 0 and/or new
  NotifyPost entries = the experiment
  works. If GmsHide fires and the loop stops
  but PushRx stays 0, fbns is not falling
  back in the clone environment and the
  MQTT-liveness question (next paragraph)
  is next.
- **v1.0.174** — **Service-creation port
  completed (ApplicationInfo uid
  normalization) + stub pool 50 → 100**
  (owner's report and go-ahead 2026-11-30).
  Target: the dead per-clone notifications
  (§7 item 6). The v1.0.173 smart report
  (2026-11-30 10:52), captured while the
  owner reproduced the failure with the
  Facebook clone open, shows MqttServiceV2
  startService from katana and orca, each
  followed by the dispatcher's startCommand,
  yet PushRx = 0 and NotifyPost = 0 — no
  push is ever delivered to a guest. (The
  "startService FAILED result=null" lines
  are structural: BActivityManagerService
  .startService returns null by
  construction, success or failure alike.)
  Change 1, `HCallbackProxy.java` only
  (BActivityManagerService untouched, §8
  rule): the DualSpaceLivre
  handleCreateService port is completed.
  Their 2026-08-02 piece — create the proxy
  service manually with the existing guest
  Application, register it in both
  ActivityThread service maps, acknowledge
  with serviceDoneExecuting — was already
  ported in v1.0.168. Their 2026-07-30
  piece was missing: before proxy creation,
  `normalizeServiceApplicationInfoUid`
  copies the CreateServiceData's
  ApplicationInfo and rewrites its uid to
  Process.myUid(), so if the manual path
  ever declines and ActivityThread creates
  the service the stock way, getPackageInfo
  reuses the cached LoadedApk (with its
  Application and ContentProviders) instead
  of rebuilding a fresh one and
  re-instantiating the guest Application —
  the failure DualSpaceLivre device-verified
  on Instagram (NetworkSecurityConfig
  conflicts, InitializationProvider NPE).
  A `ProxySvc: applicationInfo uid X -> Y`
  trace fires only when a rewrite actually
  happens. Change 2: the stub (proxy)
  process pool grows 50 → 100 —
  ProxyManifest.FREE_COUNT, P50..P99 stub
  classes in all six proxy classes, and
  matching Bcore manifest declarations
  (processes :p50..:p99, content-provider
  authorities 50..99); every commercial
  cloner surveyed on 2026-11-30 declares
  100–101 stubs, and a larger pool means
  fewer process-recycling stalls for
  service-hosting processes.
  **First evidence to check:** on .174,
  open the Facebook clone and have a
  message/notification sent to it; then in
  the report check (a) any `ProxySvc:
  applicationInfo uid` lines — none at all
  means the uid mismatch never occurs on
  this device and Change 1 was inert here,
  (b) MqttTrace create→destroy lifetimes
  for MqttServiceV2, (c) NotifyPost > 0 for
  the first time. If notifications still
  never arrive, the service-creation seam
  is exhausted; suspicion moves to the
  MQTT/FBNS connection itself (§7 item 6).
- **v1.0.173** — **Guests can list gallery media
  but cannot open it — media folders exempted
  from the IO redirect** (owner's report
  2026-11-30 09:05, go-ahead the same morning).
  Device evidence: inside the Facebook clone,
  Create reel first showed "No photos on this
  device"; after the owner granted CloneMe the
  host Photos-and-videos permission the gallery
  LISTED, but selecting a video failed with
  Facebook's "Couldn't play video — An unknown
  Data source error" and a photo post failed the
  same way. Root cause, code-proven: the guest's
  MediaStore query is served by the real provider
  (listing works), but Facebook's composer opens
  the picked item by its real `_data` path, and
  `IOCore.redirectPath` rewrites every
  /sdcard//storage path into the guest's virtual
  external dir — where the real gallery files do
  not exist, so every open hits ENOENT. The one
  existing exemption was broken too: a black-tree
  hit returned the matched PREFIX (`return
  search;`), truncating .../Pictures/IMG.jpg to
  the .../Pictures directory itself (inherited
  upstream behaviour, not a local regression).
  Fix, `IOCore.java` only: (1) a black-tree hit
  now returns the original path; (2)
  `enableRedirect`'s blackRule now also exempts
  DCIM, Movies, Download, Documents and Music
  (both the /sdcard and
  /storage/emulated/<hostUserId> forms). The
  storage root and Android/ stay redirected, so
  app-private external data remains virtualised.
  Accepted trade-off, told to the owner: clones
  read/write the REAL shared media folders (that
  is what media posting needs); those folders are
  shared across clones and the host. **First
  evidence to check:** on .173, in the Facebook
  clone, post a photo and then the same AYAN
  video that failed on .172 — both must open in
  the composer. If opens still fail, the composer
  is consuming descriptors or another path form,
  and the fallback is the Blacks-BlackBox
  approach (copy/share media into the virtual
  space); see the study file's "Media access
  defect — 2026-11-30" section.
- **v1.0.172** — **Broadcast gate v2: strip
  SCREEN_ON/OFF at dynamic registration**
  (owner's go-ahead 2026-11-28 19:44). Root
  cause, proven from the .171 report + code: the
  ANR'd screen broadcasts never travel the
  virtual chain at all. Guest code registers
  receivers dynamically, and
  IActivityManagerProxy's RegisterReceiver /
  RegisterReceiverWithFeature hooks pass those
  registrations through to the REAL AMS with the
  real IntentFilter — so the system delivers
  SCREEN_ON/OFF straight into the guest main
  thread (AMS records them as
  cmp=com.example.cloner/<guest class>), and a
  busy main thread turns each delivery into a
  broadcast ANR. The .170 gate points
  (ProxyBroadcastReceiver, BActivityThread.
  scheduleReceiver) guard only the virtual chain
  and remain as a second layer. v2: both
  registerReceiver hooks strip ACTION_SCREEN_ON /
  ACTION_SCREEN_OFF from the filter before it
  reaches the real AMS — a filtered copy
  preserving other actions, categories, data and
  priority; if nothing remains, the registration
  is skipped and null returned. Trace:
  `BcastGate:`.
- **v1.0.171** — **Emergency revert of the
  FileSystemHook installation** (owner's report
  2026-11-28 19:21, minutes after installing
  .170: "আগে যা চলত এখন Open ই হয়না" — Facebook
  and other clones no longer open AT ALL). The
  broadcast gate from .170 is unchanged; only the
  DobbyHook-on-libc-open/open64 installation is
  removed, restoring FileSystemHook.cpp to its
  pre-.170 (upstream) state. Lesson recorded in
  §7: never ship a libc-level hook without
  on-device testing. Installs as an update over
  .170 (versionCode 156), so clones/logins are
  preserved.
- **v1.0.170** — **Broadcast gate + FileSystemHook
  installed** (owner's .169 verdict 2026-11-28
  18:53: popup STILL comes; he chose the
  dead-hook audit first, then approved
  "gate + FileSystemHook" together). Evidence:
  the .169 report — 8 fresh broadcast ANRs, ALL
  on SCREEN_OFF/SCREEN_ON; residency (.169)
  cannot help because the cascades strike
  processes of the same space while their main
  threads sit blocked 6–7s in their own work
  under swap pressure. (A) **Broadcast gate**:
  ACTION_SCREEN_ON / ACTION_SCREEN_OFF are no
  longer delivered to guests at all. Two points:
  `ProxyBroadcastReceiver.onReceive` (in :black)
  finishes and returns before any fan-out — the
  downstream-chained PendingResult was why :black
  itself kept ANR'ing after .166 — and
  `BActivityThread.scheduleReceiver` finishes
  the chain and returns BEFORE bindApplication,
  so a screen broadcast never cold-wakes a guest
  and never waits on its main thread. Guest
  screen-event receivers do no user-visible work
  (analytics/reconnect nudges; apps reconnect on
  launch/network change) — the accepted
  trade-off, told to the owner: a sleeping
  clone's message connection may wait until the
  app is opened. Trace: `BcastGate:`. (B)
  **FileSystemHook installed** (cpp): init() only
  resolved orig_open/orig_open64 via xdl_sym for
  the family's whole history (upstream #89); it
  now DobbyHooks both (trampoline kept only on
  success), so the written replacements — ENOENT
  for resource-cache/@idmap/.frro/systemui opens
  — finally run. No openat hook (none was ever
  written). Expected gain is guest resource-crash
  reduction; NO popup claim is made for (B).
- **v1.0.169** — **One-foreground-space
  residency** (owner's verdict 2026-11-28 12:51:
  the popup STILL comes repeatedly on .168; he
  approved this round the same hour). Evidence:
  the .168 report's AnrExit section — 5 fresh
  broadcast ANRs on SCREEN_OFF/SCREEN_ON in one
  minute (12:49–12:50), FOUR processes (:p2, :p0,
  :black, :p1) ANR'ing on the same screen-off
  sequence, the :p0 Facebook-clone process at
  ~790 MB RSS. The broadcast/service fixes
  (.166/.168) cannot cure ANRs in a process that
  is frozen under memory pressure or mid-restart;
  the ranked list's residency item (§7.5) is the
  remaining lever. Port of DualSpaceLivre's
  pattern, adapted because BAMS is untouchable
  here: (1) `BProcessManagerService.killAllByUserId`
  + `getRunningUserIds` (their names/recipes);
  removal uses our record.buid map key directly
  (our lineage stores the full uid there — cf.
  killAllByPackageName); notifications are NOT
  deleted (v1.0.167 rule — DSL deletes them, we
  deliberately differ) and user data is untouched,
  so a parked space cold-reopens intact.
  (2) `BProcessManagerService.onSpaceForeground`:
  a generation-guarded run on a daemon "SpacePark"
  scheduled executor fires 2000ms after a space
  switch (DSL PROCESS_FLUSH_GRACE_MS) and parks
  every other running user. (3) Trigger:
  `ActivityStack.startActivityLocked` calls
  onSpaceForeground(userId) after a successful
  resolve — DSL triggers inside their BAMS; ours
  is the equivalent editable seam in :black.
  DSL's clearAllTasks/stopAll pre-steps are NOT
  ported (that state is BAMS-owned here); process
  death cleans service records via the existing
  onProcessDie paths, as in DSL's own kill step.
  Trace: `ParkTrace:` (parking run + per-process
  kill lines). Expected trade-off, told to the
  owner in advance: background spaces cold-reopen,
  and a parked space's messages wait until it is
  opened again (the last-used space stays awake).
- **v1.0.168** — **Proxy-service creation the
  DualSpaceLivre way + the report in named parts**
  (owner's verdict 2026-11-27 19:51: the popup
  STILL comes on .167, "same as before"; he ordered
  this build at once). Two workstreams:
  (A) **createProxyService port**
  (`HCallbackProxy`, plus two BlackReflection
  additions: `ActivityThread.mServices/
  mServicesData` and
  `IActivityManager.serviceDoneExecuting`; BAMS
  untouched). Until now a CREATE_SERVICE for one
  of our own proxy services fell through to
  ActivityThread's stock path, which resolves the
  proxy's LoadedApk against the GUEST's bound
  package — it can build a second LoadedApk and
  instantiate the guest Application again (Meta
  apps' one-per-process singletons and network
  config cannot survive that), and the proxy
  service stays in AM's "executing" state until a
  false service ANR fires — a popup seam and the
  leading suspect for WhatsApp's bind-without-
  start (§7.3; its .167 report verdict is still
  "bind হয়েছে, কিন্তু অ্যাক্টিভিটি শুরু হয়নি").
  Now the proxy Service is created directly,
  attached with the EXISTING guest Application,
  registered in both ActivityThread service maps,
  and acknowledged via serviceDoneExecuting.
  Any failure returns false and the stock path
  runs exactly as before. Traces: `ProxySvc:`
  (created / maps unavailable / FAILED) in the
  init trace; keyword added to the report lists.
  (B) **Report in named parts** (owner's spec,
  2026-11-27 19:49–19:50 — his phone's copy
  truncates at exactly 20,000 chars, so full
  pastes arrived cut and the decisive sections
  were lost): the Smart Report dialog now lists
  named parts split on the report's own section
  headers, each part capped at ~9,000 chars with
  its own Copy button (the pasted part carries a
  "Part N/M" header line), plus a **Share file**
  button that shares smart_report.txt as a real
  file via a new FileProvider
  (`${applicationId}.fileprovider`, cache-path).
  Workflow: Muse asks for a part by name/number;
  the owner sends only that part.
  **First evidence to check:** the owner's popup
  count on .168; whether WhatsApp now starts an
  activity; `ProxySvc:` lines in the .168 report
  (created for katana/orca/whatsapp services, no
  FAILED); and a part-copy arriving whole.

## 7. Open problems (start here)

1. **Chrome clone — two layers.** (a) **Bind-time abort (targeted in
   v1.0.188, verdict pending):** since the v1.0.180-era reports the clone
   did not open AT ALL — it died mid-bind in `LinkerJni.nativeLoadLibrary`
   with Chromium's JNI Zero hash check ("JNI Zero multiplexing hashes do
   not align"; the exception was named by the v1.0.183 capture, the fix
   and full evidence chain are in the §6 v1.0.188 entry: `fixJar()` was
   stripping the shared library / Trichrome APK out of the guest's
   ApplicationInfo). First evidence: `ChromeLibs188:` lines, no new
   Chrome crash file, Chrome's trace reaching onResume, and the owner
   opening the clone and loading a page. (b) **Renderer deaths while
   browsing / on YouTube (older, still open):** the browser process
   stays alive, but tab renderers die (`primaryMainFrameRenderProcessGone`,
   termination status 0; native `_exit(0)` traces from `ChildProcessMain`).
   Long-standing across many versions; mitigations exist (RELRO nulling,
   `--no-sandbox`, keep-alive on unbind/destroy) but the churn persists.
   **Already tried — do not repeat blindly:** RELRO blocking/nulling
   (v1.0.80s), `--no-sandbox` append (v1.0.84), child keep-alive on
   unbind/destroy (v1.0.132), `KeepChildProcessAfterIPCReset` enable-features
   merge (v1.0.139 — whether the flag truly reaches the child was unverifiable
   until the v1.0.143 `ChromeArgs:` line). A v1.0.127 experiment proved the
   parcel rewrite itself is NOT the cause (untouched forward dies identically).
   **First evidence to check in a v1.0.143+ report:** the `ChromeArgs:` line —
   does the child actually receive `KeepChildProcessAfterIPCReset` in
   `--enable-features`? If yes and renderers still die, that flag does not
   cover this exit family; say so plainly and weigh effort vs. a work-profile
   second Chrome for this one app.
2. **Facebook → Messenger handoff — FIXED in v1.0.149, verified
   2026-11-23.** Root cause was the missing `queryIntentActivities`
   hook (fell through to the real PM, where virtual apps are invisible).
   Device proof: PMCheck found=true in both directions (katana→orca
   13:06:31, orca→katana 13:05:46), `CrossClone:` fired on the owner's
   Messages tap (13:09:59), and the owner confirms Messenger opens.
   Remaining nuance: the first open after a LOW_MEMORY kill wave is
   slow (full cold start of the Messenger process); that is the
   memory-pressure problem in item 5's family, not a handoff defect.
   The **wrong-process launch** behind the 2026-11-22 16:12:34 katana
   crash is likewise guarded in v1.0.149 (HCallbackProxy package guard
   + `launch assigned` traces); no LAUNCH MISMATCH lines and no fbApp
   crash repeat in the 2026-11-23 reports. (v1.0.142's
   chooseBestActivity tie→first-match change and StartActivity
   cross-clone rescue remain in place, harmless.)
3. **Several other apps don't open properly** (WhatsApp / Gemini / Google-app
   class, per the user). Take them one at a time, evidence first (a report
   from a build whose verdicts can be trusted — v1.0.142+), and remember the
   rule in §5: the user's experience outranks the trace.
   **WhatsApp corroborated (v1.0.154 report, 2026-11-24):** its trace
   verdict reads "bind হয়েছে, কিন্তু অ্যাক্টিভিটি শুরু হয়নি" — bind
   completes but no activity ever starts, matching the owner's
   "খোলে না". (For Meta apps that same verdict text was once a report
   artifact — §6 v1.0.142 — but for WhatsApp no onResume marker exists
   either, so treat it as real until a device test says otherwise.)
   **Update (v1.0.168, 2026-11-27):** the
   DualSpaceLivre createProxyService port (§6)
   targets exactly this seam — proxy-service
   creation could previously rebuild the guest
   Application. Pending the owner's device test:
   does WhatsApp open now?
   **Update (.168 report, 2026-11-28):** the
   summary trace STILL reads bind-without-start
   for WhatsApp — the createProxyService port did
   not change the trace picture; the owner's own
   device word on .168 WhatsApp is still pending.
4. **Google Photos clone** opens but crashed on a tap with
   `SecurityException: Package ... does not belong to <uid>` from
   `ICrossProfileApps.getTargetUserProfiles` (same calling-UID family as the
   v1.0.141 provider issue; there is no cross-profile proxy yet).
5. **CloneMe main-process ANR** ("CloneMe isn't responding"; the owner
   taps Wait and it later returns). Seen 2026-11-23 03:47 (crash file)
   and ~13:12 (owner-confirmed dialog, NO crash file) — both times while
   many heavy clones were restarting at once under memory pressure
   (INIT_FAILURE restarts on SCREEN_ON/OFF broadcast deliveries +
   LOW_MEMORY kills across the stub pool).
   **Update (2026-11-27):** the owner's verdicts
   on .166 AND .167 are both POPUP STILL COMES
   ("same as before", 19:51) — .166's broadcast
   round did not cure it on his phone. v1.0.168
   attacks the false-service-ANR seam (§6); if
   the popup persists on .168, the remaining
   ranked candidates are the one-foreground-space
   residency policy and the dead-hook audit (now
   including the native layer — NewBlackbox #89:
   FileSystemHook replacements are defined but
   never installed). **Update (2026-11-28):** the
   popup DID persist on .168 — owner's verdict
   12:51, and the .168 report's AnrExit section
   shows 5 fresh broadcast ANRs on SCREEN_OFF/
   SCREEN_ON within one minute (12:49–12:50),
   four processes (:p2/:p0/:black/:p1) ANR'ing on
   the same screen-off sequence, :p0 (Facebook
   clone) at ~790 MB RSS. v1.0.169 implements the
   residency policy (§6); the dead-hook audit
   (incl. the native layer) is the next remaining
   candidate. **Update (2026-11-28 evening):** the
   owner's .169 verdict is POPUP STILL COMES
   (18:53), and the .169 report (11 parts) shows
   8 fresh broadcast ANRs on SCREEN_OFF/SCREEN_ON
   — residency did not cure it: the cascades
   struck processes of the SAME space (plus both
   spaces' GMS), :p0 at ~952 MB RSS, three
   LOW_MEMORY deaths (:p4/:p5/:p6) between the
   cascades, and MainStallStack shows the katana
   main thread blocked 6–7s in its own work when
   SCREEN_OFF arrived. The dead-hook audit
   (owner's choice; done 2026-11-28, full text in
   the study file) found 7 dead Java injectors +
   FileSystemHook dead verbatim — all family-wide,
   none explains the ANRs. v1.0.170 therefore
   implements the broadcast gate and installs
   FileSystemHook (§6). **Update 2 (2026-11-28
   ~19:44):** the owner's .171 verdict — popup
   STILL comes (rarely inside Facebook now, mostly
   at app switching) — and the .171 report's
   AnrExit (4 fresh SCREEN_ON/OFF broadcast ANRs)
   plus a code read proved the gate guarded the
   wrong door: those broadcasts are DYNAMIC
   registrations by guest code, passed through to
   the real AMS by IActivityManagerProxy's
   registerReceiver hooks, so the system delivers
   them straight into guest main threads. v1.0.172
   strips the two actions at that registration
   point (§6). v1.0.150 added `MainStall:`
   tracing only (watchdog writes one trace line per stall episode at
   >4 s blocked) — **no cure is claimed**. The launch path already runs
   off the main thread (v1.0.131). The 2026-11-23 18:58 report shows
   the stalls at ~6,004–6,009 ms on a ~10-minute cadence (17:07 /
   17:17 / 17:28 / 17:38) in the host main process, plus :black
   INIT_FAILURE deaths on SCREEN_ON (18:58:06) and SCREEN_OFF
   (18:38:47) broadcast wakes. v1.0.152 adds `MainStallStack:` frames
   to each stall episode, `BlackWake:`/`BlackInit:` tracing for the
   wake deaths, and widens the init catches to Throwable (see the §6
   v1.0.152 entry). **First evidence to check:** the MainStallStack
   frames — the cadence smells like a periodic job and the frames
   should name the blocking code path — and whether :black still
   dies on screen wakes (any BlackInit line names the throwable).
   Do not promise to fix the LOW_MEMORY deaths themselves — with
   ~150 MB per stub and many heavy clones resident, LMK reaping cached
   stubs is Android behaving normally. **Update (v1.0.153):** the
   v1.0.152 device window DID run (19:15–19:23), but its report was
   cut by the report builder's 20,000-char cap before any
   MainStallStack line (see §6 v1.0.153) — the stack evidence is
   still outstanding; read it from the first v1.0.153 report or its
   smart_report.txt, where the MainStall section now sits early.
   **Update (v1.0.154):** that report arrived (2026-11-23 20:47)
   and the stack names the culprit exactly: the guest-service
   UNBIND path making a synchronous provider call to :black on
   the main thread (FutureTask.get, ~6 s timeout — full chain in
   the §6 v1.0.154 entry). v1.0.154 fixes that path with a
   cached-only binder lookup (`UnbindSvc:` trace) and leaves
   getService() untouched for all other callers. **First evidence
   to check:** UnbindSvc lines in the next report, and whether
   the ~6 s / ~10-min MainStall cadence is gone; if a stall
   remains, its MainStallStack names the NEXT blocking path —
   do not assume unbind was the only one.
   **Update (v1.0.154 report + owner verdict, 2026-11-24):**
   the unbind fix is proven (UnbindSvc cached=true ×14, zero
   cached=false, old stack gone) — and the popup STILL came
   many times on .154 (owner, 01:45). Do not call the ANR
   fixed. The symptom has also sharpened: it strikes at
   LAUNCH time, not idle mid-use — after a Messenger→Facebook
   shared-link handoff the FB clone stayed partially
   responsive (feed scrolled) while heavy launches (Reels/
   video open) stalled. v1.0.155 instruments exactly that:
   2 s guest-process stall capture with repeat samples + fg
   tags, and LaunchTime/SlowLaunch per-activity timing (see
   §6). **First evidence to check:** :pN MainStall samples
   and SlowLaunch lines in the next report, read against the
   owner's own popup count.
   **Update (v1.0.155 report + v1.0.156, 2026-11-24):** the
   .155 window (~20 min) added NO new MainStall lines (total
   still 21, all pre-.155) and launches were fast — but the
   window is too short to conclude anything. The second
   .154 report (13:12) captured a REAL ANR (04:46:08) with
   the next root cause in full: the STARTUP chain —
   doCreate → ensureBlackProcessInitialized →
   isBlackProcessRunning blocking the host main thread
   6,003 ms, while :black's own main thread blocked
   6,006 ms reading package confs in Settings.scanPackage
   (100-byte read buffer in FileUtils.toByteArray).
   Process restarts are frequent under the LOW_MEMORY
   churn, so this startup block is the leading explanation
   for the popup returning again and again. v1.0.156
   targets all three legs (async ensure + cached check,
   8 KB read buffer, async guest unbind — see §6).
   **First evidence to check:** BlackInitAsync lines,
   absence of new ~6 s startup MainStall entries across a
   long window with restarts, and the owner's popup count.
   **Update (v1.0.156 report + owner verdict, 2026-11-25):**
   .156's three legs are live (BlackInitAsync, UnbindSvc
   cached=true ×12) and the startup MainStall entries in
   the old doCreate/scan stacks are gone — but the popup
   STILL returns (owner, 10:32), and the report shows why:
   :black still died INIT_FAILURE on SCREEN_OFF (09:48:54)
   and SCREEN_ON (10:04:05) broadcast wakes, and its main
   thread blocked 6,011 ms in the one heavy startup step
   .156 did not touch — BroadcastManager.startup's
   synchronous registerReceiver loop (called from
   BAMS.systemReady inside SystemCallProvider.onCreate,
   i.e. during :black process init). v1.0.157 defers that
   registration to a background thread (see §6) — the
   wake itself is legitimate and kept; the init weight
   was the failure. **First evidence to check:**
   `BcastReg: deferred done` lines, no new :black
   BroadcastManager-stack stalls, INIT_FAILURE wake
   deaths gone/reduced, and the owner's popup count.
   **Update (v1.0.157 report + owner verdict,
   2026-11-25):** .157's fix is proven for :black
   (BcastReg deferred registration; :black survives
   both screen wakes; the old 6 s BroadcastManager
   stack is gone; no crashes; fast launches) — and
   the popup STILL came (owner, 17:37). The failure
   has moved into the GUEST processes: :p0 died
   INIT_FAILURE on the SCREEN_OFF wake (17:31:38,
   ~1 GB rss, amid LOW_MEMORY kills), and the only
   two MainStalls (~2 s, :p2) name the guest startup
   path — HookManager.injectAll's annotation scan
   during attachBaseContext, and the
   areServicesAvailable latch park during doCreate.
   v1.0.158 cuts the guest budgets on those waits
   (latch 6 s → 1.5 s, NativeCore.init wait 8 s →
   3 s, guests only) and adds SvcWait / HookInit
   traces (see §6). **First evidence to check:**
   SvcWait + HookInit lines in the next report, any
   :pN INIT_FAILURE entries on screen wakes, and the
   owner's popup count. If HookInit shows injection
   now dominates the guest init window, .159 goes
   after the injection cost itself. The popup is
   still OPEN — narrowed to the guest wake path,
   not fixed.
   **Update (v1.0.158 verdict + .159 report + v1.0.160,
   2026-11-26):** the owner reports the popup on .158
   is reduced to OCCASIONAL ("মাঝে মাঝে ডিস্টাব দেয়")
   but the app also HANGS at times — not fixed. The
   .159 report (2026-11-26 16:21) then stack-proved
   the remaining all-day stall: the PACKAGE_ADDED/
   REMOVED receiver running a full package scan on
   the main thread (conf read + an unconditional
   whole-package save per package). v1.0.160 moves
   that scan to a background thread and makes the
   save conditional (see §6). **First evidence to
   check:** PkgScan traces, no scan-path MainStall
   stacks, and the owner's popup count on .160.
   **Update (v1.0.160 verdict + v1.0.161, 2026-11-26):**
   the owner reports the popup STILL comes on .160.
   Its report shows no new MainStall after install,
   but :black still dies INIT_FAILURE on screen
   wakes — because the same full package scan still
   ran synchronously inside :black's process init
   (BPackageManagerService.systemReady, called from
   SystemCallProvider.onCreate during binding).
   v1.0.161 defers that scan to a PmReady background
   thread with a ready latch for its two ordered
   consumers (BroadcastManager registration,
   BlackBoxSystem pre-install). **First evidence to
   check:** PmReady traces, :black wake deaths in
   the death-records section, and the owner's popup
   count on .161.
   **Update (v1.0.161 report + owner verdict,
   2026-11-27):** the owner reports the popup on
   .161 comes **exactly as before — NOT fixed** —
   and its report (09:18, the first with clones
   actually opened) shows why the hunt continues:
   MainStall = 0 in the window, yet :black STILL
   died INIT_FAILURE on SCREEN_OFF (09:16:11) and
   SCREEN_ON (09:18:24), with :p0/:p1/:p2 dying on
   the same SCREEN_OFF. The PmReady deferral did
   not cure the wake-death, and no existing trace
   says which init stage dies. v1.0.162 is a
   tracing-only build for exactly that question:
   `BlackStage:` begin/done lines around every
   :black startup stage (provider onCreate,
   BlackBoxSystem.startup, each systemReady, the
   PmReady scan/resolver, BcastReg, PreInstall),
   in a dedicated report section. **First evidence
   to check:** the BlackStage section against the
   death records — the stage with a begin but no
   done at a wake death is the next fix target;
   plus the owner's popup count on .162.
   **Update (v1.0.162 report + owner verdict,
   2026-11-27):** the owner reports the popup on
   .162 STILL comes repeatedly — NOT fixed. The
   .162 report's BlackStage shows two clean :black
   startups (no init stage hangs in that window),
   but its MainStallStack names a new guest-side
   blocker: katana's main thread parked 4–7 s in
   the framework's ShortcutManager.requestPin
   Shortcut future-wait after a tap, with a real
   ANR captured in :p1 — because
   IShortcutManagerProxy swallowed the pin request
   without ever firing the IShortcutCallback that
   completes the framework's future. v1.0.163
   completes that callback immediately with false
   (fail fast; see §6). **First evidence to
   check:** PinShortcut completed=true lines, no
   repeat of the requestPinShortcut stack, and
   the owner's popup count on .163. The :black
   wake-death question stays open (BlackStage
   showed clean startups in the .162 window; the
   10:44 restart's reason was not in the pasted
   excerpt).
   **Update (v1.0.163 report + owner verdict +
   v1.0.164, 2026-11-27):** the .163 report (11:34)
   shows the pin-shortcut fix working — that stack
   is gone from the .163-era MainStall samples and
   there is no new crash file — and the owner
   reports the popup STILL comes on .163 (11:37).
   The same report's stacks name the next blocker:
   a guest main thread parked 4697 ms in the
   stopServiceToken binder transact into :black
   (Chromium ChildProcessService.onBind →
   Service.stopSelf). v1.0.164 makes that call
   fire-and-forget: BActivityManager.stopServiceToken
   dispatches to a single-thread background
   executor and returns immediately (`StopSvcToken:`
   traces; see §6). **First evidence to check:**
   StopSvcToken queued/done pairs, no repeat of
   the stopServiceToken stack, and the owner's
   popup count on .164.
   **Update (v1.0.164 report + owner verdict +
   v1.0.165, 2026-11-27):** the owner reports the
   popup STILL comes repeatedly on .164 — while
   its report recorded ZERO new MainStall lines in
   the same window. That trace/verdict mismatch is
   now the problem statement. Two code facts
   reframe it: the ANR dialog's "CloneMe" label is
   the package label shared by main, :black and
   every :pN process, so it never named the
   ANR'ing process; and the existing watchdog
   (which DOES run in the host main process — it
   caught the .152-era host stalls) samples too
   coarsely there (4 s threshold / 3 s cycle /
   crash file at >8 s) to guarantee a line for a
   dialog the owner dismisses at ~5 s. The host
   UI layer re-read found no main-thread blocker
   (all heavy work is on Dispatchers.IO).
   v1.0.165 therefore ships attribution, not a
   guess: a host-only HostStall watchdog (2 s,
   full main-thread stack + host foreground
   activity) and an AnrExit report section (the
   system's own REASON_ANR records with process
   names + the newest ANR's system trace
   excerpt), plus the one-paste report trim (see
   §6). **First evidence to check:** the AnrExit
   processName(s) from a popup window — that name
   decides where round 8 aims.
   **Update (FULL .165 report + v1.0.166,
   2026-11-27):** the AnrExit evidence arrived
   complete (via Google Doc — chat pastes truncate;
   the full report is 61,978 chars) and it is
   unambiguous: **5 system ANR records, ALL
   broadcast ANRs on SCREEN_ON/OFF** — :black ×3
   (ProxyBroadcastReceiver), :p1 (guest GMS
   receiver), :p0 (Facebook guest receiver). The
   popup is the broadcast path, not the host UI.
   v1.0.166 (see §6) fixes the three proven seams
   without touching BActivityManagerService:
   BroadcastManager's timeout moved from :black's
   main looper to a dedicated executor (the safety
   net could not run while the main thread was
   blocked — the central hole), ProxyBroadcast
   Receiver's fan-out moved off the receiver
   thread, and BActivityThread's scheduleReceiver
   catch now finishes the broadcast; plus the
   64-job proxy cap and the getRunningAppProcesses
   self-entry guarantee. **First evidence to
   check:** .166 report AnrExit after screen
   on/off cycles (expect NO new broadcast ANRs)
   + the owner's popup verdict.
   **Update (v1.0.187, 2026-12-03):** the
   idle/Doze face of this family is now the
   dominant one — the 2026-12-03 reports show
   mass SIGNALED kills at 21:05 and 21:16
   while the phone sat idle (guest_death
   225) and a GMS-guest ANR on a Doze
   broadcast. v1.0.187 ports NewBlackbox
   PR #75's dead-clone recovery (bounded
   initLock wait, kill() pid resolution,
   dead-task pruning — see §6). It does not
   claim to stop LMK itself; it targets the
   aftermath — launches hanging on dead
   records and stale tasks returning as
   black screens. **First evidence to
   check:** .187 report guest_death rate
   across idle periods + relaunch behaviour
   after idle kills + the owner's verdict.
6. **Per-clone notifications unreliable — pinned symptom: the Facebook
   clone (com.facebook.katana) receives NO notifications at all, while
   the ORIGINAL Facebook app (outside CloneMe) notifies normally**
   (owner, 2026-11-23; total absence — not delay, not misattribution —
   and the fault is clone-side only). **Trace verdict (v1.0.150,
   two reports, 2026-11-23): never-posts.** NotifyPost = 0 across
   all clones while NotifyCancel fires normally — katana never
   calls notify() inside the clone, though its in-app bell badge
   shows 6 unread (server fetch on open works). **Investigation
   (v1.0.151, code-proven; full detail in the §6 v1.0.151 entry):**
   the post path itself is sound (proxy → BNotificationManager
   Service → real NotificationManager under the host package).
   Real-GMS FCM is structurally unreachable for clones — GMS
   dispatches FCM as a package-targeted broadcast and AMS delivers
   those only to the real package. The only possible route is the
   guest GMS clone's own MCS connection dispatching inside the
   env; whether that connection is alive is the remaining unknown.
   v1.0.151 fixed a separate real break found on the way (raw
   system broadcasts to guest MANIFEST receivers were silently
   dropped by ProxyBroadcastReceiver — now forwarded) and added
   PushRx/PushBcast/PushSvc/NotifyChannel tracing + a PushTrace
   report section to isolate the push chain to one hop.
   **First evidence to check:** the PushTrace section of the next
   report. PushBcast from=com.google.android.gms present = guest
   GMS dispatches FCM inside the env (then check PushSvc/Notify
   Post downstream); ALL push lines zero = nothing push-shaped
   ever moves inside the env — guest GMS checkin/MCS is dead or
   katana registered with the real GMS, and effort should go to
   the guest GMS's liveness (its own traces/PMCheck activity),
   not to the notification path. Also check NotifyChannel for
   katana: no line = its notification subsystem never even
   initialized in-clone. **Update (2026-11-23 18:58 report):** the
   FCM branch is now confirmed dead (PushRx=0, PushBcast=0), but
   NotifyChannel=21 (katana's subsystem initialized) and
   PushSvc=14 (its MQTT service starts repeatedly) — the MQTT
   channel is the last untried in-env route. v1.0.152 adds
   `MqttTrace` (AMS start/stop + guest create/startCommand/
   destroy) to measure that service's lifetime. **First evidence
   to check:** MqttTrace lifetimes for
   com.facebook.mqtt.service.MqttServiceV2 — long create→destroy
   gaps mean the service (and plausibly its connection) lives;
   rapid create/destroy cycling means it crash-loops under the
   same memory pressure and MQTT cannot carry pushes either.
   **Update (v1.0.153):** the v1.0.152 window showed MqttTrace
   startService/startCommand lines (19:16:15, ×7) but the report
   itself was truncated by the 20,000-char cap before the
   MqttTrace block (see §6 v1.0.153) — create→destroy lifetimes
   are still unmeasured and this evidence is still outstanding;
   read it from the first v1.0.153 report's early PushTrace
   section or its smart_report.txt. **Update (v1.0.153 report,
   2026-11-23 20:47):** MqttTrace now measures the service:
   katana + orca MqttServiceV2 create/startCommand fire in
   bursts (PushSvc=48 cumulative) — the MQTT services DO
   start — but the processes hosting them keep dying in
   broadcast-wake INIT_FAILUREs (SCREEN_OFF and idle-mode
   wakes hitting :black and the stub processes, 20:25–20:36),
   so no MQTT connection survives long enough to deliver.
   Notifications are now a PROCESS-SURVIVAL problem, not a
   notification-path problem. v1.0.154 attacks the wake
   deaths (ProxyBroadcastReceiver Throwable guard +
   BlackInitFail capture on the receiver and guest-bind
   paths; see §6). **First evidence to check:** BlackInitFail
   lines and whether INIT_FAILURE wake deaths drop in the
   next report; if the processes survive, re-read the
   MqttTrace create→destroy lifetimes — long lifetimes with
   NotifyPost still 0 would move suspicion to the MQTT
   connection itself.
   **Update (v1.0.154 report, 2026-11-24 01:38):** deaths in
   that window were one synchronised SIGNALED wave (app
   restart-like), LOW_MEMORY on :p3/:p7, and ONE INIT_FAILURE
   (:black, SCREEN_ON, 00:47:49) whose build attribution is
   uncertain (the owner was mid-Y17-flash until 00:33; .154's
   install time is unconfirmed, and the pasted report was
   truncated before any BlackInitFail section). NotifyPost
   still 0, NotifyCancel 51. Unresolved: whether the receiver
   guard changed wake deaths at all — needs a clean .154+
   window with the smart_report.txt file, not a paste.
   **Update (v1.0.159, 2026-11-25):** the owner ordered the
   notifications fix directly. The code re-trace (§6 v1.0.159)
   proved the shape of the dead end: GMS **is** cloned in
   katana's user slot (PMCheck only prints for virtually
   installed targets, and gms shows found=true), so katana's
   GMS-availability checks pass against the guest GMS and it
   registers for FCM instead of falling back — but whether
   that registration bind reaches the guest GMS, silently
   fails (BindServiceCommon returns 0 with no trace), or
   falls through to the real AMS was unobserved, as were
   the guest GMS's own service starts and the non-c2dm
   action of the firebase-iid thread's first-registration
   broadcast (proven to exist by the v1.0.156 crash).
   v1.0.159 is a tracing-only build for exactly those three
   hops: `GmsBind:` (bind outcomes to gms/gsf targets),
   `FcmReg:` (registration broadcasts beyond the c2dm
   trio), `GmsSvc:` (startService to Google packages,
   incl. from guest GMS itself), plus MQTT-class binds
   folded into `MqttTrace:`. No fix is claimed — the
   candidate fixes (PM lie to force MQTT fallback,
   MQTT keep-alive, c2dm routing) were all weighed and
   none is provable yet; see the §6 entry for the
   reasoning. **First evidence to check:** the PushTrace
   section of the first .159 report — GmsBind outcome
   for katana decides the next build: virtual → guest
   GMS liveness work (pair with GmsSvc from=gms and
   the gms bind markers); failed0 → the bind path
   itself, component named in the line; no GmsBind and
   no FcmReg at all → katana attempts nothing
   FCM-shaped in-clone and suspicion moves to its
   in-app push arming (e.g. its own settings/token
   state), not to transport.
   **Update (v1.0.161 report, 2026-11-27 09:18 —
   the first report with clones actually opened;
   owner verdict the same morning: notifications
   STILL never arrive):** the .159 evidence finally
   landed. GmsBind outcome=virtual — katana's c2dm
   REGISTER binds reach the guest GMS (never
   failed0); the guest GMS is alive (GmsSvc lines);
   MqttServiceV2 starts repeatedly (PushSvc /
   MqttTrace); 27 notification channels exist for
   katana user 0. But FcmReg = 0, PushRx = 0, and
   NotifyPost = 0 — no REGISTRATION result and no
   RECEIVE ever reaches a guest, and katana never
   posts. The unobserved hop is now precise: does
   anything get DELIVERED into a guest process?
   v1.0.162 traces exactly that —
   `FcmReg: delivered` at BActivityThread
   .scheduleReceiver for REGISTRATION/RECEIVE
   intents, plus `MqttTrace: startService FAILED`
   for virtual MQTT starts that return null.
   **First evidence to check:** FcmReg delivered
   lines in the next report (present → the break
   is inside the guest receiver/Firebase handling;
   absent → the guest GMS never dispatches, and
   its MCS/checkin liveness is the target), and
   NotifyPost, still the bottom line.
   **Update (v1.0.167, 2026-11-27):** the attainable
   half of this problem is addressed - see §6: the
   silent drop in BNotificationManagerService is
   removed (layered package resolution + NotifyDrop
   trace), guest notification icons are made
   self-contained VA-style (NotifyFix), a guest
   process's death no longer cancels its
   notifications (the deletePackageNotification
   call moved from onProcessDie to the uninstall
   paths), getActiveNotifications returns the
   space-local empty result, and GuestDeath tracing
   records every guest death. Still open and NOT
   solved by .167: whether katana's MQTT connection
   stays alive long enough to receive at all
   (liveness - the GuestDeath data is the evidence),
   and real FCM (architecturally impossible for
   clones - do not retry). First evidence: the
   owner messages the Facebook clone with the clone
   recently opened; then the .167 report's
   NotifyPost/NotifyFix/GuestDeath lines.

   **Update (v1.0.173 report, 2026-11-30 10:52 —
   the first report captured while the owner
   reproduced the failure live, Facebook clone
   open):** MqttTrace shows MqttServiceV2
   startService from katana (10:49:20, 10:50:47)
   and orca (10:49:05), each followed by the
   dispatcher's startCommand — the starts are
   delivered to the stub — yet PushRx = 0 and
   NotifyPost = 0 across the whole window:
   nothing is ever delivered to a guest. (The
   "startService FAILED result=null" lines are
   structural, not per-start failures:
   BActivityManagerService.startService always
   returns null by construction.) v1.0.174
   responds on the service-creation seam (see
   §6): the DualSpaceLivre handleCreateService
   port is completed with the ApplicationInfo
   uid normalization, and the stub pool grows
   50 → 100 so service-hosting processes
   recycle less. **First evidence to check:**
   the .174 report — `ProxySvc: applicationInfo
   uid` lines (whether the mismatch fires on
   this device at all), MqttTrace
   create→destroy lifetimes, and any
   NotifyPost > 0.

   **Update (v1.0.174 verdict + v1.0.175,
   2026-11-30):** the owner's verdict on .174
   is "still no notifications, same as
   before", and the .174 report contains no
   `ProxySvc: applicationInfo uid` lines at
   all — the uid mismatch does not occur on
   this device and the service-creation seam
   is exhausted. The same report pins the
   loop precisely: GmsBind x350 of c2dm
   REGISTER binds from katana (incl. :fbns)
   and orca into the guest GMS, FcmReg = 0,
   PushRx = 0, NotifyPost unchanged.
   v1.0.175 therefore runs the PM-lie
   experiment weighed since .159: GMS is
   hidden from the katana/orca guests
   (GmsHidePolicy) so fbns falls back to its
   MQTT channel — see §6 v1.0.175 for the
   mechanism, the gsf/vending decisions, and
   the evidence checklist.

   **Update (v1.0.177 verdict + v1.0.178,
   2026-11-30):** .177's fast-fail flipped
   detection (owner's 13:05 screenshot: katana
   itself posted the "Google Play services
   missing" warning; the REGISTER loop is gone
   from the traces; :fbns alive, MQTT service
   starts) but the owner's message test FAILED
   — a real message from another account to
   the background-resident Facebook clone
   produced no notification. Decisive
   side-finding: the .175 server-side hide
   NEVER engaged (zero `GmsHide:` lines in all
   .176/.177 reports); its pid-based caller
   identification does not resolve on this
   device. v1.0.178 moves the same policy into
   the guest-side IPackageManagerProxy
   (`pm178-` trace prefix) and adds session
   reports — see §6 v1.0.178. **First evidence
   to check:** `GmsHide:` pm178- lines, then
   the owner's repeat message test.

   **Update (v1.0.178 verdict + v1.0.179,
   2026-11-30):** the owner's .178 message
   test FAILED again, but the 13:36 launch
   report reframed the problem: `PMCheck`
   lines (prefix is case-sensitive `PMCheck:`)
   show katana's getPackageInfo(gms) already
   returned null on .177 — detection was
   flipped all along; the .178 pm178 hooks
   never fired because katana did not re-query
   PM for gms in that window. The remaining
   seam is residency: guest_death=31, stubs
   dying at importance=400 (LOW_MEMORY), each
   death cutting the MQTT line. v1.0.179 is
   the residency round (katana/orca stub
   keep-alive) — see §6 v1.0.179.

7. **Fresh clone opens then closes immediately (second
   Facebook clone, katana user 1) — FIXED in v1.0.156,
   pending the owner's device verdict.** Root cause
   (v1.0.155 report, 2026-11-24 13:34:50): on a fresh
   clone's first launch, the guest's Firebase IID thread
   sends a broadcast; :black's
   `BActivityManagerService.sendBroadcast` NPEs on a null
   PackageItemInfo, and the exception is rethrown into the
   guest thread uncaught, killing the process ~2 s after
   the login screen appears. Long-registered clones never
   fire that path, so only NEW clones die. v1.0.156 guards
   the client side (BActivityManager.sendBroadcast
   RuntimeException catch + BroadcastIntent hook Throwable
   guard, `BcastGuard:` traces) — BActivityManagerService
   itself untouched per the §8 rule. **First evidence to
   check:** create/open a fresh clone on .156 — it must
   reach and STAY on its login screen; BcastGuard lines in
   the report show the guard absorbing the failure.
   **Update (2026-11-25):** the v1.0.156 report contains
   NO new crash file — the only crash is the old .155-era
   IID NPE (24 Nov 13:37) — so the crash did not recur in
   that window; katana launches at 08:21 / 09:10 completed
   with normal LaunchTime lines. The owner's explicit
   stay-open verdict for the second clone is still the
   deciding test.

8. **Guests cannot open gallery media (list yes,
   open no) — FIXED in v1.0.173, confirmed by
   the owner's device verdict 2026-11-30
   09:50** (photo post and the previously
   failing AYAN video both work inside the
   Facebook clone). Kept as the root-cause
   record. Owner's report
   2026-11-30: the Facebook clone's picker listed
   photos/videos (after the host media permission
   was granted) but every open failed (video:
   "Couldn't play video — Data source error";
   photo post failed too). Root cause: the
   composer opens items by their real `_data`
   paths, which `IOCore.redirectPath` rewrote
   into the empty virtual external dir; the
   Pictures exemption was itself broken (the
   matched prefix was returned instead of the
   path). v1.0.173 exempts the shared media roots
   (DCIM, Movies, Download, Documents, Music,
   Pictures) from the redirect — see §6. **First
   evidence to check:** a photo post and the
   previously failing AYAN video inside the
   Facebook clone on .173.
9. **Links tapped inside a clone died
   silently — generalised escape shipped in
   v1.0.186, verdict pending.** Owner's
   report 2026-12-03: links inside the
   Facebook clone (web links, Telegram /
   WhatsApp / other app links) did nothing
   at all. The .184 escape covered only
   Telegram / WhatsApp hosts with a cloned
   target; everything else fell to the
   virtual resolve, which routes web links
   into the cloned Chrome — and the Chrome
   clone never launches (item 1's family),
   so the tap died with no visible result.
   v1.0.186 generalises the rule in
   `ActivityManagerCommonProxy` (see §6):
   a link whose target app is not cloned
   inside now escapes to the real app /
   real browser, and a plain web link whose
   only virtual handler is a cloned browser
   escapes to the real browser too; cloned
   targets keep the existing routing.
   **First evidence to check:** the owner's
   taps on .186 (real Chrome / real app
   opens) and `EscapeOut186:` lines in the
   next auto-report. The Chrome clone's own
   bind-time crash (JniAndroid
   nativeLoadLibrary) is item 1(a) —
   targeted separately in v1.0.188.
   **Update (v1.0.189, 2026-12-04):** the
   owner's .186 verdict arrived — Telegram
   links inside the Facebook clone STILL did
   nothing. Cause: Facebook wraps outbound
   links via l.facebook.com/l.php?u=…, so
   the hook only ever saw the shim host and
   neither escape block could fire (see §6
   v1.0.189). v1.0.189 unwraps the shim and
   escapes through a system chooser (two
   Telegrams outside CloneMe — main app +
   HiOS twin — the owner picks each time).
   **First evidence:** `UnwrapFb189:` lines
   in the next auto-report and the owner's
   tap test. The RAW-link escape in the .186
   block still passes unpinned without a
   chooser — unchanged.

**Fixed in v1.0.150 — do not chase again:** the com.facebook.aura
"Missing ComponentInfo!" crash (malformed ResolveInfo from the virtual
PM; root cause and fix in the §6 v1.0.150 entry).

Also known: the guest processes are heavy (~150 MB per stub). Launching many
heavy clones within minutes gets background stubs killed by LMK
(`LOW_MEMORY`, importance 400) — that is Android behaving normally, not a bug
to chase.

**App icon — the ORIGINAL logo stands (exact pixels since v1.0.148).**
The app's logo is the overlapping-squares design (light-blue back square
#AEDCFB, blue front square #1B9BF5, white glyph, white canvas) from the
mipmap PNGs. Since v1.0.148 the launcher icon is the original PNG itself
(see the §6 entry for the base64/generated-res mechanism) — **do NOT
redesign or redraw the logo; if it must change, show the owner the exact
image first and ship the exact file.** A redesign (v1.0.145) and a vector
recreation (v1.0.146/147) were both shipped and both rejected. The
blue-grid robot on HiOS's install/security-scan screen is HiOS-side
(placeholder/cache) — it persists even with no robot image in the APK,
so it cannot be fixed from the app.

## 8. Working rules (learned the hard way)

- **Read the real file before editing.** Paraphrased/summary-based edit
  anchors silently fail. Verify every edit landed, and review the full diff
  before pushing.
- **One hypothesis per build, evidence before claims.** Do not tell the user
  something is fixed until his own device test says so. If a fix didn't work,
  say so plainly and instrument instead of guessing again.
- **The user is the final judge.** He tests on his phone and reports in
  Bengali; reply in Bengali, keep it short, one question at a time.
- Every delivery: verify artifact hash vs GitHub's digest, badging, and the
  signer fingerprint (§4); state the download link's expiry; remind him
  whether this build needs an uninstall (only v1.0.144 does — the last one)
  or updates in place (all later builds).
- If you push through the Muse GitHub connector (snapshot pushes): it
  accepts UTF-8 text files only — no binaries, no deletions, and **no
  `.github/workflows/` changes** (403). Workflow edits must go through the
  GitHub web UI as the repo owner.
