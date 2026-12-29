import { createHash } from "node:crypto";
import { google } from "googleapis";
import { initializeApp } from "firebase-admin/app";
import { FieldValue, getFirestore } from "firebase-admin/firestore";
import { HttpsError, onCall } from "firebase-functions/v2/https";
import { onMessagePublished } from "firebase-functions/v2/pubsub";
import * as logger from "firebase-functions/logger";

initializeApp();

const db = getFirestore();
const PACKAGE_NAME = "com.rushgames.barrier";
const PRODUCT_ID = "barrier_premium_yearly";
const RTDN_TOPIC = "play-rtdn";

type VerifiedEntitlement = {
  status: string;
  productId: string;
  expiresAtEpochMillis: number | null;
  verifiedAtEpochMillis: number;
  autoRenewEnabled: boolean;
  purchaseTokenHash: string;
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

function mapSubscriptionState(state: string | null | undefined): string {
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

  const status = mapSubscriptionState(subscription.subscriptionState);
  const offerTags = lineItem.offerDetails?.offerTags ?? [];
  const isTrial = status === "ACTIVE" && offerTags.includes("barrier-14-day-trial");
  const expiry = lineItem.expiryTime ? Date.parse(lineItem.expiryTime) : null;

  return {
    status: isTrial ? "TRIAL" : status,
    productId: PRODUCT_ID,
    expiresAtEpochMillis: expiry,
    verifiedAtEpochMillis: Date.now(),
    autoRenewEnabled: lineItem.autoRenewingPlan?.autoRenewEnabled ?? false,
    purchaseTokenHash: tokenHash(purchaseToken),
  };
}

async function persistEntitlement(uid: string, purchaseToken: string, entitlement: VerifiedEntitlement) {
  const hash = entitlement.purchaseTokenHash;
  await db.runTransaction(async transaction => {
    const ownerRef = db.doc(`purchaseTokenOwners/${hash}`);
    const existingOwner = await transaction.get(ownerRef);
    const existingUid = existingOwner.data()?.uid;
    if (existingUid && existingUid !== uid) {
      throw new HttpsError("permission-denied", "This Google Play purchase is already linked to another Barrier account.");
    }
    transaction.set(db.doc(`users/${uid}/entitlement/current`), {
      ...entitlement,
      updatedAt: FieldValue.serverTimestamp(),
    });
    transaction.set(ownerRef, {
      uid,
      productId: PRODUCT_ID,
      updatedAt: FieldValue.serverTimestamp(),
    });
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
      await persistEntitlement(request.auth.uid, purchaseToken, entitlement);
      return {
        status: entitlement.status,
        productId: entitlement.productId,
        expiresAtEpochMillis: entitlement.expiresAtEpochMillis,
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
    const messageId = event.data.message.messageId ?? event.id;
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
      const notification = payload.subscriptionNotification;
      const purchaseToken = notification?.purchaseToken;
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
      await persistEntitlement(owner.data()!.uid, purchaseToken, entitlement);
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
