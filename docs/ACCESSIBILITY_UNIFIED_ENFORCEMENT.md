# Unified Accessibility App and Website Enforcement

## Branch scope

This branch changes Barrier's enforcement ownership so the AccessibilityService can enforce both app rules and supported-browser website rules. It does not change the default branch and is not merged.

## Runtime design

- `BarrierAccessibilityService` receives window-state events for installed packages because app-level allowlist/blocklist enforcement requires foreground package transitions.
- For non-browser packages, the service uses only the event's package name. It does not call `rootInActiveWindow`, traverse nodes, read text, or inspect window content.
- Only the explicitly supported browser packages enter the browser URL/page inspection path.
- Financial packages in `FinancialAppPackages.defaultPackages` and the user's `financialAppExclusions` are never blocked by Barrier rules. A foreground window-state event from one of these packages causes a payment-safety notification and `disableSelf()`.
- `BlockingService` remains active as the UsageStats fallback. While Accessibility is connected, it does not duplicate app restriction actions. When Accessibility disables itself, UsageStats resumes app-rule enforcement on its next polling pass.
- Website URL enforcement stops when Accessibility is disabled. UsageStats cannot replace URL inspection.

## Important Android limitation

This implementation does not guarantee that banking or payment apps will accept Barrier while its AccessibilityService is enabled. The service is globally registered with Android. Filtering event delivery, avoiding financial-app window inspection, and excluding financial packages from Barrier's own rules do not hide the enabled service from another app querying Android's enabled-service registry.

Automatic `disableSelf()` is best effort only. A payment app can perform its check before Barrier receives the foreground event. Android controls service unbinding and when the updated enabled-service list becomes observable. The user must manually re-enable Barrier in Accessibility settings after payment.

The service uses a broad event package scope because app blocking needs foreground package events across apps. It does not use broad window-content inspection: only supported browsers reach the browser tree extraction path. This is a deliberate trade-off and is not equivalent to a browser-only AccessibilityService.

## Protection behaviour

| Mode | App enforcement | Website enforcement |
|---|---|---|
| Accessibility connected | Accessibility window-state events | Supported browser URL/page inspection |
| Accessibility disabled after payment | UsageStats fallback | Paused |
| Usage Access unavailable while Accessibility disabled | App enforcement unavailable | Paused |
| Financial app in configured exclusions | Never blocked by Barrier | Service requests self-disable |

A locked session is not silently completed when Accessibility disables itself. However, the protection mode changes and website enforcement is paused. The UI and notification must describe that state accurately.

## Verification still required

All items below are untested until run on physical Android 14 and Android 15 devices:

1. Compile and run unit tests.
2. Verify app blocking in BLOCK_SELECTED, ALLOWLIST_ONLY, and app blocklist modes while Accessibility is connected.
3. Verify the UsageStats fallback after Accessibility calls `disableSelf()`.
4. Verify supported-browser website blocking and allowed-domain behaviour.
5. Verify configured financial apps are never blocked and trigger the disable notification.
6. Measure the interval between a financial app foreground transition, Barrier's callback, and service unbinding.
7. Test Google Pay, PhonePe, Paytm, BHIM, and the user's actual banking apps with Accessibility enabled and after automatic disable.
8. Verify that the service is manually re-enabled after payment; Barrier cannot re-enable it programmatically.
9. Verify Android 14/15 background activity launch behaviour for `RestrictionActivity`.
10. Verify that app-block overlays or restriction activities are dismissed before the financial app is usable.

## Release gates

- Do not claim guaranteed banking compatibility.
- Do not claim payment-app compatibility based only on package filtering.
- Confirm the in-app prominent disclosure and affirmative consent flow before enabling Accessibility.
- Verify Play Console Accessibility API declaration and current foreground-service declarations before release.
- Do not merge this branch until CI and physical-device tests pass.
