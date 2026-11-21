<p align="center">
  <img src="docs/logo.svg" width="128" height="128" alt="PowerGuard Logo">
</p>

<h1 align="center">PowerGuard</h1>

<p align="center">
  <b>Unified child-safe Android charging &amp; battery guard — locks the screen while charging, protects the 20% battery floor, and eliminates micro-charging ("yo-yo" charging) with dynamic charge commitments up to 80% and a 3-stage traffic-light UI.</b>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Platform-Android%20Phone%20%7C%20Tablet-3DDC84?logo=android&logoColor=white" alt="Platform">
  <img src="https://img.shields.io/badge/Min%20SDK-30%20(Android%2011%2B)-0091EA" alt="Min SDK">
  <img src="https://img.shields.io/badge/Anti--Yo--Yo-%E2%89%A420%25%20%7C%20%2B20%25%20%E2%86%92%2080%25-00C853" alt="Rules">
  <img src="https://img.shields.io/badge/UI-Jetpack%20Compose-4285F4?logo=jetpackcompose&logoColor=white" alt="Jetpack Compose">
  <img src="https://img.shields.io/badge/License-MIT-00C853" alt="License">
</p>

---

## Overview

**PowerGuard** combines charging safety (`ChargeLock`) and battery hysteresis protection (`BatteryLock`) into **one unified, zero-flicker APK** (`com.ravi.powerguard`) with a single foreground service, a single persistent state machine, and a single full-screen Compose lock UI.

### How It Stops the `21%` Yo-Yo Loophole
With a fixed `≤ 20% → 50%` rule alone, clever kids learn to stop at `21%`, plug in for 2 minutes to `25%`, unplug, and repeat endlessly. **PowerGuard** closes both the `21%` loophole and any attempt to shift micro-charging to `48%–50%`:

| Trigger | Rule | Example |
| :--- | :--- | :--- |
| **While Charging** | Screen is **always locked** until cable is unplugged | Prevents overheating & USB-C port damage |
| **Low Battery (`≤ 20%`)** | Locks immediately until charged to **`50%`** | `20%` → must charge to **`50%`** |
| **Plug-In under `80%`** | Strict second-0 commitment (`AC`, `USB`, wireless): **`min(80%, max(50%, level + 20%))`** | `21% → 50%`, `35% → 55%`, `48% → 68%`, `65% → 80%` |
| **Plug-In at `≥ 80%`** | **Free zone** — stays Green while plugged, unlocks immediately on unplug | `82%` → unplug anytime |
| **Early Unplug** | Morphs instantly **Amber → Red** on the *same* screen (zero Home flash), keeping the original target locked | Unplug at `40%` (target `50%`) → Red lock |
| **Battery Protection (`FULL`)** | `BATTERY_STATUS_FULL` automatically fulfills active target | Safe for Samsung *Protect Battery* / Lenovo *Conservation Mode* |

---

## 3-Stage Traffic-Light UI (`Red → Amber → Green`)

<p align="center">
  <img src="docs/screen-preview.svg" width="760" alt="PowerGuard 3-Stage Traffic-Light Lock UI">
</p>

1. **Red (`UNPLUGGED_LOCKED`)** — Battery dropped to `≤ 20%` or unplugged before target was reached.
2. **Amber (`CHARGING_TARGET`)** — Charging toward active dynamic target, with live animated progress bar (`48% / Target 68%`).
3. **Green (`CHARGING_READY`)** — Target reached (`✅ TARGET 68% REACHED`) or plugged in at `≥ 80%`. Unplug to unlock cleanly to the Home screen.

---

## Key Features

- **Single Unified Architecture**: One `specialUse` Foreground Service (`PowerGuardService`), one `DeviceProtectedStorage` state machine (`PowerGuardState`), a native `TYPE_APPLICATION_OVERLAY` fullscreen shield (`LockOverlayController`), and a hardened `LockActivity` (`resizeableActivity="false"`).
- **Tamper- & Low-RAM-Resilient (3-Layer Hardening)**:
  - **OS-Level Charging Wake (`JobScheduler` `setRequiresCharging(true)`) + Periodic 15-Min Watchdog + Crash/Task-Swipe Auto-Restart**: Even if Android's Low Memory Killer (`lmkd`) on 2–3 GB RAM tablets kills the background service while gaming, Android OS automatically revives `PowerGuard` the instant a charger is plugged in.
  - **Impenetrable `TYPE_APPLICATION_OVERLAY` Shield**: Cannot be minimized via Home, Recents, Notification Shade, Samsung Split-Screen, or Pop-Up View, and is immune to Android 14 Background Activity Launch cooldowns.
  - **Active 1.5s Enforcement Watchdog**: Automatically re-asserts lock layers while awake & locked, and pauses completely when unlocked or screen-off for zero battery overhead.
