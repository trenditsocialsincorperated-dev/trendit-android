import { Capacitor } from '@capacitor/core';
import { Media } from '@capacitor-community/media';
import type { MediaSaveOptions } from '@capacitor-community/media';

export type TrenditGalleryMediaType = 'image' | 'video';

const TRENDIT_ALBUM_NAME = 'Trendit';

function getSafeFileName(fileName?: string): string {
  const fallback = `trendit_${Date.now()}`;
  const value = (fileName || fallback)
    .trim()
    .replace(/\\.[a-zA-Z0-9]{2,5}$/, '')
    .replace(/[^a-zA-Z0-9_-]/g, '_')
    .replace(/_+/g, '_')
    .replace(/^_+|_+$/g, '');

  return value || fallback;
}

/**
 * Finds Trendit's app-associated gallery album or creates it on first save.
 *
 * On Android, the album path is used as well as the name so we don't
 * accidentally select another folder with the same name.
 */
async function getOrCreateTrenditAlbumIdentifier(): Promise<string> {
  const platform = Capacitor.getPlatform();
  const { albums } = await Media.getAlbums();

  let album = undefined;

  if (platform === 'android') {
    const { path: albumsPath } = await Media.getAlbumsPath();

    album = albums.find(
      (item) =>
        item.name === TRENDIT_ALBUM_NAME &&
        item.identifier.startsWith(albumsPath)
    );
  } else {
    album = albums.find(
      (item) => item.name === TRENDIT_ALBUM_NAME
    );
  }

  if (!album) {
    await Media.createAlbum({ name: TRENDIT_ALBUM_NAME });

    const refreshed = await Media.getAlbums();

    if (platform === 'android') {
      const { path: albumsPath } = await Media.getAlbumsPath();

      album = refreshed.albums.find(
        (item) =>
          item.name === TRENDIT_ALBUM_NAME &&
          item.identifier.startsWith(albumsPath)
      );
    } else {
      album = refreshed.albums.find(
        (item) => item.name === TRENDIT_ALBUM_NAME
      );
    }
  }

  if (!album?.identifier) {
    throw new Error(
      'Trendit could not create or find its gallery album. Please try again.'
    );
  }

  return album.identifier;
}

/**
 * Saves a photo or video into the phone's public Trendit gallery album.
 *
 * This function is only called after the user explicitly chooses
 * "Save to Trendit". It does not run when media is merely viewed or cached.
 *
 * `mediaUrl` may be an HTTPS URL or a local file URI supported by the
 * Capacitor Community Media plugin.
 */
export async function saveMediaToTrenditGallery(
  mediaUrl: string,
  mediaType: TrenditGalleryMediaType,
  fileName?: string
): Promise<void> {
  if (!Capacitor.isNativePlatform()) {
    throw new Error(
      'Saving media to the phone gallery is available in the Trendit mobile app.'
    );
  }

  if (!mediaUrl || !mediaUrl.trim()) {
    throw new Error('There is no media file available to save.');
  }

  if (mediaType !== 'image' && mediaType !== 'video') {
    throw new Error('Only photos and videos can be saved to the Trendit album.');
  }

  const albumIdentifier = await getOrCreateTrenditAlbumIdentifier();

  const options: MediaSaveOptions = {
    path: mediaUrl,
    albumIdentifier,
    fileName: getSafeFileName(fileName),
  };

  if (mediaType === 'video') {
    await Media.saveVideo(options);
  } else {
    await Media.savePhoto(options);
  }
}
