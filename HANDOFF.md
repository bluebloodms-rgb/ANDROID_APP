# HANDOFF — Drone GCS (Android)

> **Read this file first.** Single source of truth for the current state of the project.
> Last updated: **2026-10-04** · branch `android-gcs-bootstrap-77e8a` · HEAD `514ae14`
> Superseded session docs are archived in `docs/archive/` — see §14.

---

## 1. Mission

A ground control station for a **SIYI FPV camera drone with on-board AI target tracking**,
whose flight controller runs **ArduPilot**.

- **Link:** Bluetooth Classic **SPP (RFCOMM)** carrying **MAVLink v2**, with a custom
  **STATUSTEXT-based command protocol**. Not real MAVLink commands.
- **Video:** SIYI RTSP stream, or the phone's back camera as fallback.
- **Two implementations coexist:**
  | | Path | Role |
  |---|---|---|
  | Python / PySide6 desktop | `main.py`, `core/`, `ui/` | Legacy. **Protocol oracle** — the Kotlin port mirrors its strings byte-for-byte. |
  | Android / Kotlin / Compose | `android/` | **Active development.** |

The Android app is a port of the Python app, not of the "real" MAVLink spec. When the two
disagree about a command string, `core/flight_interface.py` wins.

---

## 2. Environment

| Thing | Value |
|---|---|
| JDK 17 (Temurin 17.0.20.1) | `/home/mohammad/jdk17` — **must `export JAVA_HOME`; system java is 11 and fails** |
| Android SDK | `/home/mohammad/android-sdk` (platform-34, build-tools 34.0.3, platform-tools) |
| `android/local.properties` | `sdk.dir=/home/mohammad/android-sdk` (gitignored — machine-specific) |
| Gradle | wrapper 8.5; deps cached in `~/.gradle` (**first download ~1h — do not delete**) |
| App id | `com.dronegcs.app`, minSdk 26, target/compile 34, versionName 1.0 |
| Compose BOM | 2024.05.00 (pinned deliberately), Material3 1.2.1, Compose compiler ext 1.5.8 |
| DI | Hilt 2.50 + KSP 1.9.22-1.0.17 |

`dl.google.com` is **network-filtered** on this machine. `settings.gradle.kts` mirrors
Aliyun/Tencent/MavenCentral. SDK parts came from `https://mirrors.cloud.tencent.com/AndroidSDK/`;
JDK from GitHub Adoptium. `/tmp` is wiped on sandbox reset — `~/.gradle`, the SDK and the JDK survive.

---

## 3. Build / test / install

```bash
cd /home/mohammad/Desktop/ai-priject-folder/ANDROID_APP/android
export JAVA_HOME=/home/mohammad/jdk17

# ONE Gradle daemon at a time (9.6 GB RAM machine — kotlin in-process, workers 2).
# 2026-11-02: the two product flavors REPLACED the old unflavored tasks —
# `testDebugUnitTest` / `assembleDebug` no longer exist.
./gradlew :app:testFullDebugUnitTest                 # 128 tests (full debug)
./gradlew :app:assembleFullDebug                     # full  → apk/full/debug/app-full-debug.apk   (~25 MB)
./gradlew :app:assembleNologDebug                    # NoLog → apk/nolog/debug/app-nolog-debug.apk (~25 MB, side-by-side id)
./gradlew :app:assembleFullRelease                   # release: signed, R8-minified (per flavor: …NologRelease)
./gradlew :app:compileFullDebugKotlin --offline -q   # fast syntax check; exit 0 = OK

adb install -r app/build/outputs/apk/full/debug/app-full-debug.apk
adb install -r app/build/outputs/apk/nolog/debug/app-nolog-debug.apk   # installs AS A SECOND APP
adb shell am start -n com.dronegcs.app/.MainActivity          # full
adb shell am start -n com.dronegcs.app.nolog/.MainActivity    # NoLog
```

**Two flavors (2026-11-02, owner request "a version without logger and mark, named clearly"):**
- **full** — `com.dronegcs.app`, label **"Drone GCS"**, `BuildConfig.LOGGING = true`; identical
  to everything above (logger, manager, MARK). Nothing was removed from it.
- **nolog** — **side-by-side install** under `com.dronegcs.app.nolog`, launcher label
  **"Drone GCS NoLog"** (`src/nolog/res/values/strings.xml` override), versionName suffixed
  `-nolog`; file logging, crash dumps and LOG/MARK are compiled off via `BuildConfig.LOGGING`
  (see §5). Flavor dimension `logging` in `app/build.gradle.kts`.
  **Release artifact (2026-11-02):** `apk/nolog/release/app-nolog-release.apk` — **5.8 MB**
  (R8 + shrinking strip every dead logging branch: the debug NoLog APK is ~25 MB), signed
  with the store key (§13 keystore). Same version stamp as the debug NoLog (`1.3.0-nolog (7)`);
  debug and release REPLACE each other (same id), and per convention each new **install** of
  this flavor bumps its versionCode.

**Version convention (2026-10-28, owner request "set version numbers so I can compare builds"):**
- **Bump `versionCode` on EVERY build that gets installed**; `versionName` per work batch
  (patch = fixes only, minor = features/deps/toolchain). **Per flavor:** the variants are
  separate installs (different ids), so each carries its own versionCode stream; `nolog`
  starts at 7 vs full's 6.
- `BuildConfig.GIT_SHA` (short hash of this nested repo, `"nogit"` fallback) is baked at build
  time via a `ProcessBuilder("git", "rev-parse")` call in `app/build.gradle.kts`.
- `DroneGCSApplication` prints both in the session log header (full flavor) —
  `DroneGCS 1.3.0 (6) debug [8fe6296] | QUALCOMM MK15 | Android 9 | session ...` — so any two
  installs/logs can be compared build-for-build. NoLog has no files, so → **Settings → Apps**
  shows `1.3.0-nolog (7)` there instead.
- Current: **full = 1.3.0 (6)** = log features batch (1.3.0 (5): per-session files
  `f05bd19` + in-app manager `a09953b`) + close-open fix and checkbox manager
  (`42db788` `73c1467` `c0f3952` `8fe6296`, MK15-verified); **nolog = 1.3.0-nolog (7)**
  `fa44669`/`e6b76cc` = same code minus logger/MARK. 1.2.0 (3)/(4) = toolchain batch;
  1.1.0 (2) = P0 bug-fix batch; 1.0 = pre-convention.

**Unit tests: 128 total, all green** (`:app:testFullDebugUnitTest`; MavlinkProtocolTest 18,
FileLogTreeTest 16, CommandTest 13, ZoomSyncStateTest 13, FlightStateTest 10,
HeadingDecodeTest 10, PitchSyncStateTest 10, LogFilesRepositoryTest 9, LogSessionsTest 6,
FrameBufferTest 7, PitchTapStepTest 4, SelectionStateTest 3, VideoCoordinateMapperTest 3,
BluetoothLinkTest 3, SppWriteWorkerTest 2, RealFrameTest 1).
Older docs said "44", "49", … "120", "127" — all stale. Coverage is **protocol + logging +
zoom sync + the extracted SPP write loop + the RX parse pipeline + link-send semantics**:
`SppWriteWorkerTest` covers the write worker's error-survival and stall watchdog;
`FrameBufferTest`/`MavlinkProtocolTest` cover the zero-copy parse pipeline (§9d);
`BluetoothLinkTest` pins "sendRaw = false while not Connected" (§9d);
`BluetoothSppService` itself (Service/Hilt machinery), `MavlinkFlightRepository`, any ViewModel,
or Compose UI remain uncovered (`src/androidTest/` is empty). The heading field decoders in
`MavlinkProtocol` ARE covered.

**Release build:** R8 full-mode + resource shrinking are **ON** (`fd76ece`, 2026-10-14) with the
keep rules in `proguard-rules.pro`; signed from `android/app/release-keystore.jks` via
`android/keystore.properties` (both gitignored — see §13). Release is byte-parity with debug
except for the `debuggable` flag and the **planted trees**: debug plants `DebugTree` (logcat) +
`FileLogTree`, release plants `FileLogTree` only — release **logcat is silent by design**; read
the on-device file instead (§5 "On-device log files"). There are no `BuildConfig.DEBUG` log
gates left at call sites (removed 2026-10-28) — level policy lives in the trees.

---

## 4. Hardware

- **Phone:** Samsung Galaxy A54, `SM-A546E`, serial `RZCW405PT1B`.
  `adb devices` shows **`unauthorized`** if the user must tap the RSA prompt — ask them.
  Verified device settings (re-apply after a reboot):
  ```bash
  adb shell svc power stayon usb
  adb shell settings put global stay_on_while_plugged_in 7
  adb shell settings put system accelerometer_rotation 0
  adb shell settings put system user_rotation 0
  ```
