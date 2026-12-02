
import {
  addDoc,
  collection,
  getDocs,
  limit,
  orderBy,
  query,
  serverTimestamp,
} from 'firebase/firestore';

import { db } from '@/services/firebase';
import type { FirestoreTimestamp } from '@/types';

export type FeedEventType =
  | 'like'
  | 'unlike'
  | 'bookmark'
  | 'unbookmark'
  | 'share'
  | 'video_watch'
  | 'video_complete'
  | 'video_skip';

export interface FeedEventMetadata {
  watchDurationMs?: number;
  completionPercent?: number;
}

export interface FeedBehaviorEvent {
  id: string;
  postId: string;
  creatorUid: string;
  eventType: FeedEventType;
  createdAt?: FirestoreTimestamp;
  watchDurationMs?: number;
  completionPercent?: number;
}

/**
 * Records an interaction under:
 * users/{uid}/feedEvents/{eventId}
 */
export async function recordFeedEvent(
  uid: string,
  postId: string,
  creatorUid: string,
  eventType: FeedEventType,
  metadata: FeedEventMetadata = {}
): Promise<void> {
  if (!uid || !postId || !creatorUid) return;

  try {
    const event: Record<string, unknown> = {
      postId,
      creatorUid,
      eventType,
      createdAt: serverTimestamp(),
    };

    if (typeof metadata.watchDurationMs === 'number') {
      event.watchDurationMs = Math.max(
        0,
        Math.min(3600000, Math.round(metadata.watchDurationMs))
      );
    }

    if (typeof metadata.completionPercent === 'number') {
      event.completionPercent = Math.max(
        0,
        Math.min(100, metadata.completionPercent)
      );
    }

    await addDoc(
      collection(db, 'users', uid, 'feedEvents'),
      event
    );
  } catch (error) {
    console.warn('[Trendit Feed] Could not record feed event:', error);
  }
}

/**
 * Retrieves the latest 500 events for a user.
 * Events are private to their owner through Firestore rules.
 */
export async function fetchRecentFeedEvents(
  uid: string
): Promise<FeedBehaviorEvent[]> {
  if (!uid) return [];

  try {
    const eventsQuery = query(
      collection(db, 'users', uid, 'feedEvents'),
      orderBy('createdAt', 'desc'),
      limit(500)
    );

    const snapshot = await getDocs(eventsQuery);

    return snapshot.docs.map((document) => {
      const data = document.data();

      return {
        id: document.id,
        postId: String(data.postId || ''),
        creatorUid: String(data.creatorUid || ''),
        eventType: data.eventType as FeedEventType,
        createdAt: data.createdAt as FirestoreTimestamp | undefined,
        watchDurationMs:
          typeof data.watchDurationMs === 'number'
            ? data.watchDurationMs
            : undefined,
        completionPercent:
          typeof data.completionPercent === 'number'
            ? data.completionPercent
            : undefined,
      };
    }).filter(
      (event) =>
        event.postId &&
        event.creatorUid &&
        [
          'like',
          'unlike',
          'bookmark',
          'unbookmark',
          'share',
          'video_watch',
          'video_complete',
          'video_skip',
        ].includes(event.eventType)
    );
  } catch (error) {
    console.warn('[Trendit Feed] Could not load feed events:', error);
    return [];
  }
}
