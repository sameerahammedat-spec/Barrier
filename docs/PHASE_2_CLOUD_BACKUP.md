# Cloud Backup and Consistency Hardening

## Scope delivered

- Stable cloud identity (syncId) for every local blocklist.
- Room migrations 3 → 4 and 4 → 5 add stable cloud identities and durable tombstones without deleting user data.
- Room migration 5 → 6 changes blocked-app identity to `(packageName, blocklistId)`, so the same app can belong to multiple blocklists without overwriting another list's entry.
- Existing seeded default lists receive the same stable IDs across devices.
- Authenticated Firestore backup and restore for blocklist names, categories, enabled state, blocked apps, and blocked websites.
- Timestamp-based conflict policy: newer local copy uploads; newer cloud copy restores; equal timestamps are left untouched.
- Durable deletion tombstones are uploaded before blocklist payloads, and prevent older devices from resurrecting deleted lists.
- Remote deletions are applied locally only when the list is not protected by an active Strict Mode session.
- Deleting a local blocklist now removes its child app and website rows in the same Room transaction and records a tombstone.
- Room transaction protects each restored blocklist and its child rows.
- Manual and WorkManager sync operations are serialized by a repository mutex to avoid overlapping merge passes in the app process.
- Local blocklists and their app/website child rows are captured in one Room read transaction before upload, preventing mixed-version cloud payloads during concurrent local edits.
- Scheduled work is bound to the Firebase UID that enabled backup; queued work exits without syncing if a different account is currently signed in.
- Firestore rules allow only the authenticated owner to read/write their own backup subtree.
- Settings exposes a manual Sync Blocklists action for Firebase accounts. Offline guest profiles cannot sync.

## Deliberately device-local

Active sessions, strict-mode runtime state, device permissions, accessibility state, usage access, device identifiers, and subscription entitlements are not backed up or restored. A second device must establish its own enforcement permissions and sessions.

## Current limitations before production rollout

- Tombstones are retained indefinitely for safety. A future compaction policy must account for every registered device before removing them.
- A failed first manual sync queues a network-constrained one-time retry with exponential backoff. Periodic 12-hour sync is enabled after the first successful backup.
- Theme and other preferences are not synced in this phase.
- After the first successful manual sync, WorkManager schedules a network-constrained background sync every 12 hours with exponential retry backoff. Android may defer execution under battery and background restrictions.
- Merge uses per-blocklist updatedAt timestamps. It is not a field-level merge.
- A very large blocklist may exceed Firestore's per-document size limit; payload chunking is a later hardening task.
- The sync mutex is process-local. Firestore timestamp conflict resolution remains the cross-device coordination mechanism; this is not a distributed lock.
- Firestore rules in firestore.rules are source changes only. They must be validated and deployed to the Firebase project before cloud sync can work in production.

## Validation

Run Android unit tests, debug assembly, and lint after pulling this phase. Then test with two signed-in test devices/accounts:
1. Device A creates a blocklist with app and website rules, then syncs.
2. Device B signs into the same Firebase account and syncs; the blocklist and child rules should restore.
3. Add the same app package to two different blocklists and confirm both memberships remain after sync.
4. Edit the same blocklist on each device at different times; the newer timestamp should win.
5. Delete a blocklist on Device A, sync, and confirm Device B removes it after sync unless an active Strict Mode session protects it.
6. Confirm active sessions and permissions are not copied to Device B.
7. Confirm a different Firebase account cannot read the first account's backup path.

Do not deploy the Firestore rules or perform the two-device test until local validation succeeds.