- **MK15 handheld GCS (primary live rig since 2026-10-28):** SiYI MK15, `adb` serial
  `878007c5` (USB; a reboot may drop it off adb until re-plugged), Android 9, Qualcomm
  `msm8953_64`. App renders 1920×1080 landscape (`wm size`: 1080x1920 physical),
  `wm density` override 397. Runs the same `com.dronegcs.app` debug build (session header
  prints `QUALCOMM MK15`). The screen **re-dozes within seconds** even with
  `svc power stayon true` — see §5 "MK15 automation notes". Auto-connects to the drone
  radio on launch.
- **Drone FC:** Bluetooth name `SIYI-5902210770`, MAC `41:42:83:D2:50:E0`, ArduPilot.
  It is the **saved auto-connect device** in DataStore.
- **FC over USB** for PC-side inspection: `/dev/ttyACM1` (use `tools/fc_verify.py`).
- The **manifest forces landscape** on this phone — that is deliberate, not a rotation-lock bug.
- The SiYI BT bridge **wedges after many abrupt connect/disconnect cycles** (accepts SPP, streams
  nothing). Power-cycle the drone to recover; avoid rapid reconnect loops.

---

## 5. ADB / UI-automation cheat sheet

```bash
adb shell uiautomator dump /sdcard/ui.xml && adb pull /sdcard/ui.xml /tmp/ui.xml
grep -oE '(text|content-desc)="[^"]+"' /tmp/ui.xml | sort -u
adb shell input tap X Y
adb exec-out screencap -p > /tmp/s.png
adb logcat -c && adb logcat -v time | grep -E 'FATAL|AndroidRuntime'
adb shell run-as com.dronegcs.app cat files/datastore/settings.preferences_pb | strings
```

Compose nodes surface as `text=` (chips, button labels) and/or `content-desc=` (icon-only
controls); a tappable parent often shows up as a **separate empty-text
`clickable="true"` node**, so dump the XML and read `bounds` rather than assuming. Last
known tap coords in the final layout: START `(587,957)`, CANCEL `(1345,957)`, mode button
`(1976,974)`. The TopBar **Bluetooth status/connect chip and RTSP chip sit in an inline Row
after the target chip**, so their x moves with state: measured 2026-10-07 with a target
selected, BT chip center `(1561,148)` (label `DISCONNECT`/`CONNECT`) and RTSP chip
`(1714,148)`; without the target chip they shift left (~`(1315,148)` / `(1449,148)` in older
captures). **Dump the XML before tapping either chip.**

Connect flow from cold: tap the BT chip → sheet titled `Bluetooth Devices` → scroll the
list → tap the device row. The drone's radio is **`SIYI-5902210770`
`41:42:83:D2:50:E0`** — it is the **saved auto-connect device** (§4) and is verified in
the 2026-10-28 MK15 logs carrying our drone's full telemetry + tracking echoes.
An older note here claimed `SIYI-5902216128` `41:42:E4:6E:8A:33` was ours and 0770 a
neighbour — **superseded, do not rely on it** (§4 and the logs both say 0770).

### MK15 automation notes (added 2026-10-28)

- The screen re-dozes seconds after wake even with `svc power stayon true`. Before any
  capture: `adb shell "settings put system screen_off_timeout 1800000; svc power stayon
  true; input keyevent 224"`. The lockscreen is disabled (`locksettings get-disabled` →
  `true`), so WAKEUP lands straight in the app.
- `uiautomator dump` **fails with `ERROR: could not get idle state`** while the app
  renders (RTSP/Compose never idle) and then contains only `systemui` nodes. Diagnose UI
  with `adb exec-out screencap -p > s.png` + pixel/crop analysis instead (pill/dock are
  findable by their amber/green borders).
- Landscape 1920×1080. Zoom pill (right edge, vertically centred), measured on-device:
  **zoom-out (1666,606)**, zoom-in (1666,464), reset (1666,676), `N.NX` label (1666,536)
  — re-derive from a screenshot if the layout changes.
- Multi-taps inside one `adb shell` (`input tap …; sleep 0.3; …`) land ~0.5–1 s apart
  (each `input` spawn costs time) — fine for zoom steps, too slow for double-tap tests.
- `adb shell "wc -l < FILE"` returns a **CR-terminated** number — `tr -d '\r'` before
  arithmetic, or a `sed -n "$((B+1)),\$p"` range silently breaks (one did, 2026-10-28).

### On-device log files (rewritten 2026-11-01 — one file per app OPEN + checkbox manager, MK15-verified 1.3.0 (6))

Two ways to read the logs — **neither needs the log to be exported first**:

