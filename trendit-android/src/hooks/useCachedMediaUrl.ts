
import { useEffect, useState } from 'react';
import { getCachedMediaUrl } from '@/services/mediaCacheService';

/**
 * Resolves a remote media URL to its private on-device
 * cached URL when available.
 *
 * On web, or when caching fails, it uses the original URL.
 */
export function useCachedMediaUrl(
  remoteUrl: string | undefined | null
): string | null {
  const [mediaUrl, setMediaUrl] = useState<string | null>(null);

  useEffect(() => {
    let active = true;

    if (!remoteUrl) {
      setMediaUrl(null);
      return () => {
        active = false;
      };
    }

    setMediaUrl(null);

    getCachedMediaUrl(remoteUrl)
      .then((resolvedUrl) => {
        if (active) {
          setMediaUrl(resolvedUrl || remoteUrl);
        }
      })
      .catch(() => {
        if (active) {
          setMediaUrl(remoteUrl);
        }
      });

    return () => {
      active = false;
    };
  }, [remoteUrl]);

  return mediaUrl;
}
