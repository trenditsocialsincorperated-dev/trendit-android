
import { Capacitor } from '@capacitor/core';
import { Directory, Filesystem } from '@capacitor/filesystem';
import { FileTransfer } from '@capacitor/file-transfer';

const CACHE_DIRECTORY = 'trendit-media-cache';
const MAX_CACHE_BYTES = 250 * 1024 * 1024;
const MAX_FILE_BYTES = 100 * 1024 * 1024;

interface CachedFile {
  name: string;
  size: number;
  modifiedAt: number;
}

function hashUrl(url: string): string {
  let hash1 = 0x811c9dc5;
  let hash2 = 0x45d9f3b;

  for (let i = 0; i < url.length; i++) {
    const code = url.charCodeAt(i);

    hash1 = Math.imul(hash1 ^ code, 0x01000193);
    hash2 = Math.imul(hash2 ^ code, 0x45d9f3b);
  }

  return (
    (hash1 >>> 0).toString(36) +
    (hash2 >>> 0).toString(36)
  );
}

function getExtension(url: string): string {
  try {
    const pathname = new URL(url).pathname;
    const match = pathname.match(/\.([a-zA-Z0-9]{2,5})$/);

    if (match) {
      return match[1].toLowerCase();
    }
  } catch {
    // Use a safe default below.
  }

  return 'media';
}

function isCacheableUrl(url: string): boolean {
  return (
    url.startsWith('https://') ||
    url.startsWith('http://')
  );
}

async function ensureCacheDirectory(): Promise<void> {
  try {
    await Filesystem.mkdir({
      path: CACHE_DIRECTORY,
      directory: Directory.Cache,
      recursive: true,
    });
  } catch {
    // The directory may already exist.
  }
}

async function getCachedFile(
  filename: string
): Promise<string | null> {
  try {
    const result = await Filesystem.stat({
      path: `${CACHE_DIRECTORY}/${filename}`,
      directory: Directory.Cache,
    });

    if (result.type !== 'file') return null;

    return Filesystem.getUri({
      path: `${CACHE_DIRECTORY}/${filename}`,
      directory: Directory.Cache,
    }).then((item) => item.uri);
  } catch {
    return null;
  }
}

async function listCachedFiles(): Promise<CachedFile[]> {
  try {
    const result = await Filesystem.readdir({
      path: CACHE_DIRECTORY,
      directory: Directory.Cache,
    });

    const files: CachedFile[] = [];

    for (const entry of result.files) {
      if (entry.type !== 'file') continue;

      try {
        const info = await Filesystem.stat({
          path: `${CACHE_DIRECTORY}/${entry.name}`,
          directory: Directory.Cache,
        });

        files.push({
          name: entry.name,
          size: info.size,
          modifiedAt: info.mtime || info.ctime || 0,
        });
      } catch {
        // Ignore files that disappeared during inspection.
      }
    }

    return files;
  } catch {
    return [];
  }
}

async function enforceCacheLimit(): Promise<void> {
  const files = await listCachedFiles();

  let totalBytes = files.reduce(
    (total, file) => total + file.size,
    0
  );

  if (totalBytes <= MAX_CACHE_BYTES) return;

  // Remove the oldest cached media first.
  files.sort((a, b) => a.modifiedAt - b.modifiedAt);

  for (const file of files) {
    if (totalBytes <= MAX_CACHE_BYTES) break;

    try {
      await Filesystem.deleteFile({
        path: `${CACHE_DIRECTORY}/${file.name}`,
        directory: Directory.Cache,
      });

      totalBytes -= file.size;
    } catch {
      // Continue cleaning other files.
    }
  }
}

/**
 * Returns a locally cached media URL on native platforms.
 * Falls back to the original remote URL if caching fails.
 */
export async function getCachedMediaUrl(
  remoteUrl: string
): Promise<string> {
  if (
    !remoteUrl ||
    !Capacitor.isNativePlatform() ||
    !isCacheableUrl(remoteUrl)
  ) {
    return remoteUrl;
  }

  try {
    await ensureCacheDirectory();

    const filename = `${hashUrl(remoteUrl)}.${getExtension(remoteUrl)}`;

    const existingUri = await getCachedFile(filename);

    if (existingUri) {
      return Capacitor.convertFileSrc(existingUri);
    }

    const relativePath = `${CACHE_DIRECTORY}/${filename}`;

    const destination = await Filesystem.getUri({
      path: relativePath,
      directory: Directory.Cache,
    });

    const download = await FileTransfer.downloadFile({
      url: remoteUrl,
      path: destination.uri,
    });

    const downloadedPath = download.path || destination.uri;

    const info = await Filesystem.stat({
      path: relativePath,
      directory: Directory.Cache,
    });

    if (info.size > MAX_FILE_BYTES) {
      await Filesystem.deleteFile({
        path: relativePath,
        directory: Directory.Cache,
      });

      return remoteUrl;
    }

    await enforceCacheLimit();

    return Capacitor.convertFileSrc(downloadedPath);
  } catch (error) {
    console.warn(
      '[Trendit Media Cache] Could not cache media:',
      error
    );

    return remoteUrl;
  }
}

/**
 * Clears Trendit's private cached media.
 * This does not delete gallery downloads or Firebase uploads.
 */
export async function clearMediaCache(): Promise<void> {
  try {
    await Filesystem.rmdir({
      path: CACHE_DIRECTORY,
      directory: Directory.Cache,
      recursive: true,
    });
  } catch {
    // The cache may already be empty.
  }
}

/**
 * Returns the current private cache size in bytes.
 */
export async function getMediaCacheSize(): Promise<number> {
  const files = await listCachedFiles();

  return files.reduce(
    (total, file) => total + file.size,
    0
  );
}
