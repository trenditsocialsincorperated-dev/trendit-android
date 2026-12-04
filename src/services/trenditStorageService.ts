
import { NativeModules, Platform } from 'react-native';

const { TrenditStorage } = NativeModules;

export interface BackupAccount {
  configured: boolean;
  email?: string;
  dedicated?: boolean;
  source?: 'dedicated' | 'trendit_google';
}

export interface LocalBackup {
  name: string;
  size: number;
  modified: number;
}

export interface CreatedBackup {
  success: boolean;
  fileName: string;
  location: 'private';
  size: number;
}

export interface DriveBackup {
  id: string;
  name: string;
  createdTime: string;
  size: number;
}

function requireNativeModule() {
  if (Platform.OS !== 'android' || !TrenditStorage) {
    throw new Error(
      'Trendit native storage is unavailable on this platform.'
    );
  }

  return TrenditStorage;
}

export const trenditStorageService = {
  async setTrenditGoogleAccount(email: string): Promise<boolean> {
    return requireNativeModule().setTrenditGoogleAccount(email);
  },

  async setBackupAccount(email: string): Promise<boolean> {
    return requireNativeModule().setBackupAccount(email);
  },

  async useTrenditGoogleAccount(): Promise<boolean> {
    return requireNativeModule().useTrenditGoogleAccount();
  },

  async getBackupAccount(): Promise<BackupAccount> {
    return requireNativeModule().getBackupAccount();
  },

  async createLocalBackup(
    password: string
  ): Promise<CreatedBackup> {
    return requireNativeModule().createLocalBackup(password);
  },

  async restoreLocalBackup(
    fileName: string,
    password: string
  ): Promise<boolean> {
    return requireNativeModule().restoreLocalBackup(
      fileName,
      password
    );
  },

  async listLocalBackups(): Promise<LocalBackup[]> {
    return requireNativeModule().listLocalBackups();
  },

  async deleteLocalBackup(
    fileName: string
  ): Promise<boolean> {
    return requireNativeModule().deleteLocalBackup(fileName);
  },

  /**
   * Validate the native module is available.
   */
  isAvailable(): boolean {
    return Platform.OS === 'android' && !!TrenditStorage;
  },
};

export default trenditStorageService;
