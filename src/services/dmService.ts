import {
  collection,
  doc,
  getDoc,
  setDoc,
  addDoc,
  updateDoc,
  query,
  where,
  orderBy,
  onSnapshot,
  serverTimestamp,
  Timestamp,
  writeBatch,
  type Unsubscribe,
} from 'firebase/firestore';
import { db } from './firebase';
import { getUserProfile, checkIsFollowing } from './userService';
import { sendSocialNotification } from './notificationService';
import type { CallType, DmMessage, DmThreadSummary, FirestoreTimestamp, MediaType, UserProfile } from '@/types';
import { dmThreadId, toMillisSafe } from '@/utils/formatters';
import { archiveThreadMessages } from '@/services/trenditStorageService';

export function subscribeToDmInbox(
  currentUid: string,
  onUpdate: (threads: DmThreadSummary[]) => void
): Unsubscribe {
  const q = query(collection(db, 'dmThreads'), where('participants', 'array-contains', currentUid));

  return onSnapshot(
    q,
    async (snapshot) => {
      const results: DmThreadSummary[] = [];

      await Promise.all(
        snapshot.docs.map(async (docSnap) => {
          const data = docSnap.data() || {};
          const participants: string[] = Array.isArray(data.participants) ? data.participants : [];
          const otherUid = participants.find((id) => id !== currentUid);
          if (!otherUid) return;

          const user = await getUserProfile(otherUid);
          if (!user) return;

          results.push({
            threadId: docSnap.id,
            updatedAt: toMillisSafe(data.updatedAt),
            lastMessage: typeof data.lastMessage === 'string' ? data.lastMessage : undefined,
            user,
          });
        })
      );

      results.sort((a, b) => b.updatedAt - a.updatedAt);
      onUpdate(results);
    },
    (err) => {
      console.warn('DM inbox listener error:', err);
      onUpdate([]);
    }
  );
}

export function subscribeToThreadMessages(
  threadId: string,
  onUpdate: (messages: DmMessage[]) => void
): Unsubscribe {
  const q = query(collection(db, 'dmThreads', threadId, 'messages'), orderBy('createdAt', 'asc'));

  return onSnapshot(
    q,
    (snapshot) => {
      const msgs: DmMessage[] = [];
      snapshot.forEach((docSnap) => {
        const d = docSnap.data();
        msgs.push({
          id: docSnap.id,
          type: d.type || (d.mediaUrl ? 'media' : 'text'),
          senderUid: d.senderUid || '',
          recipientUid: d.recipientUid || '',
          text: d.text || '',
          mediaUrl: d.mediaUrl || null,
          mediaType: d.mediaType || null,
          callerUid: d.callerUid,
          calleeUid: d.calleeUid,
          callType: d.callType,
          callStatus: d.callStatus,
          durationSec: d.durationSec,
          createdAt: d.createdAt || null,
          deliveredAt: d.deliveredAt || null,
          readAt: d.readAt || null,
        });
      });
      // Keep an encrypted on-device snapshot for Trendit's local backup system.
      // Firebase remains the live sync source in this first storage milestone.
      scheduleThreadArchive(threadId, msgs);
      onUpdate(msgs);
    },
    (err) => {
      console.warn('Thread messages listener error:', err);
      onUpdate([]);
    }
  );
}

export interface SendMessageParams {
  sender: UserProfile;
  recipientUid: string;
  text: string;
  mediaUrl?: string | null;
  mediaType?: MediaType | null;
}

export async function sendDirectMessageToUser({
  sender,
  recipientUid,
  text,
  mediaUrl = null,
  mediaType = null,
}: SendMessageParams): Promise<void> {
  const cleanText = text.trim();
  if (!cleanText && !mediaUrl) return;

  const followed = await checkIsFollowing(sender.uid, recipientUid);
  if (!followed) {
    throw new Error('Follow this person first to send a direct message.');
  }

  const threadId = dmThreadId(sender.uid, recipientUid);
  const threadRef = doc(db, 'dmThreads', threadId);

  await setDoc(
    threadRef,
    {
      participants: [sender.uid, recipientUid],
      lastMessage: cleanText || (mediaType === 'video' ? 'Sent a video' : mediaType === 'audio' ? 'Sent an audio clip' : 'Sent a photo'),
      updatedAt: serverTimestamp(),
    },
    { merge: true }
  );

  const msgPayload: Record<string, any> = {
    senderUid: sender.uid,
    recipientUid,
    text: cleanText,
    createdAt: serverTimestamp(),
  };

  if (mediaUrl) {
    msgPayload.type = 'media';
    msgPayload.mediaUrl = mediaUrl;
    msgPayload.mediaType = mediaType || 'image';
  }

  await addDoc(collection(db, 'dmThreads', threadId, 'messages'), msgPayload);

  sendSocialNotification({
    recipientUid,
    sender,
    type: 'dm',
    text: `${sender.displayName} sent you a message: "${cleanText.slice(0, 60) || 'Attachment'}"`,
  }).catch(() => {});
}

