import { Capacitor } from '@capacitor/core';
import AgoraRTC, {
  type IAgoraRTCClient,
  type IAgoraRTCRemoteUser,
  type ICameraVideoTrack,
  type IMicrophoneAudioTrack,
} from 'agora-rtc-sdk-ng';
import type { CallType } from '@/types';
import { getAgoraNumericUid } from '@/utils/formatters';

AgoraRTC.setLogLevel(3); // Only warnings & errors

export const TRENDIT_AGORA_APP_ID =
  import.meta.env.VITE_AGORA_APP_ID || '02fde73deba244599248162cca0c8baf';

const NETLIFY_AGORA_TOKEN_URL =
  'https://trenditsocilas.netlify.app/.netlify/functions/agora-token';

export interface AgoraSessionCallbacks {
  onRemoteUsersChanged: (users: IAgoraRTCRemoteUser[]) => void;
  onConnectionStateChange: (state: string) => void;
  onError?: (message: string) => void;
}

class AgoraCallEngine {
  private client: IAgoraRTCClient | null = null;
  private localAudioTrack: IMicrophoneAudioTrack | null = null;
  private localVideoTrack: ICameraVideoTrack | null = null;
  private remoteUsers = new Map<string, IAgoraRTCRemoteUser>();
  private joinedChannel: string | null = null;
  private currentCameraIndex = 0;

  private async requestServerToken(
    channel: string,
    uid: number
  ): Promise<{ token: string; appId: string }> {
    // Capacitor's Android WebView uses its own local origin, not the Netlify
    // website origin. Use the absolute Netlify function URL on native platforms.
    // Keep the existing relative routes for the browser website.
    const endpoints = Capacitor.isNativePlatform()
      ? [NETLIFY_AGORA_TOKEN_URL]
      : ['/.netlify/functions/agora-token', '/api/agora-token'];

    let lastError: Error | null = null;

    for (const endpoint of endpoints) {
      try {
        const response = await fetch(endpoint, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          cache: 'no-store',
          body: JSON.stringify({ channelName: channel, uid }),
        });

        const data = await response.json().catch(() => null);

        if (!response.ok) {
          throw new Error(
            typeof data?.error === 'string'
              ? data.error
              : `Agora token service returned HTTP ${response.status}.`
          );
        }

        if (!data || typeof data !== 'object') {
          throw new Error('Agora token service returned an invalid response.');
        }

        const appId = typeof data.appId === 'string' ? data.appId.trim() : '';
        const token = typeof data.token === 'string' ? data.token.trim() : '';

        if (!appId) {
          throw new Error('Agora token service did not return an App ID.');
        }

        if (data.certificateConfigured !== true) {
          throw new Error(
            'Agora token service reports that the App Certificate is not configured.'
          );
        }

        if (!token || token === appId) {
          throw new Error('Agora did not return a valid authentication token.');
        }

        if (Number(data.uid) !== uid || data.channel !== channel) {
          throw new Error(
            'Agora returned a token for a different channel or user. Please retry the call.'
          );
        }

        return { token, appId };
      } catch (error) {
        lastError =
          error instanceof Error
            ? error
            : new Error('Could not contact the Agora token service.');

        // On Android there is one authoritative absolute endpoint. Do not
        // silently fall back to a relative URL that points inside the WebView.
        if (Capacitor.isNativePlatform()) break;
      }
    }

