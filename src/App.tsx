
import React, { useEffect, useRef, useState } from 'react';
import { Capacitor } from '@capacitor/core';
import { App as CapacitorApp } from '@capacitor/app';
import {
  BrowserRouter,
  Navigate,
  Route,
  Routes,
  useLocation,
  useNavigate,
} from 'react-router-dom';
import { Loader2 } from 'lucide-react';
import { ThemeProvider } from '@/contexts/ThemeContext';
import { ToastProvider } from '@/contexts/ToastContext';
import { AuthProvider, useAuth } from '@/contexts/AuthContext';
import { SocialDataProvider } from '@/contexts/SocialDataContext';
import { CallProvider, useCall } from '@/contexts/CallContext';
import { AppShell } from '@/layouts/AppShell';
import { AuthPage } from '@/pages/AuthPage';
import { FeedPage } from '@/pages/FeedPage';
import { ExplorePage } from '@/pages/ExplorePage';
import { ReelsPage } from '@/pages/ReelsPage';
import { PostDetailPage } from '@/pages/PostDetailPage';
import { MessagesPage } from '@/pages/MessagesPage';
import { NotificationsPage } from '@/pages/NotificationsPage';
import { BookmarksPage } from '@/pages/BookmarksPage';
import { ProfilePage } from '@/pages/ProfilePage';
import { SettingsPage } from '@/pages/SettingsPage';
import { SupportPage } from '@/pages/SupportPage';
import { useToast } from '@/contexts/ToastContext';
import { sendDirectMessageReply } from '@/services/dmService';
import { likePostFromNotification } from '@/services/postService';
import { updateOwnPresence } from '@/services/dmService';

interface PushTapPayload {
  type?: string;
  recipientUid?: string;
  senderUid?: string;
  senderName?: string;
  postId?: string;
  title?: string;
  body?: string;
  action?: 'reply' | 'like' | 'bookmark' | string;
  replyText?: string;
  callId?: string;
}

interface NativePushListener {
  remove: () => void | Promise<void>;
}

const ScrollToTopOnRouteChange: React.FC = () => {
  const { pathname } = useLocation();

  useEffect(() => {
    window.scrollTo({ top: 0, behavior: 'instant' as ScrollBehavior });
  }, [pathname]);

  return null;
};

const CallNotificationActionHandler: React.FC<{ payload: PushTapPayload | null; onHandled: () => void }> = ({ payload, onHandled }) => {
  const { activeCall, acceptCall, declineCall } = useCall();
  const navigate = useNavigate();
  const handledActionRef = useRef('');
  useEffect(() => {
    const action = String(payload?.action || '').toLowerCase();
    const callId = String(payload?.callId || '').trim();
    if (String(payload?.type || '').toLowerCase() !== 'call' || !callId || !['answer', 'decline'].includes(action)) return;
    if (!activeCall || activeCall.id !== callId) return;
    const key = `${callId}:${action}`;
    if (handledActionRef.current === key) return;
    handledActionRef.current = key;
    onHandled();
    navigate(`/messages/${encodeURIComponent(activeCall.callerUid)}`);
    if (action === 'answer') void acceptCall();
    else void declineCall();
  }, [payload, activeCall, acceptCall, declineCall, navigate, onHandled]);
  return null;
}
/**
 * Receives notification taps from the Android NativePush bridge.
 *
 * Supports both synchronous and asynchronous listener registration.
 * The native plugin retains launch intents until this listener is ready,
 * including notification taps that start Trendit from a closed state.
 */
