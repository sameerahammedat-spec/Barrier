# Android branch integration audit

Audit date: 2026-12-25
Repository: sameerahammedat-spec/Barrier

## Selected integration baseline

Create the integration branch from `feature/play-subscription-trial-gating` at
`96b5d6709ea159bd4dd40c5f7a342a99c08c704d`.

The branch `integration/android-baseline` was created from that exact commit.
No existing branch was overwritten and no existing branch was merged or deleted.

## Why this baseline

- It is 254 commits ahead of `master` and 0 commits behind it.
- It contains the December 11 Android 16 / Kotlin-Hilt compatibility work.
- It includes the December 13 browser/app enforcement diagnostics and the
  AccessibilityService-based restriction presentation fixes.
- It includes the December 13 Play Billing adapter and subscription entitlement
  model, plus the December 15 Firebase Android configuration and Firestore rules.
- GitHub Actions reports successful Android validation runs on the branch head
  `96b5d670`. The workflow runs `testDebugUnitTest`, `assembleDebug`, and
  `lintDebug`. These are CI results, not physical-device verification.

## Relevant branch findings

- `feature/strict-device-owner-enforcement`: earlier foundation; the selected
  baseline is its descendant and includes its 224-commit history.
- `fix/enforcement-diagnostics-and-session-setup`: 11 commits after the strict
  branch. Its browser-only AccessibilityService scope, app-restriction delegation,
  task reuse and website target refresh are included in the selected baseline.
- `feature/core-enforcement-payment-safety`,
  `feature/accessibility-unified-app-website-enforcement`,
  `feature/banking-compatibility-usage-stats`, and
  `feature/fast-website-enforcement-vpn`: earlier or parallel development lines;
  their relevant common work is represented in the selected baseline, but the
  branches remain preserved for reference.
- `fix/reliable-app-blocking-v2` and
  `feature/usage-stats-overlay-enforcement`: diverged after the banking-
  compatibility line and contain a separate `AppBlockOverlay` approach plus
  additional foreground Activity lifecycle handling. Do not merge these branches
  wholesale. Review and selectively port only changes proven to improve the
  selected AccessibilityService-based approach. In particular, do not introduce
  a second competing restriction surface without device tests.
- `production-readiness/phase-1-hardening`: earlier baseline work already included
  in the selected branch's ancestry.
- `fix/hilt-kotlin-metadata-compat`: earlier compatibility line; the selected
  baseline includes later Hilt/Kotlin metadata fixes.

## Confirmed gaps in selected baseline

### App and website enforcement

- App enforcement still relies on UsageStats foreground detection and a
  restriction Activity requested through the connected AccessibilityService.
- Website checks inspect accessibility content only for supported browsers;
  this is not universal device-wide URL filtering.
- Browser event timing, page-render race, OEM behavior, overlay/Activity behavior,
  and banking-app compatibility require physical-device verification.
- UsageStats polling is still once per second.
- Device Admin is not equivalent to managed Device Owner enforcement or
  uninstall protection.

### Subscription architecture conflict — must resolve before implementation

The branch contains Firebase Android dependencies, a Firebase
`google-services.json`, Firestore rules, and Firebase architecture documentation.
However, the purchase-verification Edge Function and SQL schema are Supabase-based,
and the setup document instructs creating Supabase Auth and deploying a Supabase
Edge Function. Meanwhile, `AuthRepository` explicitly reports Firebase
Authentication as unavailable, and the Billing adapter is not connected to a
paywall or entitlement state holder.

Choose one backend architecture and remove the unused/conflicting path before
wiring purchase verification. Do not deploy either backend based on the current
mixed documentation.

### Release

- The selected CI workflow validates unit tests, debug APK assembly and lint.
- Release signing, release AAB generation, Play Console declarations, subscription
  offer setup, purchase verification, RTDN reconciliation and license-tester
  purchase flows remain outstanding.
- CI success does not replace local clean build, phone testing or Play testing.

## Next integration sequence

1. Keep `master` and all feature branches unchanged.
2. Use `integration/android-baseline` as the only integration target.
3. Review the divergent foreground-event improvements from
   `fix/reliable-app-blocking-v2` and overlay experiment before porting anything.
4. Resolve the Firebase-versus-Supabase backend choice before subscription code
   is wired into the UI.
5. Run a clean local Gradle test/build/lint baseline and record results.
6. Only then proceed to physical-device tests and release work.
