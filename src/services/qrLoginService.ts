import { signInWithCustomToken, type User } from 'firebase/auth';
import { auth } from '@/services/firebase';

const QR_API = 'https://trendit-android.trenditsocialsincorperated.workers.dev/api/qr-login';

async function qrRequest<T>(path: string, body: Record<string, unknown>, token?: string): Promise<T> {
  const response = await fetch(QR_API + path, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: 'Bearer ' + token } : {}),
    },
    body: JSON.stringify(body),
    cache: 'no-store',
  });
  const data = await response.json().catch(() => ({}));
  if (!response.ok) throw new Error(data?.error || 'QR sign-in request failed.');
  return data as T;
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
