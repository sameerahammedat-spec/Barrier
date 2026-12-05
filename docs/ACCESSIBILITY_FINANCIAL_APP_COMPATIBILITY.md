# Accessibility and Financial-App Compatibility

## Architecture

Barrier uses two separate enforcement paths:

- **App blocking:** `UsageStatsManager` in `BlockingService`. It does not require the Accessibility service.
- **External-browser website checks:** optional `BarrierAccessibilityService`, scoped to Chrome, Edge and Google Search. Website checks pause when the user disables this service.

Barrier does not hide its Accessibility service, falsify service metadata, or bypass a financial app's security checks. A financial app may enumerate enabled Accessibility services system-wide even when Barrier receives no events from that app. Package filtering cannot prevent that detection.

## Accessibility configuration

Current configured events:

- `TYPE_WINDOW_STATE_CHANGED`
- `TYPE_WINDOW_CONTENT_CHANGED`
- `TYPE_VIEW_TEXT_CHANGED`

Configured package names:

- `com.android.chrome`
- `com.microsoft.emmx`
- `com.google.android.googlequicksearchbox`

Other configuration:

- Feedback: `FEEDBACK_GENERIC`
- `canRetrieveWindowContent=true`: retained because external-browser website enforcement needs the browser's address bar and accessible page text.
- Runtime flags: only `FLAG_REPORT_VIEW_IDS`, retained because the URL extractor recognizes browser address-bar resource IDs.
- `FLAG_RETRIEVE_INTERACTIVE_WINDOWS`: not requested.
- `FLAG_INCLUDE_NOT_IMPORTANT_VIEWS`: not requested.
- Gesture dispatch: not implemented or declared.
- `isAccessibilityTool=false`: retained truthfully; Barrier is not an assistive technology service.

Before traversing any node, Barrier verifies that the active root package exactly matches the supported browser package on the event. This rejects window-switch races. Password nodes are skipped; password text-change events are ignored. Event text payloads are not read. Queued child nodes are recycled even if traversal exits early.

The service still reads browser node text, content descriptions and hints when required for URL/page checks. It does not subscribe to financial app packages and does not intentionally read their screens.

## Financial app exclusions

Settings > Financial App Exclusions controls which known packages Barrier skips while enforcing app/session rules. Exclusions are enabled by default. Disabling an exclusion means the app can again be selected by session app rules or custom app blocklists.

Default package entries:

| App | Package |
|---|---|
| Google Pay | `com.google.android.apps.nbu.paisa.user` |
| PhonePe | `com.phonepe.app` |
| Paytm | `net.one97.paytm` |
| BHIM | `in.org.npci.upiapp` |
| Amazon Pay (Amazon app) | `in.amazon.mShop.android.shopping` |
| ICICI iMobile | `com.csam.icici.bank.imobile` |
| SBI UPI | `com.sbi.upi` |
| ICICI Pockets | `com.icicibank.pockets` |
| Axis Mobile | `com.axis.mobile` |
| Axis Pay | `com.upi.axispay` |
| Bank of Baroda UPI | `com.bankofbaroda.upi` |
| Indian Bank IndOASIS | `com.IndianBank.IndOASIS` |
| HDFC (Snapwork) | `com.snapwork.hdfc` |
| HDFC (Wibmo) | `com.enstage.wibmo.hdfc` |

The UPI package identifiers are a maintained sample, not an exhaustive or authoritative catalogue. The Indian Bank package identifier is based on a third-party app catalogue and should be confirmed against the installed app on a test device. Users can toggle any listed exclusion in Settings. A future enhancement can add an installed-app picker for additional financial apps.

These exclusions affect Barrier's own app-blocking behavior only. They do not affect what a financial app can discover in Android's enabled Accessibility-service list.

## UsageStats compatibility

- API 29+: foreground transitions use `ACTIVITY_RESUMED`.
- API 26–28: foreground transitions use `MOVE_TO_FOREGROUND`.
- The service seeds its last foreground package from recent event history once, then uses an overlapping incremental event window and retains the latest foreground package. This avoids losing the current app merely because its original resume event aged out of a short rolling query.
- Session data is loaded once per monitoring iteration rather than queried a second time inside the foreground check.
- The persistent notification is refreshed only when its displayed remaining-minute value changes.
- Poll interval remains one second; real-device latency and battery impact still require measurement.

UsageStats remains subject to user-granted Usage Access, OEM background limits, Android scheduling, and incomplete/misordered event histories. It is not guaranteed to detect every transition instantly.

## Permission and manifest review

The current manifest remains unchanged by this feature:

