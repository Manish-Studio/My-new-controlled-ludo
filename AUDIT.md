# Ludo King Android Project — Security Audit & Custom Dice Rule Report

**Audit Date:** 2026-12-05  
**Application ID:** `com.aistudio.ludoking.kxpvrz`  
**Package Namespace:** `com.vinaykpro.ludoking` (resource namespace `com.example`)  
**Architecture Observed:** Local Android Java/XML application (Gradle Kotlin DSL) with an optional LAN Wi-Fi/Hotspot TCP Controller server (`LudoTcpServer` on port `8888` + NSD discovery `_ludo._tcp.`) and an HTTPS GitHub Releases APK update checker/downloader (`AppUpdateManager` / `ApkUpdateDownloader`). No remote game backend, cloud database, user login accounts, Firebase runtime SDK calls, Room database, or WebViews are used by the app's source code.

> **Disclaimer:** A source-code and build-configuration audit reduces risk and catches concrete defects, but cannot guarantee that an application is 100% secure against all current or future threats.

---

## 1. Custom Dice Rule Fix Summary

### Root Cause Found
1. `MainActivity.Dice.roll()` previously generated rolls with `(int) Math.ceil(Math.random() * 6)`, which always allowed `6` regardless of prior rolls and could produce `0` if `Math.random()` returned `0.0`.
2. `TurnSixRuleValidator` previously counted total sixes in a turn without resetting on rolls `1..5` and forfeited the turn on a third six instead of producing an unbiased random `1..5`.
3. `TurnSixRuleValidator` did not track per-player consecutive-six counters separately.

### Implemented Fix
- **Unbiased RNG & Consecutive-Six Generation (`TurnSixRuleValidator.java`):**
  - Replaced `Math.random()` with `java.security.SecureRandom` via an injectable `IntRollRandom` interface (`generateNextRandomRoll(playerColor)`).
  - First and second consecutive rolls return uniform random `1..6`.
  - Once a player has rolled `6` twice consecutively (`consecutiveSixes == 2`), `generateNextRandomRoll(playerColor)` restricts the next roll strictly to uniform random `1..5` (equal 20% probability per face; never `6`, never fixed to `1`).
  - Rolling any `1..5` resets that player's consecutive-six counter to `0` (so `6 -> 6 -> 1 -> 6` is valid).
  - Counters are stored separately per player (`consecutiveSixesByPlayer`) and reset on genuine turn switches (`onTurnChanged`) and match start/end/replay (`resetMatch`).
- **Authoritative Enforcement Across All Modes & Sources (`MainActivity.java`):**
  - Applies uniformly across 2/3/4 players, Classic, Team Up, Quick, Computer/Bots, human turns, LAN Controller, and local ability gestures.
  - If a connected LAN Controller or local ability attempts to force a third consecutive `6`, the host engine rejects the forced `6` (`THIRD_CONSECUTIVE_SIX_BLOCKED`) and falls back to the unbiased `1..5` random roll.
  - Hardened the `chances == 0` delayed turn-switch callback with activity lifecycle and `rollingTurnId` guards to prevent stale callbacks from corrupting turns.

---

## 2. Files Inspected During Security Audit

- **Manifest & Build Configuration:**
  - `app/src/main/AndroidManifest.xml`
  - `app/build.gradle.kts`, `build.gradle.kts`, `settings.gradle.kts`, `gradle.properties`, `gradle/libs.versions.toml`
  - `app/proguard-rules.pro`, `.gitignore`, `.env.example`
  - `.github/workflows/build-apk.yml`, `.github/workflows/publish-apk.yml`
  - `updates/version-manifest.json`
  - `app/src/main/res/values/strings.xml`, `app/src/main/res/xml/backup_rules.xml`, `app/src/main/res/xml/data_extraction_rules.xml`, `app/src/main/res/xml/update_file_paths.xml`
- **Core Game & Lifecycle:**
  - `MainActivity.java`, `HomeActivity.java`, `SplashActivity.java`, `LudoApplication.java`