**NoLog variant (owner request 2026-11-02, "a version without logger and mark, named
clearly"):** the `nolog` product flavor has **NO logging at all** — no session files, no
crash dumps, no MARK button, no LOG panel. It installs SIDE-BY-SIDE with the logging app
under its own applicationId `com.dronegcs.app.nolog`, launcher label **"Drone GCS NoLog"**
(app_name string override in `src/nolog/res`), versionName `1.3.0-nolog`, own versionCode
stream (starts at 7). The gate is one constant, `BuildConfig.LOGGING` (false there): the
Application plants nothing (Timber no-ops; debug builds still get a logcat-only DebugTree),
MainActivity skips the rotation, the control panel hides MARK+LOG, and `di/LoggingModule`
points the tree at an app-internal path so NOT EVEN an empty external logs folder is
created. Everything non-logging (BT, MAVLink, RTSP, START/CANCEL, settings) is identical to
full. Inspect with `run-as com.dronegcs.app.nolog` (different data dir).

**1. On the phone (no PC — owner requirement):** control panel (dock chevron) → **LOG**.
`LogViewerDialog` has two tabs:
- **LIVE** — tail of the current session's file (last 1 MB, newest lines at the bottom),
  REFRESH re-reads while the link is live (the 1 MB cap ≈ 20-30 min dense logging keeps the
  dialog snappy; older content is still on disk).
- **FILES** — the **log manager** (owner request 2026-11-01): every managed log file on disk
  listed newest-first (name = its open date/time, size, modified time). Each row carries a
  **checkbox** — tick any set of files and **DELETE SELECTED (k)** deletes exactly those
  behind one confirm dialog; with nothing ticked the button reads **DELETE ALL (n)**
  (everything except the live session file). Tapping a file name still views its tail and
  the per-row trash is kept for quick single deletes. The live session row is tagged `LIVE`,
  its checkbox is disabled and it has **no trash** — the writer holds that file open, and
  `LogFilesRepository` re-checks the name on EVERY delete path (single / selected / all) as
  a second guard. Selection clears itself after a delete. Crash dumps are NOT listed (owner
  choice) — they stay on disk, pullable via adb, newest-5 rule unchanged. The list is a
  scrollable LazyColumn: with many files the oldest ones sit below the landscape viewport
  (DELETE ALL (n) always counts them — n = total on disk, verified).
- **NO auto-prune** (owner decision 2026-11-01): session files accumulate until deleted by
  hand here. There is no retention cap on session logs — check FILES occasionally on
  long-lived installs.

**2. From a PC** (full files, grep, histograms):

```bash
adb pull /sdcard/Android/data/com.dronegcs.app/files/logs/ ./gcs-logs
less gcs-logs/gcs-260101-193042-1b7c.log    # any one session (name = open date/time)
grep -rn "MARK" gcs-logs/                   # jump to manual bookmarks
grep "HEARTBEAT: custom_mode" gcs-logs/gcs-2601*.log | ...   # mode/gap analysis (see §11.2)
```

- **Naming / layout (1.3.0+):** one file per app open — `gcs-<session>.log` where
  `<session>` = `yyMMdd-HHmmss-xxxx` (open date/time + 4 hex digits), e.g.
  `gcs-261101-193042-1b7c.log`. When a session file reaches 4 MB it is renamed
  `gcs-<session>-partN.log` (immutable history) and writing continues in a fresh
  `gcs-<session>.log` — **the base name always identifies the live file** of that session.
  Legacy builds (≤1.2.x) wrote one shared `gcs.log` + `gcs.log.N`; those files remain on
  disk, listed in FILES, never written again. Crash context lives in separate
  `crash-<session>-<ts>.txt` (stack trace + last 200 log lines; newest 5 kept).
- **One session = one app OPEN, not one process** (fixed 2026-11-01, owner-reported: a
  close-open cycle produced no second file): pressing BACK / swipe-away finishes the
  Activity but the Bluetooth foreground service keeps the process — and thus the old
  writer — alive, so the open is keyed to `MainActivity` launches via
  `data/logging/LogSessions.kt`: every FRESH launch (`savedInstanceState == null`) calls
  `LogSessions.onMainActivityCreate` → `FileLogTree.startNewSession()`, which flushes +
  closes the previous writer (the old file FINISHES growing at that instant), swaps the
  session id, resets the crash ring and stamps a new header — a real close-open cycle gets
  a new file even inside one process. Configuration recreations (`savedInstanceState !=
  null`) are NOT an open and never rotate; HOME-then-reopen also does not (the Activity was
  never finished — that is one continuous session by design; close-open = BACK/recents
  first). Cold starts rotate in `DroneGCSApplication.onCreate`; because the launcher
  Activity's first onCreate belongs to that SAME launch, `LogSessions` arms a 15 s one-shot
  suppress window at process start that the Activity's fresh-create consumes — cold start
  makes exactly ONE file, and a service restart with no Activity lets the window expire so
  the next real open still rotates (fix for cold starts creating two files, 2026-11-01).
- **Line format** (logcat-like, so grep recipes transfer):
  `2026-11-01 09:41:24.657 D/ConnectionViewModel: ...` — thread name in `[brackets]` only
  off the main thread. Every app start opens its own file with a
  `======== DroneGCS <ver> (<code>) <build> | <maker model> | Android <v> | session <id> ========`
  header line (the header also pins WHICH file a session wrote to).
- **Level:** file gets DEBUG+ only; `Timber.v` per-frame spam (Ignored/Unhandled, up to ~65/s)
  stays logcat-only. Release logcat is silent — the FILE is the release diagnostic channel.
- **Redaction (file only, logcat stays raw):** BT MACs keep only the last 2 octets
  (`**:**:**:**:50:E0`), RTSP `user:pass@` becomes `***:***@`. lat/lon and command text are
  kept — logs can contain flight position, treat pulls as sensitive.
- **MARK button** (collapsible control panel, dock chevron): writes `=== MARK #n (manual) ===`
  + Toast, so a long file can be jumped to the moment a problem was spotted.
- **Implementation:** `data/logging/FileLogTree.kt` (Timber tree, Hilt singleton via
  `di/LoggingModule.kt` — Application, writer and manager share one instance),
  `data/logging/LogSessions.kt` (open-lifecycle: rotation entry points + cold-start
  dedupe window, shared by Application and MainActivity),
  `data/logging/LogFilesRepository.kt` (list / delete / deleteAllExceptLive /
  deleteSelected / readTail, all `Dispatchers.IO`),
  `data/logging/CrashLogger.kt`, `LogMarker.kt`;
  `viewmodel/LogFilesViewModel.kt`; UI = `ui/components/controls/LogViewerDialog.kt`
  (opened from the control-panel **LOG** button; plain `Dialog` — no `scaled()`, dialogs sit
  outside the `UiScaleContainer`). Level policy lives in the trees — never re-add
  `if (BuildConfig.DEBUG)` at call sites (that pattern was removed 2026-10-28).
- **Verified end-to-end on the MK15** (2026-11-01, 1.3.0 (6) [8fe6296]): cold start →
  exactly ONE new file; BACK (process 10557 survived) → relaunch → new
  `gcs-...-152947-44d7.log` while the previous file froze (12145 → 12145 B over 10 s);
  FILES rows render checkboxes (live row amber + `LIVE`, disabled checkbox, no trash),
  ticking two rows flipped the bottom button to DELETE SELECTED (2) → "Delete 2 selected
  log files?" confirm → exactly those two vanished from disk, ticks auto-cleared and the
  button returned to DELETE ALL (2).
- **Pull BEFORE `adb uninstall`** — logs are app-private and die with the app (same trap as the
  debug/release variant swap). Some OEM/Android builds block `adb shell` access to
  `Android/data/`; verified working on the A54 (Android 16) and G990E.

---

## 6. Architecture

```
ui/screens/MainScreen.kt        (619 L)  permissions, control-panel visibility, RTSP + BT dialogs
ui/components/hud/TopBar.kt              fc-mode chip (ALT_HOLD), BAT/SAT/ALT/AGL/HDG chips,
                                         target+speed chip, BT status chip + RTSP chip (icon over
                                         action word, both state-coloured) — row must FIT, no scroll
ui/components/hud/TargetSpeedChip.kt     drone-echo target icon stacked over the speed value
                                         (ECHO ONLY — a pending bottom-menu tap never moves it)
domain/model/TargetChoice.kt             shared TARGET_CHOICES/SPEED_PRESETS + SelectionState;
                                         every choice carries its icon COLOUR, one per class:
                                         Balloon = AlertRed, Person = PhosphorGreen,
                                         Car = AvionicsAmber, Drone = ElectricBlue
ui/components/controls/ControlDock.kt    slim bottom dock: chevron | START | CANCEL | MODE
                                         (panel fill + 1dp border so it reads as a button; the
                                         label is SEGMENTED "MANUAL | AUTO" — the drone-echoed
                                         state gets a 2dp border + bold + green/amber, the other
                                         fades; no echo yet = both faded)
ui/components/controls/BottomControlPanel.kt  slide-up panel: PID rows, Speed/Target dropdowns,
                                         MARK (manual bookmark) + LOG (in-app log viewer, §5)
ui/components/controls/LogViewerDialog.kt   on-phone log reader + manager: LIVE tail tab +
                                         FILES manager tab (list/delete/delete-all, live
                                         file protected), 1 MB tail, newest line at the
                                         bottom, REFRESH — the no-PC path (§5)
ui/components/video/VideoSurface.kt      CameraX preview OR Media3 PlayerView (RTSP)
viewmodel/ConnectionViewModel.kt         connect/disconnect/reconnect, send* wrappers
data/bluetooth/BluetoothSppService.kt    foreground service, RFCOMM socket, read loop;
                                         handleDisconnect() publishes Disconnected BEFORE
                                         closing (a wedged socket close must not suppress
                                         state — §9c), then closes async on a daemon thread
data/bluetooth/SppWriteWorker.kt         THE single write loop + 5 s stall watchdog (§9c):
                                         never exits on a write error, parks while
                                         disconnected, resumes on reconnect
data/logging/FileLogTree.kt              Timber tree -> gcs-<session>.log (+ -partN chunks):
                                         DEBUG+ level policy, MAC/RTSP redaction, 200-line
                                         ring, crash dumps; Hilt singleton (LoggingModule)
data/logging/LogFilesRepository.kt       manager backend: list/delete/deleteAll/readTail,
                                         live file guarded (§5)
data/logging/CrashLogger.kt              uncaught-exception handler -> crash-*.txt (§5)
data/logging/LogMarker.kt                MARK button target: === MARK #n === line
data/mavlink/MavlinkFlightRepository.kt  (580 L) parse/telemetry/command dispatch — the core
domain/protocol/MavlinkProtocol.kt       hand-written MAVLink v2 codec (no mavlink library)
domain/protocol/MavlinkCrcExtra.kt       official 306-entry msgId -> crcExtra table
domain/model/Command.kt                  the STATUSTEXT command protocol
domain/model/FlightState.kt              immutable telemetry state + fcModeName mapping
domain/model/PitchSyncState.kt           optimistic pitch gate (pending vs lagged echo) +
                                         MIN_PITCH/MAX_PITCH hard clip (-90..90)
domain/model/ZoomSyncState.kt            zoom twin of PitchSyncState: skips unchanged sends
                                         (no `Zoom:1.0` spam at the floor), 2 s echo grace,
                                         `droneHolds`=true → pill AUTO hint when the drone
                                         re-asserts its own zoom during tracking (§7)
data/video/RtspVideoRepository.kt        Media3/ExoPlayer RTSP with catch-up watchdog
ui/theme/UiScale.kt                       LocalUiScale + Dp.scaled() for cross-device sizing
```

Layering: Compose UI -> ViewModel -> Repository -> Service. Repositories own parsing; ViewModels
own state; nothing below the UI knows about Compose.

---

## 7. Wire protocol (do not "fix" this without hardware evidence)

MAVLink v2 framing is standard; **the payload semantics are not.** All commands are
`STATUSTEXT` (msgId 253) with **severity 6 (INFO)**, max 50 chars.

**GCS identity is `sysId=255`, `compId=190`** (`MavlinkProtocol.GCS_SYSTEM_ID/GCS_COMPONENT_ID`).
ArduPilot runs as sysId 1 and **ignores frames whose sysId equals its own** — using 1 is why
phone commands silently never reached the FC.

| Intent | Exact STATUSTEXT string |
|---|---|
| Start | `START:TRUE` or `START:TRUE,<pid k=v pairs>` |
| Cancel | `CANCEL:TRUE,Notcare:TRUE` |
| Mode | `MANUAL` / `AUTOMAT` |
| Speed | `Speed 19.0 → Pitch 19.0` |
| Target class | `CLASS:<n>,Notcare:<n>` |
| Zoom | `Zoom:<x.x>` (1.0–10.0) |
| Pitch | `Pitch:<x.x>` (−90…90) |
| Tap-to-position | `Pos:<x>,<y>` (drone-camera 1280x720 coords) |

Class map: `BALLOON=0, PERSON=1, CAR=2, DRONE=3`.

Pitch tap-step is zoom-scaled (`pitchTapStepDeg(zoom)` in `PitchSlider.kt`): each ± press moves
3° at zoom ≤ 2, 2° at zoom 2–5, and exactly 1° from zoom 5 up — whole degrees only, because
`commit()` rounds. The hold-ramp (0.5°/100 ms → 1°/60 ms) is intentionally zoom-independent.

**The state echo's `Pitch:` lags our sends by 1–2 values** (it snapshots server state, it is
not an ACK of our command), so the display is gated by `PitchSyncState`
(`domain/model/PitchSyncState.kt`): a tap applies locally and is held `pending` until a
matching echo confirms it; lagged echoes are ignored meanwhile; a 5 s timeout accepts the
last echo as truth if the command never applies. Without the gate a lagged echo snaps the
slider back a step and the 1° throttle then swallows the *next* tap ("press does nothing") —
seen live 2026-10-08: `TX Pitch:39, TX Pitch:36, rx Pitch:39`. Zoom is gated the same way by
`ZoomSyncState` (2 s grace — see the zoom-lock note below).

