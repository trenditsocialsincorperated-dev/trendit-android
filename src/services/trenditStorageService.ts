
import { Capacitor, registerPlugin } from '@capacitor/core';

export interface TrenditBackupStatus {
  automaticEnabled: boolean;
  frequencyDays: number;
  lastBackupTime?: number | null;
  nextBackupTime?: number | null;
  storagePath?: string;
  backupCount?: number;

  // Compatibility fields consumed by the existing SettingsPage.
  enabled: boolean;
  intervalDays: number;
  lastBackupAt?: number | null;
  lastBackupFile?: string;
}

interface NativeBackupStatus {
  automaticEnabled?: boolean;
  frequencyDays?: number;
  lastBackupTime?: number | null;
  nextBackupTime?: number | null;
  storagePath?: string;
  backupCount?: number;
  enabled?: boolean;
  intervalDays?: number;
  lastBackupAt?: number | null;
  lastBackupFile?: string;
}

export interface TrenditDriveConnectionStatus {
  connected: boolean;
  requiresAuthorization: boolean;
  account?: string;
}

export interface TrenditDriveAutoBackupStatus {
  automaticEnabled: boolean;
  frequencyDays: number;
  lastBackupTime?: number | null;
  nextBackupTime?: number | null;
  lastBackupFile?: string;
  lastError?: string;
  requiresAuthorization?: boolean;
}

interface TrenditStorageNativePlugin {
  initializeTrenditStorage(): Promise<NativeBackupStatus>;
  isTrenditNativeStorageAvailable(): Promise<{ available: boolean }>;

  createLocalBackup(options?: { password?: string }): Promise<
    NativeBackupStatus & {
      success?: boolean;
      fileName?: string;
      size?: number;
    }
  >;

  restoreLocalBackup(options: {
    fileName: string;
    password?: string;
  }): Promise<unknown>;

  listLocalBackups(): Promise<{ backups: unknown[] }>;

  deleteLocalBackup(options: {
    fileName: string;
  }): Promise<unknown>;

  updateTrenditBackupSettings(options: {
    automaticEnabled: boolean;
    frequencyDays: number;
  }): Promise<NativeBackupStatus>;

  authorizeDriveAccess(): Promise<unknown>;

  checkDriveConnection(): Promise<TrenditDriveConnectionStatus>;

  updateDriveAutoBackupSettings(options: {
    automaticEnabled: boolean;
    frequencyDays: number;
    password?: string;
  }): Promise<TrenditDriveAutoBackupStatus>;

  getDriveAutoBackupStatus(): Promise<TrenditDriveAutoBackupStatus>;

  uploadLocalBackupToDrive(options: {
    fileName: string;
  }): Promise<unknown>;

  listDriveBackups(): Promise<{ backups: unknown[] }>;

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

  archiveThreadMessages(options: {
    threadId: string;
    messages: unknown[];
  }): Promise<unknown>;
}

const NativeStorage =
  registerPlugin<TrenditStorageNativePlugin>('TrenditStorage');

const isNativeAndroid = () =>
  Capacitor.isNativePlatform() &&
  Capacitor.getPlatform() === 'android';

const unavailable = (): never => {
  throw new Error(
    'Trendit native storage is available only in the Android app.'
  );
};

function normalizeStatus(
  raw: NativeBackupStatus
): TrenditBackupStatus {
  const enabled = raw.automaticEnabled ?? raw.enabled ?? true;
  const intervalDays = raw.frequencyDays ?? raw.intervalDays ?? 1;
  const lastBackupAt =
    raw.lastBackupTime ?? raw.lastBackupAt ?? null;

  return {
    automaticEnabled: enabled,
    frequencyDays: intervalDays,
    lastBackupTime: lastBackupAt,
    nextBackupTime: raw.nextBackupTime ?? null,
    storagePath: raw.storagePath,
    backupCount: raw.backupCount,
    enabled,
    intervalDays,
    lastBackupAt,
    lastBackupFile: raw.lastBackupFile ?? '',
  };
}

export async function isTrenditNativeStorageAvailable(): Promise<boolean> {
  if (!isNativeAndroid()) return false;

  try {
    const result =
      await NativeStorage.isTrenditNativeStorageAvailable();

    return result.available;
  } catch {
    return false;
  }
}

export async function initializeTrenditStorage(): Promise<TrenditBackupStatus | null> {
  if (!isNativeAndroid()) return null;

  return normalizeStatus(
    await NativeStorage.initializeTrenditStorage()
  );
}

export async function createTrenditBackup(
  password?: string
): Promise<TrenditBackupStatus> {
  if (!isNativeAndroid()) return unavailable();

  const result = await NativeStorage.createLocalBackup(
    password ? { password } : {}
  );

  return normalizeStatus(result);
}

export async function restoreTrenditBackup(
  fileName: string,
  password?: string
) {
  if (!isNativeAndroid()) return unavailable();

  return NativeStorage.restoreLocalBackup({
    fileName,
    ...(password ? { password } : {}),
  });
}

export async function listTrenditBackups() {
  if (!isNativeAndroid()) {
    return { backups: [] };
  }

  return NativeStorage.listLocalBackups();
}

export async function deleteTrenditBackup(fileName: string) {
  if (!isNativeAndroid()) return unavailable();

  return NativeStorage.deleteLocalBackup({ fileName });
}

export async function updateTrenditBackupSettings(
  automaticEnabled: boolean,
  frequencyDays: number
): Promise<TrenditBackupStatus> {
  if (!isNativeAndroid()) return unavailable();

  const result =
    await NativeStorage.updateTrenditBackupSettings({
      automaticEnabled,
      frequencyDays,
    });

  return normalizeStatus(result);
}

export async function authorizeTrenditDrive() {
  if (!isNativeAndroid()) return unavailable();

  return NativeStorage.authorizeDriveAccess();
}

/**
 * Checks whether Google Drive was previously linked and attempts
 * to recover an access token silently.
 *
 * If Google requires user interaction, requiresAuthorization
 * will be true and the user should use the Connect button.
 */
export async function checkTrenditDriveConnection(): Promise<TrenditDriveConnectionStatus> {
  if (!isNativeAndroid()) {
    return {
      connected: false,
      requiresAuthorization: false,
    };
  }

  return NativeStorage.checkDriveConnection();
}

export async function uploadTrenditBackupToDrive(
  fileName: string
) {
  if (!isNativeAndroid()) return unavailable();

  return NativeStorage.uploadLocalBackupToDrive({ fileName });
}

export async function listTrenditDriveBackups() {
  if (!isNativeAndroid()) {
    return { backups: [] };
  }

  return NativeStorage.listDriveBackups();
}

export async function downloadTrenditDriveBackup(
  fileId: string,
  fileName: string
) {
  if (!isNativeAndroid()) return unavailable();

  return NativeStorage.downloadDriveBackup({
    fileId,
    fileName,
  });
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

  await NativeStorage.archiveThreadMessages({
    threadId,
    messages,
  });
}


export async function updateTrenditDriveAutoBackupSettings(
  automaticEnabled: boolean,
  frequencyDays: number,
  password?: string
): Promise<TrenditDriveAutoBackupStatus> {
  if (!isNativeAndroid()) return unavailable();
  return NativeStorage.updateDriveAutoBackupSettings({
    automaticEnabled,
    frequencyDays,
    ...(password ? { password } : {}),
  });
}

export async function getTrenditDriveAutoBackupStatus(): Promise<TrenditDriveAutoBackupStatus | null> {
  if (!isNativeAndroid()) return null;
  return NativeStorage.getDriveAutoBackupStatus();
}