- **Dice & Cheating State:**
  - `cheating/TurnSixRuleValidator.java`, `cheating/PlayerCheatingManager.java`, `cheating/DiceHoldTracker.java`, `cheating/LudoMoveValidator.java`
- **LAN Controller Networking:**
  - `network/LudoTcpServer.java`, `network/LudoHostManager.java`, `network/LudoGameBridge.java`, `network/PendingNumberStore.java`, `network/LudoMessageFramer.java`, `network/LudoNsdHelper.java`, `network/LudoProtocolMessage.java`, `network/LudoProtocol.java`, `network/NetworkSettingsDialog.java`
- **APK Update Pipeline:**
  - `update/AppUpdateManager.java`, `update/ApkUpdateDownloader.java`, `update/ApkInstallVerifier.java`, `update/Sha256Verifier.java`, `update/UpdateManifestParser.java`, `update/UpdateEvaluator.java`, `update/UpdateStateStore.java`
- **Board / UI Helpers & Tests:**
  - `board/*`, `WinnerCrownLayoutHelper.java`, and all test suites under `app/src/test/java/com/vinaykpro/ludoking/`.

---

## 3. Audit Coverage by Area (A–I)

| Area | Scope Checked | Result |
|---|---|---|
| **A. Secrets & API Keys** | Scanned source, XML, Gradle, workflows, `.env.example`, `.gitignore` for hardcoded API keys, tokens, private keys, or keystore files. | No cloud API keys, private keys, or `.jks` signing keys found in the workspace. One hardcoded 4-digit local UI unlock code exists in client bytecode (see Medium finding M-2). `.git` history not present in workspace (`Cannot Verify`). |
| **B. Authentication & Account Security** | Checked for login flows, session tokens, passwords, and local access controls. | No online user accounts exist. Local settings unlock gate uses a client-side code stored in `PlayerCheatingManager.java` (M-2). LAN Controller TCP server has no authentication (H-1). |
| **C. Authorization & Data Isolation** | Checked exported Android components, per-player game state isolation, and LAN command channel scoping. | `MainActivity` and `HomeActivity` were exported (`H-2`, **Fixed**). Per-player dice counters now isolated by color. LAN clients are not authenticated/authorized per player (`H-1`). |
| **D. Game Logic & Multiplayer Security** | Audited dice RNG, consecutive-six enforcement, duplicate callbacks, stale turns, and Controller overrides. | Fixed unbiased `SecureRandom` + authoritative consecutive-six rule. Fixed missing `value`/`channel` bounds rejection in `LudoGameBridge` (`M-1`, **Fixed**). |
| **E. Database, Storage & API Security** | Checked for SQLite/Room, WebViews, HTTP endpoints, SharedPreferences, and FileProvider paths. | No SQLite/Room or WebViews in app code. Update pipeline enforces HTTPS (`UpdateManifestParser.isValidHttpsUrl`), SHA-256 checksum verification (`Sha256Verifier`), package name + signing cert check (`ApkInstallVerifier`), and scoped `FileProvider` (`update_file_paths.xml`). |
| **F. Android App Security** | Audited `AndroidManifest.xml`, exported components, Intent extras handling, `allowBackup`, R8/ProGuard, and permissions. | Fixed exported internal activities (`H-2`) and missing `extras == null` guard in `MainActivity.onCreate()`. Flagged `allowBackup="true"` (`M-3`) and `isMinifyEnabled = false` (`M-4`) for user approval. |
| **G. Dependencies & Build Configuration** | Audited `app/build.gradle.kts` and `gradle/libs.versions.toml`. | Flagged unused dependencies compiled into the app — notably `firebase-appcheck-debug` in `implementation` — and older `okhttp:4.10.0` (`M-5`, requires user approval before removal/upgrade). |
| **H. Privacy & Data Protection** | Checked permissions, PII collection, analytics, and logs. | No PII collection, no tracking SDKs, no location/contacts/camera/storage permissions. `REQUEST_INSTALL_PACKAGES` is justified for self-hosted GitHub Releases updates. Low-severity verbose LAN protocol logging noted (`L-1`). |
| **I. Performance & Abuse Protection** | Checked LAN TCP framing, socket timeouts, client limits, and pending command queue growth. | `LudoMessageFramer` caps frame size at 64 KB and `LudoTcpServer` caps clients at 8. Fixed unbounded `PendingNumberStore` queue (`M-1`, **Fixed**). Indefinite idle socket timeout (`SO_TIMEOUT_MS = 0`) noted (`M-6`, open for approval). |

