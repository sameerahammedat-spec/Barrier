// Supabase Edge Function: verify-subscription
// Required secrets (set with `supabase secrets set`; never commit values):
// SUPABASE_URL
// SUPABASE_SERVICE_ROLE_KEY
// GOOGLE_PLAY_SERVICE_ACCOUNT_JSON
// GOOGLE_PLAY_PACKAGE_NAME=com.rushgames.barrier
// GOOGLE_PLAY_SUBSCRIPTION_PRODUCT_ID=barrier_premium_yearly
//
// The caller must be authenticated. This function verifies the purchase token
// with Google Play before persisting an entitlement. It does not trust a client
// supplied expiry, trial start date, or premium flag.

import { createClient } from "npm:@supabase/supabase-js@2";

const corsHeaders = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};

function json(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { ...corsHeaders, "Content-Type": "application/json" },
  });
}

function base64Url(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replaceAll("=", "").replaceAll("+", "-").replaceAll("/", "_");
}

function pemBytes(pem: string): ArrayBuffer {
  const body = pem
    .replaceAll("-----BEGIN PRIVATE KEY-----", "")
    .replaceAll("-----END PRIVATE KEY-----", "")
    .replaceAll("\n", "")
    .replaceAll("\r", "")
    .replaceAll(" ", "")
    .replaceAll("\t", "");
  const binary = atob(body);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
  return bytes.buffer;
}

async function googleAccessToken(serviceAccount: { client_email: string; private_key: string }) {
  const now = Math.floor(Date.now() / 1000);
  const header = base64Url(new TextEncoder().encode(JSON.stringify({ alg: "RS256", typ: "JWT" })));
  const claims = base64Url(new TextEncoder().encode(JSON.stringify({
    iss: serviceAccount.client_email,
    scope: "https://www.googleapis.com/auth/androidpublisher",
    aud: "https://oauth2.googleapis.com/token",
    iat: now,
    exp: now + 3600,
  })));
  const unsigned = header + "." + claims;
  const key = await crypto.subtle.importKey(
    "pkcs8",
    pemBytes(serviceAccount.private_key),
    { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
    false,
    ["sign"],
  );
  const signature = new Uint8Array(
    await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, new TextEncoder().encode(unsigned)),
  );
  const assertion = unsigned + "." + base64Url(signature);
  const response = await fetch("https://oauth2.googleapis.com/token", {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({
      grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
      assertion,
    }),
  });
  if (!response.ok) throw new Error("Google OAuth token request failed");
  const data = await response.json();
  return data.access_token as string;
}

async function sha256Hex(value: string): Promise<string> {
  const digest = new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(value)));
  return Array.from(digest).map((b) => b.toString(16).padStart(2, "0")).join("");
}