    throw new Error(
      lastError?.message ||
        'Could not obtain an Agora authentication token. Check your internet connection and try again.'
    );
  }

  async joinChannel(
    channel: string,
    firebaseUid: string,
    callType: CallType,
    callbacks: AgoraSessionCallbacks
  ): Promise<{
    localAudioTrack: IMicrophoneAudioTrack | null;
    localVideoTrack: ICameraVideoTrack | null;
  }> {
    await this.leaveChannel();

    const client = AgoraRTC.createClient({ mode: 'rtc', codec: 'vp8' });
    this.client = client;
    this.remoteUsers.clear();

    const emitRemotes = () => {
      callbacks.onRemoteUsersChanged(Array.from(this.remoteUsers.values()));
    };

    client.on('user-published', async (user, mediaType) => {
      try {
        await client.subscribe(user, mediaType);
        this.remoteUsers.set(String(user.uid), user);
        if (mediaType === 'audio' && user.audioTrack) {
          user.audioTrack.play();
        }
        emitRemotes();
      } catch (err) {
        console.error('Agora subscribe error:', err);
        callbacks.onError?.('Could not receive remote audio/video stream.');
      }
    });

    client.on('user-unpublished', (user) => {
      this.remoteUsers.set(String(user.uid), user);
      emitRemotes();
    });

    client.on('user-left', (user) => {
      this.remoteUsers.delete(String(user.uid));
      emitRemotes();
    });

    client.on('connection-state-change', (curState) => {
      callbacks.onConnectionStateChange(curState);
    });

    try {
      const numericUid = getAgoraNumericUid(firebaseUid);
      const { token, appId } = await this.requestServerToken(channel, numericUid);

      // Never call join() with a missing token. The Netlify function is
      // configured for App ID + App Certificate authentication.
      if (!token || !appId) {
        throw new Error('Agora authentication is incomplete. The call was not started.');
      }

      await client.join(appId, channel, token, numericUid);
      this.joinedChannel = channel;

      this.localAudioTrack = await AgoraRTC.createMicrophoneAudioTrack();
      if (callType === 'video') {
        this.localVideoTrack = await AgoraRTC.createCameraVideoTrack();
      } else {
        this.localVideoTrack = null;
      }

      const tracksToPublish: (IMicrophoneAudioTrack | ICameraVideoTrack)[] = [
        this.localAudioTrack,
      ];
      if (this.localVideoTrack) {
        tracksToPublish.push(this.localVideoTrack);
      }

      await client.publish(tracksToPublish);

      return {
        localAudioTrack: this.localAudioTrack,
        localVideoTrack: this.localVideoTrack,
      };
    } catch (error) {
      // Leave a partially-created client cleanly if token validation, join,
      // permission prompts, track creation, or publishing fails.
      await this.leaveChannel();
      throw error;
    }
  }

  getLocalVideoTrack(): ICameraVideoTrack | null {
    return this.localVideoTrack;
  }

  async setMicMuted(muted: boolean): Promise<void> {
    if (this.localAudioTrack) {
      await this.localAudioTrack.setMuted(muted);
    }
  }

  async setCameraEnabled(enabled: boolean): Promise<ICameraVideoTrack | null> {
    if (!this.client) return null;

    if (enabled) {
      if (!this.localVideoTrack) {
        this.localVideoTrack = await AgoraRTC.createCameraVideoTrack();
        await this.client.publish([this.localVideoTrack]);
      } else {
        await this.localVideoTrack.setMuted(false);
      }
      return this.localVideoTrack;
    } else {
      if (this.localVideoTrack) {
        await this.localVideoTrack.setMuted(true);
      }
      return this.localVideoTrack;
    }
  }

  async switchCamera(): Promise<boolean> {
    if (!this.localVideoTrack) return false;
    try {
      const cameras = await AgoraRTC.getCameras();
      if (cameras.length < 2) return false;
      this.currentCameraIndex = (this.currentCameraIndex + 1) % cameras.length;
      await this.localVideoTrack.setDevice(cameras[this.currentCameraIndex].deviceId);
      return true;
    } catch (err) {
      console.warn('Camera switch failed:', err);
      return false;
    }
  }

  async leaveChannel(): Promise<void> {
    const tracks = [this.localAudioTrack, this.localVideoTrack].filter(Boolean);
    for (const track of tracks) {
      try {
        track?.stop();
      } catch {}
      try {
        track?.close();
      } catch {}
    }

    this.localAudioTrack = null;
    this.localVideoTrack = null;
    this.remoteUsers.clear();

    // Call leave even if join() did not finish; Agora may have allocated a
    // client before authentication or connection failed.
    if (this.client) {
      try {
        await this.client.leave();
      } catch (err) {
        console.warn('Agora leave warning:', err);
      }

      this.client.removeAllListeners();
      this.client = null;
    }

    this.joinedChannel = null;
  }
}

export const agoraEngine = new AgoraCallEngine();
