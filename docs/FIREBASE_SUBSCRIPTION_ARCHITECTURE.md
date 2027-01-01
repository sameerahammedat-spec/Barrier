# Barrier Firebase + Google Play subscription architecture

## Firebase project

- Firebase project ID: `barrier-1ff0e`
- Android application ID: `com.rushgames.barrier`
- Firebase Android configuration: `app/google-services.json`
- Client SDKs: Firebase Authentication and Cloud Firestore
- Initial console plan: Spark (no-cost); Cloud Functions deployment requires Blaze.

The Firebase config file contains project/app identifiers and an API key, not a service-account private key. Never commit Google service-account JSON, Play Developer API credentials, private signing keys, or other server secrets.

## Product contract

- Product ID: `barrier_premium_yearly`
- Type: auto-renewing yearly subscription
- Introductory offer: Google Play eligible 14-day free trial
- Trial is granted by Google Play, not by an app-side clock.
- Full Barrier feature access during a verified trial and paid entitlement.
- No permanent free tier.

## Trust boundaries

1. Firebase Authentication identifies the account.
2. Google Play Billing displays the product and eligible offer and returns purchase tokens.
3. Android sends the purchase token to an authenticated trusted backend.
4. The backend verifies the token with the Google Play Developer API using a server-only service account.
5. Only after successful verification does the backend write
   `users/{uid}/entitlement/current` using the Firebase Admin SDK.
6. Android may read its own entitlement document, but Firestore rules prohibit client writes.
7. Real-time Developer Notifications (RTDN) arrive through Cloud Pub/Sub. A backend handler must deduplicate each message and re-query Google Play before changing entitlement state.

The app must not trust a local premium flag, client-provided expiry, or a successful BillingClient callback as proof of entitlement.

## Firestore entitlement document

Path: `users/{uid}/entitlement/current`

Server-written fields:
- `status`: `TRIAL`, `ACTIVE`, `CANCELED_BUT_VALID`, `GRACE_PERIOD`, `PENDING`, `ON_HOLD`, `PAUSED`, `EXPIRED`, `REVOKED`, or `UNKNOWN`
- `productId`: expected to equal `barrier_premium_yearly`
- `expiresAtEpochMillis`: Google Play expiry timestamp in milliseconds
- `verifiedAtEpochMillis`: backend verification timestamp
- `purchaseTokenHash`: SHA-256 digest for deduplication/audit; never expose the raw token to clients
- `autoRenewEnabled`: backend-derived renewal state\n- `accessGranted`: backend-derived convenience flag; clients must also require a supported status and a future expiry time

Firestore rules in this repository allow an authenticated user to read only their own entitlement and deny all client writes. All other collections remain closed until their rules are explicitly designed.

## App enforcement safety

- Room remains the source of truth for local blocklists and active focus sessions.
- Firebase, Firestore, BillingClient and network calls must never run inside
  `BlockingService` or `BarrierAccessibilityService`.
- Entitlement refresh runs in the app/repository layer and is cached locally.
- An expired entitlement must not trap a user inside an active strict session.
  Preserve a safe exit and deterministic session completion.
- A missing, stale or unverifiable entitlement is not a new trial. Do not start
  an unverified local 14-day timer.

## Console setup still required

1. Enable Email/Password (and optionally Google) under Firebase Authentication.
2. Create the Firestore database and deploy `firestore.rules`.
3. Create `barrier_premium_yearly` as a yearly auto-renewing subscription in Play Console.
4. Add an eligible 14-day free-trial offer to its yearly base plan.
5. Add license testers and use an internal testing track to test purchases.
6. Link a Google Cloud service account to the Play Console app with the minimum
   required Play Developer API permissions.
7. Enable Blaze before deploying Cloud Functions and configure budget alerts.
8. Configure RTDN with a Pub/Sub topic and a backend consumer.

## Implementation status

- [x] Firebase Android app registered and config file added.
- [x] Google Services Gradle plugin and Firebase Auth/Firestore SDK dependencies.
- [x] Firestore least-privilege rules baseline.
- [x] Architecture and trust-boundary documentation.
- [x] Firebase email/password registration and sign-in client flow; email verification is sent on registration. Google sign-in is not enabled.
- [ ] Firestore entitlement repository and local entitlement cache.
- [x] Callable Firebase Cloud Function verifies purchase tokens with Google Play Developer API and writes server-owned entitlements (deployment and Play API access still required).
- [x] Pub/Sub RTDN consumer with hashed message IDs, package/product checks, retry for temporarily unmapped tokens, linked-token ownership, stale-token protection, and Google Play re-query (deployment and Play Console topic configuration still required).\n- [x] Subscription state/expiry domain helpers and Node built-in unit tests.\n- [x] CI validation on Node.js 22 with lockfile-based install, tests, and npm audit.
- [ ] Connect BillingClient callbacks, restore flow, and paywall to verified entitlement.
- [ ] Deploy and validate backend; connect Android billing/paywall and entitlement gate; add CI, internal-track purchase tests, and physical-device validation.

Do not advertise subscription enforcement as production-ready until all unchecked
items have been implemented and tested.
