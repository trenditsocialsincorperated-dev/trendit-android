
import type { Post } from '@/types';
import { toMillisSafe } from '@/utils/formatters';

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
  limit?: number;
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

  // Newer posts receive a stronger boost.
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

    // Allow a match when an interest is a phrase.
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

/**
 * Produces a personalized ranking of the available posts.
 * This function does not modify the original posts array.
 */
export function rankForYouFeed(
  posts: Post[],
  options: FeedRankingOptions
): Post[] {
  const {
    currentUid,
    followingIds = [],
    preferences = {},
    limit,
  } = options;

  const followed = new Set(followingIds);
  const preferredCreators = new Set(preferences.preferredCreators || []);
  const hiddenCreators = new Set(preferences.hiddenCreators || []);
  const hiddenPosts = new Set(preferences.hiddenPosts || []);
  const likedPosts = new Set(preferences.likedPostIds || []);
  const bookmarkedPosts = new Set(preferences.bookmarkedPostIds || []);

  const interests = (preferences.interests || []).map(normalize);

  const ranked = posts
    .filter((post) => {
      if (!post.id || !post.uid) return false;
      if (post.id === '') return false;
      if (hiddenPosts.has(post.id)) return false;
      if (hiddenCreators.has(post.uid)) return false;

      return true;
    })
    .map((post) => {
      const keywords = getPostKeywords(post);

      let score = 0;

      // Strong signals of existing creator preference.
      if (followed.has(post.uid)) score += 18;
      if (preferredCreators.has(post.uid)) score += 28;

      // Strong signals of content preference.
      score += calculateInterestScore(keywords, interests);

      if (likedPosts.has(post.id)) score += 12;
      if (bookmarkedPosts.has(post.id)) score += 20;

      // Existing post engagement and freshness.
      score += calculateEngagement(post);
      score += calculateFreshness(post.createdAt);

      // Give new creators a modest discovery opportunity.
      if (!followed.has(post.uid) && post.uid !== currentUid) {
        score += 4;
      }

      // Keep the user's own posts visible without dominating the feed.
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
