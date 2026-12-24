import { Capacitor } from '@capacitor/core';
import React, {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useRef,
  useState,
} from 'react';
import {
  collection,
  doc,
  getDoc,
  onSnapshot,
  query,
  runTransaction,
  serverTimestamp,
  setDoc,
  updateDoc,
  where,
  type Unsubscribe,
} from 'firebase/firestore';
import type { IAgoraRTCRemoteUser, ICameraVideoTrack } from 'agora-rtc-sdk-ng';
import { db } from '@/services/firebase';

type AgoraEngineInstance = typeof import('@/services/agoraService').agoraEngine;
let loadedAgoraEngine: AgoraEngineInstance | null = null;
let agoraEngineLoad: Promise<AgoraEngineInstance> | null = null;

const loadAgoraEngine: () => Promise<AgoraEngineInstance> =
  import.meta.env.VITE_ANDROID_NATIVE === 'true'
    ? async () => {
        throw new Error('The browser Agora engine is disabled in this Android build.');
      }
    : async () => {
        if (!agoraEngineLoad) {
          agoraEngineLoad = import('@/services/agoraService').then(({ agoraEngine }) => {
            loadedAgoraEngine = agoraEngine;
            return agoraEngine;
          });
        }
        return agoraEngineLoad;
      };
import { checkIsFollowing, getUserProfile } from '@/services/userService';
import { recordCallHistoryItem } from '@/services/dmService';
import { sendSocialNotification, sendCallStatusPush } from '@/services/notificationService';
import { useAuth } from './AuthContext';
import { useToast } from './ToastContext';
import type { CallSession, CallType, UserProfile } from '@/types';
import { dmThreadId, makeAgoraChannelName } from '@/utils/formatters';

interface CallContextValue {
  activeCall: CallSession | null;
  peerUser: UserProfile | null;
  isIncomingRinging: boolean;
  callStatusText: string;
  durationSec: number;
  isMicMuted: boolean;
  isCameraOff: boolean;
  isMinimized: boolean;
  localVideoTrack: ICameraVideoTrack | null;
  remoteUsers: IAgoraRTCRemoteUser[];
  startCall: (targetUid: string, type: CallType) => Promise<void>;
  acceptCall: () => Promise<void>;
  declineCall: () => Promise<void>;
  endCall: () => Promise<void>;
  toggleMic: () => Promise<void>;
  toggleCamera: () => Promise<void>;
  flipCamera: () => Promise<void>;
  setMinimized: (minimized: boolean) => void;
}

const CallContext = createContext<CallContextValue>({
  activeCall: null,
  peerUser: null,
  isIncomingRinging: false,
  callStatusText: '',
  durationSec: 0,
  isMicMuted: false,
  isCameraOff: false,
  isMinimized: false,
  localVideoTrack: null,
  remoteUsers: [],
  startCall: async () => {},
  acceptCall: async () => {},
  declineCall: async () => {},
  endCall: async () => {},
  toggleMic: async () => {},
  toggleCamera: async () => {},
  flipCamera: async () => {},
  setMinimized: () => {},
});