Deno.serve(async (request) => {
  if (request.method === "OPTIONS") return new Response("ok", { headers: corsHeaders });
  if (request.method !== "POST") return json({ error: "Method not allowed" }, 405);

  try {
    const supabaseUrl = Deno.env.get("SUPABASE_URL");
    const serviceRoleKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
    const packageName = Deno.env.get("GOOGLE_PLAY_PACKAGE_NAME");
    const expectedProductId = Deno.env.get("GOOGLE_PLAY_SUBSCRIPTION_PRODUCT_ID");
    const serviceAccountJson = Deno.env.get("GOOGLE_PLAY_SERVICE_ACCOUNT_JSON");
    if (!supabaseUrl || !serviceRoleKey || !packageName || !expectedProductId || !serviceAccountJson) {
      return json({ error: "Subscription verification backend is not configured" }, 503);
    }

    const authorization = request.headers.get("Authorization");
    if (!authorization?.startsWith("Bearer ")) return json({ error: "Authentication required" }, 401);

    const userClient = createClient(supabaseUrl, serviceRoleKey, {
      global: { headers: { Authorization: authorization } },
      auth: { persistSession: false, autoRefreshToken: false },
    });
    const { data: userData, error: userError } = await userClient.auth.getUser();
    if (userError || !userData.user) return json({ error: "Invalid user session" }, 401);

    const body = await request.json();
    const purchaseToken = typeof body.purchaseToken === "string" ? body.purchaseToken : "";
    const productId = typeof body.productId === "string" ? body.productId : "";
    if (!purchaseToken || productId !== expectedProductId) {
      return json({ error: "Invalid purchase details" }, 400);
    }

    const serviceAccount = JSON.parse(serviceAccountJson);
    const accessToken = await googleAccessToken(serviceAccount);
    const googleUrl = "https://androidpublisher.googleapis.com/androidpublisher/v3/applications/" +
      encodeURIComponent(packageName) + "/purchases/subscriptionsv2/tokens/" +
      encodeURIComponent(purchaseToken);
    const googleResponse = await fetch(googleUrl, {
      headers: { Authorization: "Bearer " + accessToken },
    });
    if (!googleResponse.ok) {
      return json({ error: "Google Play could not verify this purchase" }, 409);
    }

    const purchase = await googleResponse.json();
    const lineItems = Array.isArray(purchase.lineItems) ? purchase.lineItems : [];
    const matchingItem = lineItems.find((item: { productId?: string }) => item.productId === expectedProductId);
    if (!matchingItem) return json({ error: "Purchase does not contain the Barrier yearly product" }, 403);

    const expiry = matchingItem.expiryTime ? new Date(matchingItem.expiryTime) : null;
    const now = new Date();
    const state = purchase.subscriptionState as string;
    const expiryIsFuture = expiry !== null && expiry.getTime() > now.getTime();

    let entitlementState: string;
    if (state === "SUBSCRIPTION_STATE_ACTIVE" && expiryIsFuture) {
      entitlementState = "ACTIVE";
    } else if (state === "SUBSCRIPTION_STATE_IN_GRACE_PERIOD" && expiryIsFuture) {
      entitlementState = "GRACE_PERIOD";
    } else if (state === "SUBSCRIPTION_STATE_CANCELED" && expiryIsFuture) {
      entitlementState = "CANCELED_BUT_VALID";
    } else if (state === "SUBSCRIPTION_STATE_PENDING") {
      entitlementState = "PENDING";
    } else if (state === "SUBSCRIPTION_STATE_ON_HOLD") {
      entitlementState = "ON_HOLD";
    } else if (state === "SUBSCRIPTION_STATE_PAUSED") {
      entitlementState = "PAUSED";
    } else if (state === "SUBSCRIPTION_STATE_EXPIRED" || !expiryIsFuture) {
      entitlementState = "EXPIRED";
    } else {
      return json({ error: "Subscription state is not entitled" }, 403);
    }

    const tokenHash = await sha256Hex(purchaseToken);
    const admin = createClient(supabaseUrl, serviceRoleKey, {
      auth: { persistSession: false, autoRefreshToken: false },
    });

    const { data: existing } = await admin
      .from("subscription_entitlements")
      .select("user_id")
      .eq("purchase_token_sha256", tokenHash)
      .maybeSingle();
    if (existing && existing.user_id !== userData.user.id) {
      return json({ error: "This purchase is already linked to another Barrier account" }, 409);
    }

    const row = {
      user_id: userData.user.id,
      product_id: expectedProductId,
      purchase_token: purchaseToken,
      purchase_token_sha256: tokenHash,
      subscription_state: entitlementState,
      expires_at: expiry?.toISOString() ?? null,
      auto_renew_enabled: matchingItem.autoRenewingPlan?.autoRenewEnabled === true,
      verified_at: now.toISOString(),
      updated_at: now.toISOString(),
    };
    const { error: writeError } = await admin
      .from("subscription_entitlements")
      .upsert(row, { onConflict: "user_id" });
    if (writeError) throw writeError;

    const grantsAccess = ["ACTIVE", "GRACE_PERIOD", "CANCELED_BUT_VALID"].includes(entitlementState);
    return json({
      productId: expectedProductId,
      status: entitlementState,
      expiresAt: expiry?.toISOString() ?? null,
      verifiedAt: now.toISOString(),
      grantsAccess,
      acknowledgementState: purchase.acknowledgementState ?? "UNKNOWN",
    });
  } catch (error) {
    console.error("verify-subscription failed", error);
    return json({ error: "Subscription verification failed" }, 500);
  }
});