- **Immutable Target Until Fulfilled**: Re-plugging after a loose cable never penalizes or bumps the target; deliberately draining the battery never lowers the target.
- **No Re-Trigger on Same Session**: Once a target is reached (e.g. `68%`), continuing to charge to `69%`, `75%`, etc. stays Green until unplugged.
- **Remote Parental Override via Google Family Link**:
  - Zero on-device PINs for kids to spy on or guess.
  - Block `PowerGuard` remotely from **Google Family Link** during travel emergencies; when unblocked (`MY_PACKAGE_UNSUSPENDED`), any unfinished old commitment is automatically cleared before resuming live monitoring.
- **Stealth Launcher Footprint**: `CATEGORY_INFO` + `excludeFromRecents="true"` keeps `PowerGuard` hidden from Home Screen, App Drawer, and Recent Apps.
- **Automatic 8-Language Localization**: English, Bahasa Indonesia, Bahasa Melayu, 日本語, 한국어, 简体中文, العربية (RTL), and Español.

---

## State Machine

```mermaid
stateDiagram-v2
    [*] --> Unlocked : Battery > 20% (Unplugged)
    Unlocked --> RedLock : Battery <= 20% (Target = 50%)
    Unlocked --> AmberCharging : Plugged in at < 80% (Target = min(80, max(50, level + 20)))
    Unlocked --> GreenCharging : Plugged in at >= 80% (Free Zone)
    RedLock --> AmberCharging : Charger Plugged In (Red -> Amber)
    AmberCharging --> RedLock : Early Unplug before Target (Amber -> Red, Zero Flash)
    AmberCharging --> GreenCharging : Reaches Target or BATTERY_STATUS_FULL (Amber -> Green)
    GreenCharging --> Unlocked : Charger Unplugged
```

---

## Quick Install & Migration from Legacy `BatteryLock` + `ChargeLock`

```bash
# 1. (Optional) Uninstall legacy split apps if previously installed
adb uninstall com.ravi.batterylock || true
adb uninstall com.ravi.chargelock || true

# 2. Build Debug APK
./gradlew testDebugUnitTest assembleDebug

# 3. Install PowerGuard APK
adb install -r app/build/outputs/apk/debug/app-debug.apk

# 4. Grant Overlay, Notification, & OEM Background Exemptions (Samsung / Xiaomi / etc.)
adb shell appops set com.ravi.powerguard SYSTEM_ALERT_WINDOW allow
adb shell appops set com.ravi.powerguard RUN_IN_BACKGROUND allow
adb shell appops set com.ravi.powerguard RUN_ANY_IN_BACKGROUND allow
adb shell pm grant com.ravi.powerguard android.permission.POST_NOTIFICATIONS
adb shell dumpsys deviceidle whitelist +com.ravi.powerguard

# 5. Launch MainActivity once to exit Android's fresh-install STOPPED state and start PowerGuardService
adb shell am start -n com.ravi.powerguard/.MainActivity
```

---

## Project Structure

```text
app/src/main/
├── AndroidManifest.xml
├── java/com/ravi/powerguard/
│   ├── PowerGuardApp.kt              # Auto-starts service, schedules watchdogs, & crash recovery
│   ├── PowerGuardState.kt            # Direct-boot safe unified state machine & persistence
│   ├── PowerGuardWatchdogJobService.kt # OS charging-trigger & 15-min periodic revival jobs
│   ├── BootReceiver.kt               # Boot, package update, & Family Link unsuspend receiver
│   ├── PowerGuardService.kt          # Single charging & battery monitor + 1.5s enforcement watchdog
│   ├── LockOverlayController.kt      # Lightweight native Canvas TYPE_APPLICATION_OVERLAY shield
│   ├── LockActivity.kt               # Hardened non-resizeable fallback lock Activity
│   ├── MainActivity.kt                 # Stealth permission diagnostics & live status screen
│   └── ui/theme/                       # Material 3 Emerald/Amber/Crimson theme definitions
└── res/                                # Custom adaptive vector icon, status icon, & 8 locales
```

---

## Testing & Verification

Run the JVM unit test suite (covers dynamic target math, 21% anti-yo-yo, 48%→68% anti-shift, immutable target on replug/drain, `BATTERY_STATUS_FULL`, unplug race protection, and mechanical bounce window):

```bash
./gradlew testDebugUnitTest
```

### Samsung One UI & Family Link Setup Tips
- Add **PowerGuard** to **Settings → Battery → Background usage limits → Never auto sleeping apps** on low-RAM tablets (`2–3 GB`).
- Disable **Edge Panels** (`adb shell settings put secure edge_enable 0`) so kids cannot pull side panels while locked.
- Replaces legacy companion apps [**ChargeLock**](https://github.com/Ravizikrillah/ChargeLock) and [**BatteryLock**](https://github.com/Ravizikrillah/BatteryLock) with one unified, hardened APK.

---

## License

Released under the [MIT License](LICENSE).
