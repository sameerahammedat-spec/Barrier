# Barrier implementation plan

## Phase 1 — Critical foundation (in progress)

- Implement persistent protection state, honest live capability status, permission-aware service start/stop, and transactional session transitions.
- Keep automatic backup disabled until authenticated, consented backup exists.
- Add converter and session policy tests.
- **Database release decision (2026-11-17):** the project owner confirms no earlier Barrier version was distributed. Room schema version 2 is the initial release baseline; no v1 migration is required. Keep schema export enabled and commit the v2 schema. Do not add destructive migration fallback. Every future released schema version must have a forward migration and preservation test.
- Corrupt Room converter values now use safe read defaults. The converter itself does not write to the database, but a later Room entity update can persist those defaults; users are warned to recreate affected sessions before acknowledging recovery. The recovery notice is persisted in DataStore and checked by both enforcement paths across process restarts.
- Usage Access is rechecked during the running poll loop; revocation stops the foreground monitor. Accessibility permission status uses Android's enabled-service registry; the Protection Center separately tracks the service connection lifecycle. The Home screen now refreshes both special-access permission states when it resumes from Android settings.
- **Remaining Phase 1 gate:** compile and run the new recovery tests, then verify service recovery, permission revocation, process death and reboot on a working Android device. Unit/build success alone does not prove Android lifecycle behavior.

## Phase 2 — Core protection

- Separate app filtering from website filtering. App sessions use UsageStatsManager through BlockingService with Off, Block Selected, and Allowlist Only modes, persisted package selections, and essential-package exclusions. External-browser website checks remain an optional Accessibility-only path. Financial-app exclusions are configurable in Settings. This is source implementation on a feature branch and still requires build/device verification.
- Custom focus durations now target 5 minutes through 7 days with minute/hour/day input and an estimated end time; duration remains stored as whole minutes. Quick Session remains 25 minutes.
- Generate and commit the Room schema version 3 export from the local KSP build; verify the 2-to-3 migration preserves existing allowlist sessions before merging.
- Keep app blocking independent of Accessibility: UsageStatsManager is the app-enforcement path; Accessibility is reserved for supported-browser URL/page checks.
- Complete and test website rule parsing and subdomain matching; communicate browser coverage limits.
- Verify session scheduling, permission revocation, boot, force-stop, and Android background execution behavior.

## Phase 3 — Accounts and cloud

- Integrate Firebase Authentication and authenticated backup after `google-services.json`, enabled providers, OAuth fingerprints, Firestore schema/rules, and privacy/retention decisions are available.
- Add consent, backup/restore, conflict handling, retry behavior, and Firebase emulator tests.

## Phase 4 — Advanced protection

- Evaluate a licensed, privacy-conscious on-device content classifier; keep heuristic image detection labeled experimental or unavailable.
- VPN-based filtering is intentionally out of scope. Keep website enforcement in the supported-browser Accessibility path and clearly disclose its coverage limits.

## Phase 5 — Security and release

- Complete manifest, data, Accessibility disclosure, permissions, dependency, and Play policy review.
- Run physical-device tests, configure signing through local/CI secrets, build and verify a release AAB, and prepare privacy/data-safety/store materials.
