import { createHash } from "node:crypto";
import { google } from "googleapis";
import { initializeApp } from "firebase-admin/app";
import { FieldValue, getFirestore } from "firebase-admin/firestore";
import { HttpsError, onCall } from "firebase-functions/v2/https";
import { onMessagePublished } from "firebase-functions/v2/pubsub";
import * as logger from "firebase-functions/logger";
import { hasEntitlementAccess, parseExpiryTime, resolveEntitlementStatus, shouldReplaceCurrentEntitlement, type EntitlementStatus } from "./subscription-domain";

initializeApp();

const db = getFirestore();
const PACKAGE_NAME = "com.rushgames.barrier";
const PRODUCT_ID = "barrier_premium_yearly";
const RTDN_TOPIC = "play-rtdn";

type VerifiedEntitlement = {
  status: EntitlementStatus;
  productId: string;
  expiresAtEpochMillis: number | null;
  purchaseStartTimeEpochMillis: number;
  verifiedAtEpochMillis: number;
  autoRenewEnabled: boolean;
  purchaseTokenHash: string;
  linkedPurchaseTokenHash: string | null;
};

function tokenHash(token: string): string {
  return createHash("sha256").update(token).digest("hex");
}

async function getPublisher() {
  const auth = new google.auth.GoogleAuth({
    scopes: ["https://www.googleapis.com/auth/androidpublisher"],
  });
  return google.androidpublisher({ version: "v3", auth });
}


async function verifyWithGoogle(purchaseToken: string): Promise<VerifiedEntitlement> {
  const publisher = await getPublisher();
  const response = await publisher.purchases.subscriptionsv2.get({
    packageName: PACKAGE_NAME,
    token: purchaseToken,
  });
  const subscription = response.data;
  const lineItem = subscription.lineItems?.find(item => item.productId === PRODUCT_ID);
  if (!lineItem) {
    throw new HttpsError("permission-denied", "Purchase does not match the Barrier subscription.");
  }

  const expiry = parseExpiryTime(lineItem.expiryTime);
  const purchaseStart = parseExpiryTime(subscription.startTime);
  if (purchaseStart === null) {
    throw new Error("Google Play returned a subscription without a valid start time.");
  }
  if (expiry === null) {
    throw new Error("Google Play returned a subscription line item without a valid expiry time.");
  }
  // subscriptionsv2.get exposes the current price phase. A free-trial phase
  // is stronger evidence than a developer-defined offer tag.
  const status = resolveEntitlementStatus(
    subscription.subscriptionState,
    Boolean(lineItem.offerPhase?.freeTrial),
    expiry,
  );

  return {
    status,
    productId: PRODUCT_ID,
    expiresAtEpochMillis: expiry,
    purchaseStartTimeEpochMillis: purchaseStart,
    verifiedAtEpochMillis: Date.now(),
    autoRenewEnabled: lineItem.autoRenewingPlan?.autoRenewEnabled ?? false,
    purchaseTokenHash: tokenHash(purchaseToken),
    linkedPurchaseTokenHash: subscription.linkedPurchaseToken ? tokenHash(subscription.linkedPurchaseToken) : null,
  };
}

async function persistEntitlement(uid: string, entitlement: VerifiedEntitlement) {
  const hash = entitlement.purchaseTokenHash;
  await db.runTransaction(async transaction => {
    const ownerRef = db.doc(`purchaseTokenOwners/${hash}`);
    const existingOwner = await transaction.get(ownerRef);
    const existingUid = existingOwner.data()?.uid;
    if (existingUid && existingUid !== uid) {
      throw new HttpsError("permission-denied", "This Google Play purchase is already linked to another Barrier account.");
    }
    const linkedOwnerRef = entitlement.linkedPurchaseTokenHash
      ? db.doc(`purchaseTokenOwners/${entitlement.linkedPurchaseTokenHash}`)
      : null;
    const linkedOwner = linkedOwnerRef ? await transaction.get(linkedOwnerRef) : null;
    const linkedUid = linkedOwner?.data()?.uid;
    if (linkedUid && linkedUid !== uid) {
      throw new HttpsError("permission-denied", "The linked Google Play purchase belongs to another Barrier account.");
    }
    const entitlementRef = db.doc(`users/${uid}/entitlement/current`);
    const currentSnapshot = await transaction.get(entitlementRef);
    const current = currentSnapshot.exists ? currentSnapshot.data() : undefined;
    if (shouldReplaceCurrentEntitlement(current, entitlement)) {
      transaction.set(entitlementRef, {
        ...entitlement,
        accessGranted: hasEntitlementAccess(entitlement.status, entitlement.expiresAtEpochMillis),
        updatedAt: FieldValue.serverTimestamp(),
      });
    }
    // Keep ownership for every verified token, including an older linked token,
    // so its later RTDN can be safely identified and ignored as stale.
    transaction.set(ownerRef, {
      uid,
      productId: PRODUCT_ID,
      updatedAt: FieldValue.serverTimestamp(),
    });
    if (linkedOwnerRef && entitlement.linkedPurchaseTokenHash !== hash) {
      transaction.set(linkedOwnerRef, {
        uid,
        productId: PRODUCT_ID,
        linkedToPurchaseTokenHash: hash,
        updatedAt: FieldValue.serverTimestamp(),
      }, { merge: true });
    }
  });
}