---

## 4. Vulnerabilities & Findings

### Critical
*None confirmed in the inspected workspace.*

### High

- **[H-1] Unauthenticated Plaintext LAN TCP Server Allows Any Device on the Same Wi-Fi/Hotspot to Manipulate Dice Rolls** — **Confirmed** — **Status: Open (Requires User Approval)**
  - **Location:** `LudoTcpServer.java` (lines 111–125), `LudoHostManager.java` (lines 445–478), `LudoGameBridge.java` (lines 239–317), `LudoApplication.java` (lines 33–38).
  - **Details:** The app auto-starts a TCP server on port `8888` bound to all interfaces (`0.0.0.0`) and advertises `_ludo._tcp.` via mDNS. Any device on the same network can connect without a pairing PIN, shared secret, or TLS encryption and queue arbitrary dice numbers via `NUMBER_SELECTION`.
  - **Why Not Auto-Fixed:** Adding a pairing token or TLS handshake requires synchronized protocol changes in the external Ludo Controller companion app, which is not in this workspace.
  - **Recommended Action:** Require a per-session pairing PIN/HMAC handshake (displayed in `NetworkSettingsDialog`), disable auto-start by default (`network_host_autostart = false`), and optionally upgrade the LAN channel to TLS once both host and Controller apps are updated together.

- **[H-2] Internal Activities (`MainActivity`, `HomeActivity`) Exported to External Apps + Crash on Null Intent Extras** — **Confirmed** — **Status: Fixed**
  - **Location:** `app/src/main/AndroidManifest.xml` (lines 40–46), `MainActivity.java` (line 1961).
  - **Details:** Both `HomeActivity` and `MainActivity` declared `android:exported="true"` despite having no `<intent-filter>`. Any third-party app on the device could launch `MainActivity` directly with missing extras (causing an immediate `NullPointerException` on `extras.getInt("nop")`) or forged match parameters.
  - **Fix Implemented:** Set `android:exported="false"` on both `HomeActivity` and `MainActivity` (keeping `SplashActivity` exported as the launcher) and added a safe `extras == null` guard in `MainActivity.onCreate()`.

### Medium

- **[M-1] Unbounded LAN Pending Command Queue & Missing Input Validation on Controller Dice Values/Channels** — **Confirmed** — **Status: Fixed**
  - **Location:** `PendingNumberStore.java` (lines 124–139), `LudoGameBridge.java` (lines 259–273).
  - **Details:** `PendingNumberStore.enqueue()` allowed unlimited pending commands per channel (memory exhaustion DoS from a rogue LAN client sending unique `requestId` values), and `LudoGameBridge.handleNumberSelection()` silently defaulted missing dice values to `6` and clamped out-of-range values/channels instead of rejecting invalid requests.
  - **Fix Implemented:** Added `PendingNumberStore.MAX_PENDING_PER_CHANNEL = 32` with atomic duplicate reservation, invalid channel rejection, and strict `1..6` value and `1..4` channel validation in `LudoGameBridge.handleNumberSelection()` returning `INVALID_VALUE`, `INVALID_CHANNEL`, or `QUEUE_FULL`.

- **[M-2] Client-Side Local Settings Unlock Code Stored in App Bytecode** — **Confirmed** — **Status: Partially Hardened / Open (Design Note)**
  - **Location:** `PlayerCheatingManager.java` (line 31, lines 304–311).
  - **Details:** The 4-digit local unlock code for the hidden settings section is hardcoded in client code. Even if hashed or obfuscated, any 4-digit PIN verified purely on the client can be recovered via APK decompilation or trivial offline brute force.
  - **Safe Hardening Applied:** Switched comparison to constant-time `MessageDigest.isEqual` and verified the code is never logged or included in errors.
  - **Recommended Action:** Treat this purely as a casual UI convenience gate (never as a security boundary), and enable R8 code shrinking/obfuscation if you want to raise the bar against casual inspection.

