import React, { createContext, useContext, useEffect, useMemo, useRef, useState } from 'react';
import { useAuth } from './AuthContext';
import { computeTrendingFromPosts, fetchMoreFeedPosts, subscribeToFeedPosts } from '@/services/postService';
import type { QueryDocumentSnapshot, DocumentData } from 'firebase/firestore';
import { subscribeToStories } from '@/services/storyService';
import { subscribeToNotifications } from '@/services/notificationService';
import type {
  AppNotification,
  MediaType,
  Post,
  RepostPreview,
  Story,
  TrendingTopic,
} from '@/types';

interface LightboxMedia {
  url: string;
  type: MediaType;
  caption?: string;
}

interface SocialDataContextValue {
  posts: Post[];
  postsLoading: boolean;
  hasMorePosts: boolean;
  loadingMorePosts: boolean;
  loadMorePosts: () => Promise<void>;
  stories: Story[];
  notifications: AppNotification[];
  unreadNotificationsCount: number;
  trendingTopics: TrendingTopic[];
  lightboxMedia: LightboxMedia | null;
  openLightbox: (url: string, type?: MediaType, caption?: string) => void;
  closeLightbox: () => void;
  composerModalOpen: boolean;
  quotePostTarget: RepostPreview | null;
  openComposerModal: (quote?: RepostPreview | null) => void;
  closeComposerModal: () => void;
}

const SocialDataContext = createContext<SocialDataContextValue>({
  posts: [],
  postsLoading: true,
  hasMorePosts: false,
  loadingMorePosts: false,
  loadMorePosts: async () => {},
  stories: [],
  notifications: [],
  unreadNotificationsCount: 0,
  trendingTopics: [],
  lightboxMedia: null,
  openLightbox: () => {},
  closeLightbox: () => {},
  composerModalOpen: false,
  quotePostTarget: null,
  openComposerModal: () => {},
  closeComposerModal: () => {},
});

export const SocialDataProvider: React.FC<{ children: React.ReactNode }> = ({ children }) => {
  const { firebaseUser } = useAuth();
  const [posts, setPosts] = useState<Post[]>([]);
  const [postsLoading, setPostsLoading] = useState(true);
  const [hasMorePosts, setHasMorePosts] = useState(false);
  const [loadingMorePosts, setLoadingMorePosts] = useState(false);
  const [feedCursor, setFeedCursor] = useState<QueryDocumentSnapshot<DocumentData> | null>(null);
  const loadedOlderPages = useRef(false);
  const [rawStories, setRawStories] = useState<Story[]>([]);
  const [notifications, setNotifications] = useState<AppNotification[]>([]);
  const [unreadNotificationsCount, setUnreadNotificationsCount] = useState(0);
  const [lightboxMedia, setLightboxMedia] = useState<LightboxMedia | null>(null);
  const [composerModalOpen, setComposerModalOpen] = useState(false);
  const [quotePostTarget, setQuotePostTarget] = useState<RepostPreview | null>(null);

  useEffect(() => {
    if (!firebaseUser) {
      setPosts([]);
      setFeedCursor(null);
      loadedOlderPages.current = false;
      setHasMorePosts(false);
      setRawStories([]);
      setNotifications([]);
      setUnreadNotificationsCount(0);
      setPostsLoading(false);
      return;
    }

    setPostsLoading(true);
    const unsubPosts = subscribeToFeedPosts((page) => {
      const liveIds = new Set(page.posts.map((post) => post.id));
      setPosts((current) => [
        ...page.posts,
        ...current.filter((post) => !liveIds.has(post.id)),
      ]);
      if (!loadedOlderPages.current) {
        setFeedCursor(page.lastDoc);
        setHasMorePosts(page.hasMore);
      }
      setPostsLoading(false);
    });

    const unsubStories = subscribeToStories((items) => {
      setRawStories(items);
    });

    const unsubNotifs = subscribeToNotifications(firebaseUser.uid, (items, unread) => {
      setNotifications(items);
      setUnreadNotificationsCount(unread);
    });

    return () => {
      unsubPosts();
      unsubStories();
      unsubNotifs();
    };
  }, [firebaseUser]);

  const loadMorePosts = async () => {
    if (!feedCursor || !hasMorePosts || loadingMorePosts) return;
    loadedOlderPages.current = true;
    setLoadingMorePosts(true);
    try {
      const page = await fetchMoreFeedPosts(feedCursor);
      setPosts((current) => {
        const existingIds = new Set(current.map((post) => post.id));
        return [...current, ...page.posts.filter((post) => !existingIds.has(post.id))];
      });
      setFeedCursor(page.lastDoc);
      setHasMorePosts(page.hasMore);
    } catch (error) {
      console.error('Could not load older feed posts:', error);
    } finally {
      setLoadingMorePosts(false);
    }
  };

  // Combine dedicated 24h stories with recent visual media highlights from posts if few stories exist
  const stories = useMemo<Story[]>(() => {
    if (rawStories.length > 0) return rawStories;

    const seenUsers = new Set<string>();
    const derived: Story[] = [];
    for (const post of posts) {
      if (!post.mediaUrl || (post.mediaType !== 'image' && post.mediaType !== 'video')) continue;
      if (seenUsers.has(post.uid)) continue;
      seenUsers.add(post.uid);
      derived.push({
        id: `post_${post.id}`,
        uid: post.uid,
        displayName: post.displayName,
        handle: post.handle,
        userPhotoURL: post.userPhotoURL,
        mediaUrl: post.mediaUrl,
        mediaType: post.mediaType,
        caption: post.text || '',
        createdAt: post.createdAt,
      });
      if (derived.length >= 12) break;
    }
    return derived;
  }, [rawStories, posts]);

  const trendingTopics = useMemo(() => computeTrendingFromPosts(posts), [posts]);

  const openLightbox = (url: string, type: MediaType = 'image', caption?: string) => {
    setLightboxMedia({ url, type, caption });
  };

  const closeLightbox = () => setLightboxMedia(null);

  const openComposerModal = (quote: RepostPreview | null = null) => {
    setQuotePostTarget(quote);
    setComposerModalOpen(true);
  };

  const closeComposerModal = () => {
    setComposerModalOpen(false);
    setQuotePostTarget(null);
  };

  return (
    <SocialDataContext.Provider
      value={{
        posts,
        postsLoading,
        hasMorePosts,
        loadingMorePosts,
        loadMorePosts,
        stories,
        notifications,
        unreadNotificationsCount,
        trendingTopics,
        lightboxMedia,
        openLightbox,
        closeLightbox,
        composerModalOpen,
        quotePostTarget,
        openComposerModal,
        closeComposerModal,
      }}
    >
      {children}
    </SocialDataContext.Provider>
  );
};

export function useSocialData() {
  return useContext(SocialDataContext);
}
