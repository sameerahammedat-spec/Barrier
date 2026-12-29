export type EntitlementStatus =
  | "TRIAL"
  | "ACTIVE"
  | "CANCELED_BUT_VALID"
  | "GRACE_PERIOD"
  | "PENDING"
  | "ON_HOLD"
  | "PAUSED"
  | "EXPIRED"
  | "REVOKED"
  | "UNKNOWN";

const ACCESSIBLE_STATUSES = new Set<EntitlementStatus>([
  "TRIAL",
  "ACTIVE",
  "CANCELED_BUT_VALID",
  "GRACE_PERIOD",
]);

export function mapSubscriptionState(state: string | null | undefined): EntitlementStatus {
  switch (state) {
    case "SUBSCRIPTION_STATE_ACTIVE": return "ACTIVE";
    case "SUBSCRIPTION_STATE_IN_GRACE_PERIOD": return "GRACE_PERIOD";
    case "SUBSCRIPTION_STATE_CANCELED": return "CANCELED_BUT_VALID";
    case "SUBSCRIPTION_STATE_PENDING": return "PENDING";
    case "SUBSCRIPTION_STATE_ON_HOLD": return "ON_HOLD";
    case "SUBSCRIPTION_STATE_PAUSED": return "PAUSED";
    case "SUBSCRIPTION_STATE_EXPIRED": return "EXPIRED";
    case "SUBSCRIPTION_STATE_PENDING_PURCHASE_CANCELED": return "REVOKED";
    default: return "UNKNOWN";
  }
}

export function parseExpiryTime(expiryTime: string | null | undefined): number | null {
  if (!expiryTime) return null;
  const parsed = Date.parse(expiryTime);
  return Number.isFinite(parsed) ? parsed : null;
}

export function resolveEntitlementStatus(
  subscriptionState: string | null | undefined,
  isFreeTrialPhase: boolean,
  expiresAtEpochMillis: number | null,
  nowEpochMillis = Date.now(),
): EntitlementStatus {
  const mapped = mapSubscriptionState(subscriptionState);
  if (mapped === "UNKNOWN" || mapped === "PENDING" || mapped === "ON_HOLD" ||
      mapped === "PAUSED" || mapped === "EXPIRED" || mapped === "REVOKED") {
    return mapped;
  }
  if (expiresAtEpochMillis === null || expiresAtEpochMillis <= nowEpochMillis) {
    return "EXPIRED";
  }
  if (mapped === "ACTIVE" && isFreeTrialPhase) return "TRIAL";
  return mapped;
}

export function hasEntitlementAccess(
  status: EntitlementStatus,
  expiresAtEpochMillis: number | null,
  nowEpochMillis = Date.now(),
): boolean {
  return ACCESSIBLE_STATUSES.has(status) &&
    expiresAtEpochMillis !== null &&
    Number.isFinite(expiresAtEpochMillis) &&
    expiresAtEpochMillis > nowEpochMillis;
}

export type CurrentEntitlementVersion = {
  purchaseTokenHash?: string;
  purchaseStartTimeEpochMillis?: number;
  expiresAtEpochMillis?: number | null;
};

/**
 * Prevents a delayed RTDN for an older replacement token from overwriting
 * the user's newer subscription. Updates for the same token are always
 * accepted because renewals/cancellations change that token's current state.
 */
export function shouldReplaceCurrentEntitlement(
  current: CurrentEntitlementVersion | undefined,
  incoming: CurrentEntitlementVersion,
): boolean {
  if (!current) return true;
  if (current.purchaseTokenHash === incoming.purchaseTokenHash) return true;

  const currentStart = current.purchaseStartTimeEpochMillis;
  const incomingStart = incoming.purchaseStartTimeEpochMillis;
  if (typeof currentStart !== "number" || typeof incomingStart !== "number") return true;
  if (incomingStart !== currentStart) return incomingStart > currentStart;

  const currentExpiry = current.expiresAtEpochMillis ?? 0;
  const incomingExpiry = incoming.expiresAtEpochMillis ?? 0;
  return incomingExpiry > currentExpiry;
}
