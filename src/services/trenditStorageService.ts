
import { Capacitor, registerPlugin } from '@capacitor/core';

export interface TrenditBackupStatus {
  automaticEnabled: boolean;
  frequencyDays: number;
  lastBackupTime?: number | null;
  nextBackupTime?: number | null;
  storagePath?: string;
  backupCount?: number;
}

interface TrenditStorageNativePlugin {
  initializeTrenditStorage(): Promise<TrenditBackupStatus>;
  isTrenditNativeStorageAvailable(): Promise<{ available: boolean }>;
  createLocalBackup(options: { password: string }): Promise<unknown>;
  restoreLocalBackup(options: {
    fileName: string;
    password: string;
  }): Promise<unknown>;
  listLocalBackups(): Promise<{ backups: unknown[] }>;
  deleteLocalBackup(options: { fileName: string }): Promise<unknown>;
  updateTrenditBackupSettings(options: {
    automaticEnabled: boolean;
    frequencyDays: number;
  }): Promise<TrenditBackupStatus>;

  authorizeDriveAccess(): Promise<unknown>;
  uploadLocalBackupToDrive(options: {
    fileName: string;
  }): Promise<unknown>;
  listDriveBackups(): Promise<unknown>;
  downloadDriveBackup(options: {
    fileId: string;
    fileName: string;
  }): Promise<unknown>;
  restoreDriveBackup(options: {
    fileId: string;
    fileName: string;
    password: string;
  }): Promise<unknown>;
  deleteDriveBackup(options: {
    fileId: string;
  }): Promise<unknown>;
  disconnectBackupAccount(): Promise<unknown>;
}

const NativeStorage = registerPlugin<TrenditStorageNativePlugin>(
  'TrenditStorage'
);

const isNativeAndroid = () =>
  Capacitor.isNativePlatform() && Capacitor.getPlatform() === 'android';

const unavailable = (): never => {
  throw new Error('Trendit native storage is available only in the Android app.');
};

export async function isTrenditNativeStorageAvailable(): Promise<boolean> {
  if (!isNativeAndroid()) return false;

  try {
    const result = await NativeStorage.isTrenditNativeStorageAvailable();
    return result.available;
  } catch {
    return false;
  }
}

export async function initializeTrenditStorage(): Promise<TrenditBackupStatus | null> {
  if (!isNativeAndroid()) return null;
  return NativeStorage.initializeTrenditStorage();
}

export async function createTrenditBackup(password: string) {
  if (!isNativeAndroid()) return unavailable();
  return NativeStorage.createLocalBackup({ password });
}

export async function restoreTrenditBackup(
  fileName: string,
  password: string
) {
  if (!isNativeAndroid()) return unavailable();
  return NativeStorage.restoreLocalBackup({ fileName, password });
}

export async function listTrenditBackups() {
  if (!isNativeAndroid()) return { backups: [] };
  return NativeStorage.listLocalBackups();
}

export async function deleteTrenditBackup(fileName: string) {
  if (!isNativeAndroid()) return unavailable();
  return NativeStorage.deleteLocalBackup({ fileName });
}

export async function updateTrenditBackupSettings(
  automaticEnabled: boolean,
  frequencyDays: number
) {
  if (!isNativeAndroid()) return unavailable();

  return NativeStorage.updateTrenditBackupSettings({
    automaticEnabled,
    frequencyDays,
  });
}

export async function authorizeTrenditDrive() {
  if (!isNativeAndroid()) return unavailable();
  return NativeStorage.authorizeDriveAccess();
}

export async function uploadTrenditBackupToDrive(fileName: string) {
  if (!isNativeAndroid()) return unavailable();
  return NativeStorage.uploadLocalBackupToDrive({ fileName });
}

export async function listTrenditDriveBackups() {
  if (!isNativeAndroid()) return { backups: [] };
  return NativeStorage.listDriveBackups();
}

export async function downloadTrenditDriveBackup(
  fileId: string,
  fileName: string
) {
  if (!isNativeAndroid()) return unavailable();
  return NativeStorage.downloadDriveBackup({ fileId, fileName });
}

export async function restoreTrenditDriveBackup(
  fileId: string,
  fileName: string,
  password: string
) {
  if (!isNativeAndroid()) return unavailable();

  return NativeStorage.restoreDriveBackup({
    fileId,
    fileName,
    password,
  });
}

export async function deleteTrenditDriveBackup(fileId: string) {
  if (!isNativeAndroid()) return unavailable();
  return NativeStorage.deleteDriveBackup({ fileId });
}

export async function disconnectTrenditBackupAccount() {
  if (!isNativeAndroid()) return unavailable();
  return NativeStorage.disconnectBackupAccount();
}
export async function archiveThreadMessages(
  threadId: string,
  messages: unknown[]
): Promise<void> {
  if (!isNativeAndroid()) return;

  const plugin = NativeStorage as TrenditStorageNativePlugin & {
    archiveThreadMessages?: (options: {
      threadId: string;
      messages: unknown[];
    }) => Promise<void>;
  };

  if (typeof plugin.archiveThreadMessages !== 'function') {
    console.warn(
      'Trendit native message archiving is not implemented yet.'
    );
    return;
  }

  await plugin.archiveThreadMessages({ threadId, messages });
}