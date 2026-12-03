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