const PresenceLifecycle: React.FC = () => {
  const { firebaseUser } = useAuth();
  const { activeCall } = useCall();
  const activeCallRef = useRef(activeCall);

  useEffect(() => {
    activeCallRef.current = activeCall;
  }, [activeCall]);

  useEffect(() => {
    const uid = firebaseUser?.uid;
    if (!uid) return;

    let appIsActive = document.visibilityState === 'visible';
    let disposed = false;
    let nativeStateListener: { remove: () => Promise<void> | void } | null = null;

    const hasActiveCall = () => {
      const status = activeCallRef.current?.status;
      return status === 'calling' || status === 'ringing' || status === 'accepted';
    };
    const publishPresence = (online = appIsActive || hasActiveCall()) => {
      updateOwnPresence(uid, online).catch((error) => {
        console.error('Trendit presence update failed:', {
          uid,
          online,
          error,
        });
      });
    };
    const onVisibilityChange = () => {
      appIsActive = document.visibilityState === 'visible';
      publishPresence();
    };
    const onPageHide = () => {
      appIsActive = false;
      publishPresence(hasActiveCall());
    };

    publishPresence();
    const heartbeat = window.setInterval(() => {
      if (appIsActive || hasActiveCall()) publishPresence(true);
    }, 30000);

    document.addEventListener('visibilitychange', onVisibilityChange);
    window.addEventListener('pageshow', onVisibilityChange);
    window.addEventListener('focus', onVisibilityChange);
    window.addEventListener('pagehide', onPageHide);

    if (Capacitor.isNativePlatform()) {
      CapacitorApp.addListener('appStateChange', ({ isActive }) => {
        appIsActive = isActive;
        publishPresence();
      }).then((listener) => {
        if (disposed) void listener.remove();
        else nativeStateListener = listener;
      }).catch((error) => {
        console.warn('Could not subscribe to native app-state changes:', error);
      });
    }

    return () => {
      disposed = true;
      window.clearInterval(heartbeat);
      document.removeEventListener('visibilitychange', onVisibilityChange);
      window.removeEventListener('pageshow', onVisibilityChange);
      window.removeEventListener('focus', onVisibilityChange);
      window.removeEventListener('pagehide', onPageHide);
      if (nativeStateListener) void nativeStateListener.remove();
      publishPresence(hasActiveCall());
    };
  }, [firebaseUser?.uid]);

  useEffect(() => {
    if (activeCall?.id) {
      updateOwnPresence(firebaseUser?.uid || '', true).catch((error) => {
        console.warn('Could not keep presence active during a call:', error);
      });
    }
  }, [activeCall?.id, activeCall?.status, firebaseUser?.uid]);

  return null;
};

