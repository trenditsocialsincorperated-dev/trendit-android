import agoraTokenPkg from "agora-token";

const { RtcTokenBuilder, RtcRole } = agoraTokenPkg;
const TOKEN_EXPIRATION_SECONDS = 3600;
let firebaseCertCache = null;
let firebaseCertExpiresAt = 0;
let googleAccessTokenCache = null;

function json(body, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store",
      "Access-Control-Allow-Origin": "*",
      "Access-Control-Allow-Headers": "Content-Type, Authorization",
      "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
    },
  });
}

function base64UrlEncode(value) {
  const bytes = typeof value === "string" ? new TextEncoder().encode(value) : value;
  let binary = "";
  for (let i = 0; i < bytes.length; i++) binary += String.fromCharCode(bytes[i]);
  return btoa(binary).replace(/=/g, "").replace(/\+/g, "-").replace(/\//g, "_");
}

function decodeBase64Url(value) {
  const normalized = value.replace(/-/g, "+").replace(/_/g, "/");
  const padded = normalized + "=".repeat((4 - (normalized.length % 4)) % 4);
  const binary = atob(padded);
  return Uint8Array.from(binary, (char) => char.charCodeAt(0));
}

function decodeJwtPart(value) {
  return JSON.parse(new TextDecoder().decode(decodeBase64Url(value)));
}

function pemToBytes(pem) {
  const body = pem.replace(/-----BEGIN PRIVATE KEY-----/g, "")
    .replace(/-----END PRIVATE KEY-----/g, "").replace(/\s/g, "");
  return decodeBase64Url(body.replace(/\+/g, "-").replace(/\//g, "_"));
}

async function signServiceAccountJwt(serviceAccount, scope) {
  const now = Math.floor(Date.now() / 1000);
  const header = base64UrlEncode(JSON.stringify({ alg: "RS256", typ: "JWT" }));
  const claims = base64UrlEncode(JSON.stringify({
    iss: serviceAccount.client_email,
    scope,
    aud: "https://oauth2.googleapis.com/token",
    iat: now,
    exp: now + 3600,
  }));
  const unsigned = header + "." + claims;
  const key = await crypto.subtle.importKey(
    "pkcs8", pemToBytes(serviceAccount.private_key),
    { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"]
  );
  const signature = await crypto.subtle.sign(
    "RSASSA-PKCS1-v1_5", key, new TextEncoder().encode(unsigned)
  );
  return unsigned + "." + base64UrlEncode(new Uint8Array(signature));
}

function readServiceAccount(env) {
  if (!env.FIREBASE_SERVICE_ACCOUNT_JSON) {
    throw new Error("FIREBASE_SERVICE_ACCOUNT_JSON is not configured.");
  }
  let account;
  try { account = JSON.parse(env.FIREBASE_SERVICE_ACCOUNT_JSON); }
  catch { throw new Error("FIREBASE_SERVICE_ACCOUNT_JSON is not valid JSON."); }
  if (!account.client_email || !account.private_key || !account.project_id) {
    throw new Error("Firebase service-account JSON is missing required fields.");
  }
  return account;
}

async function getGoogleAccessToken(env) {
  if (googleAccessTokenCache && googleAccessTokenCache.expiresAt > Date.now() + 60000) {
    return googleAccessTokenCache.token;
  }
  const account = readServiceAccount(env);
  const assertion = await signServiceAccountJwt(
    account,
    "https://www.googleapis.com/auth/datastore https://www.googleapis.com/auth/firebase.messaging"
  );
  const response = await fetch("https://oauth2.googleapis.com/token", {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({
      grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
      assertion,
    }),
  });
  const data = await response.json();
  if (!response.ok || !data.access_token) {
    throw new Error("Google service-account authentication failed.");
  }
  googleAccessTokenCache = {
    token: data.access_token,
    expiresAt: Date.now() + Number(data.expires_in || 3600) * 1000,
  };
  return data.access_token;
}

function readDerElement(bytes, offset, limit = bytes.length) {
  if (offset >= limit) throw new Error("Invalid Firebase certificate.");
  const start = offset;
  const tag = bytes[offset++];
  if (offset >= limit) throw new Error("Invalid Firebase certificate.");
  let length = bytes[offset++];
  if (length & 0x80) {
    const count = length & 0x7f;
    if (count === 0 || count > 4 || offset + count > limit) {
      throw new Error("Invalid Firebase certificate.");
    }
    length = 0;
    for (let i = 0; i < count; i++) {
      length = length * 256 + bytes[offset++];
    }
  }
  const contentStart = offset;
  const end = contentStart + length;
  if (end > limit || end < contentStart) {
    throw new Error("Invalid Firebase certificate.");
  }
  return { tag, start, contentStart, end };
}

function extractCertificatePublicKey(certBytes) {
  const certificate = readDerElement(certBytes, 0);
  if (certificate.tag !== 0x30 || certificate.end !== certBytes.length) {
    throw new Error("Invalid Firebase certificate.");
  }

  const tbs = readDerElement(certBytes, certificate.contentStart, certificate.end);
  if (tbs.tag !== 0x30) throw new Error("Invalid Firebase certificate.");

  let offset = tbs.contentStart;
  let field = readDerElement(certBytes, offset, tbs.end);

  // TBSCertificate.version is optional and uses the context-specific [0] tag.
  if (field.tag === 0xa0) {
    offset = field.end;
  }

  // Skip serialNumber, signature, issuer, validity, and subject.
  for (let i = 0; i < 5; i++) {
    field = readDerElement(certBytes, offset, tbs.end);
    offset = field.end;
  }

  // SubjectPublicKeyInfo is the next complete DER SEQUENCE.
  const spki = readDerElement(certBytes, offset, tbs.end);
  if (spki.tag !== 0x30) throw new Error("Invalid Firebase public key.");
  return certBytes.slice(spki.start, spki.end);
}

async function verifyFirebaseIdToken(token, projectId) {
  const parts = token.split(".");
  if (parts.length !== 3) throw new Error("Invalid Firebase ID token.");
  const header = decodeJwtPart(parts[0]);
  const claims = decodeJwtPart(parts[1]);
  const now = Math.floor(Date.now() / 1000);
  if (
    header.alg !== "RS256" || !header.kid ||
    claims.aud !== projectId ||
    claims.iss !== "https://securetoken.google.com/" + projectId ||
    typeof claims.sub !== "string" || !claims.sub || claims.sub.length > 128 ||
    !Number.isFinite(claims.exp) || claims.exp <= now ||
    !Number.isFinite(claims.iat) || claims.iat > now + 300 ||
    !Number.isFinite(claims.auth_time) || claims.auth_time > now + 300
  ) throw new Error("Invalid or expired Firebase session.");

  if (!firebaseCertCache || firebaseCertExpiresAt <= Date.now()) {
    const response = await fetch(
      "https://www.googleapis.com/robot/v1/metadata/x509/securetoken@system.gserviceaccount.com"
    );
    if (!response.ok) throw new Error("Could not retrieve Firebase token certificates.");
    firebaseCertCache = await response.json();
    const cacheControl = response.headers.get("Cache-Control") || "";
    const maxAge = Number((cacheControl.match(/max-age=(\d+)/) || [])[1] || 300);
    firebaseCertExpiresAt = Date.now() + maxAge * 1000;
  }

  const pem = firebaseCertCache[header.kid];
  if (!pem) throw new Error("Firebase signing certificate is unavailable.");
  const der = Uint8Array.from(
    atob(pem.replace(/-----BEGIN CERTIFICATE-----/g, "")
      .replace(/-----END CERTIFICATE-----/g, "").replace(/\s/g, "")),
    (char) => char.charCodeAt(0)
  );
  const key = await crypto.subtle.importKey(
    "spki", extractCertificatePublicKey(der),
    { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["verify"]
  );
  const valid = await crypto.subtle.verify(
    "RSASSA-PKCS1-v1_5", key, decodeBase64Url(parts[2]),
    new TextEncoder().encode(parts[0] + "." + parts[1])
  );
  if (!valid) throw new Error("Firebase session signature is invalid.");
  return claims;
}

function decodeFirestoreValue(value) {
  if (!value) return undefined;
  if ("stringValue" in value) return value.stringValue;
  if ("booleanValue" in value) return value.booleanValue;
  if ("integerValue" in value) return Number(value.integerValue);
  if ("doubleValue" in value) return value.doubleValue;
  return undefined;
}

async function getUserDocument(env, accessToken, uid) {
  const projectId = env.FIREBASE_PROJECT_ID || "trend-it-c7ea4";
  const url = "https://firestore.googleapis.com/v1/projects/" + projectId +
    "/databases/(default)/documents/users/" + encodeURIComponent(uid);
  const response = await fetch(url, { headers: { Authorization: "Bearer " + accessToken } });
  if (response.status === 404) return null;
  if (!response.ok) throw new Error("Firestore user lookup failed.");
  const document = await response.json();
  return Object.fromEntries(Object.entries(document.fields || {}).map(
    ([key, value]) => [key, decodeFirestoreValue(value)]
  ));
}

async function removeStaleToken(env, accessToken, uid, field) {
  const projectId = env.FIREBASE_PROJECT_ID || "trend-it-c7ea4";
  const url = new URL("https://firestore.googleapis.com/v1/projects/" + projectId +
    "/databases/(default)/documents/users/" + encodeURIComponent(uid));
  url.searchParams.append("updateMask.fieldPaths", field);
  await fetch(url, {
    method: "PATCH",
    headers: { Authorization: "Bearer " + accessToken, "Content-Type": "application/json" },
    body: JSON.stringify({ fields: {} }),
  });
}

async function sendFcm(env, accessToken, token, message) {
  const projectId = env.FIREBASE_PROJECT_ID || "trend-it-c7ea4";
  const response = await fetch(
    "https://fcm.googleapis.com/v1/projects/" + projectId + "/messages:send",
    {
      method: "POST",
      headers: { Authorization: "Bearer " + accessToken, "Content-Type": "application/json" },
      body: JSON.stringify({ message: { token, ...message } }),
    }
  );
  const data = await response.json().catch(() => ({}));
  if (!response.ok) {
    const error = new Error(data?.error?.message || "FCM delivery failed.");
    error.code = data?.error?.details?.[0]?.errorCode || data?.error?.status || "FCM_ERROR";
    throw error;
  }
  return data.name || "sent";
}

async function handleAgoraToken(request, env) {
  if (request.method !== "POST") return json({ error: "Method not allowed. Use POST." }, 405);
  const appId = env.AGORA_APP_ID || "071250a7f6b049ac8548d9a9eb4deb32";
  const certificate = env.AGORA_APP_CERTIFICATE || "";
  if (!certificate) return json({ error: "Agora App Certificate is not configured on Cloudflare." }, 503);
  let body;
  try { body = await request.json(); } catch { return json({ error: "Invalid JSON body." }, 400); }
  const channel = String(body?.channelName || body?.channel || "").trim();
  const uid = Number(body?.uid);
  if (!channel || channel.length > 64) {
    return json({ error: "channel must be a non-empty string of 64 characters or fewer." }, 400);
  }
  if (!Number.isInteger(uid) || uid < 1 || uid > 2147483647) {
    return json({ error: "uid must be a positive 32-bit integer." }, 400);
  }
  try {
    const token = RtcTokenBuilder.buildTokenWithUid(
      appId, certificate, channel, uid, RtcRole.PUBLISHER,
      TOKEN_EXPIRATION_SECONDS, TOKEN_EXPIRATION_SECONDS
    );
    return json({ token, appId, certificateConfigured: true, uid, channel, expiresIn: TOKEN_EXPIRATION_SECONDS });
  } catch (error) {
    console.error("Agora token generation failed:", error);
    return json({ error: "Failed to generate Agora authentication token." }, 500);
  }
}

async function handleSocialPush(request, env) {
  if (request.method !== "POST") return json({ error: "Use POST." }, 405);
  const match = (request.headers.get("Authorization") || "").match(/^Bearer\s+(.+)$/i);
  if (!match) return json({ error: "Sign-in required." }, 401);
  let body;
  try { body = await request.json(); } catch { return json({ error: "Invalid JSON body." }, 400); }

  const recipientUid = String(body?.recipientUid || "").trim();
  const type = String(body?.type || "").trim().toLowerCase();
  const text = String(body?.text || "").trim();
  const postId = body?.postId ? String(body.postId).slice(0, 200) : "";
  const callId = body?.callId ? String(body.callId).slice(0, 200) : "";
  const callAction = String(body?.callAction || "ringing").slice(0, 20);
  if (!recipientUid || recipientUid.length > 200 || !text || text.length > 500 ||
      !["like", "follow", "unfollow", "post", "reply", "comment", "dm", "call"].includes(type)) {
    return json({ error: "Invalid notification details." }, 400);
  }

  try {
    const projectId = env.FIREBASE_PROJECT_ID || "trend-it-c7ea4";
    const decoded = await verifyFirebaseIdToken(match[1], projectId);
    if (decoded.sub === recipientUid) return json({ sent: false, reason: "self-notification" });

    const accessToken = await getGoogleAccessToken(env);
    const pair = await Promise.all([
      getUserDocument(env, accessToken, decoded.sub),
      getUserDocument(env, accessToken, recipientUid),
    ]);
    const sender = pair[0];
    const recipient = pair[1];
    if (!recipient) return json({ error: "Recipient not found." }, 404);

    const targets = [
      { token: recipient.fcmToken, field: "fcmToken", platform: "android" },
      { token: recipient.webFcmToken, field: "webFcmToken", platform: "web" },
    ].filter((item) => typeof item.token === "string" && item.token.length > 0);
    if (!targets.length) return json({ sent: false, reason: "recipient-has-no-fcm-token" });

    const senderName = String(sender?.displayName || sender?.handle || "Someone").slice(0, 100);
    const titleByType = {
      like: "New like on Trendit",
      follow: "New follower on Trendit",
      unfollow: "Someone unfollowed you on Trendit",
      post: "New post from " + senderName,
      reply: "New reply on Trendit",
      comment: "New comment on Trendit",
      dm: "New message from " + senderName,
      call: "Incoming call from " + senderName,
    };
    const safeText = text.slice(0, 180) || senderName + " interacted with you.";
    const results = await Promise.all(targets.map(async ({ token, field, platform }) => {
      const data = {
        type, recipientUid, senderUid: decoded.sub, senderName, postId, callId, callAction,
        title: titleByType[type] || "Trendit Notification",
        body: safeText,
        platform,
        click_action: "FLUTTER_NOTIFICATION_CLICK",
      };
      const message = {
        data,
        ...(platform === "web" ? {
          notification: { title: data.title, body: safeText },
          webpush: {
            headers: { Urgency: "high" },
            notification: { icon: "/icon-192.png", badge: "/icon-192.png" },
            fcmOptions: { link: "/" },
          },
        } : {
          android: {
            priority: "high",
            // Android displays ordinary social pushes itself in background.
            // Calls remain data-only for IncomingCallService.
            ...(type !== "call" ? {
              notification: {
                title: data.title,
                body: safeText,
                channel_id: "trendit_general_v2",
                notification_priority: "PRIORITY_HIGH",
                sound: "default",
              },
            } : {}),
          },
        }),
      };
      try {
        const messageId = await sendFcm(env, accessToken, token, message);
        return { platform, sent: true, messageId };
      } catch (error) {
        if (["UNREGISTERED", "messaging/registration-token-not-registered", "messaging/invalid-registration-token"].includes(error.code)) {
          await removeStaleToken(env, accessToken, recipientUid, field);
          return { platform, sent: false, reason: "stale-token-removed" };
        }
        console.error("FCM delivery failed:", platform, error.code || error.message);
        return {
          platform,
          sent: false,
          reason: "send-failed",
          errorCode: String(error.code || "FCM_ERROR").slice(0, 80),
        };
      }
    }));
    return json({ sent: results.some((item) => item.sent), results });
  } catch (error) {
    const message = String(error?.message || error);
    console.error("Social push backend error:", message);
    if (message.includes("FIREBASE_SERVICE_ACCOUNT_JSON")) {
      return json({ sent: false, reason: "missing-service-account" }, 503);
    }
    if (message.includes("Firebase session") || message.includes("Firebase ID token") ||
        message.includes("Invalid or expired")) {
      return json({ error: "Session expired. Sign in again." }, 401);
    }
    return json({ error: "Could not process push notification." }, 500);
  }
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (request.method === "OPTIONS" &&
        (url.pathname.startsWith("/api/") || url.pathname.startsWith("/.netlify/functions/"))) {
      // CORS preflight responses must not include a body when using HTTP 204.
      return new Response(null, {
        status: 204,
        headers: {
          "Access-Control-Allow-Origin": "*",
          "Access-Control-Allow-Headers": "Content-Type, Authorization",
          "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
          "Access-Control-Max-Age": "86400",
        },
      });
    }

    const path = url.pathname;
    if (path === "/api/backend-status" || path === "/.netlify/functions/backend-status") {
      let firebaseConfigured = false;
      if (env.FIREBASE_SERVICE_ACCOUNT_JSON) {
        try { readServiceAccount(env); firebaseConfigured = true; } catch {}
      }
      return json({
        projectId: env.FIREBASE_PROJECT_ID || "trend-it-c7ea4",
        fcmAdminConfigured: firebaseConfigured,
        agoraAppIdConfigured: Boolean(env.AGORA_APP_ID || "071250a7f6b049ac8548d9a9eb4deb32"),
        agoraCertificateConfigured: Boolean(env.AGORA_APP_CERTIFICATE),
      });
    }
    if (path === "/api/agora-token" || path === "/.netlify/functions/agora-token") {
      return handleAgoraToken(request, env);
    }
    if (path === "/api/social-push" || path === "/.netlify/functions/social-push") {
      return handleSocialPush(request, env);
    }
    return env.ASSETS.fetch(request);
  },
};