**Zoom-lock while tracking — vehicle behaviour, not an app bug (measured 2026-10-28, MK15):**
during `Op:2` the Jetson's auto-zoom owns the camera and re-asserts its own value over the
operator's commands, in two shapes: (a) it echoes our value briefly, then snaps back —
`Zoom:2.0` sent 15:05:06 → echo `Zoom:2` confirmed 15:05:07 → **echo yanked back to
`Zoom:3` 15:05:08**; and a `Zoom:2→7` ladder echoed `6→3.5→3→5.5→5→3` clamped mid-travel;
(b) it never echoes our value at all — `Zoom:2.0` sent 15:10:56 with every echo holding
`Zoom:3` (pending never confirmed). Floor presses used to re-send `Zoom:1.0` with every
tap (duplicate frames at 14:06:19–21); `ZoomSyncState` now skips unchanged sends, holds the
press optimistically for 2 s, then accepts the drone value and lights the pill's **AUTO**
hint (`droneHolds`) whenever a post-press echo differs from the last request — covering
both shapes (idle-echo drift sets the hint too, post-confirm re-assert included). The deep
fix is Jetson-side: respect operator zoom during tracking, or document the lock; §11 item 7.

**Pitch is hard-clipped to −90…90 everywhere** (user requirement: never higher, never lower).
`MIN_PITCH`/`MAX_PITCH` are top-level consts in `PitchSyncState.kt` (domain) — `PitchSlider`
imports them instead of keeping private copies. `PitchSyncState` clamps constructor input,
`localChange` and every echo, so an out-of-range gimbal reading can never display; MainScreen
sends `pitchSync.display` (clamped), never the raw slider callback value; `Command.SetPitch`'s
`require(pitch in -90f..90f)` stays as the final backstop. The slider's ± buttons additionally
disable at the limits (`pitch < MAX_PITCH` / `pitch > MIN_PITCH`).

**Flight state arrives as a STATUSTEXT reply:**
`Op:1,St:1,Md:1,Cls:0,Spd:19.0,Zoom:1.0,Pitch:0.0,Can:0`

**COMMAND_LONG is deliberately NOT sent.** `encodeCommandLong()` still exists in
`MavlinkProtocol.kt:141` but the send path does not use it — MAV_CMD 400/22 would genuinely
arm and fly the vehicle. Leave it dead unless the user explicitly asks. It also carries the
**XML-order payload landmine** (see field-order bullet below) — fix that before ever enabling it.

