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
      archiveThreadMessages(threadId, msgs).catch((error) => {
        console.warn('Trendit encrypted local message archive failed:', error);
      });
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


/** Live presence records are intentionally minimal; never store private profile data here. */
export interface DmPresence {
  online: boolean;
  lastSeen?: FirestoreTimestamp;
  updatedAt?: FirestoreTimestamp;
}

export interface DmTypingState {
  isTyping: boolean;
  updatedAt?: FirestoreTimestamp;
}

export function subscribeToPresence(uid: string, onUpdate: (presence: DmPresence | null) => void): Unsubscribe {
  return onSnapshot(doc(db, 'presence', uid), (snapshot) => {
    onUpdate(snapshot.exists() ? (snapshot.data() as DmPresence) : null);
  }, (error) => {
    console.warn('Presence listener error:', error);
    onUpdate(null);
  });
}

export async function updateOwnPresence(uid: string, online: boolean): Promise<void> {
  if (!uid) return;
  await setDoc(doc(db, 'presence', uid), {
    online,
    // Firestore rules require a timestamp on creation; while online this is
    // refreshed with the heartbeat and becomes the final last-seen time offline.
    lastSeen: serverTimestamp(),
    updatedAt: serverTimestamp(),
  }, { merge: true });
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
  const ref = doc(db, 'dmThreads', threadId, 'typing', uid);
  if (isTyping) {
    await setDoc(ref, { isTyping: true, updatedAt: serverTimestamp() }, { merge: true });
  } else {
    await setDoc(ref, { isTyping: false, updatedAt: serverTimestamp() }, { merge: true });
  }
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

  await addDoc(collection(db, 'dmThreads', threadId, 'messages'), {
    senderUid: sender.uid,
    recipientUid,
    text: cleanText,
    createdAt: serverTimestamp(),
  });
  await setDoc(threadRef, {
    lastMessage: cleanText,
    updatedAt: serverTimestamp(),
  }, { merge: true });

  sendSocialNotification({
    recipientUid,
    sender,
    type: 'dm',
    text: `${sender.displayName} replied: "${cleanText.slice(0, 80)}"`,
  }).catch(() => {});
}