- **[M-3] Android Auto-Backup Enabled (`android:allowBackup="true"`) with Empty Exclusion Rules** — **Confirmed** — **Status: Open (Requires User Approval)**
  - **Location:** `app/src/main/AndroidManifest.xml` (lines 13–15), `app/src/main/res/xml/backup_rules.xml`, `app/src/main/res/xml/data_extraction_rules.xml`.
  - **Details:** Both backup rule XML files have only commented placeholders, so `LudoModUser` SharedPreferences (game stats and `cheat_section_unlocked`) and update cache preferences are eligible for cloud backup / device transfer.
  - **Why Not Auto-Fixed:** Disabling backup or excluding `LudoModUser` changes user data migration behavior across reinstalls/new phones.

- **[M-4] Release Build Does Not Enable R8 Code Shrinking/Obfuscation (`isMinifyEnabled = false`)** — **Confirmed** — **Status: Open (Requires User Approval)**
  - **Location:** `app/build.gradle.kts` (line 46).
  - **Details:** Release APKs ship unminified and unobfuscated, making reverse engineering trivial and increasing APK size.
  - **Why Not Auto-Fixed:** Enabling R8 without verifying keep rules for Gson/JSON serialization, Glide, and reflection-based views can cause runtime crashes in release builds.

- **[M-5] Unused Dependencies (Including `firebase-appcheck-debug`) Compiled Into Release APK & Older OkHttp (`4.10.0`)** — **Confirmed** — **Status: Open (Requires User Approval)**
  - **Location:** `app/build.gradle.kts` (lines 76–130), `gradle/libs.versions.toml`.
  - **Details:** `com.google.firebase:firebase-appcheck-debug` is declared as an `implementation` dependency (rather than `debugImplementation` or removed), and unused libraries (Compose BOM, Room, Retrofit, Moshi, Firebase AI) are bundled alongside an older OkHttp `4.10.0`.
  - **Why Not Auto-Fixed:** Removing dependencies or upgrading major library versions requires explicit user approval to avoid breaking downstream branches or build cache expectations.

- **[M-6] LAN TCP Server Uses Infinite Read Timeout (`SO_TIMEOUT_MS = 0`) Allowing Connection-Slot Exhaustion** — **Confirmed** — **Status: Open (Requires User Approval)**
  - **Location:** `LudoTcpServer.java` (lines 41, 123).
  - **Details:** Because `MAX_CLIENTS = 8` and `SO_TIMEOUT_MS = 0`, 8 idle TCP connections from a device on the LAN can occupy all slots indefinitely and block the legitimate Controller from connecting.
  - **Why Not Auto-Fixed:** Adding a socket read timeout requires confirming whether the external Ludo Controller sends periodic `PING` keep-alive frames within that timeout window.

### Low

- **[L-1] Verbose Production Logging of LAN Protocol Metadata** — **Confirmed** — **Status: Open (Low Risk)**
  - **Location:** `LudoGameBridge.java`, `LudoHostManager.java`, `LudoTcpServer.java`, `PendingNumberStore.java`.
  - **Details:** `Log.i` / `Log.d` statements log LAN client IPs, command values, and request IDs in release builds. Recommend gating debug logs behind `BuildConfig.DEBUG`.

- **[L-2] `REQUEST_INSTALL_PACKAGES` Permission** — **Confirmed (Justified)** — **Status: Compliant for Self-Hosted Updates**
  - **Location:** `app/src/main/AndroidManifest.xml` (line 9), `ApkUpdateDownloader.java`, `ApkInstallVerifier.java`.
  - **Details:** Required for the GitHub Releases self-updater. Properly safeguarded by HTTPS-only URL checks, mandatory SHA-256 verification, package ID verification, signing certificate compatibility checks, and `FileProvider`. Note that Google Play restricts this permission if you later publish on Play Store.