**On connect the app also transmits two link frames** (since 2026-10-07, see §9b:
`REQUEST_DATA_STREAM` (msgId 66, broadcast 0/0, ALL streams @ **1 Hz**, sent **2×** ~0.7 s
apart — was 3× @ 4 Hz, which congested the shared half-duplex radio) then
`HEARTBEAT` (msgId 0, GCS type 6 / autopilot 8 / ACTIVE) at 1 Hz while the link is Connected.
Neither is a command and neither can move the vehicle.

Known quirks:
- `SetSpeed` emits a **Unicode arrow** `→` (U+2192, 3 UTF-8 bytes) on the wire. This is
  **inherited from the Python original** (`core/flight_interface.py:392`), not a porting bug.
  Unresolved: whether the vehicle's responder tolerates it. Needs hardware evidence — do not
  "fix" it blind.
- STATUSTEXT v2 **chunk reassembly**: severity high-nibble = chunk seq, `0x0F` = last chunk.
  Filtering on severity-6 alone would drop multi-chunk state replies.
- 64-byte BT chunks **split MAVLink frames** -> `MavlinkFlightRepository` keeps a persistent
  cross-chunk buffer with 1-byte resync and a 4096-byte overflow flush.
- `crc_extra` is accumulated as **ONE byte** (`MavlinkProtocol.calculateCrc`).
- MAVLink v2 field order is **size-sorted**, not XML order (mavgen stable-sorts base fields
  by descending type size; `ordered_fieldnames` ≠ `fieldnames`). Worked example:
  `REQUEST_DATA_STREAM` packs `req_message_rate(u16) first → "<HBBBB"` (6-byte payload), not
  the XML `u8,u8,u8,u16,u8` order. `encodeRequestDataStream()` follows the wire order and is
  asserted **byte-for-byte against pymavlink 2.4.43** in `MavlinkProtocolTest`; the dead
  `encodeCommandLong()` still uses XML order (would be misdecoded if ever enabled).

---

## 8. Telemetry sources

| Chip | MAVLink message | Field |
|---|---|---|
| BAT | `BATTERY_STATUS` (147) | `voltages[0]` @5 |
| SAT | `GPS_RAW_INT` (24) | `sats_visible` @29 |
| HDOP | `GPS_RAW_INT` (24) | `eph` @20 / 100 |
| **ALT** (baro/EKF) | `AHRS2` (178) | `altitude` @12 — **METERS as-is** (a `/100` bug here shipped as `5faa19e`) |
| **AGL** | `RANGEFINDER` (173) | `distance + 0.05` |
| Mode / armed | `HEARTBEAT` (0) | `custom_mode` u32 LE @0; `base_mode` u8 @6, armed = bit 7 |
| Lat/lon | `GLOBAL_POSITION_INT` (33) | lat/lon only — **not** altitude |
| **HDG** (compass heading) | `AHRS2` (178) | `yaw` f32 @8 rad → deg 0..360 (0 = north) — **primary** |
| HDG fallback | `GLOBAL_POSITION_INT` (33) | `hdg` u16 @26 centideg, `0xFFFF` = unknown; **only** writes when AHRS2 has been silent > `HEADING_FALLBACK_STALE_MS` (2 s) so two live sources can't fight over the chip |

Connection-chip semantics (changed 2026-10-08): the chip mirrors the Bluetooth socket **only**.
The 1 s watchdog never writes `Disconnected("Heartbeat timeout")` anymore — this link's measured
heartbeat gaps are median 1 s / p90 2 s but routinely 6-30 s (and minutes) inside radio-noise
windows, so a 5 s silence-to-disconnect flipped the chip red every 10-20 s under a live socket.
Now, once a *past* heartbeat goes silent > `FlightState.TELEMETRY_STALE_MS` (10 s) the watchdog
sets `telemetryStale` and calls `withAgedTelemetry()`: BAT/SAT/ALT/AGL/HDG render `--` instead of
frozen numbers, and the next heartbeat clears the flag (`Vehicle silent...` /
`Vehicle telemetry recovered` log pair). The mode chip is deliberately NOT aged — it keeps the
last known mode. Link down/up still mirrors `connectionState` and `observeLinkConnectionState`
still clears `lastHeartbeat = 0` on disconnect (reconnect must not inherit a stale clock).
Mode-chip latency = time until the next HEARTBEAT parses (reactive, no throttle); during noise
windows the RX stream delivers zero valid frames, which is radio-side, not app-side.
`FlightState.fcModeName` maps ArduPilot Copter custom_mode 0..26 to names.
The bottom MODE button draws MANUAL|AUTO as two `weight(1f)` segments; the active border fills
its whole half-slot (ModeSegment: `fillMaxSize` + `3.dp.scaled()` inset, and the mode DockButton
passes `contentPadding = PaddingValues(horizontal = 4.dp.scaled(), vertical = 0.dp)`).
Do not "simplify" the border back to a text-hugging chip — with fontScale ~1.2 the text line
nearly fills the default content box (that is exactly why v0 contentPadding is needed).

Heading decoders are unit-tested pure functions in `MavlinkProtocol`
(`decodeAhrs2YawDeg`, `decodeGlobalPositionHdgDeg`); the 16-point cardinal letter
comes from `FlightState.headingCardinal`, and the TopBar chip rounds with
`Math.round(h) % 360` so 359.6° shows `0° N`.

---

## 9. TX-path root causes (do not regress)

### 9a. The dead write worker (fixed 2026-09-01)

`BluetoothSppService.connect()` used to call `startReadLoop()` but **never
`startWriteWorker()`**. Every send was queued into `link.outgoing` and `trySend` reported
success, so the app logged "Sent STATUSTEXT" — but no coroutine ever consumed the channel and
**no bytes were written to the socket**. RX worked; TX was silently dead. No amount of MAVLink
identity work could have fixed it.

**Current invariant (since 2026-10-07, hardened 2026-10-28): exactly ONE write worker
exists.** `BluetoothSppService.onCreate()` (`:73`) builds `SppWriteWorker`
(`data/bluetooth/SppWriteWorker.kt`) and must **outlive disconnects**:

- Do **NOT** re-add a worker in `connect()` — a second worker on the same channel
  duplicated every TX frame and only one of them was ever cancelled. `connect()` starts only
  `startReadLoop()` (`:141`), once per connection.
- Do **NOT** cancel or rebuild the write worker on disconnect: the service keeps no
  reference to `SppWriteWorker.job` — nothing can cancel it. disconnectInternal()
  (`:251`) only tears down the socket; the loop self-parks across disconnects
  (`if (!isConnected) continue`) and resumes on the next connection.
- Do **NOT** re-add `break`/`return` on a write `IOException` — that was the 2026-10-28
  regression (§9c): the first `Broken pipe` ended the loop and TX stayed silently dead for
  the rest of the process. Errors go to `onWriteError` (which publishes Disconnected);
  the loop keeps consuming.

Proven end-to-end on the FC wire (2026-09-01): phone sent `START:TRUE` and
`STATUSTEXT sev=6 src sys255/comp190: START:TRUE` appeared on a USB capture of the FC. That
capture is also how we know the SiYI BT bridge is a **raw byte pipe** in both directions —
frames pass through unmodified with original seq/sys/comp preserved. ArduPilot re-broadcasts GCS
STATUSTEXT between links preserving source sys/comp, which is why phone frames show up on USB.

### 9b. The first-connect telemetry gate (fixed 2026-10-07)

**Symptom:** on a *fresh* (never-primed) radio/FC pairing the app connects — green
`DISCONNECT` chip — but every telemetry chip stays `--`. Opening Mission Planner once on the
same link fixes that hardware permanently.

**Root cause:** the app was a **silent GCS**. `connect()` transmitted nothing, and no
`HEARTBEAT`/`REQUEST_DATA_STREAM` encoder existed anywhere in the Kotlin port — the Python
original got both for free from dronekit (`core/flight_interface.py`). The FC/SPP bridge only
starts streaming once the host talks first; Mission Planner was masking the bug.

**Fix:** `MavlinkFlightRepository.observeLinkConnectionState()` (`:79`) launches
`startGcsLinkHandshake()` (`:120`) on every `Connected`: 2× `REQUEST_DATA_STREAM`
(~0.7 s apart) at **1 Hz** (was 3× @ 4 Hz — the 4 Hz ALL-stream flood was measured
2026-10-28 to congest the half-duplex radio; see §11.2), then `HEARTBEAT` every 1 s. The job
is cancelled whenever the link leaves Connected (`gcsHeartbeatJob`). Encoders:
`MavlinkProtocol.encodeHeartbeat()` (`:85`), `encodeRequestDataStream()` (`:110`) — both via
the shared `buildFrame()` (`:347`), RDS in size-sorted wire order (§7).

**Bench-verified 2026-10-07:** on connect the FC answers the FIRST RDS with a 64-byte chunk
within milliseconds and streams continuously (`AHRS2`, `GPS_RAW_INT`, `SYS_STATUS`,
`HEARTBEAT: custom_mode=2`); TX stops instantly on disconnect and re-arms on reconnect; the
single surviving write worker passes the whole cycle; no FATALs; 49/49 tests green including
**pymavlink byte-exact reference frames** (HB + RDS, seq forced via the internal
`setNextSequenceForTest()` seam).

**Still pending — needs the owner and a power-cycle:** the true first-connect test on an
**un-primed** link: power-cycle the radio/drone, open the app FIRST (no Mission Planner),
chips must fill; repeat disconnect/reconnect; then confirm MP still works alone. Fallback if
it fails: capture MP's first seconds on the link and diff its TX.

### 9c. TX dead after a radio drop (fixed 2026-10-28)

**Incident (MK15, `gcs.log`, 2026-10-28 13:30–13:57):** CANCEL at 13:30:54 was honoured
(echo `Op:1`→`Op:0`). 2.4 min later the BT socket died — read
`IOException: bt socket closed, read return: -1` (`BluetoothSppService.kt:190`) and write
`IOException: Broken pipe` (`:218`), 17 ms apart. Then: **no `Disconnected` state was ever
published, auto-reconnect never fired, the write worker died, and the whole process hung**
(log silent for 24 min; the user restarted the app at 13:57:39, new session header). The UI
kept showing Connected while nothing could be transmitted — reported as "after CANCEL the
app couldn't send any commands" (its RX side had already stopped too; the user's separate
TX-dead-with-RX-alive observation matches defect 3).

**Three defects:**
1. **State published after a close that can hang.** `handleDisconnect()` ran
   `closeSocket()` **before** `publishState()`. A wedged `BluetoothSocket.close()`
   (Android 9 + SiYI stack) blocked the read worker forever before the state ever
   published, so `ConnectionViewModel.observeConnectionState` never saw Disconnected and
   `scheduleAutoReconnect` never ran.
2. **`break` in the write worker's `catch`.** The first write `IOException` ended the loop
   — killing the single worker (§9a invariant) for the rest of the process. After that,
   every `trySend` still "succeeded" into the UNLIMITED `link.outgoing` channel, frames
   piled up unconsumed, and TX was silently dead even across working reconnects.
3. **No detection for a write that blocks forever without throwing** (half-dead radio:
   accepts the socket, streams RX, never drains TX).

**Fixes (2026-10-28):**
- `handleDisconnect()` publishes `Disconnected` **first**, then nulls the socket field and
  closes the **captured** socket on a daemon thread (`closeAsync`) — a hung close can no
  longer suppress state publication, block `onDestroy`, or race a reconnect's fresh socket.
  `disconnectInternal()` got the same treatment.
- The write loop moved to `data/bluetooth/SppWriteWorker.kt` with no exit on error:
  exceptions feed `onWriteError`, the loop parks on `!isConnected` and resumes on
  reconnect. `SppWriteWorkerTest` proves error survival + post-reconnect delivery, and no
  duplicate loops (worker owned by the test scope, cancelled in `finally`).
- **5 s stall watchdog** inside `SppWriteWorker` (`WRITE_STALL_LIMIT_MS`, sampled every 1 s:
  `WRITE_STALL_CHECK_MS`): a write blocked past the limit fires `onStalled` exactly once →
  `handleDisconnect("Write stalled (radio not draining)")` → publish → async close turns
  the blocked write into an IOException → normal auto-reconnect. Test: fires once per stall.

**Verified live (2026-10-28, MK15 15:0x–15:11, new build installed mid-session):** restart
auto-connect → Connected in ~5 s; 3 zoom presses produced a clean 2 sends (no floor spam);
no `Write error`/`Read error` in the new session; rotation of the previous session's 4 MB
`gcs.log` confirmed the §5 rotation cap works.

---

### 9d. P0 bug-hunt batch (fixed 2026-10-28, versions 1.1.0 (2) + 1.2.0 (3); MK15 A54-verified + MK15 install checked)

Evidence base: full device-log mining of `gcs.log` + `gcs.log.1` (RTSP probe storm 9 probes /
3.5 min at 12:52; the 13:33 link-death incident; ~14% of log lines were duplicate RX STATUSTEXT;
CRC bursts are benign x1–x4). Commit-by-commit:

1. **RFCOMM connect was unbounded and un-cancellable** (`fef65bc`). The 10 s
   `withTimeoutOrNull` wrapped `createRfcommSocketToServiceRecord()` (instant) while the REAL
   blocker — `socket.connect()` — had no timeout, and coroutine cancel cannot unblock it: a
   wedged RFCOMM peer left "Connecting…" forever with a leaked blocked IO thread. Also
   `connect()` was not re-entrant (overlapping connects raced on `bluetoothSocket`). Now:
   connect() tears down in-flight/active first; a 10 s watchdog
   (`CONNECT_TIMEOUT_MS`) `close()`s the socket — the only thing that unblocks connect() —
   turning it into a normal IOException path ("Connect timed out (radio not accepting)"); a
   superseded socket is discarded via `bluetoothSocket === socket` + `isActive` re-check.