- `PACKAGE_USAGE_STATS` — app monitoring; user grants special access in Settings.
- `BIND_ACCESSIBILITY_SERVICE` — system binding permission on the Accessibility service declaration.
- `FOREGROUND_SERVICE` and `FOREGROUND_SERVICE_SPECIAL_USE` — persistent app-monitoring service.
- `RECEIVE_BOOT_COMPLETED`, `POST_NOTIFICATIONS`, `VIBRATE`, `ACCESS_NOTIFICATION_POLICY`, `WAKE_LOCK`, `SCHEDULE_EXACT_ALARM`, `INTERNET`, `ACCESS_NETWORK_STATE`, `QUERY_ALL_PACKAGES`.
- No VPN/DNS service or VPN permission is present.
- No `SYSTEM_ALERT_WINDOW` permission is declared in the manifest; the existing permission UI should not be interpreted as proof that Barrier has overlay access.
- Minimum SDK 26, compile SDK 35, target SDK 35.

`QUERY_ALL_PACKAGES` is used by the installed-app selection feature and remains a separate Google Play policy-review item.

## Automated tests added

- API 26–28 versus API 29+ UsageStats foreground event selection.
- Accessibility root package must match the emitting supported browser package.
- Financial packages are protected in both Block Selected and Allowlist Only session modes.
- A user who removes an app from the financial exclusion set can apply normal session rules to it.

These tests are committed but have **not yet been executed in a local Gradle environment**.

## Manual device test matrix

Use a physical device with Usage Access granted. Do not conduct real transactions.

1. Disable Accessibility; verify app blocking still works using Usage Access.
2. Enable Accessibility; open Chrome and test a known blocked domain.
3. Open Chrome, then rapidly switch to GPay; verify Barrier never displays a restriction screen over GPay.
4. Open GPay, PhonePe, Paytm, BHIM and Indian Bank IndOASIS; verify no Barrier app-block screen appears while their exclusions are enabled.
5. Navigate only as far as non-sensitive login/landing screens. Do not enter passwords, OTPs, UPI PINs, card details or account data.
6. Verify the service does not log page text, credentials or transaction information. Inspect logcat for Barrier tags.
7. In Settings, disable one financial exclusion and verify the user understands that ordinary session rules can then block that app; re-enable it afterward.
8. Test Block Selected, Allowlist Only, custom app blocklists, scheduled sessions and Strict Mode with ordinary non-financial test apps.
9. Repeat on API 26–28 and API 29+ if available.
10. Reboot, test service recovery, screen-off/background behavior and battery optimization settings.
11. Compare GPay/banking behavior with Barrier Accessibility enabled versus disabled. If the bank still blocks while enabled, disable Barrier Browser Filter in Android Accessibility settings. Do not attempt to conceal the service.

Record Android version, device model, app versions, Usage Access state, Accessibility state and observed latency. Never capture or share screenshots containing balances, account identifiers, OTPs or payment data.

## Remaining limitations

- A package exclusion cannot guarantee that a bank accepts an enabled third-party Accessibility service.
- External-browser URL/page inspection still requires window-content retrieval and therefore retains more capability than a pure foreground-app detector.
- Website checks cover only the configured browsers and accessible UI nodes; they are heuristic and can miss pages.
- UsageStats enforcement must be validated on real devices, especially OEM-modified Android builds.
- Build, unit-test and physical-device results are pending.


## UsageStats app-block enforcement — overlay requirement

UsageStats access is a foreground-app detection signal; it does not itself place a blocking UI above another app. Starting `RestrictionActivity` directly from the background monitoring service is not a reliable enforcement mechanism on modern Android because background Activity starts are restricted.

The app-block path now uses a temporary `TYPE_APPLICATION_OVERLAY` full-screen surface:
- The manifest declares `SYSTEM_ALERT_WINDOW`; the user must grant "Display over other apps" in Android settings.
- The overlay consumes touches and is shown only while the current foreground package is blocked by the active session.
- It is removed when the foreground package becomes allowed, protected, financially excluded, Barrier itself, or monitoring stops.
- The overlay is not used as a persistent floating control and does not intentionally cover payment apps.
- If the permission is missing or Android rejects the window, Barrier logs the failure and reports that app enforcement is unavailable; UsageStats detection alone is not described as successful blocking.

This is an explicit, user-consented permission and is not a way to hide Barrier from financial apps. A bank may independently object to apps that hold overlay permission, even when Barrier's overlay is not currently visible. Device/OEM behaviour and Play policy eligibility must be reviewed before release.

### Required real-device validation

1. Grant Usage Access and Display over other apps.
2. Turn Barrier Accessibility OFF.
3. Start an Allowlist Only session with only Settings/phone essentials intentionally permitted.
4. Open Adobe Scan (package expected to be verified on device as `com.adobe.scan.android`).
5. Confirm the temporary Barrier surface appears above Adobe Scan and consumes taps.
6. Return Home, open an allowed app, and confirm the surface disappears immediately after foreground detection.
7. Open each payment app from Home and verify no Barrier surface remains above it.
8. Revoke overlay permission during a session and confirm the Protection Center no longer reports app enforcement active.

Not yet tested on a physical device. UsageStats delivery latency, overlay permission restrictions, OEM battery management, payment-app compatibility and Android 10–15 behaviour remain validation items.
