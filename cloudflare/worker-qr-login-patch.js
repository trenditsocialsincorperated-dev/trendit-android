
function qrRandomToken(bytes = 32) {
  const data = new Uint8Array(bytes);
  crypto.getRandomValues(data);
  return base64UrlEncode(data);
}
async function qrSha256(value) {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(value));
  return base64UrlEncode(new Uint8Array(digest));
}
function qrChallengePath(id) {
  return "qrLoginChallenges/" + id;
}
async function qrReadChallenge(env, id) {
  return getFirestoreRestDocument(env, await getGoogleAccessToken(env), qrChallengePath(id));
}
async function qrCommitChallenge(env, id, updateTime, fields) {
  const projectId = env.FIREBASE_PROJECT_ID || "trend-it-c7ea4";
  const name = "projects/" + projectId + "/databases/(default)/documents/" + qrChallengePath(id);
  const writes = [{
    update: { name, fields: Object.fromEntries(Object.entries(fields).map(([k,v]) => [k, encodeFirestoreValue(v)])) },
    updateMask: { fieldPaths: Object.keys(fields) },
    currentDocument: { updateTime }
  }];
  const response = await fetch("https://firestore.googleapis.com/v1/projects/" + projectId + "/databases/(default)/documents:commit", {
    method: "POST",
    headers: { Authorization: "Bearer " + await getGoogleAccessToken(env), "Content-Type": "application/json" },
    body: JSON.stringify({ writes })
  });
  if (!response.ok) throw new Error("QR challenge state changed.");
  return true;
}
async function qrCreateCustomToken(env, uid) {
  const account = readServiceAccount(env);
  const now = Math.floor(Date.now() / 1000);
  const header = base64UrlEncode(JSON.stringify({ alg: "RS256", typ: "JWT" }));
  const claims = base64UrlEncode(JSON.stringify({
    iss: account.client_email, sub: account.client_email,
    aud: "https://identitytoolkit.googleapis.com/google.identity.identitytoolkit.v1.IdentityToolkit",
    iat: now, exp: now + 300,
    uid, claims: { loginMethod: "qr", provider: "trendit" }
  }));
  const unsigned = header + "." + claims;
  const key = await crypto.subtle.importKey("pkcs8", pemToBytes(account.private_key), { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"]);
  const signature = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, new TextEncoder().encode(unsigned));
  return unsigned + "." + base64UrlEncode(new Uint8Array(signature));
}
async function handleQrLogin(request, env, url) {
  const path = url.pathname;
  const projectId = env.FIREBASE_PROJECT_ID || "trend-it-c7ea4";
  if (path === "/api/qr-login/create" && request.method === "POST") {
    const challengeId = qrRandomToken(24);
    const browserSecret = qrRandomToken(32);
    const expiresAt = Date.now() + 60000;
    try {
      const accessToken = await getGoogleAccessToken(env);
      const projectId = env.FIREBASE_PROJECT_ID || "trend-it-c7ea4";
      const createUrl = "https://firestore.googleapis.com/v1/projects/" + projectId + "/databases/(default)/documents/" + qrChallengePath(challengeId);
      const createResponse = await fetch(createUrl, {
        method: "PATCH",
        headers: { Authorization: "Bearer " + accessToken, "Content-Type": "application/json" },
        body: JSON.stringify({ fields: Object.fromEntries(Object.entries({
          browserSecretHash: await qrSha256(browserSecret),
          status: "pending", createdAt: Date.now(), expiresAt,
          userUid: "", exchangedAt: 0
        }).map(([key, value]) => [key, encodeFirestoreValue(value)])) })
      });
      if (!createResponse.ok) throw new Error("Could not persist QR challenge.");
      return json({ challengeId, browserSecret, expiresAt, qrText: "trendit://qr-login?challenge=" + challengeId });
    } catch (error) {
      console.error("QR challenge creation failed:", error);
      return json({ error: "Could not start QR sign-in." }, 503);
    }
  }
  if (path === "/api/qr-login/status" && request.method === "POST") {
    let body;
    try { body = await request.json(); } catch { return json({ error: "Invalid request." }, 400); }
    const id = String(body?.challengeId || "");
    const secret = String(body?.browserSecret || "");
    if (!/^[A-Za-z0-9_-]{20,80}$/.test(id) || secret.length < 32) return json({ error: "Invalid challenge." }, 400);
    try {
      const challenge = await qrReadChallenge(env, id);
      if (!challenge || challenge.expiresAt <= Date.now() || await qrSha256(secret) !== challenge.browserSecretHash) return json({ error: "QR session expired. Refresh and try again." }, 410);
      return json({ status: challenge.status, expiresAt: challenge.expiresAt });
    } catch (error) {
      console.error("QR status check failed:", error);
      return json({ error: "Could not check QR sign-in." }, 503);
    }
  }
  if (path === "/api/qr-login/approve" && request.method === "POST") {
    const authHeader = request.headers.get("Authorization") || "";
    const tokenMatch = authHeader.match(/^Bearer\s+(.+)$/i);
    if (!tokenMatch) return json({ error: "Sign in to Trendit on your phone first." }, 401);
    let claims, body;
    try { claims = await verifyFirebaseIdToken(tokenMatch[1], projectId); body = await request.json(); }
    catch { return json({ error: "Your mobile session is invalid or expired." }, 401); }
    const id = String(body?.challengeId || "");
    if (!/^[A-Za-z0-9_-]{20,80}$/.test(id)) return json({ error: "Invalid QR code." }, 400);
    try {
      const accessToken = await getGoogleAccessToken(env);
      const documentUrl = "https://firestore.googleapis.com/v1/projects/" + projectId + "/databases/(default)/documents/" + qrChallengePath(id);
      const raw = await fetch(documentUrl, { headers: { Authorization: "Bearer " + accessToken } });
      if (!raw.ok) return json({ error: "QR request not found or expired." }, 404);
      const rawDoc = await raw.json();
      const challenge = decodeFirestoreRestDocument(rawDoc);
      if (challenge.status !== "pending" || challenge.expiresAt <= Date.now()) return json({ error: "This QR request has expired or was already handled." }, 409);
      await qrCommitChallenge(env, id, rawDoc.updateTime, { status: "approved", userUid: claims.sub, approvedAt: Date.now() });
      return json({ approved: true });
    } catch (error) {
      console.error("QR approval failed:", error);
      return json({ error: "This QR request could not be approved. Try again." }, 409);
    }
  }
  if (path === "/api/qr-login/exchange" && request.method === "POST") {
    let body;
    try { body = await request.json(); } catch { return json({ error: "Invalid request." }, 400); }
    const id = String(body?.challengeId || "");
    const secret = String(body?.browserSecret || "");
    if (!/^[A-Za-z0-9_-]{20,80}$/.test(id) || secret.length < 32) return json({ error: "Invalid challenge." }, 400);
    try {
      const accessToken = await getGoogleAccessToken(env);
      const projectId = env.FIREBASE_PROJECT_ID || "trend-it-c7ea4";
      const documentUrl = "https://firestore.googleapis.com/v1/projects/" + projectId + "/databases/(default)/documents/" + qrChallengePath(id);
      const raw = await fetch(documentUrl, { headers: { Authorization: "Bearer " + accessToken } });
      if (!raw.ok) return json({ error: "QR session expired. Start again." }, 410);
      const rawDoc = await raw.json();
      const challenge = decodeFirestoreRestDocument(rawDoc);
      if (challenge.status !== "approved" || challenge.expiresAt <= Date.now() || await qrSha256(secret) !== challenge.browserSecretHash) return json({ error: "QR sign-in is not approved or has expired." }, 403);
      await qrCommitChallenge(env, id, rawDoc.updateTime, { status: "exchanged", exchangedAt: Date.now() });
      const customToken = await qrCreateCustomToken(env, challenge.userUid);
      return json({ customToken });
    } catch (error) {
      console.error("QR token exchange failed:", error);
      return json({ error: "Could not complete QR sign-in. Start again." }, 409);
    }
  }
  return null;
}
