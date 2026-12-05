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

## App-blocking policy

There is no hardcoded financial-app exclusion list and no special bank/UPI bypass in Barrier's app-rule evaluator.

- Every installed application that is not an essential Android/system package or Barrier itself can be selected in a session's Block Selected list.
- Every installed application can be excluded from an Allowlist Only session by adding it to the allowlist.
- Custom app blocklists follow the same rule evaluation.
- Google Pay, BHIM, Indian Bank IndOASIS, PhonePe, Paytm and other financial apps are not silently exempted by package name.
- If a user selects a banking/payment app for blocking, UsageStats-based app enforcement may show Barrier's restriction screen for that app. The user should understand this before starting the session.

The protected-package list is limited to Android/system-critical packages, the current HOME app, the default dialer and Barrier itself. It must not include financial apps.

Removing the financial-app exclusion UI does not make Accessibility invisible to banks. It only removes Barrier's own special-case app-blocking exemption.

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
- Financial apps are not special-cased by the app-rule evaluator; a selected banking app is treated like any other non-system app.

These tests are committed but have **not yet been executed in a local Gradle environment**.

## Manual device test matrix

Use a physical device with Usage Access granted. Do not conduct real transactions.

1. Disable Accessibility; verify app blocking still works using Usage Access.
2. Enable Accessibility; open Chrome and test a known blocked domain.
3. Open Chrome, then rapidly switch to GPay; verify Barrier never displays a restriction screen over GPay.
4. Confirm no restriction screen appears over a banking app unless that exact app was explicitly selected by the active session's app rules.
5. Navigate only as far as non-sensitive login/landing screens. Do not enter passwords, OTPs, UPI PINs, card details or account data.
6. Verify the service does not log page text, credentials or transaction information. Inspect logcat for Barrier tags.
7. Create a test session that explicitly selects a banking app for blocking; verify the restriction is enforced through UsageStats and that the app is no longer silently exempted.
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
