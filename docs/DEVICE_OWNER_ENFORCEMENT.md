# Barrier Device Owner enforcement (experimental)

## What this mode changes

When Barrier is provisioned as the **Device Owner** of a fully managed Android device, it can use `DevicePolicyManager.setPackagesSuspended()` to prevent selected installed third-party apps from launching. This is package-level Android policy enforcement; it does not depend on polling which app is currently in the foreground, an Accessibility service, or a draw-over-other-apps overlay.

This is an advanced, opt-in device-management mode. It is not the same as enabling the legacy Device Administrator screen.

## Important provisioning requirements

- Device Owner can only be established through Android managed-device provisioning (for example QR/NFC/zero-touch) or a development ADB provisioning flow on an eligible, unprovisioned test device.
- A normal already-configured phone cannot be silently converted. In practice, plan for a factory reset and complete device provisioning.
- Device Owner is intended for fully managed/company-owned or dedicated devices. It gives Barrier broad device-management authority. Do not enable it on a primary phone without understanding the consequences.
- Removing Device Owner is controlled by Android and is not an ordinary in-app toggle. Plan a documented deprovisioning/recovery procedure before testing.
- This branch adds the Android 12+ DPC provisioning callbacks and package-suspension engine. It does not claim Play Store approval, a managed Google Play/Android Management API enrollment backend, or OEM compatibility. Android 8–11 users can use the documented ADB path for development validation; the modern QR callback flow is not implemented for those older versions.

## Development-only ADB provisioning

Use a spare test device or emulator. Do not use a daily-use phone.

1. Factory-reset the test device and leave it eligible for Device Owner provisioning.
2. Install the debug APK.
3. From an authorized development workstation, run:

```powershell
adb shell dpm set-device-owner com.rushgames.barrier/.receiver.BarrierDeviceAdminReceiver
```

4. Verify ownership:

```powershell
adb shell dumpsys device_policy
```

The output must identify `com.rushgames.barrier/.receiver.BarrierDeviceAdminReceiver` as Device Owner. Merely seeing Barrier under active device administrators is not sufficient.

ADB provisioning is for development and validation, not an end-user onboarding method.

## Enforcement behaviour in this branch

- `BLOCK_SELECTED`: suspends selected installed launchable third-party app packages.
- `ALLOWLIST_ONLY`: suspends installed launchable third-party app packages not on the session allowlist.
- Session blocklists and unsupported-browser rules are included.
- Barrier itself, configured protected packages, known financial/payment package IDs, and all system apps are excluded. Only packages exposed through the launcher app picker are considered, avoiding non-launchable helper/service packages. Finance-category detection and the package list are safeguards, not a guarantee that every bank app is identified; unknown banking apps should be added to the explicit protected list before production.
- Barrier tracks only packages it successfully suspended. It does not unsuspend packages that were already suspended by another policy controller.
- Packages removed from the desired rule set are unsuspended. Stopping or expiring a session releases Barrier-owned suspensions.
- Packages Android refuses to suspend are reported as failures; they are not silently reported as blocked.

## Critical limitation / recovery

Device Owner suspension persists at the Android package-policy layer. If Barrier is force-stopped, crashes, loses its data, or is removed while packages remain suspended, the normal service cleanup path may not run. The app therefore must not be marketed as an unbreakable consumer focus lock. Test session-expiry recovery and maintain a device-owner recovery/deprovisioning procedure before production use.

## Verification checklist

- Confirm Device Owner using `dumpsys device_policy`.
- Confirm an ordinary third-party package becomes suspended during an active matching session.
- Confirm it cannot launch (not merely that Barrier displays an overlay).
- Confirm the package is unsuspended immediately after session expiry/cancellation.
- Confirm financial apps, system apps, launcher, settings, dialer, package installer, and Barrier itself remain available.
- Force-stop Barrier during a test session and verify the documented recovery path before using this on a personal device.
- Repeat on each supported OEM/Android version. No device-level result should be inferred from unit tests or a successful APK build alone.