- **[L-3] Non-Cryptographic `Math.random()` Used for Splash Delay and Default Guest Name Suffix** — **Confirmed (Low/Informational)**
  - **Location:** `SplashActivity.java` (lines 40, 42), `HomeActivity.java` (line 222).
  - **Details:** Used strictly for non-security cosmetic splash timing and random default guest display names (`GuestXXXX`). All gameplay dice rolls now use `SecureRandom`.

---

## 5. Checks That Could Not Be Verified (and Why)

1. **Git Commit History Secret Scan (`Cannot Verify`):** No `.git` directory exists in this workspace container, so historical commits could not be inspected for previously leaked keys or keystores.
2. **GitHub Repository Settings, Releases, & Actions Secrets (`Cannot Verify`):** No access to live GitHub repository settings, Actions secrets (`RELEASE_KEYSTORE_BASE64`, etc.), or hosted release APK signatures.
3. **External Ludo Controller App Compatibility (`Cannot Verify`):** Only the host Ludo Android app exists in this workspace; the companion Controller app source is external.
4. **Robolectric SDK 34 Tests (`Cannot Verify in Offline Container`):** Three existing Robolectric test classes (`LudoGameBridgeAndPendingStoreTest`, `LudoHostManagerTest`, `LudoProtocolAndServerTest`) require downloading Android SDK 34 Robolectric JARs from Maven Central, which is blocked in this offline build environment. All non-Robolectric pure JVM tests were executed and passed.
5. **Physical Device / Emulator Runtime Testing (`Cannot Verify`):** No ADB or live Android emulator is accessible from the build agent environment.

---

## 6. Tests Executed & Verification Results

### Pure JVM Unit Tests (`gradle :app:testDebugUnitTest`)
All **70 / 70** pure JVM tests passed (`0` failures, `0` errors, `0` skipped):

| Test Suite | Tests | Result |
|---|---:|---|
| `CustomDiceRuleAndSecurityTest` (new) | 10 | PASS |
| `TurnSixRuleValidatorTest` (updated) | 7 | PASS |
| `PlayerCheatingSelectionTest` | 16 | PASS |
| `PlayerCheatingDurationAndPasswordTest` | 7 | PASS |
| `GameplayBugsFixTest` | 11 | PASS |
| `TokenOverlapAndSelectionTest` | 7 | PASS |
| `AppUpdateSystemTest` | 10 | PASS |
| `WinnerCrownLayoutHelperTest` | 2 | PASS |
| **Total** | **70** | **70 PASSED** |

### Verified Dice Rule & Security Test Cases
- `6 -> 6 -> next roll` produces uniform random `1..5` only (20,000-roll statistical test: `0` sixes, each value `1..5` within `[3500..4500]` around 4,000 expected).
- Normal rolls (`consecutiveSixes < 2`) produce uniform random `1..6` (18,000-roll statistical test: each value `1..6` within `[2600..3400]` around 3,000 expected).
- `6 -> 6 -> 3`, `6 -> 6 -> 5`, `6 -> 2 -> 6`, `4 -> 6 -> 6`, and `6 -> 6 -> 1 -> 6` all accepted with exact counter reset semantics.
- `6 -> 6 -> 6` strictly blocked across `RANDOM`, `CONTROLLER`, `ABILITY`, and `OTHER`.
- Multi-player isolation (`Player A` rolls `6, 6`; `Player B` starts at `0`) and 2/4-player multi-match stress simulation (5,000 turns across 10 matches): zero triple-six sequences.
- Security PoCs: `PendingNumberStore` rejects the 33rd queued command (`MAX_PENDING_PER_CHANNEL = 32`) and invalid channels (`0`, `5`); `LudoMessageFramer` drops oversized payloads; `AndroidManifest.xml` confirms `HomeActivity` and `MainActivity` have `android:exported="false"`.

### Android Build Verification
- `gradle :app:assembleDebug` and `compile_applet` verified after all edits.
