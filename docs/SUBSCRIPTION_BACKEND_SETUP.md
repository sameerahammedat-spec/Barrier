# Barrier Firebase subscription backend setup

This repository uses Firebase Authentication, Cloud Firestore and Firebase Cloud Functions. The former Supabase setup is not part of the selected implementation.

## Product contract

- Package: `com.rushgames.barrier`
- Google Play product ID: `barrier_premium_yearly`
- Product type: yearly auto-renewing subscription
- Introductory offer: eligible 14-day free trial
- Full access only while a Google Play subscription is verified as trial/active/valid.
- No permanently free tier and no client-created trial clock.

## Implemented backend endpoints

- Callable function: `verifyBarrierSubscription`
  - Requires Firebase Authentication and Firebase App Check.
  - Accepts only the configured product ID and purchase token.
  - Re-queries Google Play Developer API using server application credentials.
  - Writes `users/{uid}/entitlement/current` using Admin SDK.
  - Prevents the same purchase token from being linked to two Barrier accounts.
- Pub/Sub function: `reconcilePlaySubscription`
  - Subscribes to topic `play-rtdn`.
  - Deduplicates processed message IDs.
  - Re-queries Google Play; notification payload is not treated as authoritative state.
  - Updates the server-owned entitlement.

The backend uses Application Default Credentials. Do not commit a Play service-account JSON key or service-role credential. Grant the Cloud Functions runtime service account the required Google Play Console API access. The current offer phase returned by Google Play is used to distinguish a free trial from the paid base phase; the actual 14-day duration remains a Play Console product configuration that must be verified with a license tester.

## Firebase and Google Play setup still required

1. Select Firebase project `barrier-1ff0e` and enable Email/Password in Authentication.
2. Create the Firestore database and deploy `firestore.rules`.
3. Enable Firebase App Check for Android using Play Integrity. Configure a debug token for local debug builds only.
4. Create `barrier_premium_yearly` in Play Console with a yearly base plan and a 14-day free trial.
5. Configure the eligible offer with a 14-day free-trial phase in Play Console. The backend identifies the current phase using `lineItems[].offerPhase.freeTrial` from `purchases.subscriptionsv2.get`; it does not infer a trial from a developer-defined offer tag.
6. Create Pub/Sub topic `play-rtdn` in the same Google Cloud project.
7. Configure the Play Console Real-time developer notifications topic to that exact topic. Grant the Google Play notifications publisher permission to publish to it.
8. Enable the Google Play Android Developer API and grant the Cloud Functions runtime service account the minimum subscription/order permissions in Play Console.
9. Upgrade Firebase to Blaze before deploying Cloud Functions. Configure billing budgets and alerts.
10. Deploy with `firebase deploy --only firestore:rules,functions`.
11. Test with Play license testers on an internal testing track.

## Important remaining Android work

The Android app still needs to call `verifyBarrierSubscription` after a purchase and after restore, wait for server confirmation, acknowledge only verified purchases, read the server entitlement, and enforce the entitlement gate. The current Billing adapter is not yet connected to that flow. Do not ship or claim end-to-end subscription enforcement until this is complete.

## Operational cautions

- RTDN reconciliation requires the purchase token to have been mapped to a Firebase UID by a successful verification call at least once.
- Never accept client-supplied expiry dates or premium flags.
- Do not store raw purchase tokens in Firestore.
- Do not end or trap an already-running strict session when an entitlement expires; preserve the safe exit behavior.