2. **RX parse was O(N²)** (`1524343`). Every 64-byte BT chunk copied the whole accumulated
   buffer (`toByteArray()`), and every frame attempt copied the entire tail
   (`copyOfRange(offset, size)`) only for the parser to re-scan STX from index 0. New
   `data/mavlink/FrameBuffer.kt` + `MavlinkProtocol.parseFrameAt(buf, startIdx, endExclusive)`
   parse in place; only the payload is copied. Public `parseMavlinkMessage` unchanged.
   Garbage-flood flush (>4 KB tail) behaviour preserved.
3. **Offline sends looked successful** (`cf789e6`). `sendRaw` returned
   `trySend(...).isSuccess` on an UNLIMITED channel — never false — so the repository's
   5-attempt retry was dead code and sends "succeeded" while disconnected (frames piled up
   unconsumed). Now `sendRaw` is false unless Connected; `sendCommand` logs
   `NOT sent (link not connected)`; `ConnectionViewModel.sendRejectedAt` lets the UI revert
   the dock's "SENDING…" hint immediately.
4. **RTSP auto-restore probe storm** (`eb2042e`). Every Activity recreation re-ran
   restore → probe → 2 s TCP timeout → error (9 probes/3.5 min while the MK15 dozed/waked).
   `RtspVideoRepository.playAuto()` now skips if the same host failed a probe within
   `AUTO_RETRY_BACKOFF_MS` (5 min — matches the power-cycle workflow); manual `play()` clears
   the backoff. `CameraViewModel.restoreSavedVideoSource` routes through `playAuto`; UI-driven
   switches keep `play`.
5. **Auto-reconnect gave up silently after one failed attempt** (`c4fce8c`). Two compounding
   bugs: after a failure the service publishes Error so uiState was Error, but the retry loop
   only fired on Idle → it broke out immediately; and the loop called `connect()`, which
   cancelled its own job and reset `backoffIndex` → the ladder never advanced. Rewrite:
   `connectInternal()` (no reset) for retries; loop fires on Idle OR Error; `backoffIndex`
   survives job restarts; after the 1 s→30 s ladder it retries **every 60 s forever**
   ("slow phase", logged) instead of dying. B5: the "first bonded device" fallback is gone —
   retries only target `_connectedDevice ?: _lastAttemptedDevice`.
6. **Chunked-STATUSTEXT buffer leaked across sessions** (`c32bcba`). Half-reassembled chunks
   persisted across a reconnect (garbled first status line of the next session) and an
   unterminated buffer grew forever. Now cleared on disconnect + capped at
   `STATUSTEXT_CHUNK_MAX_CHARS` (1024). Same commit: `FlightState.updateFromMessage` keeps the
   previous Zoom/Pitch/Can on unparsable values (was: null zoom/pitch, Can forced 0).
7. **Screen dozed mid-session** (`0f7a0bf`). `MainScreen` sets
   `FLAG_KEEP_SCREEN_ON` on the Activity window via `DisposableEffect` (cleared on dispose;
   only holds while the window is visible).
8. **Out-of-range zoom/pitch crashed the UI thread** (`5467638`). `require()` in
   `Command.SetZoom/SetPitch` threw from Compose event handlers on slider rounding artifacts.
   Construction no longer throws; `toStatustextString()` clamps to
   `ZOOM_MIN/MAX` (1..10) / `PITCH_MIN/MAX` (-90..90).
9. **Duplicate RX STATUSTEXT logging** (`c965ac8`): `processStatustext` re-logged what the
   caller already logged at INFO (~14% of gcs.log was repeats).

Also in this window: crash-file prune tie-break made deterministic (`aff6e19`),
deps batch (`a7352bd`: media3 1.4.1, CameraX 1.4.2, LeakCanary 2.14 debug-only), toolchain
batch (`c9b4648`: Kotlin 2.0.21 + AGP 8.5.2 + Gradle 8.9 + Compose plugin 2.0.21 + KSP
2.0.21-1.0.27 + BOM 2024.09.03 + coroutines 1.8.1; Hilt stays 2.50), and the first-ever
`lintDebug` triage (`3ef51d7`, 17 errors fixed: media3 `@UnstableApi` class opt-in,
`safeName()` guards for the BLUETOOTH_CONNECT name reads, `ACCESS_COARSE_LOCATION` paired
with FINE; gradle.properties now builds single-JVM — Kotlin in-process, workers max 2 — per
the 9.6 GB RAM constraint).

**Live-verified on the Samsung A54 / Android 16 (2026-10-29, build 1.2.0 (3) [3ef51d7]; radio
powered, drone indoors):** version header correct in `gcs.log`; auto-connect on launch →
Connected to SIYI-5902210770 in ~0.3 s; B2 parse pipeline under real load (1 Hz STATUSTEXT +
AHRS2 + GLOBAL_POSITION_INT + HEARTBEAT + signed-frame skips resyncing cleanly, zero CRC
storms); B3/B10 zoom end-to-end — `Sent STATUSTEXT: Zoom:2.0` → vehicle echo `Zoom:2` →
`Zoom:1.0` → echo `Zoom:1`, one clean send per press, stale echo ignored while pending;
B5 — `Auto-reconnect skipped: no previously connected/attempted device` (no bonded-device
guessing); B4 — probe fails once (ENETUNREACH, 2 s), then TWO Activity recreations
(ui-mode toggles) each logged `Auto-restore skipped … (backoff 300s)` with ZERO re-probes,
and a fresh process probes exactly once again (recovery confirmed); B9 — app window carries
FLAG_KEEP_SCREEN_ON (`fl=…80` in dumpsys window) with the wake lock held.
**B6 verified with a real link drop (2026-10-29 06:34–06:41, radio power-cycle):** socket
died (`read return: -1`) → Disconnected published instantly → ladder attempts at exactly
1 s/2 s/4 s/8 s/16 s/30 s → then SIX slow-phase cycles 60 s apart (retries continue
indefinitely) → radio powered back on → next slow-phase attempt connected in 0.9 s with no
user action. Each failed attempt errored at ~6.4 s (radio off ⇒ fast-fail under the B1
10 s watchdog cap — the watchdog itself stays armed for the wedged-peer case, where the
expected line is `Connect timed out (radio not accepting)`).
**MK15 (Android 9) — 1.3.0 (5) installed + live-checked (2026-11-01 14:33, `878007c5`):**
new version header correct (`DroneGCS 1.3.0 (5) debug [c5aa964] | QUALCOMM MK15 | Android 9`),
auto-connect ladder runs against the unpowered radio (attempt 7 → `slow phase` 60 s — B6
behaviour confirmed on Android 9), fresh process fired exactly ONE RTSP probe (B4 by design,
`Cannot reach … SocketTimeout` overlay once, no storm). **§5 log features verified
end-to-end on the MK15 UI:** two app opens → two timestamped files (`gcs-261101-143303-36a0`,
`gcs-261101-143332-af41`); LOG → LIVE tails the session file; FILES lists all four managed
files newest-first (live tagged, no trash) with legacy `gcs.log*` included and crash files
excluded; per-row trash deleted the first session file; DELETE ALL (2) confirmed via the
AlertDialog → only the live file remained and kept growing (writer unharmed); row tap →
tail view with ← FILES back. 120 unit tests green; lintDebug clean.
**Still pending: B7 chunked reassembly across disconnect (this vehicle sends unchunked
texts) and the full MK15 connect/zoom regression with a powered radio.**

---

## 10. THE open blocker: vehicle-side, not an app bug

**The FC does not act on `START:TRUE`, and no `Op:...` state reply ever arrives.** The app
therefore cannot show live vehicle state. Findings:

- FC firmware has **no Lua scripting** (no SCR_* params of protocol 1129) and **no companion
  port**: `SERIAL0=MAVLink2/USB`, `SERIAL1=MAVLink2(SiYI, 57600)`, `SERIAL2=23 RCIN`,
  `SERIAL3=GPS`.
- The `Op:...` responder is **missing on this vehicle**. The user confirms the Windows app *did*
  show live `Op:` state before, so the responder existed then — it may live in SiYI unit
  firmware, or need custom FC firmware / a Lua script reinstalled.
- ArduPilot **PreArm blockers** independently prevent arming: Battery 1 unhealthy, Rangefinder 1
  not detected, Motors emergency-stopped (interlock), RC not found.

So: uplink is proven, downlink state is absent. Do not go hunting for an app bug here without
first confirming the responder exists on the vehicle.

---

## 11. Next steps, in priority order

