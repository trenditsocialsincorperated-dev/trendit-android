# Trendit DM notification reply — Cloudflare Worker patch

This patch adds the missing `POST /api/dm-notification-reply` route used by the Android background notification Reply action.

## 1. Add this handler to the existing Worker

Place it alongside the other API handlers. It uses helper functions already present in the Trendit Worker: `verifyFirebaseIdToken`, `getGoogleAccessToken`, `getFirestoreRestDocument`, `patchFirestoreRestDocument`, `handleSocialPush`, and `json`.

```js
async function handleDmNotificationReply(request, env) {
  if (request.method !== "POST") {
    return json({ error: "Method not allowed" }, 405);
  }

  try {
    const authorization = request.headers.get("Authorization") || "";
    const match = authorization.match(/^Bearer\s+(.+)$/i);
    if (!match) return json({ error: "Missing bearer token" }, 401);

    const body = await request.json();
    const recipientUid = String(body?.recipientUid || "").trim();
    const text = String(body?.text || "").trim();
    const clientMessageId = String(body?.clientMessageId || "").trim();

    if (!recipientUid || recipientUid.length > 128 || recipientUid.includes("/")) {
      return json({ error: "Invalid recipientUid" }, 400);
    }
    if (!text || text.length > 4000) {
      return json({ error: "Invalid message text" }, 400);
    }
    if (!/^[A-Za-z0-9_-]{8,80}$/.test(clientMessageId)) {
      return json({ error: "Invalid clientMessageId" }, 400);
    }

    const projectId = env.FIREBASE_PROJECT_ID || "trend-it-c7ea4";
    const decoded = await verifyFirebaseIdToken(match[1], projectId);
    const senderUid = decoded?.sub;
    if (!senderUid) return json({ error: "Invalid Firebase identity" }, 401);
    if (senderUid === recipientUid) {
      return json({ error: "Cannot reply to yourself" }, 400);
    }

    const threadId = [senderUid, recipientUid].sort().join("_");
    const accessToken = await getGoogleAccessToken(env);
    const thread = await getFirestoreRestDocument(
      env,
      accessToken,
      `dmThreads/${threadId}`
    );

    const participants = thread?.fields?.participants?.arrayValue?.values || [];
    const participantUids = participants.map((item) => item?.stringValue);
    if (!participantUids.includes(senderUid) || !participantUids.includes(recipientUid)) {
      return json({ error: "Not a participant in this conversation" }, 403);
    }

    const now = new Date().toISOString();
    const messagePath = `dmThreads/${threadId}/messages/${clientMessageId}`;

    // Stable clientMessageId makes WorkManager retries idempotent.
    await patchFirestoreRestDocument(env, accessToken, messagePath, {
      senderUid,
      recipientUid,
      text,
      createdAt: { __timestamp: now },
    });

    await patchFirestoreRestDocument(env, accessToken, `dmThreads/${threadId}`, {
      lastMessage: text,
      updatedAt: { __timestamp: now },
    });

    // The message is already saved; a push failure must not undo it.
    try {
      const pushRequest = new Request("https://worker.internal/api/social-push", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          recipientUid,
          type: "dm",
          text: text.slice(0, 180),
        }),
      });
      await handleSocialPush(pushRequest, env);
    } catch (pushError) {
      console.error("DM reply saved, but follow-up push failed:", pushError);
    }

    return json({ sent: true, messageId: clientMessageId }, 200);
  } catch (error) {
    console.error("DM notification reply failed:", error);
    const message = String(error?.message || error);
    if (/token|firebase auth|unauthorized|invalid credential/i.test(message)) {
      return json({ error: "Authentication failed" }, 401);
    }
    return json({ error: "Unable to send reply" }, 500);
  }
}
```

## 2. Add this route to the Worker fetch handler

Add it before the existing `/api/social-push` route:

```js
if (path === "/api/dm-notification-reply") {
  return handleDmNotificationReply(request, env);
}
```

## 3. Important deployment notes

- Keep the existing data-only Android FCM behavior that enables the custom native Reply action.
- This patch is for the Cloudflare Worker; it does not require an APK rebuild.
- It assumes the existing helper functions and Firestore REST document shape listed above.
- Validate the message field names against the app's normal DM message schema before production use. The patch has not been tested against the live Firebase project.
