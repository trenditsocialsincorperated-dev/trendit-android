import { signInWithCustomToken, type User } from 'firebase/auth';
import { auth } from '@/services/firebase';

const QR_API = 'https://trendit-android.trenditsocialsincorperated.workers.dev/api/qr-login';
const REQUEST_TIMEOUT_MS = 10000;

async function qrRequest<T>(path: string, body: Record<string, unknown>, token?: string): Promise<T> {
  const controller = new AbortController();
  const timeout = window.setTimeout(() => controller.abort(), REQUEST_TIMEOUT_MS);

  try {
    const response = await fetch(QR_API + path, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        ...(token ? { Authorization: 'Bearer ' + token } : {}),
      },
      body: JSON.stringify(body),
      cache: 'no-store',
      signal: controller.signal,
    });
    const data = await response.json().catch(() => ({}));
    if (!response.ok) {
      throw new Error(data?.error || `QR sign-in service returned HTTP ${response.status}.`);
    }
    return data as T;
  } catch (error) {
    if (error instanceof Error && error.name === 'AbortError') {
      throw new Error('QR sign-in service timed out. Please try again; if this keeps happening, the QR login Worker needs checking.');
    }
    if (error instanceof TypeError) {
      throw new Error('Could not reach the QR sign-in service. Check your connection and try again.');
    }
    throw error;
  } finally {
    window.clearTimeout(timeout);
  }
}

export interface QrLoginChallenge {
  challengeId: string;
  browserSecret: string;
  expiresAt: number;
  qrText: string;
}

export async function createQrLoginChallenge(): Promise<QrLoginChallenge> {
  return qrRequest<QrLoginChallenge>('/create', {});
}

export async function getQrLoginStatus(challengeId: string, browserSecret: string): Promise<{status: string; expiresAt: number}> {
  return qrRequest('/status', { challengeId, browserSecret });
}

export async function exchangeQrLoginChallenge(challengeId: string, browserSecret: string): Promise<User> {
  const result = await qrRequest<{customToken: string}>('/exchange', { challengeId, browserSecret });
  const credential = await signInWithCustomToken(auth, result.customToken);
  return credential.user;
}

export async function approveQrLoginChallenge(challengeId: string): Promise<void> {
  const user = auth.currentUser;
  if (!user) throw new Error('Sign in to Trendit on your phone first.');
  const idToken = await user.getIdToken(true);
  await qrRequest('/approve', { challengeId }, idToken);
}
