import React, { useMemo, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { Capacitor } from '@capacitor/core';
import {
  Heart,
  MessageCircle,
  Share2,
  Volume2,
  VolumeX,
  Clapperboard,
  Plus,
  Download,
} from 'lucide-react';

import { useAuth } from '@/contexts/AuthContext';
import { useSocialData } from '@/contexts/SocialDataContext';
import { useToast } from '@/contexts/ToastContext';
import { UserAvatar } from '@/components/ui/UserAvatar';

import { useCachedMediaUrl } from '@/hooks/useCachedMediaUrl';

import { toggleLikeOnPost } from '@/services/postService';
import { toggleFollowUser } from '@/services/userService';
import { saveTrenditMediaToDownloads } from '@/services/trenditStorageService';

import {
  formatCompactNumber,
  formatTimeAgo,
} from '@/utils/formatters';

import type { Post } from '@/types';

interface CachedReelMediaProps {
  reel: Post;
  muted: boolean;
  onToggleMute: () => void;
}

const CachedReelMedia: React.FC<CachedReelMediaProps> = ({
  reel,
  muted,
  onToggleMute,
}) => {
  const cachedMediaUrl = useCachedMediaUrl(reel.mediaUrl);

  if (!cachedMediaUrl) {
    return (
      <div className="absolute inset-0 flex items-center justify-center bg-black">
        <div className="w-8 h-8 rounded-full border-2 border-white/30 border-t-white animate-spin" />
      </div>
    );
  }

  return (
    <>
      <div className="absolute inset-0 flex items-center justify-center bg-black">
        {reel.mediaType === 'video' ? (
          <video
            src={cachedMediaUrl}
            loop
            playsInline
            autoPlay
            muted={muted}
            controls={false}
            preload="metadata"
            onClick={(e) => {
              const video = e.currentTarget;

              if (video.paused) {
                video.play().catch(() => {});
              } else {
                video.pause();
              }
            }}
            className="w-full h-full object-cover cursor-pointer"
          />
        ) : (
          <img
            src={cachedMediaUrl}
            alt={reel.text || `Visual by ${reel.displayName}`}
            referrerPolicy="no-referrer"
            loading="eager"
            className="w-full h-full object-cover"
          />
        )}
      </div>

      {reel.mediaType === 'video' && (
        <div className="absolute top-0 right-0 z-20 p-4">
          <button
            type="button"
            onClick={onToggleMute}
            aria-label={muted ? 'Unmute video' : 'Mute video'}
            className="min-h-[40px] min-w-[40px] rounded-full bg-black/50 hover:bg-black/70 text-white backdrop-blur-md flex items-center justify-center"
          >
            {muted ? (
              <VolumeX className="w-4 h-4" />
            ) : (
              <Volume2 className="w-4 h-4" />
            )}
          </button>
        </div>
      )}
    </>
  );
};

export const ReelsPage: React.FC = () => {
  const navigate = useNavigate();

  const { userProfile, isFollowingUser } = useAuth();
  const { posts, openComposerModal } = useSocialData();
  const { showToast } = useToast();

  const [muted, setMuted] = useState(true);
  const [savingReelId, setSavingReelId] = useState<string | null>(null);

  const canSaveToGallery = Capacitor.isNativePlatform();

  // Prioritize video posts, followed by visual image posts.
  const reelPosts = useMemo(() => {
    const videos = posts.filter(
      (post) => post.mediaUrl && post.mediaType === 'video'
    );

    const images = posts.filter(
      (post) =>
        post.mediaUrl &&
        (!post.mediaType || post.mediaType === 'image')
    );

    return [...videos, ...images];
  }, [posts]);

  // ==========================================
  // SHARE
  // ==========================================

  const handleShare = async (
    postId: string,
    authorName: string
  ) => {
    const url = `${window.location.origin}/post/${postId}`;

    if (navigator.share) {
      try {
        await navigator.share({
          title: `${authorName} on Trendit Reels`,
          url,
        });

        return;
      } catch {
        // Fall back to clipboard sharing.
      }
    }

    try {
      await navigator.clipboard.writeText(url);
      showToast('Reel link copied!', 'success');
    } catch {
      showToast('Could not copy the Reel link.', 'error');
    }
  };

  // ==========================================
  // SAVE TO TRENDIT GALLERY
  // ==========================================

  const handleSaveReel = async (reel: Post) => {
    if (!reel.mediaUrl || savingReelId) return;

    setSavingReelId(reel.id);

    try {
      const mediaType = reel.mediaType === 'video' ? 'video' : 'image';

      const extension = mediaType === 'video' ? 'mp4' : 'jpg';
      const mimeType = mediaType === 'video' ? 'video/mp4' : 'image/jpeg';
      const location = await saveTrenditMediaToDownloads(
        reel.mediaUrl,
        `trendit_reel_${reel.id}.${extension}`,
        mimeType
      );

      showToast(`Saved to ${location}!`, 'success');
    } catch (error) {
      const message =
        error instanceof Error
          ? error.message
          : 'Could not save this Reel to your gallery.';

      showToast(message, 'error');
    } finally {
      setSavingReelId(null);
    }
  };

  // ==========================================
  // EMPTY STATE
  // ==========================================

  if (reelPosts.length === 0) {
    return (
      <div className="bg-white dark:bg-[#11141D] border border-slate-200/80 dark:border-slate-800/80 rounded-3xl p-12 text-center max-w-lg mx-auto my-8 space-y-4">
        <div className="w-14 h-14 rounded-2xl bg-violet-500/15 text-violet-500 flex items-center justify-center mx-auto">
          <Clapperboard className="w-7 h-7" />
        </div>

        <h2 className="font-display text-xl font-bold text-slate-900 dark:text-white">
          No Reels Published Yet
        </h2>

        <p className="text-sm text-slate-500 dark:text-slate-400">
          Upload a video or visual post to launch the Trendit Reels stream.
        </p>

        <button
          type="button"
          onClick={() => openComposerModal(null)}
          className="min-h-[44px] px-6 py-2.5 rounded-xl bg-gradient-to-r from-violet-600 via-fuchsia-600 to-coral-500 text-white text-sm font-semibold inline-flex items-center gap-2"
        >
          <Plus className="w-4 h-4" />
          <span>Upload Video or Photo</span>
        </button>
      </div>
    );
  }

  // ==========================================
  // REELS PAGE
  // ==========================================

  return (
    <div className="max-w-[440px] mx-auto space-y-6 pb-8">
      <div className="flex items-center justify-between px-1">
        <div>
          <h1 className="font-display text-xl font-bold text-slate-900 dark:text-white">
            Reels & Visuals
          </h1>

          <p className="text-xs text-slate-500 dark:text-slate-400">
            Immersive videos and visual moments from the community
          </p>
        </div>

        <button
          type="button"
          onClick={() => openComposerModal(null)}
          className="min-h-[38px] px-3.5 py-1.5 rounded-xl bg-violet-600 hover:bg-violet-500 text-white text-xs font-semibold inline-flex items-center gap-1.5 whitespace-nowrap shrink-0"
        >
          <Plus className="w-4 h-4" />
          <span>Create</span>
        </button>
      </div>

      <div className="space-y-6">
        {reelPosts.map((reel) => {
          const liked = Boolean(
            userProfile?.uid &&
            reel.likedBy.includes(userProfile.uid)
          );

          const isSelf = reel.uid === userProfile?.uid;
          const following = isFollowingUser(reel.uid);
          const isSaving = savingReelId === reel.id;

          return (
            <article
              key={reel.id}
              className="relative aspect-[9/15] max-h-[76vh] w-full rounded-3xl overflow-hidden bg-slate-950 border border-slate-200/50 dark:border-slate-800 shadow-xl flex flex-col justify-between"
            >
              <CachedReelMedia
                reel={reel}
                muted={muted}
                onToggleMute={() =>
                  setMuted((current) => !current)
                }
              />

              <div className="absolute inset-x-0 bottom-0 z-10 p-5 pt-16 bg-gradient-to-t from-black/90 via-black/50 to-transparent flex items-end justify-between gap-4">
                <div className="min-w-0 flex-1 space-y-2">
                  <div className="flex items-center gap-2.5">
                    <UserAvatar
                      src={reel.userPhotoURL}
                      name={reel.displayName}
                      user={{
                        uid: reel.uid,
                        handle: reel.handle,
                      }}
                      size="sm"
                      onClick={() =>
                        navigate(
                          isSelf
                            ? '/profile'
                            : `/profile/${reel.uid}`
                        )
                      }
                    />

                    <button
                      type="button"
                      onClick={() =>
                        navigate(
                          isSelf
                            ? '/profile'
                            : `/profile/${reel.uid}`
                        )
                      }
                      className="text-sm font-bold text-white hover:underline truncate"
                    >
                      @{reel.handle}
                    </button>

                    <span className="text-xs text-white/70 whitespace-nowrap">
                      · {formatTimeAgo(reel.createdAt)}
                    </span>

                    {!isSelf && userProfile && (
                      <button
                        type="button"
                        onClick={async () => {
                          try {
                            await toggleFollowUser(
                              userProfile,
                              reel.uid
                            );
                          } catch {
                            showToast(
                              'Could not update follow status.',
                              'error'
                            );
                          }
                        }}
                        className="px-2.5 py-1 rounded-lg border border-white/40 text-xs font-semibold text-white hover:bg-white/15 whitespace-nowrap shrink-0"
                      >
                        {following ? 'Following' : 'Follow'}
                      </button>
                    )}
                  </div>

                  {reel.text && (
                    <p className="text-sm text-white/95 line-clamp-3 leading-snug">
                      {reel.text}
                    </p>
                  )}
                </div>

                <div className="flex flex-col items-center gap-3 shrink-0">
                  <button
                    type="button"
                    onClick={() =>
                      userProfile &&
                      toggleLikeOnPost(reel.id, userProfile)
                    }
                    aria-label={liked ? 'Unlike Reel' : 'Like Reel'}
                    className="flex flex-col items-center gap-1 text-white"
                  >
                    <span
                      className={`w-11 h-11 rounded-full flex items-center justify-center backdrop-blur-md transition-transform active:scale-90 ${
                        liked
                          ? 'bg-rose-500 text-white'
                          : 'bg-white/15 hover:bg-white/25'
                      }`}
                    >
                      <Heart
                        className={`w-5 h-5 ${
                          liked ? 'fill-current' : ''
                        }`}
                      />
                    </span>

                    <span className="text-xs font-semibold tabular-nums">
                      {formatCompactNumber(reel.likesCount)}
                    </span>
                  </button>

                  <button
                    type="button"
                    onClick={() => navigate(`/post/${reel.id}`)}
                    aria-label="View comments"
                    className="flex flex-col items-center gap-1 text-white"
                  >
                    <span className="w-11 h-11 rounded-full bg-white/15 hover:bg-white/25 backdrop-blur-md flex items-center justify-center">
                      <MessageCircle className="w-5 h-5" />
                    </span>

                    <span className="text-xs font-semibold tabular-nums">
                      {formatCompactNumber(reel.repliesCount)}
                    </span>
                  </button>

                  {canSaveToGallery && (
                    <button
                      type="button"
                      onClick={() => handleSaveReel(reel)}
                      disabled={Boolean(savingReelId)}
                      aria-label="Download Reel to Downloads"
                      title="Download"
                      className="flex flex-col items-center gap-1 text-white disabled:opacity-60"
                    >
                      <span className="w-11 h-11 rounded-full bg-white/15 hover:bg-white/25 backdrop-blur-md flex items-center justify-center">
                        {isSaving ? (
                          <span className="w-5 h-5 rounded-full border-2 border-white/40 border-t-white animate-spin" />
                        ) : (
                          <Download className="w-5 h-5" />
                        )}
                      </span>
                      <span className="text-xs font-semibold">
                        {isSaving ? 'Saving' : 'Save'}
                      </span>
                    </button>
                  )}

                  <button
                    type="button"
                    onClick={() =>
                      handleShare(reel.id, reel.displayName)
                    }
                    aria-label="Share Reel"
                    className="flex flex-col items-center gap-1 text-white"
                  >
                    <span className="w-11 h-11 rounded-full bg-white/15 hover:bg-white/25 backdrop-blur-md flex items-center justify-center">
                      <Share2 className="w-5 h-5" />
                    </span>

                    <span className="text-xs font-semibold">
                      Share
                    </span>
                  </button>
                </div>
              </div>
            </article>
          );
        })}
      </div>
    </div>
  );
};
