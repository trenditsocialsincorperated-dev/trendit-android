
import {
  addDoc,
  collection,
  serverTimestamp,
} from 'firebase/firestore';

import { db } from '@/services/firebase';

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

/**
 * Records a user's interaction with a feed post.
 *
 * Events are append-only and stored privately under:
 * users/{uid}/feedEvents/{eventId}
 *
 * Tracking failures never interrupt the user's interaction.
 */
export async function recordFeedEvent(
  uid: string,
  postId: string,
  creatorUid: string,
  eventType: FeedEventType,
  metadata: FeedEventMetadata = {}
): Promise<void> {
  if (!uid || !postId || !creatorUid) {
    return;
  }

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
    // Analytics must never break normal Trendit functionality.
    console.warn('[Trendit Feed] Could not record feed event:', error);
  }
}