export async function recordCallHistoryItem(params: {
  callId: string;
  callerUid: string;
  calleeUid: string;
  callType: CallType;
  callStatus: 'accepted' | 'declined';
  durationSec: number;
}): Promise<void> {
  const { callId, callerUid, calleeUid, callType, callStatus, durationSec } = params;
  const threadId = dmThreadId(callerUid, calleeUid);
  const historyRef = doc(db, 'dmThreads', threadId, 'messages', `call_${callId}`);

  await setDoc(historyRef, {
    type: 'call',
    senderUid: callerUid,
    recipientUid: calleeUid,
    callerUid,
    calleeUid,
    callType,
    callStatus,
    durationSec: Math.max(0, Math.round(durationSec || 0)),
    createdAt: serverTimestamp(),
  });
}


/** Live presence uses one expiring lease per browser/WebView session.
 * This prevents a second signed-in device or tab from marking the user offline.
 */
export interface DmPresence {
  online: boolean;
  lastSeen?: FirestoreTimestamp;
  updatedAt?: FirestoreTimestamp;
  /** True when Firestore could not provide a reliable presence result. */
  unavailable?: boolean;
}

export interface DmTypingState {
  isTyping: boolean;
  updatedAt?: FirestoreTimestamp;
}

const PRESENCE_LEASE_MS = 90_000;

function getPresenceSessionId(): string {
  const key = 'trendit_presence_session_id';
  try {
    const existing = window.sessionStorage.getItem(key);
    if (existing) return existing;
    const created = typeof crypto !== 'undefined' && 'randomUUID' in crypto
      ? crypto.randomUUID()
      : `session_${Date.now()}_${Math.random().toString(36).slice(2)}`;
    window.sessionStorage.setItem(key, created);
    return created;
  } catch {
    return `session_${Date.now()}_${Math.random().toString(36).slice(2)}`;
  }
}


const presenceSessionId = getPresenceSessionId();

// Firestore can emit several snapshots while receipts and thread metadata settle.
// Coalesce encrypted full-thread archives so every tiny update does not trigger
// another JSON serialization, native bridge call, AES-GCM operation and disk sync.
const threadArchiveTimers = new Map<string, ReturnType<typeof setTimeout>>();
const ARCHIVE_DEBOUNCE_MS = 1200;

function scheduleThreadArchive(threadId: string, messages: DmMessage[]): void {
  const previous = threadArchiveTimers.get(threadId);
  if (previous) clearTimeout(previous);
  const timer = setTimeout(() => {
    threadArchiveTimers.delete(threadId);
    void archiveThreadMessages(threadId, messages).catch((error) => {
      console.warn('Trendit encrypted local message archive failed:', error);
    });
  }, ARCHIVE_DEBOUNCE_MS);
  threadArchiveTimers.set(threadId, timer);
}

export function subscribeToPresence(uid: string, onUpdate: (presence: DmPresence | null) => void): Unsubscribe {
  let expiryTimer: ReturnType<typeof setTimeout> | null = null;
  const sessionsRef = collection(db, 'presence', uid, 'sessions');
  const unsubscribe = onSnapshot(sessionsRef, (snapshot) => {
    if (expiryTimer) { clearTimeout(expiryTimer); expiryTimer = null; }
    const sessions = snapshot.docs.map((item) => item.data());
    const publishCurrentLeaseState = () => {
      if (expiryTimer) { clearTimeout(expiryTimer); expiryTimer = null; }
      const now = Date.now();
      // updatedAt is written with serverTimestamp(), so it is authoritative.
      // expiresAt is generated by the device clock and can be wrong when a
      // phone's clock is skewed; do not let that make an active user appear offline.
      const staleAfterMs = PRESENCE_LEASE_MS + 30_000;
      const live = sessions
        .filter((session) => {
          const heartbeatAt = toMillisSafe(session.updatedAt);
          return session.online === true && heartbeatAt > 0 && now - heartbeatAt < staleAfterMs;
        })
        .sort((a, b) => toMillisSafe(b.updatedAt) - toMillisSafe(a.updatedAt));
      if (live.length > 0) {
        const nextExpiry = Math.min(...live.map((session) => toMillisSafe(session.updatedAt) + staleAfterMs));
        expiryTimer = setTimeout(publishCurrentLeaseState, Math.max(0, nextExpiry - Date.now()) + 100);
        const latestActive = live[0];
        onUpdate({ online: true, lastSeen: latestActive.lastSeen || latestActive.updatedAt, updatedAt: latestActive.updatedAt });
        return;
      }
      const latestSession = [...sessions].sort(
        (a, b) => toMillisSafe(b.lastSeen || b.updatedAt) - toMillisSafe(a.lastSeen || a.updatedAt)
      )[0];
      onUpdate({ online: false, lastSeen: latestSession?.lastSeen || latestSession?.updatedAt, updatedAt: latestSession?.updatedAt });
    };
    publishCurrentLeaseState();
  }, (error) => {
    if (expiryTimer) clearTimeout(expiryTimer);
    expiryTimer = null;
    console.error('Presence listener error:', { uid, code: error.code, message: error.message });
    // Do not turn a Firestore permission/network failure into a false Offline state.
    onUpdate({ online: false, unavailable: true });
  });
  return () => {
    if (expiryTimer) clearTimeout(expiryTimer);
    unsubscribe();
  };
}

