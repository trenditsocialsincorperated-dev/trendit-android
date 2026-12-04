import { Capacitor, registerPlugin } from '@capacitor/core';

export interface TrenditBackupStatus {
  available: boolean;
  enabled: boolean;
  intervalDays: number;
  lastBackupAt: number;
  lastBackupFile: string;
  storagePath: string;
  createdFile?: string;
}

interface TrenditStoragePlugin {
  initialize(): Promise<TrenditBackupStatus>;
  getBackupSettings(): Promise<TrenditBackupStatus>;
  setBackupSettings(options: { enabled: boolean; intervalDays: number }): Promise<TrenditBackupStatus>;
  createBackup(): Promise<TrenditBackupStatus>;
  archiveMessages(options: { threadId: string; messages: string }): Promise<void>;
  createPortableBackup(options: { password: string }): Promise<TrenditBackupStatus>;
  verifyPortableBackup(options: { password: string }): Promise<{ valid: boolean }>;
  restorePortableBackup(options: { password: string }): Promise<TrenditBackupStatus & { restored?: boolean }>;
  cachePrivateAttachment(options: { messageId: string; url: string }): Promise<{ saved: boolean; encrypted: boolean; fileName: string }>;
  saveToDownloads(options: { url: string; fileName: string; mimeType: string }): Promise<{ saved: boolean; location: string }>;
}

const TrenditStorage = registerPlugin<TrenditStoragePlugin>('TrenditStorage');

export function isTrenditNativeStorageAvailable(): boolean {
  return Capacitor.getPlatform() === 'android';
}

export async function initializeTrenditStorage(): Promise<TrenditBackupStatus | null> {
  if (!isTrenditNativeStorageAvailable()) return null;
  return TrenditStorage.initialize();
}

export async function getTrenditBackupSettings(): Promise<TrenditBackupStatus | null> {
  if (!isTrenditNativeStorageAvailable()) return null;
  return TrenditStorage.getBackupSettings();
}

export async function updateTrenditBackupSettings(
  enabled: boolean,
  intervalDays: number
): Promise<TrenditBackupStatus> {
  if (!isTrenditNativeStorageAvailable()) {
    throw new Error('Encrypted local backups are currently available in the Android app.');
  }
  return TrenditStorage.setBackupSettings({ enabled, intervalDays });
}

export async function createTrenditBackup(): Promise<TrenditBackupStatus> {
  if (!isTrenditNativeStorageAvailable()) {
    throw new Error('Manual encrypted backups are currently available in the Android app.');
  }
  return TrenditStorage.createBackup();
}

export async function archiveThreadMessages(threadId: string, messages: unknown[]): Promise<void> {
  if (!isTrenditNativeStorageAvailable() || !threadId) return;
  await TrenditStorage.archiveMessages({ threadId, messages: JSON.stringify(messages) });
}

export async function createPortableTrenditBackup(password: string): Promise<TrenditBackupStatus> {
  if (!isTrenditNativeStorageAvailable()) throw new Error('Portable backups are currently available in the Android app.');
  return TrenditStorage.createPortableBackup({ password });
}

export async function verifyPortableTrenditBackup(password: string): Promise<boolean> {
  if (!isTrenditNativeStorageAvailable()) throw new Error('Backup verification is currently available in the Android app.');
  const result = await TrenditStorage.verifyPortableBackup({ password });
  return result.valid;
}

export async function restorePortableTrenditBackup(password: string): Promise<TrenditBackupStatus & { restored?: boolean }> {
  if (!isTrenditNativeStorageAvailable()) throw new Error('Backup restore is currently available in the Android app.');
  return TrenditStorage.restorePortableBackup({ password });
}

export async function cachePrivateDmAttachment(messageId: string, url: string): Promise<void> {
  if (!isTrenditNativeStorageAvailable() || !messageId || !url) return;
  await TrenditStorage.cachePrivateAttachment({ messageId, url });
}

export async function saveTrenditMediaToDownloads(
  url: string,
  fileName: string,
  mimeType: string
): Promise<string> {
  if (!isTrenditNativeStorageAvailable()) throw new Error('Downloads saving is available in the Trendit Android app.');
  const result = await TrenditStorage.saveToDownloads({ url, fileName, mimeType });
  return result.location;
}