1. **Live-hardware test day** (user has the controller; nothing else can be closed without it).
   Verify: telemetry chips fill; START/CANCEL ACK; speed/target dropdowns send; zoom/pitch/Pos
   over the real link. **First-connect gate (§9b): ideally do this BEFORE Mission Planner ever
   touches the link** — power-cycle the radio/drone, open the app first, chips must fill with
   no other GCS involved; then disconnect/reconnect twice in-app. `Pos:` tap + reticle needs **visual** confirmation — the canvas exposes no
   accessibility node. Also verify the **HDG chip** leaves `--` and tracks 0..360° + cardinal as
   the vehicle yaws (it is decoded from `AHRS2.yaw`, which is unobserved beyond a single capture),
   and the **dock mode button's segmented MANUAL|AUTO state** moving its 2dp border + bold text
   to the echoed mode (green MANUAL / amber AUTO) with the `Md:` echo — the bench FC never
   sends `Md:` (only the Jetson server's sev-6 `Op:..,Md:..` stream does), so on this link both
   segments stay faded indefinitely, which is expected, not a bug.
2. **Diagnose the top Guided/AltHold chip latency** (user-reported regression). Partially done
   2026-10-28 (Jetson OFF, G990E): the chip is `FlightState.fcModeName`, applied the instant a
   FC HEARTBEAT parses — no debounce anywhere — so the delay is HEARTBEAT *delivery*.
   **Suspect (a) confirmed and FIXED (`1dcb921`)**: our own §9b TX requested
   `MAV_DATA_STREAM_ALL @ 4 Hz` = ~68 msg/s of FC telemetry over the shared SiYI SPP pipe.
   Dropping RDS to 1 Hz / 2 attempts, Jetson-off A/B (3 min vs 1 min captures):
   unhandled msg/s 63→15, CRC fails/s 1.8→0.77, heartbeat inter-arrival max 2027→1070 ms
   (p90 1153→1023 ms), no gap >2.5 s. Mode switch is architecturally
   app STATUSTEXT → Jetson server → SET_MODE → FC → next HEARTBEAT `custom_mode` → chip —
   with the Jetson OFF a sent `AUTOMAT` correctly never changes the FC (verified).
   **Still needs owner + drone + Jetson ON:** re-measure heartbeat gaps + mode-tap→chip
   delay under full load (dock MANUAL/AUTO needs the Jetson's `Md:` echo too); confirm the
   lock lands on the FC sysId, not sys=10 (`Locked onto vehicle` / `Ignored HEARTBEAT` lines).
   Diagnose from the **on-device log file** (§5), not logcat — release builds log only there.
3. **Confirm the `Op:` responder** — same drone and same firmware build as when the Windows app
   worked? Custom FC firmware or Lua script reinstalled? Check the SiYI unit firmware.
4. **RTSP H.264 decode** — the Media3 pipeline, restore and persistence all work offline and
   degrade gracefully, but **actual decode has never been observed** (no reachable stream). Verify
   against the real SIYI stream. **This is the one open item that also gates two unverified tuning
   changes** (see §11a): `bufferForPlaybackMs = 0` (no 1 s black before the first frame — watch for
   a momentary glitch on the opening frames) and the restored live-drift catch-up at 1.1x.
   Also verify the TopBar **RTSP chip turns green while the stream plays**    (amber = starting /
   loading with a spinning icon, red = error — the red state IS bench-verified: an unreachable
   saved URL raises the failure snackbar and reddens the chip). The overlay/dialog wording is
   now **"Loading…"** (was "Buffering…", user request 2026-10-13).
5. **`Push` the branch** — **DONE 2026-11-02**: `android-gcs-bootstrap-77e8a` pushed
   (`5faa19e..ccefca6`, 84 commits) and in sync; origin's push URL switched to SSH, so
   `git push` works without `gh` (the `gh` CLI keyring token is still invalid — only
   `gh`-based API commands need `gh auth login`).
   Still to do: install 1.3.0 (6) on the A54 (RZCW405PT1B — unplugged during the build;
   §5 label/rotation + checkbox behaviour is the same code path, a quick open-open-check
   suffices there) and install/verify the **NoLog build** (`1.3.0-nolog` (7) `e6b76cc` —
   built and aapt2-verified but NOT device-verified: the MK15 was unplugged from USB
   overnight). Device checks wanted for NoLog: label renders "Drone GCS NoLog" side-by-side
   with "Drone GCS"; the panel has no MARK/LOG buttons; zero files (not even an empty
   logs dir) under `/Android/data/com.dronegcs.app.nolog/` after opening and flying; the
   full app keeps logging normally. **A release NoLog APK also exists** (2026-11-02,
   `app-nolog-release.apk`, 5.8 MB, store-signed) — for handing the controller to third
   parties use THAT one: release plants no tree (no logcat channel at all) and R8 stripped
   every dead logging branch from the code.
6. Optional / user-driven: send PID values with START (currently display-only); landscape tuning;
   night colours; haptics on ARM/TAKEOFF confirm; restore anything lost with the Settings screen.
7. **Jetson-side zoom lock (§7):** during tracking the vehicle re-asserts its own zoom over
   the operator's (measured 2026-10-28). App-side UX is done (optimistic press + AUTO hint),
   but decide with the Jetson owner whether the tracker should *respect* operator zoom
   during `Op:2` instead of clamping; the app cannot do this for it.

### 11a. RTSP latency budget (all in `data/video/RtspVideoRepository.kt`)

Five waits sat between "Start stream" and a picture. Current values, and what each costs:

| Constant | Value | Role |
|---|---|---|
| `CONNECT_TIMEOUT_MS` | 2 000 ms | pre-flight probe; bounds the blackhole case. Measured 1.72 s to fail |
| `CONTROL_TIMEOUT_MS` | 2 500 ms | **also drives RtspClient's KEEP-ALIVE interval in media3 1.2.1 — it does NOT bound the DESCRIBE/SETUP/PLAY reads**, those only have the OS socket default |
| `STALL_RESTART_MS` | 6 000 ms | stall tolerated before a restart; give-up near 7 s |
| `WATCHDOG_POLL_MS` | 1 000 ms | stall-detection granularity |
| `bufferForPlaybackMs` | **0** | was 1000 ms — a hard delay before the FIRST frame, not a network cost |
| `bufferForPlaybackAfterRebufferMs` | 500 ms | was 2000 |
| `MAX_STALL_RESTARTS` | 1 | restarts before declaring the stream dead |
| `REACHABLE_CACHE_MS` | 30 000 ms | a host confirmed reachable this recently skips the probe |

**The probe is a hack, not a design.** ExoPlayer's connect is genuinely unbounded —
`RtspClient.getSocket()` does `new Socket(host, port)` with no timeout and never calls
`connect()` itself, so an unrouted host blocks ~130 s in the kernel with no exception.
`setSocketFactory` would be the correct hook but **android.jar omits `javax.net.SocketFactory`**,
so it is unreachable from Kotlin. Hence the pre-flight probe. If media3 or the SDK ever exposes
it, replace `awaitReachable` with a socket factory and delete the extra round-trip.

The **catch-up** branch in `startWatchdog` (1.1x above 600 ms drift, back to 1.0x under 200 ms) was
described in an earlier session handoff but had been lost from the code; it is restored but
**unverified without a live stream**. It is the only mechanism that addresses latency accumulating
*during* a flight — every other value only affects startup.

Lower-risk cleanups, any time:
- `BluetoothSppService.kt` hex-dump of the first RX chunks was removed (was
  `:195-204`): Timber spam + GC pressure at the BT pipe inlet. The repository already
  logs parsed messages; first-chunk Timber.d remains.
- `.scaled()` is now applied to **all** remaining known components: `TopBar`,
  `BottomControlPanel`, `ControlDock`, `ZoomPill`, `PitchSlider` (earlier) plus
  `CrosshairOverlay`, `HudPrimitives`, `TapReticle`, `TelemetryWidget`,
  `VideoSurface` (error/buffering/empty overlays), `OnboardingScreen`.
  Pattern: scale in the composable scope — `.scaled()` is `@Composable` and is NOT
  callable inside a Canvas `DrawScope` lambda; compute `with(LocalDensity.current) {
  x.dp.scaled().toPx() }` outside and pass plain Floats in. `Modifier.hudCornerTicks()`
  is a dead, non-composable helper, so it cannot call `.scaled()`; callers must pass
  pre-scaled `Dp`s. Keep touch targets >= 44 dp.
- Deliberate dead code: `ui/screens/Phase1TestScreen.kt` (routed in `AppNavGraph.kt` but
  unreachable), `MavlinkProtocol.encodeCommandLong()` and `parseStateString()`.

---

## 12. Things that were deliberately removed (do not "restore" blindly)

- **COMMAND_LONG arm/takeoff/RTL** — replaced by STATUSTEXT-only, because 400/22 would really arm
  and fly the vehicle.
- **Settings screen** — deleted; the TopBar videocam icon opens an in-app RTSP dialog instead.
  Lost with it: BT saved-device picker (the CONNECT dialog + persist-on-success cover it),
  baud-rate field (unused by the BT flow), flight-default speed/target editors, auto-reconnect
  toggle (DataStore default `true` still honored). `SettingsViewModel`/`SettingsRepository` still
  exist; `updateBtDevice` currently has **no UI caller**.
- **Front/back camera switch** — removed by user request. Video source is back camera or RTSP.
- **PID-on-START** — the panel's old START was the only way to send typed PID values; per user
  request the dock START now sends bare `START:TRUE`. PID fields remain display/input-only.
- **TopBar left status badge (`ConnectionStatusBadge`)** — removed by user request. Connection
  state now lives in the right-hand **status/connect chip**: Bluetooth icon with the action word
  (`CONNECT` / `CONNECTING…` / `DISCONNECT`) underneath, in a state-coloured chamfered border so
  it reads as a button. That chip **is** the connect button (tap = connect dialog / disconnect).
  Consequence: the device name (SiYI …) is no longer shown in the TopBar — it still appears in
  the connect dialog and the connecting overlay.
- Phone-camera front/back and `DirectionalPad.kt` are gone.
- **TopBar MANUAL/AUTO chip** — removed by user request; the echoed mode is now shown ONLY as
  the segmented state inside the dock's mode button. Do not re-add a top mode chip.
- **Old balloon/drone glyphs** — `ic_balloon` was a Material map-pin and `ic_drone` a wireframe
  cube; both redrawn (envelope + ropes + basket / top-view quadcopter with 4 rotor rings,
  structurally verified: 4 enclosed ring holes). Do not restore the old paths.

---

## 13. Pitfalls for the next session

- Sandbox resets wipe `/tmp`; `~/.gradle`, the SDK and the JDK survive. If the build reports a
  missing SDK, rebuild SDK parts **from the Tencent mirror only**.
- Always build with `JAVA_HOME=/home/mohammad/jdk17`. The system java is 11 and fails.
- Never commit `android/local.properties` (gitignored; machine-specific SDK path).
- `stay_on_while_plugged_in` may reset on USB re-plug — re-run the §4 commands.
- The manifest forces landscape; that is **not** a misapplied rotation lock. Keep-awake still applies.
- Landscape adb/UI quirks: Compose buttons appear as `text=`, not `content-desc=`; swipes near the
  bottom edge (y~1000) hit gesture-nav and exit the app — start swipes at y<=850; a focused
  TextField keeps re-panning above the IME, so unfocus (keyevent 111/66) before scrolling.
- **Release signing** (2026-10-14): proper RSA keystore at `android/app/release-keystore.jks`
  (alias `dronegcs-release`, password in `android/keystore.properties`). Both files are
  **gitignored** — never commit them. `build.gradle.kts` reads `keystore.properties` from the
  `android/` root via `rootProject.file()`; if the file is missing the build falls back to
  empty passwords and fails. R8 minification + resource shrinking are ON for release; keep
  rules live in `proguard-rules.pro`. The release APK (~5.7 MB) is ~77 % smaller than debug.
  Debug and release use different signing keys — **uninstall the other variant** before
  installing (signature mismatch). HANDOFF §12 removed items are enforced by deletion.
- `svc bluetooth enable` / `svc bluetooth disable` work over adb shell; BT ships **off** on this phone.
- `uiautomator dump` can return stale content right after a dialog state change — wait ~2 s, re-dump.
- `uiautomator` sometimes **drops merged text nodes that are really rendered** (e.g. a "Paired
  Device" row). Cross-check with a screencap + pixel sample before concluding a composable is missing.
- Never use Material3 `TextField` for tiny fixed-size inputs — it ignores the size constraint and
  stretches over neighbours. Use foundation `BasicTextField` with an explicit background box.
- CameraX calls must stay on the **main thread**.
- material3/animation/compose deps must share one BOM version.
- **Pinned dependency versions hide newer APIs.** material3 1.2.1 (BOM 2024.05.00) has
  `SnackbarHost`/`SnackbarHostState` but **no `rememberSnackbarHostState()`** (added in 1.3.x) —
  use `remember { SnackbarHostState() }`. Likewise media3 1.2.1 has no top-level
  `LiveConfiguration`/`setLiveConfiguration` (it is nested under `MediaItem.LiveConfiguration`)
  and `DefaultLoadControl.Builder.setBufferDurationsMs` takes exactly 4 args. Before using an API,
  confirm it exists in the pinned version rather than in current docs.
- pymavlink: use the `ardupilotmega` dialect; a v2 frame is `12 + len` bytes (header is 10!);
  `x25crc` over `frame[1:-2]` plus the `crc_extra` byte.
- `MavlinkProtocol` CRC-mismatch warnings are **rate-limited** (one summary line per 10 s with a
  count). Noise windows yield 150+ failures/10 s — never log per-failure, it floods logcat.
- **On-device logs** (§5): pull `.../files/logs/` **before** `adb uninstall` — the files are
  app-private and die with the app. Release builds are **logcat-silent by design**; the file is
  the release diagnostic channel. Redaction (MAC/RTSP creds) is **file-only** — raw values still
  appear in `adb logcat` during live debugging. Never re-gate log calls with
  `if (BuildConfig.DEBUG)` — trees decide the level (DEBUG+ file, verbose logcat-only).
- **MK15 rig (§5)**: the screen re-dozes seconds after wake (`svc power stayon true` alone is
  not enough — also raise `screen_off_timeout`); `uiautomator dump` fails with
  `could not get idle state` while the app runs — use `screencap` + pixel analysis; and
  adb's `wc -l` output carries a trailing `\r` (strip before arithmetic).

---

## 14. Doc index

| Doc | Status |
|---|---|
| `HANDOFF.md` (this file) | **Current.** Read first. |
| `project_overview.html` | Persian RTL visual overview: stack, APK build, packages, architecture, file map, roadmap. |
| `Android_Drone_GCS_Build_Plan.md` | Original build plan. Largely executed; **still the authoritative wire-protocol spec** (§ architecture, exact framing, DoD). Keep. |
| `README.md` | The **Python/PySide6** app: venv setup, dronekit `collections.MutableMapping` patch for Python 3.10+, run instructions. |
| `docs/archive/HANDOFF_NEW.md` | Session log through 2026-08-31 (UI redesign, auto-connect, Settings removal). Superseded; pitfalls folded into §13. |
| `docs/archive/SESSION_HANDOFF_MAVLINK_FIX.md` | 2026-09-01 TX-path fix + video latency + UI scaling. Root-cause narrative folded into §9. |
| `docs/archive/HANDOFF.md` | Session-1 handoff, 2026-08-26. Superseded. |
| `docs/archive/projects_status.md` | Historical running log. **Its closing advice is wrong** — it says to migrate to COMMAND_LONG; that was tried and deliberately reverted (§7, §12). |

---

## 15. Git state

- Branch `android-gcs-bootstrap-77e8a`, **IN SYNC with `origin` at `ccefca6`** (2026-11-02:
  pushed the 84 commits accumulated on top of the old remote tip `5faa19e`, 2026-09-16):
  SPP TX robustness (§9c) + zoom sync (§7) + MK15/live-test docs + the 2026-10-28 P0
  bug-hunt batch (§9d) + the 2026-11-01 log-features batch (§5: per-session files +
  in-app manager, 1.3.0 (5); commits `f05bd19` `a09953b` `c5ff27c` `c5aa964` `26e0d24`)
  + the 1.3.0 (6) follow-up fixes (§5: session-per-open — close-open rotates even though
  the BT service keeps the process alive — plus FILES checkbox multi-select; commits
  `42db788` `73c1467` `c0f3952` `8fe6296`, MK15/Android-9 verified) + the 2026-11-02
  full/nolog flavor split (§3/§5: `nolog` = side-by-side "Drone GCS NoLog",
  logger + MARK compiled off; commits `fa44669` `e6b76cc`).
  Remote: `https://github.com/bluebloodms-rgb/ANDROID_APP.git` — fetch stays HTTPS (public
  repo), **push URL is SSH** (`git@github.com:bluebloodms-rgb/ANDROID_APP.git`, key
  registered as `bluebloodms-rgb`; set 2026-11-02) because the `gh` CLI keyring token is
  invalid. Re-measure drift with `git log --oneline origin/android-gcs-bootstrap-77e8a..HEAD`.
- `just_slider_pitch` and `master` on the remote carry unrelated commits from the GitHub
  side: `origin/just_slider_pitch` = `f403dd4` (2026-09-02, PR #1 merge — NOT in this
  branch) and `origin/master` has later release-workflow commits (`c510195` 2026-11-11).
  Do NOT force-push either — only `android-gcs-bootstrap-77e8a` is this session's branch.
- The parent directory tracks `ANDROID_APP` as a gitlink with **no `.gitmodules`** and has no
  remote of its own — the nested repo is the real one. The parent's gitlink is bumped after
  HANDOFF updates (last bump in the parent repo).