export const CallProvider: React.FC<{ children: React.ReactNode }> = ({ children }) => {
  const { userProfile } = useAuth();
  const { showToast } = useToast();

  const [activeCall, setActiveCall] = useState<CallSession | null>(null);
  const [peerUser, setPeerUser] = useState<UserProfile | null>(null);
  const [isIncomingRinging, setIsIncomingRinging] = useState(false);
  const [callStatusText, setCallStatusText] = useState('');
  const [durationSec, setDurationSec] = useState(0);
  const [isMicMuted, setIsMicMuted] = useState(false);
  const [isCameraOff, setIsCameraOff] = useState(false);
  const [isMinimized, setMinimized] = useState(false);
  const [localVideoTrack, setLocalVideoTrack] = useState<ICameraVideoTrack | null>(null);
  const [remoteUsers, setRemoteUsers] = useState<IAgoraRTCRemoteUser[]>([]);

  const activeCallIdRef = useRef<string | null>(null);
  const connectedAtMsRef = useRef<number | null>(null);
  const historyWrittenRef = useRef<boolean>(false);
  const callDocUnsubRef = useRef<Unsubscribe | null>(null);
  const callTimeoutRef = useRef<number | null>(null);
  const stopRingtone = useCallback((callId?: string) => {
    const nativePush = (window as any).Capacitor?.Plugins?.NativePush;
    nativePush?.stopIncomingCallAlert?.(callId ? { callId } : {}).catch?.(() => {});
  }, []);

  const startRingtone = useCallback((callerName = 'Trendit user', callId = '') => {
    const nativePush = (window as any).Capacitor?.Plugins?.NativePush;
    nativePush?.startIncomingCallAlert?.({ callerName, callId }).catch?.(() => {});
  }, []);

  const cleanupCallState = useCallback(async (expectedCallId?: string) => {
    if (expectedCallId && activeCallIdRef.current !== expectedCallId) return;
    const callIdToStop = expectedCallId || activeCallIdRef.current || undefined;
    stopRingtone(callIdToStop);
    if (Capacitor.getPlatform() === 'android' && callIdToStop) {
      const nativePush = (window as any).Capacitor?.Plugins?.NativePush;
      nativePush?.stopNativeCall?.({ callId: callIdToStop }).catch?.(() => {});
    }
    if (callTimeoutRef.current) { clearTimeout(callTimeoutRef.current); callTimeoutRef.current = null; }
    if (callDocUnsubRef.current) {
      callDocUnsubRef.current();
      callDocUnsubRef.current = null;
    }
    if (loadedAgoraEngine) await loadedAgoraEngine.leaveChannel();
    activeCallIdRef.current = null;
    connectedAtMsRef.current = null;
    historyWrittenRef.current = false;
    setActiveCall(null);
    setPeerUser(null);
    setIsIncomingRinging(false);
    setCallStatusText('');
    setDurationSec(0);
    setIsMicMuted(false);
    setIsCameraOff(false);
    setMinimized(false);
    setLocalVideoTrack(null);
    setRemoteUsers([]);
  }, [stopRingtone]);

  // Live call duration timer
  useEffect(() => {
    if (!activeCall || isIncomingRinging || activeCall.status !== 'accepted') return;
    const interval = window.setInterval(() => {
      if (connectedAtMsRef.current) {
        setDurationSec(Math.max(0, Math.floor((Date.now() - connectedAtMsRef.current) / 1000)));
      }
    }, 1000);
    return () => window.clearInterval(interval);
  }, [activeCall, isIncomingRinging]);

  // Listen for incoming calls on Firestore `calls` collection
  useEffect(() => {
    if (!userProfile?.uid) return;

    const q = query(collection(db, 'calls'), where('calleeUid', '==', userProfile.uid));
    const unsub = onSnapshot(
      q,
      (snapshot) => {
        snapshot.docChanges().forEach(async (change) => {
          if (change.type !== 'added' && change.type !== 'modified') return;
          if (activeCallIdRef.current) return;

          const data = change.doc.data();
          if (
            !data ||
            (data.status !== 'calling' && data.status !== 'ringing') ||
            data.callerUid === userProfile.uid ||
            !data.channel
          ) {
            return;
          }

          const callId = change.doc.id;
          // Firestore may replay cached/offline call documents when the app reconnects.
          // A call invite is valid for the same 45-second window as the caller timeout.
          const createdAtMs = data.createdAt?.toMillis?.() ??
            (data.createdAt instanceof Date ? data.createdAt.getTime() : 0);
          const callAgeMs = createdAtMs > 0 ? Date.now() - createdAtMs : Number.POSITIVE_INFINITY;
          if (createdAtMs <= 0 || callAgeMs > 45_000 || callAgeMs < -120_000) {
            if (createdAtMs > 0 && callAgeMs > 45_000) {
              try {
                await runTransaction(db, async (transaction) => {
                  const callRef = doc(db, 'calls', callId);
                  const latest = await transaction.get(callRef);
                  if (latest.exists() && ['calling', 'ringing'].includes(String(latest.data().status))) {
                    transaction.update(callRef, { status: 'unavailable', endedAt: serverTimestamp() });
                  }
                });
                await sendCallStatusPush(data.callerUid, callId, 'unavailable').catch(() => {});
              } catch (error) {
                console.warn('Could not expire stale incoming call:', error);
              }
            }
            console.info('Ignoring stale or undated incoming call:', { callId, callAgeMs });
            return;
          }
          activeCallIdRef.current = callId;
          if (data.status === 'calling') {
            try {
              await runTransaction(db, async (transaction) => {
                const callRef = doc(db, 'calls', callId);
                const latest = await transaction.get(callRef);
                if (latest.exists() && latest.data().status === 'calling') {
                  transaction.update(callRef, { status: 'ringing', ringingAt: serverTimestamp() });
                }
              });
            } catch (error) {
              console.warn('Could not acknowledge incoming call:', error);
            }
          }

          // The caller may have cancelled while this listener was acknowledging the call.
          const latestCall = await getDoc(doc(db, 'calls', callId));
          if (
            activeCallIdRef.current !== callId ||
            !latestCall.exists() ||
            !['calling', 'ringing'].includes(String(latestCall.data().status))
          ) {
            if (activeCallIdRef.current === callId) await cleanupCallState(callId);
            return;
          }

          connectedAtMsRef.current = null;
          historyWrittenRef.current = false;

          const callerProfile = await getUserProfile(data.callerUid);
          // Profile lookup can take long enough for the caller to cancel. Re-check
          // the authoritative call document before exposing UI or starting audio.
          const confirmedCall = await getDoc(doc(db, 'calls', callId));
          if (
            activeCallIdRef.current !== callId ||
            !confirmedCall.exists() ||
            !['calling', 'ringing'].includes(String(confirmedCall.data().status))
          ) {
            if (activeCallIdRef.current === callId) await cleanupCallState(callId);
            return;
          }
          setPeerUser(callerProfile);
          setActiveCall({
            id: callId,
            callerUid: data.callerUid,
            calleeUid: data.calleeUid,
            callerName: callerProfile?.displayName || data.callerName || 'Trendit User',
            callerHandle: callerProfile?.handle,
            callerAvatar: callerProfile?.photoURL || null,
            type: data.type === 'video' ? 'video' : 'audio',
            channel: data.channel,
            status: 'ringing',
          });
          setIsIncomingRinging(true);
          setIsCameraOff(data.type !== 'video');
          setCallStatusText(`Incoming ${data.type === 'video' ? 'video' : 'audio'} call...`);
          startRingtone(callerProfile?.displayName || data.callerName || 'Trendit user', callId);

          // Watch call doc in case caller hangs up before we answer
          if (callDocUnsubRef.current) callDocUnsubRef.current();
          callDocUnsubRef.current = onSnapshot(doc(db, 'calls', callId), (callSnap) => {
            const latest = callSnap.data();
            if (!latest) return;
            if (latest.status === 'ended' || latest.status === 'declined') {
              void cleanupCallState(callId);
            } else if (latest.status === 'accepted') {
              stopRingtone(callId);
              if (!connectedAtMsRef.current) connectedAtMsRef.current = Date.now();
              setActiveCall((prev) => (prev ? { ...prev, status: 'accepted' } : prev));
            }
          });
        });
      },
      (err) => {
        console.warn('Incoming call listener error:', err);
      }
    );

    return () => {
      unsub();
    };
  }, [userProfile?.uid, cleanupCallState, startRingtone]);

  const startCall = useCallback(
    async (targetUid: string, type: CallType) => {
      if (!userProfile?.uid) return;
      if (activeCallIdRef.current) {
        showToast('You already have an active call in progress.', 'info');
        return;
      }

      const followed = await checkIsFollowing(userProfile.uid, targetUid);
      if (!followed) {
        showToast('Follow this user first to start an audio or video call.', 'error');
        return;
      }

      try {
        const targetProfile = await getUserProfile(targetUid);
        const threadId = dmThreadId(userProfile.uid, targetUid);

        await setDoc(
          doc(db, 'dmThreads', threadId),
          {
            participants: [userProfile.uid, targetUid],
            updatedAt: serverTimestamp(),
          },
          { merge: true }
        );

        const callId = `${threadId}_${Date.now()}`;
        const channel = makeAgoraChannelName();
        activeCallIdRef.current = callId;
        connectedAtMsRef.current = null;
        historyWrittenRef.current = false;

        const callRef = doc(db, 'calls', callId);
        await setDoc(callRef, {
          callerUid: userProfile.uid,
          calleeUid: targetUid,
          type,
          channel,
          status: 'calling',
          createdAt: serverTimestamp(),
        });

        setPeerUser(targetProfile);
        setActiveCall({
          id: callId,
          callerUid: userProfile.uid,
          calleeUid: targetUid,
          type,
          channel,
          status: 'calling',
        });
        setIsIncomingRinging(false);
        setIsMicMuted(false);
        setIsCameraOff(type !== 'video');
        setMinimized(false);
        setCallStatusText('Calling...');

        sendSocialNotification({
          recipientUid: targetUid,
          sender: userProfile,
          type: 'call',
          text: `${userProfile.displayName} is calling you (${type}).`,
          callId,
        }).catch(() => {});

        if (callDocUnsubRef.current) callDocUnsubRef.current();
        callDocUnsubRef.current = onSnapshot(callRef, async (snap) => {
          const data = snap.data();
          if (!data) return;

          if (data.status === 'calling') {
            setCallStatusText('Calling...');
          }

          if (data.status === 'ringing') {
            setActiveCall((prev) => (prev ? { ...prev, status: 'ringing' } : prev));
            setCallStatusText('Ringing...');
          }

          if (data.status === 'unavailable') {
            setCallStatusText('User is unavailable');
            if (!historyWrittenRef.current) {
              historyWrittenRef.current = true;
              await recordCallHistoryItem({
                callId,
                callerUid: userProfile.uid,
                calleeUid: targetUid,
                callType: type,
                callStatus: 'declined',
                durationSec: 0,
              }).catch(() => {});
            }
            window.setTimeout(() => { cleanupCallState(); }, 2200);
            return;
          }

          if (data.status === 'declined' || data.status === 'ended') {
            setCallStatusText(data.status === 'declined' ? 'Call declined' : 'Call ended');
            if (!historyWrittenRef.current) {
              historyWrittenRef.current = true;
              const wasAccepted = Boolean(connectedAtMsRef.current || data.acceptedAt);
              const secs = connectedAtMsRef.current
                ? Math.max(0, Math.round((Date.now() - connectedAtMsRef.current) / 1000))
                : 0;
              await recordCallHistoryItem({
                callId,
                callerUid: userProfile.uid,
                calleeUid: targetUid,
                callType: type,
                callStatus: wasAccepted ? 'accepted' : 'declined',
                durationSec: secs,
              }).catch(() => {});
            }
            window.setTimeout(() => {
              cleanupCallState();
            }, 400);
            return;
          }

          if (data.status === 'accepted') {
            if (callTimeoutRef.current) { clearTimeout(callTimeoutRef.current); callTimeoutRef.current = null; }
            if (!connectedAtMsRef.current) connectedAtMsRef.current = Date.now();
            setActiveCall((prev) => (prev ? { ...prev, status: 'accepted' } : prev));
            setCallStatusText('Connected');
          }
        });

        callTimeoutRef.current = window.setTimeout(async () => {
          try {
            const shouldNotifyUnavailable = await runTransaction(db, async (transaction) => {
              const latest = await transaction.get(callRef);
              if (!latest.exists() || !['calling', 'ringing'].includes(String(latest.data().status))) {
                return false;
              }
              transaction.update(callRef, { status: 'unavailable', endedAt: serverTimestamp() });
              return true;
            });
            if (shouldNotifyUnavailable) {
              await sendCallStatusPush(targetUid, callId, 'unavailable').catch(() => {});
            }
          } catch (error) {
            console.warn('Could not check unanswered call:', error);
          }
        }, 45_000);

        if (Capacitor.getPlatform() === 'android') {
          const nativePush = (window as any).Capacitor?.Plugins?.NativePush;
          if (!nativePush?.startNativeOutgoingCall) {
            throw new Error('Native calling is unavailable. Please restart Trendit and try again.');
          }
          await nativePush.startNativeOutgoingCall({
            callId,
            callerName: targetProfile?.displayName || 'Trendit user',
            callType: type,
          });
        } else {
          const engine = await loadAgoraEngine();
          const { localVideoTrack: videoTrack } = await engine.joinChannel(
            channel,
            userProfile.uid,
            type,
            {
              onRemoteUsersChanged: (users) => setRemoteUsers([...users]),
              onConnectionStateChange: (state) => {
                if (state === 'CONNECTED' && connectedAtMsRef.current) {
                  setCallStatusText('Connected');
                } else if (state === 'RECONNECTING') {
                  setCallStatusText('Reconnecting...');
                }
              },
              onError: (msg) => showToast(msg, 'error'),
            }
          );
          setLocalVideoTrack(videoTrack);
        }
      } catch (err: any) {
        console.error('Start call failed:', err);
        showToast(err?.message || 'Could not start call. Check microphone/camera permissions.', 'error');
        await cleanupCallState();
      }
    },
    [userProfile, showToast, cleanupCallState]
  );

  const acceptCall = useCallback(async () => {
    const callId = activeCallIdRef.current;
    if (!callId || !userProfile?.uid || !activeCall) return;

    try {
      stopRingtone(callId);
      setCallStatusText('Connecting...');

      const callRef = doc(db, 'calls', callId);
      const snap = await getDoc(callRef);
      const data = snap.data();
      if (!data || data.status !== 'ringing' || !data.channel) {
        showToast('This call is no longer available.', 'info');
        await cleanupCallState();
        return;
      }

      const callType: CallType = data.type === 'video' ? 'video' : 'audio';
      const engine = await loadAgoraEngine();
      const { localVideoTrack: videoTrack } = await engine.joinChannel(
        data.channel,
        userProfile.uid,
        callType,
        {
          onRemoteUsersChanged: (users) => setRemoteUsers([...users]),
          onConnectionStateChange: (state) => {
            if (state === 'CONNECTED') setCallStatusText('Connected');
            else if (state === 'RECONNECTING') setCallStatusText('Reconnecting...');
          },
          onError: (msg) => showToast(msg, 'error'),
        }
      );

      setLocalVideoTrack(videoTrack);

      await updateDoc(callRef, {
        status: 'accepted',
        acceptedAt: serverTimestamp(),
      });

      connectedAtMsRef.current = Date.now();
      setIsIncomingRinging(false);
      setActiveCall((prev) => (prev ? { ...prev, status: 'accepted' } : prev));
      setCallStatusText('Connected');
    } catch (err: any) {
      console.error('Accept call failed:', err);
      showToast(err?.message || 'Could not answer call. Verify camera/microphone permissions.', 'error');
      await cleanupCallState();
    }
  }, [activeCall, userProfile?.uid, stopRingtone, cleanupCallState, showToast]);

  const declineCall = useCallback(async () => {
    const callId = activeCallIdRef.current;
    stopRingtone(callId || undefined);
    if (callId) {
      await updateDoc(doc(db, 'calls', callId), {
        status: 'declined',
        endedAt: serverTimestamp(),
      }).catch(() => {});
    }
    await cleanupCallState();
  }, [stopRingtone, cleanupCallState]);

  const endCall = useCallback(async () => {
    const callId = activeCallIdRef.current;
    stopRingtone(callId || undefined);

    if (callId && userProfile?.uid) {
      try {
        const callRef = doc(db, 'calls', callId);
        const snap = await getDoc(callRef);
        if (snap.exists()) {
          const data = snap.data();
          if (data.status !== 'ended' && data.status !== 'declined') {
            await updateDoc(callRef, {
              status: 'ended',
              endedAt: serverTimestamp(),
            });
            if (data.callerUid === userProfile.uid) {
              await sendCallStatusPush(data.calleeUid, callId, 'ended');
            }
          }

          if (data.callerUid === userProfile.uid && !historyWrittenRef.current) {
            historyWrittenRef.current = true;
            const wasAccepted = Boolean(
              data.status === 'accepted' || data.acceptedAt || connectedAtMsRef.current
            );
            const secs = connectedAtMsRef.current
              ? Math.max(0, Math.round((Date.now() - connectedAtMsRef.current) / 1000))
              : 0;
            await recordCallHistoryItem({
              callId,
              callerUid: data.callerUid,
              calleeUid: data.calleeUid,
              callType: data.type === 'video' ? 'video' : 'audio',
              callStatus: wasAccepted ? 'accepted' : 'declined',
              durationSec: wasAccepted ? secs : 0,
            }).catch(() => {});
          }
        }
      } catch (err) {
        console.warn('End call cleanup warning:', err);
      }
    }

    await cleanupCallState();
  }, [userProfile?.uid, stopRingtone, cleanupCallState]);

  const toggleMic = useCallback(async () => {
    const nextMuted = !isMicMuted;
    const engine = await loadAgoraEngine();
    await engine.setMicMuted(nextMuted);
    setIsMicMuted(nextMuted);
  }, [isMicMuted]);

  const toggleCamera = useCallback(async () => {
    const nextOff = !isCameraOff;
    const engine = await loadAgoraEngine();
    const track = await engine.setCameraEnabled(!nextOff);
    setLocalVideoTrack(track);
    setIsCameraOff(nextOff);
  }, [isCameraOff]);

  const flipCamera = useCallback(async () => {
    const engine = await loadAgoraEngine();
    const switched = await engine.switchCamera();
    if (!switched) {
      showToast('No secondary camera detected on this device.', 'info');
    }
  }, [showToast]);

  return (
    <CallContext.Provider
      value={{
        activeCall,
        peerUser,
        isIncomingRinging,
        callStatusText,
        durationSec,
        isMicMuted,
        isCameraOff,
        isMinimized,
        localVideoTrack,
        remoteUsers,
        startCall,
        acceptCall,
        declineCall,
        endCall,
        toggleMic,
        toggleCamera,
        flipCamera,
        setMinimized,
      }}
    >
      {children}
    </CallContext.Provider>
  );
};

export function useCall() {
  return useContext(CallContext);
}
