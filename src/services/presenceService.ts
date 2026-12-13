import {
  collection,
  doc,
  onSnapshot,
  serverTimestamp,
  setDoc,
  Timestamp,
  type Unsubscribe,
} from 'firebase/firestore';
import { db } from '@/services/firebase';
import type { FirestoreTimestamp } from '@/types';
import { toMillisSafe } from '@/utils/formatters';

export interface DmPresence {
  online: boolean;
  lastSeen?: FirestoreTimestamp;
  updatedAt?: FirestoreTimestamp;
  unavailable?: boolean;
}

const PRESENCE_LEASE_MS = 90_000;

function getPresenceSessionId(): string {
  const key = 'trendit_presence_session_id';
  try {
    const existing = window.sessionStorage.getItem(key);
    if (existing) return existing;
    const created =
      typeof crypto !== 'undefined' && 'randomUUID' in crypto
        ? crypto.randomUUID()
        : `session_${Date.now()}_${Math.random().toString(36).slice(2)}`;
    window.sessionStorage.setItem(key, created);
    return created;
  } catch {
    return `session_${Date.now()}_${Math.random().toString(36).slice(2)}`;
  }
}

// One lease per browser tab. Other tabs/devices keep their own independent lease.
const presenceSessionId = getPresenceSessionId();

export async function updateOwnPresence(uid: string, online: boolean): Promise<void> {
  if (!uid) return;

  const sessionRef = doc(db, 'presence', uid, 'sessions', presenceSessionId);
  await setDoc(sessionRef, {
    online,
    lastSeen: serverTimestamp(),
    updatedAt: serverTimestamp(),
    expiresAt: online
      ? Timestamp.fromMillis(Date.now() + PRESENCE_LEASE_MS)
      : serverTimestamp(),
  });
}

export function subscribeToPresence(
  uid: string,
  onUpdate: (presence: DmPresence | null) => void,
): Unsubscribe {
  let expiryTimer: ReturnType<typeof setTimeout> | null = null;
  const sessionsRef = collection(db, 'presence', uid, 'sessions');

  const unsubscribe = onSnapshot(
    sessionsRef,
    (snapshot) => {
      if (expiryTimer) {
        clearTimeout(expiryTimer);
        expiryTimer = null;
      }

      const sessions = snapshot.docs.map((item) => item.data());
      const publishCurrentLeaseState = () => {
        if (expiryTimer) {
          clearTimeout(expiryTimer);
          expiryTimer = null;
        }

        const now = Date.now();
        const staleAfterMs = PRESENCE_LEASE_MS + 30_000;
        const live = sessions
          .filter((session) => {
            const heartbeatAt = toMillisSafe(session.updatedAt);
            return (
              session.online === true &&
              heartbeatAt > 0 &&
              now - heartbeatAt < staleAfterMs
            );
          })
          .sort(
            (a, b) => toMillisSafe(b.updatedAt) - toMillisSafe(a.updatedAt),
          );

        if (live.length > 0) {
          const nextExpiry = Math.min(
            ...live.map(
              (session) => toMillisSafe(session.updatedAt) + staleAfterMs,
            ),
          );
          expiryTimer = setTimeout(
            publishCurrentLeaseState,
            Math.max(0, nextExpiry - Date.now()) + 100,
          );
          const latestActive = live[0];
          onUpdate({
            online: true,
            lastSeen: latestActive.lastSeen || latestActive.updatedAt,
            updatedAt: latestActive.updatedAt,
          });
          return;
        }

        const latestSession = [...sessions].sort(
          (a, b) =>
            toMillisSafe(b.lastSeen || b.updatedAt) -
            toMillisSafe(a.lastSeen || a.updatedAt),
        )[0];

        onUpdate({
          online: false,
          lastSeen: latestSession?.lastSeen || latestSession?.updatedAt,
          updatedAt: latestSession?.updatedAt,
        });
      };

      publishCurrentLeaseState();
    },
    (error) => {
      if (expiryTimer) clearTimeout(expiryTimer);
      expiryTimer = null;
      console.error('Trendit presence listener error:', {
        uid,
        code: error.code,
        message: error.message,
      });
      onUpdate({ online: false, unavailable: true });
    },
  );

  return () => {
    if (expiryTimer) clearTimeout(expiryTimer);
    unsubscribe();
  };
}