export async function updateOwnPresence(uid: string, online: boolean): Promise<void> {
  if (!uid) return;
  const sessionRef = doc(db, 'presence', uid, 'sessions', presenceSessionId);
  try {
    await setDoc(sessionRef, {
      online,
      lastSeen: serverTimestamp(),
      updatedAt: serverTimestamp(),
      expiresAt: online
        ? Timestamp.fromMillis(Date.now() + PRESENCE_LEASE_MS)
        : serverTimestamp(),
    });
  } catch (error: any) {
    console.error('Could not update Trendit presence lease:', {
      uid,
      online,
      code: error?.code,
      message: error?.message || String(error),
    });
    throw error;
  }
}

export function subscribeToTypingState(
  threadId: string,
  peerUid: string,
  onUpdate: (typing: boolean) => void
): Unsubscribe {
  return onSnapshot(doc(db, 'dmThreads', threadId, 'typing', peerUid), (snapshot) => {
    onUpdate(snapshot.exists() && snapshot.data().isTyping === true);
  }, (error) => {
    console.warn('Typing listener error:', error);
    onUpdate(false);
  });
}

export async function updateTypingState(threadId: string, uid: string, isTyping: boolean): Promise<void> {
  if (!threadId || !uid) return;
  await setDoc(doc(db, 'dmThreads', threadId, 'typing', uid), { isTyping, updatedAt: serverTimestamp() }, { merge: true });
}

export function subscribeToRecordingState(threadId: string, peerUid: string, onUpdate: (recording: boolean) => void): Unsubscribe {
  return onSnapshot(doc(db, 'dmThreads', threadId, 'typing', peerUid), (snapshot) => {
    onUpdate(snapshot.exists() && snapshot.data().isRecording === true);
  }, (error) => {
    console.warn('Recording indicator listener error:', error);
    onUpdate(false);
  });
}

export async function updateRecordingState(threadId: string, uid: string, isRecording: boolean): Promise<void> {
  if (!threadId || !uid) return;
  await setDoc(doc(db, 'dmThreads', threadId, 'typing', uid), { isRecording, updatedAt: serverTimestamp() }, { merge: true });
}

/** Recipient-only receipt writes. Firestore rules must permit only these two timestamp fields. */
export async function markThreadMessagesDelivered(
  threadId: string,
  messages: DmMessage[],
  recipientUid: string
): Promise<void> {
  const pending = messages.filter((message) =>
    message.recipientUid === recipientUid && !message.deliveredAt && message.type !== 'call'
  );
  await Promise.all(pending.map((message) =>
    updateDoc(doc(db, 'dmThreads', threadId, 'messages', message.id), {
      deliveredAt: serverTimestamp(),
    })
  ));
}

export async function markThreadMessagesRead(
  threadId: string,
  messages: DmMessage[],
  recipientUid: string
): Promise<void> {
  const unread = messages.filter((message) =>
    message.recipientUid === recipientUid && !message.readAt && message.type !== 'call'
  );
  await Promise.all(unread.map(async (message) => {
    const ref = doc(db, 'dmThreads', threadId, 'messages', message.id);
    const updates: Record<string, unknown> = { readAt: serverTimestamp() };
    if (!message.deliveredAt) updates.deliveredAt = serverTimestamp();
    await updateDoc(ref, updates);
  }));
}


/** Replies to an existing conversation from a notification action.
 * This deliberately skips the new-conversation follow gate, but verifies
 * that both users already belong to the existing thread.
 */
export async function sendDirectMessageReply(
  sender: UserProfile,
  recipientUid: string,
  text: string
): Promise<void> {
  const cleanText = text.trim().slice(0, 4000);
  if (!cleanText || !sender?.uid || !recipientUid || sender.uid === recipientUid) {
    throw new Error('A valid reply and recipient are required.');
  }

  const threadId = dmThreadId(sender.uid, recipientUid);
  const threadRef = doc(db, 'dmThreads', threadId);
  const threadSnap = await getDoc(threadRef);
  if (!threadSnap.exists()) {
    throw new Error('This conversation is no longer available.');
  }

  const participants = threadSnap.data().participants;
  if (!Array.isArray(participants) ||
      !participants.includes(sender.uid) ||
      !participants.includes(recipientUid)) {
    throw new Error('You are not a participant in this conversation.');
  }

  // Commit the reply and thread preview atomically so the notification action
  // cannot leave a message written while the conversation update remains pending.
  const messageRef = doc(collection(db, 'dmThreads', threadId, 'messages'));
  const batch = writeBatch(db);
  batch.set(messageRef, {
    senderUid: sender.uid,
    recipientUid,
    text: cleanText,
    createdAt: serverTimestamp(),
  });
  batch.update(threadRef, {
    lastMessage: cleanText,
    updatedAt: serverTimestamp(),
  });
  await batch.commit();

  sendSocialNotification({
    recipientUid,
    sender,
    type: 'dm',
    text: `${sender.displayName} replied: "${cleanText.slice(0, 80)}"`,
  }).catch(() => {});
}
