
import type { Post } from '@/types';
import { toMillisSafe } from '@/utils/formatters';
import type { FeedBehaviorEvent } from '@/services/feedEventService';

export interface FeedPreferences {
  interests?: string[];
  preferredCreators?: string[];
  hiddenCreators?: string[];
  hiddenPosts?: string[];
  likedPostIds?: string[];
  bookmarkedPostIds?: string[];
}

export interface FeedRankingOptions {
  currentUid: string;
  followingIds?: string[];
  preferences?: FeedPreferences;
  behaviorEvents?: FeedBehaviorEvent[];
  limit?: number;
}

interface RankingEntry {
  post: Post;
  score: number;
  timestamp: number;
}

const normalize = (value: string): string =>
  value.trim().toLowerCase().replace(/^#/, '');

function getPostKeywords(post: Post): Set<string> {
  const text = `${post.text || ''} ${(post.tags || []).join(' ')}`;

  return new Set(
    text
      .toLowerCase()
      .match(/#[a-z0-9_]{2,40}|[a-z0-9]{3,}/g)
      ?.map(normalize) || []
  );
}

function calculateFreshness(createdAt: Post['createdAt']): number {
  const timestamp = toMillisSafe(createdAt);

  if (!timestamp) return 0;

  const ageHours = Math.max(
    0,
    (Date.now() - timestamp) / (1000 * 60 * 60)
  );

  return 20 * Math.exp(-ageHours / 48);
}

function calculateEngagement(post: Post): number {
  const likes = Math.max(0, post.likesCount || 0);
  const replies = Math.max(0, post.repliesCount || 0);
  const shares = Math.max(0, post.sharesCount || 0);

  return (
    Math.min(likes, 100) * 0.15 +
    Math.min(replies, 50) * 0.5 +
    Math.min(shares, 50) * 0.7
  );
}

function calculateInterestScore(
  postKeywords: Set<string>,
  interests: string[]
): number {
  let score = 0;

  for (const interest of interests) {
    const keyword = normalize(interest);

    if (!keyword) continue;

    if (postKeywords.has(keyword)) {
      score += 12;
      continue;
    }

    if (
      [...postKeywords].some(
        (word) => word.includes(keyword) || keyword.includes(word)
      )
    ) {
      score += 5;
    }
  }

  return Math.min(score, 45);
}

interface LearnedPreferences {
  creators: Map<string, number>;
  topics: Map<string, number>;
  posts: Map<string, number>;
}

/**
 * Converts interaction history into creator, topic and
 * individual post preference scores.
 */
function learnFromEvents(
  events: FeedBehaviorEvent[],
  posts: Post[]
): LearnedPreferences {
  const creators = new Map<string, number>();
  const topics = new Map<string, number>();
  const postScores = new Map<string, number>();

  const postsById = new Map(
    posts.map((post) => [post.id, post])
  );

  const addScore = (
    map: Map<string, number>,
    key: string,
    value: number
  ) => {
    if (!key || !Number.isFinite(value)) return;

    map.set(key, (map.get(key) || 0) + value);
  };

  for (const event of events) {
    const post = postsById.get(event.postId);

    const timestamp = toMillisSafe(event.createdAt);

    // Older behaviour gradually becomes less influential.
    const ageDays = timestamp
      ? Math.max(0, (Date.now() - timestamp) / 86400000)
      : 0;

    const recencyMultiplier = Math.exp(-ageDays / 45);

    let creatorWeight = 0;
    let topicWeight = 0;
    let postWeight = 0;

    switch (event.eventType) {
      case 'like':
        creatorWeight = 4;
        topicWeight = 3;
        postWeight = 5;
        break;

      case 'unlike':
        creatorWeight = -2;
        topicWeight = -2;
        postWeight = -8;
        break;

      case 'bookmark':
        creatorWeight = 6;
        topicWeight = 5;
        postWeight = 9;
        break;

      case 'unbookmark':
        creatorWeight = -3;
        topicWeight = -2;
        postWeight = -6;
        break;

      case 'share':
        creatorWeight = 5;
        topicWeight = 4;
        postWeight = 7;
        break;

      case 'video_watch': {
        const duration = event.watchDurationMs || 0;
        const completion = event.completionPercent || 0;

        const watchStrength = Math.min(
          1,
          duration / 30000
        );

        const completionStrength = Math.min(
          1,
          completion / 100
        );

        creatorWeight = 2 + watchStrength * 2;
        topicWeight = 2 + completionStrength * 3;
        postWeight = 2 + watchStrength * 4 + completionStrength * 3;
        break;
      }

      case 'video_complete':
        creatorWeight = 5;
        topicWeight = 7;
        postWeight = 10;
        break;

      case 'video_skip':
        creatorWeight = -3;
        topicWeight = -4;
        postWeight = -7;
        break;
    }

    creatorWeight *= recencyMultiplier;
    topicWeight *= recencyMultiplier;
    postWeight *= recencyMultiplier;

    addScore(creators, event.creatorUid, creatorWeight);
    addScore(postScores, event.postId, postWeight);

    // Learn topics from the original post when available.
    if (post) {
      for (const keyword of getPostKeywords(post)) {
        addScore(topics, keyword, topicWeight);
      }
    }
  }

  // Bound accumulated history so one creator or topic
  // cannot permanently dominate the entire feed.
  for (const [key, value] of creators) {
    creators.set(key, Math.max(-30, Math.min(45, value)));
  }

  for (const [key, value] of topics) {
    topics.set(key, Math.max(-25, Math.min(45, value)));
  }

  for (const [key, value] of postScores) {
    postScores.set(key, Math.max(-20, Math.min(30, value)));
  }

  return {
    creators,
    topics,
    posts: postScores,
  };
}

/**
 * Produces a personalized ranking without modifying
 * the original posts array.
 */
export function rankForYouFeed(
  posts: Post[],
  options: FeedRankingOptions
): Post[] {
  const {
    currentUid,
    followingIds = [],
    preferences = {},
    behaviorEvents = [],
    limit,
  } = options;

  const followed = new Set(followingIds);
  const preferredCreators = new Set(preferences.preferredCreators || []);
  const hiddenCreators = new Set(preferences.hiddenCreators || []);
  const hiddenPosts = new Set(preferences.hiddenPosts || []);
  const likedPosts = new Set(preferences.likedPostIds || []);
  const bookmarkedPosts = new Set(preferences.bookmarkedPostIds || []);

  const interests = (preferences.interests || []).map(normalize);

  const learned = learnFromEvents(behaviorEvents, posts);

  const ranked: RankingEntry[] = posts
    .filter((post) => {
      if (!post.id || !post.uid) return false;
      if (hiddenPosts.has(post.id)) return false;
      if (hiddenCreators.has(post.uid)) return false;

      return true;
    })
    .map((post) => {
      const keywords = getPostKeywords(post);

      let score = 0;

      // Existing creator preferences.
      if (followed.has(post.uid)) score += 18;
      if (preferredCreators.has(post.uid)) score += 28;

      // Existing content preferences.
      score += calculateInterestScore(keywords, interests);

      if (likedPosts.has(post.id)) score += 12;
      if (bookmarkedPosts.has(post.id)) score += 20;

      // Learned creator preference.
      score += learned.creators.get(post.uid) || 0;

      // Learned individual post preference.
      score += learned.posts.get(post.id) || 0;

      // Learned topic preference.
      let topicScore = 0;

      for (const keyword of keywords) {
        topicScore += learned.topics.get(keyword) || 0;
      }

      score += Math.max(-20, Math.min(30, topicScore));

      // Engagement and freshness.
      score += calculateEngagement(post);
      score += calculateFreshness(post.createdAt);

      // Discovery opportunity.
      if (!followed.has(post.uid) && post.uid !== currentUid) {
        score += 4;
      }

      // Avoid allowing personal posts to dominate.
      if (post.uid === currentUid) {
        score -= 8;
      }

      return {
        post,
        score,
        timestamp: toMillisSafe(post.createdAt),
      };
    });

  ranked.sort((a, b) => {
    if (b.score !== a.score) return b.score - a.score;
    return b.timestamp - a.timestamp;
  });

  const result = ranked.map((item) => item.post);

  return typeof limit === 'number' && limit > 0
    ? result.slice(0, limit)
    : result;
}