export const verifyBarrierSubscription = onCall(
  { enforceAppCheck: true },
  async request => {
    if (!request.auth) {
      throw new HttpsError("unauthenticated", "Sign in to verify this purchase.");
    }
    const purchaseToken = request.data?.purchaseToken;
    const productId = request.data?.productId;
    if (typeof purchaseToken !== "string" || purchaseToken.length < 20 || purchaseToken.length > 4096) {
      throw new HttpsError("invalid-argument", "A valid purchase token is required.");
    }
    if (productId !== PRODUCT_ID) {
      throw new HttpsError("invalid-argument", "Unsupported subscription product.");
    }

    try {
      const entitlement = await verifyWithGoogle(purchaseToken);
      await persistEntitlement(request.auth.uid, entitlement);
      return {
        status: entitlement.status,
        productId: entitlement.productId,
        expiresAtEpochMillis: entitlement.expiresAtEpochMillis,
        accessGranted: hasEntitlementAccess(entitlement.status, entitlement.expiresAtEpochMillis),
        verifiedAtEpochMillis: entitlement.verifiedAtEpochMillis,
        autoRenewEnabled: entitlement.autoRenewEnabled,
      };
    } catch (error) {
      if (error instanceof HttpsError) throw error;
      logger.error("Google Play subscription verification failed", {
        uid: request.auth.uid,
        error: error instanceof Error ? error.message : String(error),
      });
      throw new HttpsError("unavailable", "Purchase verification is temporarily unavailable.");
    }
  },
);

export const reconcilePlaySubscription = onMessagePublished(
  { topic: RTDN_TOPIC, retry: true },
  async event => {
    const rawMessageId = event.data.message.messageId ?? event.id;
    // Hash the external identifier so it is always a safe, fixed-length Firestore document ID.
    const messageId = createHash("sha256").update(rawMessageId).digest("hex");
    const eventRef = db.doc(`rtdnEvents/${messageId}`);
    const alreadyProcessed = await db.runTransaction(async transaction => {
      const snapshot = await transaction.get(eventRef);
      if (snapshot.data()?.status === "PROCESSED") return true;
      transaction.set(eventRef, {
        receivedAt: FieldValue.serverTimestamp(),
        status: "PROCESSING",
      }, { merge: true });
      return false;
    });
    if (alreadyProcessed) return;

    try {
      const encoded = event.data.message.data;
      if (!encoded) throw new Error("RTDN message did not include data.");
      const payload = JSON.parse(Buffer.from(encoded, "base64").toString("utf8"));
      if (payload.packageName !== PACKAGE_NAME) {
        logger.warn("Ignoring RTDN for a different or missing package name", { messageId });
        await eventRef.update({ status: "IGNORED_WRONG_PACKAGE", completedAt: FieldValue.serverTimestamp() });
        return;
      }
      // Subscription notifications and voided-purchase notifications both carry a token.
      // Always re-query Google Play rather than trusting the RTDN payload as entitlement state.
      const notification = payload.subscriptionNotification;
      const voidedNotification = payload.voidedPurchaseNotification;
      if (notification?.subscriptionId && notification.subscriptionId !== PRODUCT_ID) {
        await eventRef.update({ status: "IGNORED_WRONG_PRODUCT", completedAt: FieldValue.serverTimestamp() });
        return;
      }
      const purchaseToken = notification?.purchaseToken ?? voidedNotification?.purchaseToken;
      if (typeof purchaseToken !== "string" || !purchaseToken) {
        await eventRef.update({ status: "IGNORED", completedAt: FieldValue.serverTimestamp() });
        return;
      }

      const hash = tokenHash(purchaseToken);
      const owner = await db.doc(`purchaseTokenOwners/${hash}`).get();
      if (!owner.exists || typeof owner.data()?.uid !== "string") {
        // RTDN can arrive before the app's first successful purchase verification
        // has registered the token-to-account mapping. Do not acknowledge it:
        // Pub/Sub retry gives the initial verification time to create that mapping.
        logger.warn("RTDN token has no verified owner mapping; requesting retry", { messageId });
        await eventRef.update({
          status: "WAITING_FOR_OWNER",
          completedAt: FieldValue.serverTimestamp(),
        });
        throw new Error("RTDN purchase token is not mapped to a Barrier account yet.");
      }

      const entitlement = await verifyWithGoogle(purchaseToken);
      await persistEntitlement(owner.data()!.uid, entitlement);
      await eventRef.update({
        status: "PROCESSED",
        uid: owner.data()!.uid,
        completedAt: FieldValue.serverTimestamp(),
      });
    } catch (error) {
      await eventRef.update({
        status: "FAILED",
        error: error instanceof Error ? error.message.slice(0, 300) : "Unknown error",
        completedAt: FieldValue.serverTimestamp(),
      });
      logger.error("RTDN reconciliation failed", { messageId, error });
      throw error;
    }
  },
);
