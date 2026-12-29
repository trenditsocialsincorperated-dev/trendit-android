const crypto = require('node:crypto');
const { cert, getApp, getApps, initializeApp } = require('firebase-admin/app');
const { getAuth } = require('firebase-admin/auth');
const { getFirestore, Timestamp } = require('firebase-admin/firestore');

const PROJECT_ID = process.env.FIREBASE_PROJECT_ID || 'trend-it-c7ea4';
const TTL_MS = 60 * 1000;
let firebaseApp;

function adminApp() {
  if (firebaseApp) return firebaseApp;
  const raw = process.env.FIREBASE_SERVICE_ACCOUNT_JSON;
  if (!raw) throw new Error('Firebase Admin is not configured.');
  const serviceAccount = JSON.parse(raw);
  firebaseApp = getApps().length ? getApp() : initializeApp({
    credential: cert(serviceAccount),
    projectId: PROJECT_ID,
  });
  return firebaseApp;
}

function randomToken() {
  return crypto.randomBytes(32).toString('base64url');
}

function hash(value) {
  return crypto.createHash('sha256').update(value).digest('hex');
}

function safeEqual(left, right) {
  const a = Buffer.from(String(left || ''), 'hex');
  const b = Buffer.from(String(right || ''), 'hex');
  return a.length === b.length && a.length > 0 && crypto.timingSafeEqual(a, b);
}

function response(statusCode, body) {
  return {
    statusCode,
    headers: {
      'Content-Type': 'application/json',
      'Cache-Control': 'no-store, max-age=0',
      'Pragma': 'no-cache',
      'Access-Control-Allow-Origin': '*',
      'Access-Control-Allow-Headers': 'Content-Type, Authorization',
      'Access-Control-Allow-Methods': 'POST, OPTIONS',
    },
    body: JSON.stringify(body),
  };
}

function bearer(event) {
  const header = event.headers?.authorization || event.headers?.Authorization || '';
  const match = header.match(/^Bearer\s+(.+)$/i);
  return match ? match[1] : '';
}

exports.handler = async (event) => {
  if (event.httpMethod === 'OPTIONS') return response(204, {});
  if (event.httpMethod !== 'POST') return response(405, { error: 'Use POST.' });

  let body;
  try { body = JSON.parse(event.body || '{}'); }
  catch (_) { return response(400, { error: 'Invalid JSON body.' }); }

  const action = String(body.action || '');
  if (!['create', 'status', 'approve', 'reject', 'exchange'].includes(action)) {
    return response(400, { error: 'Unsupported QR login action.' });
  }

  try {
    const app = adminApp();
    const auth = getAuth(app);
    const db = getFirestore(app);
    const collection = db.collection('qrLoginChallenges');

    if (action === 'create') {
      const challengeId = randomToken();
      const browserSecret = randomToken();
      const scanSecret = randomToken();
      const expiresAt = Date.now() + TTL_MS;
      await collection.doc(challengeId).create({
        status: 'pending',
        browserSecretHash: hash(browserSecret),
        scanSecretHash: hash(scanSecret),
        createdAt: Timestamp.now(),
        expiresAt: Timestamp.fromMillis(expiresAt),
      });
      return response(200, {
        challengeId,
        browserSecret,
        qrPayload: JSON.stringify({ type: 'trendit-qr-login', version: 1, challengeId, scanSecret }),
        expiresAt,
      });
    }

    const challengeId = String(body.challengeId || '');
    if (!/^[A-Za-z0-9_-]{40,60}$/.test(challengeId)) {
      return response(400, { error: 'Invalid login challenge.' });
    }
    const ref = collection.doc(challengeId);

    if (action === 'approve' || action === 'reject') {
      const idToken = bearer(event);
      if (!idToken) return response(401, { error: 'Sign in to Trendit on your phone first.' });
      const decoded = await auth.verifyIdToken(idToken, true);
      const scanSecret = String(body.scanSecret || '');
      if (scanSecret.length < 40 || scanSecret.length > 100) {
        return response(400, { error: 'Invalid QR code.' });
      }
      const result = await db.runTransaction(async (tx) => {
        const snap = await tx.get(ref);
        if (!snap.exists) return { error: 'Challenge not found.' };
        const data = snap.data();
        if (data.status !== 'pending') return { error: 'This login request is no longer pending.' };
        if (!data.expiresAt || data.expiresAt.toMillis() <= Date.now()) {
          tx.update(ref, { status: 'expired' });
          return { error: 'This QR code has expired. Refresh the website and try again.' };
        }
        if (!safeEqual(hash(scanSecret), data.scanSecretHash)) {
          return { error: 'This QR code is invalid.' };
        }
        tx.update(ref, {
          status: action === 'approve' ? 'approved' : 'rejected',
          approvedUid: action === 'approve' ? decoded.uid : null,
          decidedAt: Timestamp.now(),
        });
        return { ok: true };
      });
      return result.ok ? response(200, { status: action === 'approve' ? 'approved' : 'rejected' })
        : response(400, { error: result.error });
    }

    const browserSecret = String(body.browserSecret || '');
    if (browserSecret.length < 40 || browserSecret.length > 100) {
      return response(401, { error: 'Invalid browser session.' });
    }

    if (action === 'status') {
      const snap = await ref.get();
      if (!snap.exists) return response(404, { error: 'Login request not found.' });
      const data = snap.data();
      if (!safeEqual(hash(browserSecret), data.browserSecretHash)) {
        return response(401, { error: 'Invalid browser session.' });
      }
      if (data.status === 'pending' && data.expiresAt.toMillis() <= Date.now()) {
        await ref.update({ status: 'expired' });
        return response(200, { status: 'expired' });
      }
      return response(200, { status: data.status });
    }

    const result = await db.runTransaction(async (tx) => {
      const snap = await tx.get(ref);
      if (!snap.exists) return { error: 'Login request not found.' };
      const data = snap.data();
      if (!safeEqual(hash(browserSecret), data.browserSecretHash)) {
        return { error: 'Invalid browser session.' };
      }
      if (data.status !== 'approved' || !data.approvedUid) {
        return { error: 'Login has not been approved.' };
      }
      if (!data.expiresAt || data.expiresAt.toMillis() <= Date.now()) {
        tx.update(ref, { status: 'expired' });
        return { error: 'Login request expired.' };
      }
      tx.update(ref, { status: 'consumed', consumedAt: Timestamp.now() });
      return { uid: data.approvedUid };
    });
    if (result.error) return response(400, { error: result.error });

    const customToken = await auth.createCustomToken(result.uid, { loginMethod: 'qr' });
    return response(200, { customToken });
  } catch (error) {
    console.error('QR login request failed:', error?.message || error);
    if (String(error?.message || '').includes('Firebase Admin is not configured')) {
      return response(503, { error: 'QR login is temporarily unavailable.' });
    }
    return response(500, { error: 'Could not process the QR login request.' });
  }
};