const AppRoutes: React.FC = () => {
  const { firebaseUser, userProfile, bookmarkedIds, toggleBookmark, loading } = useAuth();
  const { showToast } = useToast();
  const navigate = useNavigate();
  const [pendingPushAction, setPendingPushAction] =
    useState<PushTapPayload | null>(null);

  useEffect(() => {
    if (!Capacitor.isNativePlatform()) return;

    const nativePush = (window as any).Capacitor?.Plugins?.NativePush;
    if (!nativePush?.addListener) return;

    let active = true;
    let listenerHandle: NativePushListener | undefined;

    try {
      Promise.resolve(
        nativePush.addListener(
          'notificationAction',
          (payload: PushTapPayload) => {
            if (!active || !payload || typeof payload !== 'object') return;
            setPendingPushAction(payload);
          },
        ),
      )
        .then((handle: NativePushListener) => {
          if (!active) {
            void handle.remove();
            return;
          }

          listenerHandle = handle;
        })
        .catch((error: unknown) => {
          console.warn(
            'Could not attach Android notification-tap listener:',
            error,
          );
        });
    } catch (error) {
      console.warn(
        'Could not register Android notification-tap listener:',
        error,
      );
    }

    return () => {
      active = false;

      if (listenerHandle) {
        void listenerHandle.remove();
      }
    };
  }, []);

  // Wait for Firebase authentication before navigating.
  // This preserves notification taps received during app startup or login.
  useEffect(() => {
    if (loading || !firebaseUser || !userProfile || !pendingPushAction) return;

    const type = String(pendingPushAction.type || '').toLowerCase();
    const action = String(pendingPushAction.action || '').toLowerCase();
    const postId = String(pendingPushAction.postId || '').trim();
    const senderUid = String(pendingPushAction.senderUid || '').trim();

    if (type === 'call' && (action === 'answer' || action === 'decline')) return;

    if (action) {
      setPendingPushAction(null);
      void (async () => {
        try {
          if (pendingPushAction.recipientUid !== firebaseUser.uid) {
            throw new Error('This notification action is not valid for the signed-in account.');
          }

          if (action === 'reply') {
            const replyText = String(pendingPushAction.replyText || '').trim();
            if (type !== 'dm' || !senderUid || !replyText) {
              throw new Error('The reply was empty or the conversation details were missing.');
            }
            await sendDirectMessageReply(userProfile, senderUid, replyText);
            showToast('Reply sent.', 'success');
            navigate(`/messages/${encodeURIComponent(senderUid)}`);
            return;
          }

          if (action === 'like') {
            if (type !== 'post' || !postId) throw new Error('The post is unavailable.');
            await likePostFromNotification(postId, userProfile);
            showToast('Post liked.', 'success');
            navigate(`/post/${encodeURIComponent(postId)}`);
            return;
          }

          if (action === 'bookmark') {
            if (type !== 'post' || !postId) throw new Error('The post is unavailable.');
            if (!bookmarkedIds.includes(postId)) toggleBookmark(postId);
            showToast('Post saved to your bookmarks.', 'success');
            navigate(`/post/${encodeURIComponent(postId)}`);
            return;
          }

          throw new Error('This notification action is not supported.');
        } catch (error: any) {
          showToast(error?.message || 'Could not complete this notification action.', 'error');
        }
      })();
      return;
    }

    let destination: string | null = null;
    if (postId) {
      destination = `/post/${encodeURIComponent(postId)}`;
    } else if (type === 'dm' || type === 'call') {
      if (senderUid) destination = `/messages/${encodeURIComponent(senderUid)}`;
    } else if (senderUid) {
      destination = `/profile/${encodeURIComponent(senderUid)}`;
    }

    setPendingPushAction(null);
    if (destination) navigate(destination);
  }, [firebaseUser, userProfile, bookmarkedIds, toggleBookmark, loading, navigate, pendingPushAction, showToast]);

  if (loading) {
    return (
      <div className="min-h-screen bg-slate-50 dark:bg-[#090B10] flex flex-col items-center justify-center p-6">
        <div className="relative flex items-center justify-center mb-4">
          <img
            src="/icon-192.png"
            alt="Trendit"
            className="w-16 h-16 rounded-3xl shadow-lg object-cover"
          />
        </div>

        <div className="font-display text-2xl font-extrabold tracking-tight bg-gradient-to-r from-violet-600 via-fuchsia-500 to-coral-500 bg-clip-text text-transparent">
          Trendit
        </div>

        <div className="mt-4 flex items-center gap-2 text-xs font-medium text-slate-500 dark:text-slate-400">
          <Loader2 className="w-4 h-4 animate-spin text-violet-500" />
          <span>Connecting to Trendit...</span>
        </div>
      </div>
    );
  }

  if (!firebaseUser) {
    return (
      <Routes>
        <Route path="*" element={<AuthPage />} />
      </Routes>
    );
  }

  return (
    <SocialDataProvider>
      <CallProvider>
        <PresenceLifecycle />
        <CallNotificationActionHandler payload={pendingPushAction} onHandled={() => setPendingPushAction(null)} />
        <ScrollToTopOnRouteChange />

        <Routes>
          <Route element={<AppShell />}>
            <Route path="/" element={<FeedPage />} />
            <Route path="/explore" element={<ExplorePage />} />
            <Route path="/reels" element={<ReelsPage />} />
            <Route path="/post/:postId" element={<PostDetailPage />} />
            <Route path="/messages" element={<MessagesPage />} />
            <Route path="/messages/:uid" element={<MessagesPage />} />
            <Route path="/notifications" element={<NotificationsPage />} />
            <Route path="/bookmarks" element={<BookmarksPage />} />
            <Route path="/profile" element={<ProfilePage />} />
            <Route path="/profile/:uid" element={<ProfilePage />} />
            <Route path="/settings" element={<SettingsPage />} />
            <Route path="/support" element={<SupportPage />} />
            <Route path="*" element={<Navigate to="/" replace />} />
          </Route>
        </Routes>
      </CallProvider>
    </SocialDataProvider>
  );
};

export const App: React.FC = () => {
  return (
    <ThemeProvider>
      <ToastProvider>
        <AuthProvider>
          <BrowserRouter>
            <AppRoutes />
          </BrowserRouter>
        </AuthProvider>
      </ToastProvider>
    </ThemeProvider>
  );
};

export default App;
