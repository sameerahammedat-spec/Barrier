# Android 16 (API 36) migration and Device Owner validation

## Build configuration changes

- `compileSdk = 36` and `targetSdk = 36`.
- Android Gradle Plugin 8.13.2; Gradle wrapper remains 8.14.3 (compatible with AGP 8.13).
- Kotlin and Kotlin serialization plugin 2.4.21; KSP 2.3.15.
- Compose BOM 2026.12.00.
- Stable AndroidX updates: Core 1.19.1, Activity 1.13.0, Lifecycle 2.10.0, Navigation 2.10.2, Room 2.8.5, DataStore 1.3.0, WorkManager 2.12.0.
- Coroutines 1.11.0 and kotlinx.serialization 1.13.0.

The project intentionally remains on AGP 8.x for this migration. Moving to AGP 9 is a separate migration because it changes built-in Kotlin integration and requires a coordinated Hilt/Gradle toolchain upgrade.

## Android 16 behavior review

- MainActivity and the full-screen restriction/alarm/launcher activities already call `enableEdgeToEdge()`. Verify status/navigation-bar insets and gesture navigation on API 36.
- Android 16 changes large-screen behavior for apps targeting API 36: orientation, aspect-ratio and resizability restrictions can be ignored on qualifying large-screen devices. The session launcher grid now uses adaptive columns rather than a fixed four-column layout.
- Verify the main Compose screens, dialogs, app picker, restriction screen and strict-alarm screen on a phone and a tablet/foldable emulator. Check landscape, split-screen, font scaling and keyboard resize.
- Device Owner user restrictions remain independent of target SDK. Test actual policy application on a dedicated Device Owner test device; an ordinary emulator/app install is not proof of enforcement.
- Predictive Back is enabled by default for apps targeting API 36 on Android 16. The app uses Compose `BackHandler`; verify back-to-home, cross-activity navigation, the restriction screen, and Strict Alarm emergency flow with gesture navigation.
- Android 16 also adjusts JobScheduler execution quotas. WorkManager 2.12.0 is included; verify session expiry and reboot recovery after prolonged background/idle periods. The AlarmManager expiry path is a secondary reconciliation trigger, not a guarantee of exact delivery.
- Do not claim that Barrier can lock Android Accessibility settings. Android exposes no public Device Owner user restriction for that setting.

## Required local verification

Run with JDK 21 and Android SDK Platform 36 installed:

```powershell
.\gradlew.bat --stop
.\gradlew.bat testDebugUnitTest --no-configuration-cache
.\gradlew.bat assembleDebug --no-configuration-cache
.\gradlew.bat lintDebug --no-configuration-cache
```

Install the API 36 debug APK on a non-production test device/emulator and exercise the UI matrix above.

## Device Owner test setup — dedicated test device only

**Do not run this on the user's primary phone.** Device Owner provisioning generally requires a fresh/unprovisioned device. Back up and factory-reset only a dedicated test device if necessary. Do not disable or uninstall Stay Focused or change its permissions on the user's daily phone.

1. Use a dedicated Android 16 emulator or spare physical device. Complete a fresh setup without adding personal accounts; confirm no other Device Owner is configured.
2. Build and install the debug APK:

   ```powershell
   .\gradlew.bat assembleDebug
   adb install -r .\app\build\outputs\apk\debug\app-debug.apk
   ```

3. Provision Barrier as Device Owner on that test device:

   ```powershell
   adb shell dpm set-device-owner com.rushgames.barrier/.receiver.BarrierDeviceAdminReceiver
   ```

   If Android reports that provisioning is not allowed, stop. Do not attempt to bypass setup restrictions on a personal device; reinitialize only the dedicated test device following Android's managed-device provisioning procedure.

4. Verify ownership:

   ```powershell
   adb shell dumpsys device_policy | Select-String -Pattern "Device Owner|com.rushgames.barrier" -Context 1,2
   ```

   Also confirm Barrier's Settings screen reports **Device Owner active**, not merely Device Admin active.

## Device Owner test matrix

| Scenario | Action | Expected result |
|---|---|---|
| Owner detection | Open Barrier Settings | Reports Device Owner active |
| Strict Mode start | Start a short Strict Mode session | Android accepts all three restrictions; session starts |
| Install restriction | Open system install flow while active | User-facing install is restricted |
| Uninstall restriction | Open Barrier app info while active | User-facing uninstall is restricted |
| App-control restriction | Open app-management controls while active | App-control actions are restricted by Android |
| Normal session | Start a non-strict session | Device Owner restrictions are not applied |
| Pause/completion | Pause or end the session | Restrictions are cleared after state reconciliation |
| Expiry | Let a short strict session expire | Restrictions clear; session becomes completed |
| Reboot | Reboot during a strict session | Remaining session is restored and policies are synchronized |
| Early alarm | Change device clock in a controlled test | Receiver rechecks persisted end time and reschedules if early |
| Policy failure | Revoke/alter test provisioning only on test device | Session start reports failure; no false success |
| Non-owner install | Install on a normal non-owner device | App clearly reports in-app-only Strict Mode capability |

Inspect user restrictions while the strict session is active and again after expiry:

```powershell
adb shell dumpsys user | Select-String -Pattern "no_install_apps|no_uninstall_apps|no_control_apps"
```

Expected active restrictions are `no_install_apps`, `no_uninstall_apps`, and `no_control_apps`. After expiry/cleanup, these Barrier-owned restrictions should no longer be present.

## Important test boundaries

- Do not use ADB package installation as the only proof of the install restriction; validate the user-facing Settings/installer flow.
- Do not expect Device Owner to make Accessibility services irrevocable. Android has no public policy for that.
- Do not test by disabling Stay Focused, revoking its Accessibility permission, or changing its strict-mode settings.
- Device Owner restrictions affect the whole test device. Keep the test device separate from personal/banking use.
- A successful unit test/build/lint run does not replace the on-device policy matrix.
