const test = require("node:test");
const assert = require("node:assert/strict");
const {
  mapSubscriptionState,
  parseExpiryTime,
  resolveEntitlementStatus,
  hasEntitlementAccess,
  shouldReplaceCurrentEntitlement,
} = require("../lib/subscription-domain.js");

const NOW = Date.parse("2026-12-29T12:00:00.000Z");
const FUTURE = NOW + 60_000;
const PAST = NOW - 60_000;

test("maps Google Play subscription lifecycle states", () => {
  assert.equal(mapSubscriptionState("SUBSCRIPTION_STATE_ACTIVE"), "ACTIVE");
  assert.equal(mapSubscriptionState("SUBSCRIPTION_STATE_CANCELED"), "CANCELED_BUT_VALID");
  assert.equal(mapSubscriptionState("SUBSCRIPTION_STATE_IN_GRACE_PERIOD"), "GRACE_PERIOD");
  assert.equal(mapSubscriptionState("SUBSCRIPTION_STATE_ON_HOLD"), "ON_HOLD");
  assert.equal(mapSubscriptionState("SUBSCRIPTION_STATE_PAUSED"), "PAUSED");
  assert.equal(mapSubscriptionState("SUBSCRIPTION_STATE_EXPIRED"), "EXPIRED");
  assert.equal(mapSubscriptionState("SUBSCRIPTION_STATE_PENDING_PURCHASE_CANCELED"), "REVOKED");
  assert.equal(mapSubscriptionState("unexpected"), "UNKNOWN");
});

test("parses expiry timestamps and rejects missing or malformed values", () => {
  assert.equal(parseExpiryTime("2027-01-01T00:00:00Z"), Date.parse("2027-01-01T00:00:00Z"));
  assert.equal(parseExpiryTime(undefined), null);
  assert.equal(parseExpiryTime("not-a-date"), null);
});

test("grants TRIAL only when Google Play reports the current free-trial phase", () => {
  assert.equal(
    resolveEntitlementStatus("SUBSCRIPTION_STATE_ACTIVE", true, FUTURE, NOW),
    "TRIAL",
  );
  assert.equal(
    resolveEntitlementStatus("SUBSCRIPTION_STATE_ACTIVE", false, FUTURE, NOW),
    "ACTIVE",
  );
});

test("does not grant access to expired or non-entitled states", () => {
  assert.equal(resolveEntitlementStatus("SUBSCRIPTION_STATE_ACTIVE", true, PAST, NOW), "EXPIRED");
  for (const status of ["PENDING", "ON_HOLD", "PAUSED", "EXPIRED", "REVOKED", "UNKNOWN"]) {
    assert.equal(hasEntitlementAccess(status, FUTURE, NOW), false, status);
  }
  assert.equal(hasEntitlementAccess("ACTIVE", null, NOW), false);
  assert.equal(hasEntitlementAccess("ACTIVE", PAST, NOW), false);
});

test("keeps access for a canceled subscription only until its verified expiry", () => {
  const status = resolveEntitlementStatus("SUBSCRIPTION_STATE_CANCELED", false, FUTURE, NOW);
  assert.equal(status, "CANCELED_BUT_VALID");
  assert.equal(hasEntitlementAccess(status, FUTURE, NOW), true);
  assert.equal(hasEntitlementAccess(status, PAST, NOW), false);
});

test("allows verified active and grace-period subscriptions", () => {
  assert.equal(hasEntitlementAccess("TRIAL", FUTURE, NOW), true);
  assert.equal(hasEntitlementAccess("ACTIVE", FUTURE, NOW), true);
  assert.equal(hasEntitlementAccess("GRACE_PERIOD", FUTURE, NOW), true);
});

test("does not let a delayed old purchase token overwrite a newer subscription", () => {
  const current = {
    purchaseTokenHash: "new-token",
    purchaseStartTimeEpochMillis: 200,
    expiresAtEpochMillis: 500,
  };
  assert.equal(shouldReplaceCurrentEntitlement(current, {
    purchaseTokenHash: "old-token",
    purchaseStartTimeEpochMillis: 100,
    expiresAtEpochMillis: 900,
  }), false);
});

test("accepts a newer replacement token and updates for the same token", () => {
  const current = {
    purchaseTokenHash: "old-token",
    purchaseStartTimeEpochMillis: 100,
    expiresAtEpochMillis: 500,
  };
  assert.equal(shouldReplaceCurrentEntitlement(current, {
    purchaseTokenHash: "new-token",
    purchaseStartTimeEpochMillis: 200,
    expiresAtEpochMillis: 600,
  }), true);
  assert.equal(shouldReplaceCurrentEntitlement(current, {
    purchaseTokenHash: "old-token",
    purchaseStartTimeEpochMillis: 100,
    expiresAtEpochMillis: 500,
  }), true);
});

test("uses expiry to order different tokens with equal start times", () => {
  const current = {
    purchaseTokenHash: "first",
    purchaseStartTimeEpochMillis: 100,
    expiresAtEpochMillis: 500,
  };
  assert.equal(shouldReplaceCurrentEntitlement(current, {
    purchaseTokenHash: "second",
    purchaseStartTimeEpochMillis: 100,
    expiresAtEpochMillis: 600,
  }), true);
  assert.equal(shouldReplaceCurrentEntitlement(current, {
    purchaseTokenHash: "second",
    purchaseStartTimeEpochMillis: 100,
    expiresAtEpochMillis: 400,
  }), false);
});
