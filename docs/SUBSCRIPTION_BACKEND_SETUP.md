# Barrier subscription backend setup

This repository intentionally contains no Supabase URL, anon key, service-role key,
Google service-account JSON, or other deployment secret.

## Product contract

- Google Play subscription product ID: `barrier_premium_yearly`
- Product type: subscription
- Base plan: yearly auto-renewing
- Introductory offer: one eligible 14-day free-trial phase
- All Barrier features are available while the verified subscription entitlement is valid.
- There is no permanently free tier.

Create the subscription and offer in Play Console. The Billing Library only displays
offers that Google Play says are eligible for the current Play account. The app must
not create its own trial clock or grant a trial merely because the user installed it.

## Supabase setup

1. Create a Supabase project.
2. Apply `supabase/migrations/20261213000100_subscription_entitlements.sql`.
3. Create a Supabase Auth provider (email/password is sufficient for the first version).
4. Deploy the `verify-subscription` Edge Function.
5. Configure these Edge Function secrets:
   - `GOOGLE_PLAY_SERVICE_ACCOUNT_JSON`
   - `GOOGLE_PLAY_PACKAGE_NAME=com.rushgames.barrier`
   - `GOOGLE_PLAY_SUBSCRIPTION_PRODUCT_ID=barrier_premium_yearly`
6. Configure Supabase's standard `SUPABASE_URL`, `SUPABASE_ANON_KEY`, and
   `SUPABASE_SERVICE_ROLE_KEY` function secrets.
7. Link the Google Play Developer API service account to the Play Console app and
   grant the required subscription/order permissions.

## Purchase flow contract

1. Connect BillingClient and query `barrier_premium_yearly`.
2. Display the eligible offer returned by Play. Select an offer whose first phase
   is zero-priced and has billing period `P14D`; never hardcode its offer token.
3. Launch Google Play Billing.
4. Do not grant access for `PENDING` purchases.
5. Send the purchase token and product ID to the authenticated
   `verify-subscription` Edge Function.
6. Grant access only after the backend confirms the entitlement was saved.
7. Acknowledge the purchase only after successful verification and persistence.
8. Re-query purchases on app resume and restore. Refresh server entitlement as well.

## Production work still required

- Implement the Android Supabase Auth client and secure token persistence.
- Connect the Billing adapter to the paywall and entitlement state holder.
- Add RTDN Pub/Sub processing. Notifications must be deduplicated and followed by
  a fresh Google Play Developer API lookup; do not trust RTDN payloads as the full
  subscription state.
- Implement entitlement refresh, offline cache policy, cancellation, grace period,
  account hold, pause, expiry and revocation handling.
- Do not lock the user inside an already-running strict session when entitlement
  expires. Preserve a safe exit and deterministic session completion behavior.
- Add instrumentation/unit tests and validate using Play license testers before
  production rollout.

The current Android billing adapter is deliberately not wired to grant premium
access before backend verification is deployed and configured.
