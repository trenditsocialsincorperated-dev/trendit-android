import React, { useCallback, useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import {
  Bell,
  Camera,
  CheckCircle2,
  Headphones,
  Info,
  KeyRound,
  Loader2,
  LogOut,
  Moon,
  Monitor,
  Pencil,
  Sun,
  UserCheck,
  ShieldCheck,
  HardDriveDownload,
  RefreshCw,
  FolderOpen,
  Cloud,
  CloudUpload,
  CloudDownload,
  Trash2,
  Link2,
  Unlink,
} from 'lucide-react';
import { useAuth } from '@/contexts/AuthContext';
import { useTheme } from '@/contexts/ThemeContext';
import { useToast } from '@/contexts/ToastContext';
import { UserAvatar } from '@/components/ui/UserAvatar';
import { PWAInstallButton } from '@/components/ui/PWAInstallModal';
import { EditProfileModal } from '@/components/profile/EditProfileModal';
import { QrLoginScanner } from '@/components/auth/QrLoginScanner';
import { Capacitor } from '@capacitor/core';
import { sendPasswordReset } from '@/services/authService';
import {
  disableDevicePushNotifications,
  enableDevicePushNotifications,
  getPushDiagnostics,
} from '@/services/pushService';
import { updateUserProfileData } from '@/services/userService';
import type { PushDiagnosticState, UserPreferences } from '@/types';
import {
  createTrenditBackup,
  initializeTrenditStorage,
  isTrenditNativeStorageAvailable,
  updateTrenditBackupSettings,
  authorizeTrenditDrive,
  checkTrenditDriveConnection,
  uploadTrenditBackupToDrive,
  listTrenditDriveBackups,
  downloadTrenditDriveBackup,
  restoreTrenditDriveBackup,
  deleteTrenditDriveBackup,
  disconnectTrenditBackupAccount,
  listTrenditBackups,
  updateTrenditDriveAutoBackupSettings,
  getTrenditDriveAutoBackupStatus,
  type TrenditBackupStatus,
  type TrenditDriveAutoBackupStatus,
} from '@/services/trenditStorageService';

export const SettingsPage: React.FC = () => {
  const { firebaseUser, userProfile, signOut } = useAuth();
  const navigate = useNavigate();
  const { theme, setTheme } = useTheme();
  const { showToast } = useToast();

  const [editOpen, setEditOpen] = useState(false);
  const [qrScannerOpen, setQrScannerOpen] = useState(false);
  const [resetBusy, setResetBusy] = useState(false);
  const [pushBusy, setPushBusy] = useState(false);
  const [mediaBusy, setMediaBusy] = useState(false);
  const [mediaVerified, setMediaVerified] = useState<boolean | null>(null);
  const [pushDiag, setPushDiag] = useState<PushDiagnosticState | null>(null);
  const [savingPrefKey, setSavingPrefKey] = useState<string | null>(null);
  const [backupStatus, setBackupStatus] = useState<TrenditBackupStatus | null>(null);
  const [backupBusy, setBackupBusy] = useState(false);
  const [nativeStorageAvailable, setNativeStorageAvailable] = useState(false);

  const [driveBusy, setDriveBusy] = useState(false);
  const [driveConnected, setDriveConnected] = useState(false);
  const [driveBackups, setDriveBackups] = useState<any[]>([]);
  const [drivePassword, setDrivePassword] = useState('');
  const [restorePassword, setRestorePassword] = useState('');
  const [driveAutoStatus, setDriveAutoStatus] = useState<TrenditDriveAutoBackupStatus | null>(null);
  const [driveAutoEnabled, setDriveAutoEnabled] = useState(false);
  const [driveAutoFrequency, setDriveAutoFrequency] = useState(1);
  const [driveAutoPassword, setDriveAutoPassword] = useState('');

  const prefs: Required<UserPreferences> = {
    notifyLikes: userProfile?.preferences?.notifyLikes ?? true,
    notifyReplies: userProfile?.preferences?.notifyReplies ?? true,
    notifyFollows: userProfile?.preferences?.notifyFollows ?? true,
    notifyMessages: userProfile?.preferences?.notifyMessages ?? true,
    privateProfile: userProfile?.preferences?.privateProfile ?? false,
  };

  const refreshDiagnostics = useCallback(async () => {
    const diag = await getPushDiagnostics(userProfile);
    setPushDiag(diag);
  }, [userProfile]);

  useEffect(() => {
    refreshDiagnostics();
  }, [refreshDiagnostics]);

  useEffect(() => {
    let active = true;

    isTrenditNativeStorageAvailable()
      .then((available) => {
        if (active) setNativeStorageAvailable(available);
      })
      .catch(() => {
        if (active) setNativeStorageAvailable(false);
      });

    return () => {
      active = false;
    };
  }, []);

  useEffect(() => {
    if (!nativeStorageAvailable) return;

    initializeTrenditStorage()
      .then(setBackupStatus)
      .catch((error) => {
        console.warn('Trendit storage initialisation failed:', error);
        showToast('Could not initialise encrypted local storage.', 'error');
      });
  }, [nativeStorageAvailable, showToast]);

  // Recover the Google Drive connection when Settings opens.
  // This checks the previously linked account without automatically
  // launching an interactive Google authorization screen.
  useEffect(() => {
    if (!nativeStorageAvailable) return;

    let active = true;

    const recoverDriveConnection = async () => {
      try {
        const status = await checkTrenditDriveConnection();

        if (!active) return;

        setDriveConnected(Boolean(status.connected));
        const autoStatus = await getTrenditDriveAutoBackupStatus();
        if (active && autoStatus) {
          setDriveAutoStatus(autoStatus);
          setDriveAutoEnabled(Boolean(autoStatus.automaticEnabled));
          setDriveAutoFrequency(autoStatus.frequencyDays || 1);
        }

        if (status.connected) {
          try {
            const result = await listTrenditDriveBackups();

            if (active) {
              setDriveBackups(
                Array.isArray(result.backups) ? result.backups : []
              );
            }
          } catch (error) {
            console.warn('Could not load Google Drive backups:', error);
          }
        } else {
          setDriveBackups([]);
        }
      } catch (error) {
        console.warn('Google Drive connection recovery failed:', error);

        if (active) {
          setDriveConnected(false);
          setDriveBackups([]);
        }
      }
    };

    recoverDriveConnection();

    return () => {
      active = false;
    };
  }, [nativeStorageAvailable]);

  const handleBackupSettingChange = async (
    enabled: boolean,
    intervalDays: number
  ) => {
    if (backupBusy) return;

    setBackupBusy(true);

    try {
      const status = await updateTrenditBackupSettings(
        enabled,
        intervalDays
      );

      setBackupStatus(status);

      showToast(
        enabled
          ? `Automatic encrypted backups set to every ${
              intervalDays === 1 ? '24 hours' : `${intervalDays} days`
            }.`
          : 'Automatic backups paused. Existing backups are kept.',
        'success'
      );
    } catch (error: any) {
      showToast(
        error?.message || 'Could not update backup settings.',
        'error'
      );
    } finally {
      setBackupBusy(false);
    }
  };

  const handleCreateBackup = async () => {
    if (backupBusy) return;

    setBackupBusy(true);

    try {
      const status = await createTrenditBackup();
      setBackupStatus(status);
      showToast('Encrypted Trendit backup created successfully.', 'success');
    } catch (error: any) {
      showToast(
        error?.message || 'Could not create encrypted backup.',
        'error'
      );
    } finally {
      setBackupBusy(false);
    }
  };

  const refreshDriveBackups = async () => {
    const result = await listTrenditDriveBackups();

    setDriveBackups(
      Array.isArray(result.backups) ? result.backups : []
    );
  };

  const handleConnectDrive = async () => {
    if (driveBusy) return;

    setDriveBusy(true);

    try {
      await authorizeTrenditDrive();
      setDriveConnected(true);

      const autoStatus = await getTrenditDriveAutoBackupStatus();
      if (autoStatus) {
        setDriveAutoStatus(autoStatus);
        setDriveAutoEnabled(Boolean(autoStatus.automaticEnabled));
        setDriveAutoFrequency(autoStatus.frequencyDays || 1);
      }
      await refreshDriveBackups();

      showToast('Google Drive connected for Trendit backups.', 'success');
    } catch (error: any) {
      showToast(
        error?.message || 'Could not connect Google Drive.',
        'error'
      );
    } finally {
      setDriveBusy(false);
    }
  };

  const handleDisconnectDrive = async () => {
    if (driveBusy) return;

    setDriveBusy(true);

    try {
      await disconnectTrenditBackupAccount();

      setDriveConnected(false);
      setDriveBackups([]);
      setDriveAutoEnabled(false);
      setDriveAutoPassword('');

      showToast('Google Drive disconnected from this app session.', 'info');
    } catch (error: any) {
      showToast(
        error?.message || 'Could not disconnect Google Drive.',
        'error'
      );
    } finally {
      setDriveBusy(false);
    }
  };

  const handleDriveAutoBackupSave = async () => {
    if (driveBusy) return;
    if (driveAutoEnabled && driveAutoPassword.length < 10) {
      showToast('Set a Drive backup password with at least 10 characters.', 'error');
      return;
    }
    if (driveAutoEnabled && !driveConnected) {
      showToast('Connect Google Drive before enabling automatic cloud backups.', 'error');
      return;
    }

    setDriveBusy(true);
    try {
      const status = await updateTrenditDriveAutoBackupSettings(
        driveAutoEnabled,
        driveAutoFrequency,
        driveAutoEnabled ? driveAutoPassword : undefined
      );
      setDriveAutoStatus(status);
      setDriveAutoEnabled(status.automaticEnabled);
      setDriveAutoPassword('');
      showToast(
        status.automaticEnabled
          ? `Automatic Google Drive backups enabled every ${status.frequencyDays === 1 ? '24 hours' : `${status.frequencyDays} days`}.`
          : 'Automatic Google Drive backups paused.',
        'success'
      );
    } catch (error: any) {
      showToast(error?.message || 'Could not save automatic Drive backup settings.', 'error');
    } finally {
      setDriveBusy(false);
    }
  };

  const handleUploadPortableBackup = async () => {
    if (driveBusy) return;

    if (drivePassword.length < 10) {
      showToast(
        'Choose a backup password with at least 10 characters.',
        'error'
      );
      return;
    }

    setDriveBusy(true);

    try {
      await createTrenditBackup(drivePassword);

      const local = await listTrenditBackups();
      const portable = (local.backups || []) as any[];

      const latest = portable
        .filter((item) => String(item.fileName || '').endsWith('.trnd'))
        .sort(
          (a, b) =>
            Number(b.createdTime || 0) - Number(a.createdTime || 0)
        )[0];

      if (!latest?.fileName) {
        throw new Error('The portable backup file was not found.');
      }

      await uploadTrenditBackupToDrive(latest.fileName);
      await refreshDriveBackups();

      showToast(
        'Encrypted portable backup uploaded to Google Drive.',
        'success'
      );

      setDrivePassword('');
    } catch (error: any) {
      showToast(
        error?.message || 'Could not upload the backup to Google Drive.',
        'error'
      );
    } finally {
      setDriveBusy(false);
    }
  };

  const handleDownloadDriveBackup = async (backup: any) => {
    if (driveBusy) return;

    setDriveBusy(true);

    try {
      await downloadTrenditDriveBackup(backup.id, backup.name);

      showToast(
        'Backup downloaded into Trendit secure storage.',
        'success'
      );
    } catch (error: any) {
      showToast(
        error?.message || 'Could not download this backup.',
        'error'
      );
    } finally {
      setDriveBusy(false);
    }
  };

  const handleRestoreDriveBackup = async (backup: any) => {
    if (driveBusy) return;

    if (restorePassword.length < 10) {
      showToast(
        'Enter the password used when this backup was created.',
        'error'
      );
      return;
    }

    if (
      !window.confirm(
        'Restore this backup? Current local archive data may be replaced.'
      )
    ) {
      return;
    }

    setDriveBusy(true);

    try {
      await restoreTrenditDriveBackup(
        backup.id,
        backup.name,
        restorePassword
      );

      showToast('Google Drive backup restored successfully.', 'success');
      setRestorePassword('');
    } catch (error: any) {
      showToast(
        error?.message || 'Could not restore this backup.',
        'error'
      );
    } finally {
      setDriveBusy(false);
    }
  };
  const handleDeleteDriveBackup = async (backup: any) => {
    if (driveBusy) return;

    if (!window.confirm(`Delete ${backup.name} from Google Drive?`)) {
      return;
    }

    setDriveBusy(true);

    try {
      await deleteTrenditDriveBackup(backup.id);
      await refreshDriveBackups();

      showToast('Drive backup deleted.', 'success');
    } catch (error: any) {
      showToast(
        error?.message || 'Could not delete this Drive backup.',
        'error'
      );
    } finally {
      setDriveBusy(false);
    }
  };

  const handleTogglePreference = async (
    key: keyof UserPreferences
  ) => {
    if (!userProfile || savingPrefKey) return;

    setSavingPrefKey(key);

    const nextPrefs: UserPreferences = {
      ...prefs,
      [key]: !prefs[key],
    };

    try {
      await updateUserProfileData(userProfile.uid, {
        preferences: nextPrefs,
      });
    } catch {
      showToast('Could not save preference.', 'error');
    } finally {
      setSavingPrefKey(null);
    }
  };

  const handleSendPasswordReset = async () => {
    const email = firebaseUser?.email || userProfile?.email;

    if (!email) {
      showToast(
        'No email address is linked to this sign-in method.',
        'info'
      );
      return;
    }

    setResetBusy(true);

    try {
      await sendPasswordReset(email);
      showToast(`Password reset link sent to ${email}.`, 'success');
    } catch (err: any) {
      showToast(
        err?.message || 'Failed to send password reset email.',
        'error'
      );
    } finally {
      setResetBusy(false);
    }
  };

  const handleEnablePush = async () => {
    if (!userProfile || pushBusy) return;

    setPushBusy(true);

    try {
      const res = await enableDevicePushNotifications(userProfile.uid);

      showToast(res.message, res.success ? 'success' : 'info');
      await refreshDiagnostics();
    } finally {
      setPushBusy(false);
    }
  };

  const handleDisablePush = async () => {
    if (!userProfile || pushBusy) return;

    setPushBusy(true);

    try {
      await disableDevicePushNotifications(userProfile.uid);

      showToast(
        'Device push token removed from your profile.',
        'info'
      );

      await refreshDiagnostics();
    } catch {
      showToast('Could not remove device push token.', 'error');
    } finally {
      setPushBusy(false);
    }
  };

  const handleVerifyMediaDevices = async () => {
    if (!navigator.mediaDevices?.getUserMedia) {
      showToast(
        'Camera and microphone APIs are not available in this browser.',
        'error'
      );

      setMediaVerified(false);
      return;
    }

    setMediaBusy(true);

    try {
      const stream = await navigator.mediaDevices.getUserMedia({
        audio: true,
        video: true,
      });

      stream.getTracks().forEach((track) => track.stop());

      setMediaVerified(true);

      showToast(
        'Camera and microphone permissions are ready for Agora calling!',
        'success'
      );
    } catch {
      try {
        const audioOnly = await navigator.mediaDevices.getUserMedia({
          audio: true,
        });

        audioOnly.getTracks().forEach((track) => track.stop());

        setMediaVerified(true);

        showToast(
          'Microphone ready! Grant camera access when starting a video call.',
          'info'
        );
      } catch {
        setMediaVerified(false);

        showToast(
          'Please allow microphone and camera permissions in your browser/device settings.',
          'error'
        );
      }
    } finally {
      setMediaBusy(false);
    }
  };

  const handleSignOut = async () => {
    await signOut();
    showToast('Signed out of Trendit.', 'info');
  };

  return (
    <div className="space-y-4 pb-8">
      {Capacitor.isNativePlatform() && <div className="mb-5 rounded-2xl border border-violet-200 dark:border-violet-500/20 bg-violet-50 dark:bg-violet-500/5 p-4"><div className="flex items-center justify-between gap-3"><div><h3 className="font-semibold text-slate-900 dark:text-white">Link a browser with QR</h3><p className="text-xs text-slate-500 dark:text-slate-400 mt-1">Scan a login code on your computer and approve it securely.</p></div><button type="button" onClick={() => setQrScannerOpen(true)} className="shrink-0 px-4 py-2.5 rounded-xl bg-violet-600 text-white text-sm font-semibold">Scan QR</button></div></div>}
      {/* Page Header */}
      <div className="rounded-3xl bg-white dark:bg-[#11141D] border border-slate-200/85 dark:border-slate-800/85 p-5 shadow-xs">
        <h1 className="font-display text-2xl font-bold tracking-tight text-slate-900 dark:text-white">
          Settings
        </h1>

        <p className="text-xs text-slate-500 dark:text-slate-400 mt-0.5">
          Manage your Trendit account, appearance, notifications, and calling permissions
        </p>
      </div>

      {/* Account Card */}
      {userProfile && (
        <section className="rounded-3xl bg-white dark:bg-[#11141D] border border-slate-200/85 dark:border-slate-800/85 p-5 shadow-xs space-y-4">
          <div className="flex items-center justify-between gap-3 flex-wrap">
            <div className="flex items-center gap-3.5 min-w-0">
              <UserAvatar user={userProfile} size="lg" />

              <div className="min-w-0">
                <div className="text-base font-bold text-slate-900 dark:text-white truncate">
                  {userProfile.displayName}
                </div>

                <div className="text-xs text-slate-500 dark:text-slate-400 truncate">
                  @{userProfile.handle}
                  {firebaseUser?.email ? ` · ${firebaseUser.email}` : ''}
                </div>
              </div>
            </div>

            <button
              type="button"
              onClick={() => setEditOpen(true)}
              className="min-h-[42px] px-4 py-2 rounded-2xl border border-slate-200 dark:border-slate-800 bg-slate-50 dark:bg-[#171C29] hover:border-violet-500 text-sm font-semibold text-slate-900 dark:text-slate-100 inline-flex items-center gap-2 transition-colors whitespace-nowrap shrink-0"
            >
              <Pencil className="w-4 h-4 text-violet-500" />
              <span>Edit Profile</span>
            </button>
          </div>

          {firebaseUser?.email && (
            <div className="pt-3 border-t border-slate-100 dark:border-slate-800/80 flex items-center justify-between gap-3 flex-wrap">
              <div>
                <div className="text-sm font-semibold text-slate-900 dark:text-slate-100">
                  Password & Security
                </div>

                <div className="text-xs text-slate-500 dark:text-slate-400">
                  Send a password reset email to {firebaseUser.email}
                </div>
              </div>

              <button
                type="button"
                disabled={resetBusy}
                onClick={handleSendPasswordReset}
                className="min-h-[40px] px-3.5 py-2 rounded-xl border border-slate-200 dark:border-slate-800 hover:bg-slate-100 dark:hover:bg-slate-800 text-xs font-semibold text-slate-800 dark:text-slate-200 inline-flex items-center gap-1.5 transition-colors whitespace-nowrap shrink-0"
              >
                {resetBusy ? (
                  <Loader2 className="w-3.5 h-3.5 animate-spin" />
                ) : (
                  <KeyRound className="w-3.5 h-3.5 text-violet-500" />
                )}

                <span>Reset Password</span>
              </button>
            </div>
          )}
        </section>
      )}

      {/* Appearance */}
      <section className="rounded-3xl bg-white dark:bg-[#11141D] border border-slate-200/85 dark:border-slate-800/85 p-5 shadow-xs">
        <h2 className="text-base font-bold text-slate-900 dark:text-white mb-1">Appearance</h2>
        <p className="text-xs text-slate-500 dark:text-slate-400 mb-4">
          System is the default. Trendit follows your device appearance unless you choose a mode here.
        </p>
        <div className="grid grid-cols-3 gap-2">
          {([
            { value: 'system' as const, label: 'System', detail: 'Use device setting', Icon: Monitor },
            { value: 'light' as const, label: 'Light', detail: 'Always light', Icon: Sun },
            { value: 'dark' as const, label: 'Dark', detail: 'Always dark', Icon: Moon },
          ]).map(({ value, label, detail, Icon }) => (
            <button
              key={value}
              type="button"
              aria-pressed={theme === value}
              onClick={() => setTheme(value)}
              className={"min-h-[82px] px-2 py-3 rounded-2xl border text-center flex flex-col items-center justify-center gap-1.5 transition-all " + (theme === value
                ? "border-violet-600 bg-violet-600/8 text-violet-700 dark:text-violet-300"
                : "border-slate-200 dark:border-slate-800 hover:border-slate-300 dark:hover:border-slate-700 text-slate-700 dark:text-slate-300")}
            >
              <Icon className="w-5 h-5" />
              <span className="text-sm font-bold">{label}</span>
              <span className="text-[10px] opacity-70">{detail}</span>
            </button>
          ))}
        </div>
      </section>

      {/* Encrypted Local Storage & Backups */}
      {nativeStorageAvailable && (
        <section className="rounded-3xl bg-white dark:bg-[#11141D] border border-slate-200/85 dark:border-slate-800/85 p-5 shadow-xs space-y-4">
          <div>
            <h2 className="text-base font-bold text-slate-900 dark:text-white flex items-center gap-2">
              <ShieldCheck className="w-4 h-4 text-emerald-500" />
              <span>Encrypted Storage & Backups</span>
            </h2>

            <p className="text-xs text-slate-500 dark:text-slate-400 mt-1">
              Keep a protected local archive of your Trendit conversations.
            </p>
          </div>

          <div className="rounded-2xl bg-slate-50 dark:bg-[#0C0F17] border border-slate-200/80 dark:border-slate-800 p-3.5 space-y-1">
            <div className="flex items-center gap-2 text-sm font-semibold text-slate-900 dark:text-slate-100">
              <FolderOpen className="w-4 h-4 text-violet-500" />
              Trendit storage folder
            </div>

            <p className="text-[11px] text-slate-500 dark:text-slate-400 break-all">
              {backupStatus?.storagePath || 'Initialising secure storage…'}
            </p>
          </div>

          <div className="flex items-center justify-between gap-4">
            <div>
              <div className="text-sm font-semibold text-slate-900 dark:text-slate-100">
                Automatic encrypted backups
              </div>

              <div className="text-xs text-slate-500 dark:text-slate-400">
                Backups run in the background when Android allows.
              </div>
            </div>

            <button
              type="button"
              role="switch"
              aria-checked={backupStatus?.enabled ?? true}
              disabled={backupBusy || !backupStatus}
              onClick={() =>
                handleBackupSettingChange(
                  !(backupStatus?.enabled ?? true),
                  backupStatus?.intervalDays ?? 1
                )
              }
              className={`relative w-12 h-7 rounded-full transition-colors shrink-0 ${
                backupStatus?.enabled
                  ? 'bg-violet-600'
                  : 'bg-slate-300 dark:bg-slate-700'
              }`}
            >
              <span
                className={`absolute top-1 left-1 w-5 h-5 rounded-full bg-white shadow transition-transform ${
                  backupStatus?.enabled
                    ? 'translate-x-5'
                    : 'translate-x-0'
                }`}
              />
            </button>
          </div>

          <div>
            <label
              htmlFor="trendit-backup-frequency"
              className="block text-sm font-semibold text-slate-900 dark:text-slate-100 mb-2"
            >
              Backup frequency
            </label>

            <select
              id="trendit-backup-frequency"
              value={String(backupStatus?.intervalDays ?? 1)}
              disabled={backupBusy || !backupStatus?.enabled}
              onChange={(event) =>
                handleBackupSettingChange(
                  true,
                  Number(event.target.value)
                )
              }
              className="w-full min-h-[44px] rounded-xl border border-slate-200 dark:border-slate-800 bg-slate-50 dark:bg-[#171C29] px-3 text-sm text-slate-900 dark:text-slate-100"
            >
              <option value="1">Every 24 hours</option>
              <option value="7">Every 7 days</option>
              <option value="30">Every 30 days</option>
              <option value="90">Every 90 days</option>
            </select>
          </div>
          <div className="rounded-2xl border border-slate-200 dark:border-slate-800 p-3 space-y-1">
            <div className="text-xs text-slate-500 dark:text-slate-400">
              Last successful backup
            </div>

            <div className="text-sm font-semibold text-slate-900 dark:text-slate-100">
              {backupStatus?.lastBackupAt
                ? new Date(backupStatus.lastBackupAt).toLocaleString()
                : 'No backup created yet'}
            </div>

            {backupStatus?.lastBackupFile && (
              <div className="text-[11px] text-slate-500 dark:text-slate-400 break-all">
                {backupStatus.lastBackupFile}
              </div>
            )}
          </div>

          <button
            type="button"
            disabled={backupBusy || !backupStatus}
            onClick={handleCreateBackup}
            className="w-full min-h-[44px] px-4 py-2.5 rounded-xl bg-violet-600 hover:bg-violet-700 disabled:opacity-50 text-sm font-semibold text-white flex items-center justify-center gap-2 transition-colors"
          >
            {backupBusy ? (
              <RefreshCw className="w-4 h-4 animate-spin" />
            ) : (
              <HardDriveDownload className="w-4 h-4" />
            )}

            <span>
              {backupBusy ? 'Working…' : 'Back Up Now'}
            </span>
          </button>

          <p className="text-[11px] leading-relaxed text-slate-500 dark:text-slate-400">
            Local message snapshots and backup archives are encrypted with
            AES-256-GCM. The key is protected by Android Keystore on this
            device. These first-version backups are device-bound; uninstalling
            Trendit or changing phones can make them unrecoverable until
            recovery-key support is added. This local encryption does not yet
            provide end-to-end encryption for messages stored in Firebase.
          </p>
        </section>
      )}

      {/* Google Drive Backups */}
      {nativeStorageAvailable && (
        <section className="rounded-3xl bg-white dark:bg-[#11141D] border border-slate-200/85 dark:border-slate-800/85 p-5 shadow-xs space-y-4">
          <div>
            <h2 className="text-base font-bold text-slate-900 dark:text-white flex items-center gap-2">
              <Cloud className="w-4 h-4 text-violet-500" />
              Google Drive Backup
            </h2>

            <p className="text-xs text-slate-500 dark:text-slate-400 mt-1">
              Store password-protected Trendit backup archives in your private
              Google Drive app storage.
            </p>
          </div>

          <div className="rounded-2xl border border-slate-200 dark:border-slate-800 p-3 flex items-center justify-between gap-3">
            <div className="min-w-0">
              <div className="text-sm font-semibold text-slate-900 dark:text-white">
                Google Drive connection
              </div>

              <div className="text-xs text-slate-500 dark:text-slate-400">
                {driveConnected
                  ? 'Connected to Google Drive'
                  : 'Not connected — connect to access your cloud backups'}
              </div>
            </div>

            <button
              type="button"
              disabled={driveBusy}
              onClick={
                driveConnected
                  ? handleDisconnectDrive
                  : handleConnectDrive
              }
              className="min-h-[40px] px-3 py-2 rounded-xl bg-violet-600 hover:bg-violet-700 disabled:opacity-50 text-xs font-semibold text-white flex items-center gap-2 shrink-0"
            >
              {driveBusy ? (
                <Loader2 className="w-4 h-4 animate-spin" />
              ) : driveConnected ? (
                <Unlink className="w-4 h-4" />
              ) : (
                <Link2 className="w-4 h-4" />
              )}

              {driveConnected ? 'Disconnect' : 'Connect Drive'}
            </button>
          </div>

          {driveConnected && (
            <>
              <div className="rounded-2xl border border-violet-500/20 bg-violet-500/5 p-3 space-y-3">
                <div>
                  <div className="text-sm font-semibold text-slate-900 dark:text-white">
                    Automatic Google Drive backups
                  </div>
                  <p className="text-[11px] text-slate-500 dark:text-slate-400 mt-1">
                    Upload an encrypted portable archive on a schedule, independently of local backups.
                  </p>
                </div>

                <label className="flex items-center gap-2 text-sm text-slate-800 dark:text-slate-200">
                  <input
                    type="checkbox"
                    checked={driveAutoEnabled}
                    onChange={(event) => setDriveAutoEnabled(event.target.checked)}
                    className="accent-violet-600"
                  />
                  Enable automatic Drive backups
                </label>

                <div className="space-y-1">
                  <label htmlFor="trendit-drive-auto-frequency" className="text-xs font-semibold text-slate-700 dark:text-slate-300">
                    Backup interval
                  </label>
                  <select
                    id="trendit-drive-auto-frequency"
                    value={driveAutoFrequency}
                    onChange={(event) => setDriveAutoFrequency(Number(event.target.value))}
                    className="w-full min-h-[42px] rounded-xl border border-slate-200 dark:border-slate-800 bg-slate-50 dark:bg-[#171C29] px-3 text-sm text-slate-900 dark:text-slate-100"
                  >
                    <option value={1}>Every 24 hours</option>
                    <option value={7}>Every 7 days</option>
                    <option value={30}>Every 30 days</option>
                    <option value={90}>Every 90 days</option>
                  </select>
                </div>

                {driveAutoEnabled && (
                  <div className="space-y-1">
                    <label htmlFor="trendit-drive-auto-password" className="text-xs font-semibold text-slate-700 dark:text-slate-300">
                      Automatic backup password
                    </label>
                    <input
                      id="trendit-drive-auto-password"
                      type="password"
                      autoComplete="new-password"
                      value={driveAutoPassword}
                      onChange={(event) => setDriveAutoPassword(event.target.value)}
                      placeholder="At least 10 characters"
                      className="w-full min-h-[42px] rounded-xl border border-slate-200 dark:border-slate-800 bg-slate-50 dark:bg-[#171C29] px-3 text-sm text-slate-900 dark:text-slate-100"
                    />
                    <p className="text-[11px] text-slate-500 dark:text-slate-400">
                      Trendit encrypts this password with Android Keystore on this device. Keep a separate copy: you will need it to restore on another phone.
                    </p>
                  </div>
                )}

                <div className="text-[11px] text-slate-600 dark:text-slate-400 space-y-1">
                  <div>
                    {driveAutoStatus?.lastBackupTime
                      ? `Last successful cloud backup: ${new Date(driveAutoStatus.lastBackupTime).toLocaleString()}`
                      : 'No automatic Google Drive backup has completed yet.'}
                  </div>
                  {driveAutoStatus?.requiresAuthorization && (
                    <div className="text-amber-600 dark:text-amber-400">
                      Google Drive needs reauthorization. Reconnect Drive to resume.
                    </div>
                  )}
                  {driveAutoStatus?.lastError && (
                    <div className="text-rose-600 dark:text-rose-400">
                      {driveAutoStatus.lastError}
                    </div>
                  )}
                </div>

                <button
                  type="button"
                  disabled={driveBusy || (driveAutoEnabled && driveAutoPassword.length < 10)}
                  onClick={handleDriveAutoBackupSave}
                  className="w-full min-h-[42px] rounded-xl bg-violet-600 hover:bg-violet-700 disabled:opacity-50 text-sm font-semibold text-white"
                >
                  {driveBusy ? 'Saving…' : 'Save automatic backup settings'}
                </button>
              </div>

              <div className="space-y-2">
                <label
                  htmlFor="trendit-drive-password"
                  className="block text-sm font-semibold text-slate-900 dark:text-slate-100"
                >
                  Portable backup password
                </label>

                <input
                  id="trendit-drive-password"
                  type="password"
                  autoComplete="new-password"
                  value={drivePassword}
                  onChange={(event) =>
                    setDrivePassword(event.target.value)
                  }
                  placeholder="Create a strong backup password"
                  className="w-full min-h-[44px] rounded-xl border border-slate-200 dark:border-slate-800 bg-slate-50 dark:bg-[#171C29] px-3 text-sm text-slate-900 dark:text-slate-100"
                />

                <p className="text-[11px] text-slate-500 dark:text-slate-400">
                  Use at least 10 characters. Keep this password safe; it is
                  needed to restore the portable backup.
                </p>
              </div>

              <button
                type="button"
                disabled={driveBusy || drivePassword.length < 10}
                onClick={handleUploadPortableBackup}
                className="w-full min-h-[44px] px-4 py-2.5 rounded-xl bg-violet-600 hover:bg-violet-700 disabled:opacity-50 text-sm font-semibold text-white flex items-center justify-center gap-2"
              >
                {driveBusy ? (
                  <Loader2 className="w-4 h-4 animate-spin" />
                ) : (
                  <CloudUpload className="w-4 h-4" />
                )}

                Create & Upload Portable Backup
              </button>

              <div className="flex items-center justify-between gap-2">
                <h3 className="text-sm font-bold text-slate-900 dark:text-white">
                  Your Drive backups
                </h3>

                <button
                  type="button"
                  disabled={driveBusy}
                  onClick={() =>
                    refreshDriveBackups().catch((error) =>
                      showToast(
                        error?.message || 'Could not load Drive backups.',
                        'error'
                      )
                    )
                  }
                  className="text-xs font-semibold text-violet-600 dark:text-violet-400 flex items-center gap-1.5"
                >
                  <RefreshCw className="w-3.5 h-3.5" />
                  Refresh
                </button>
              </div>

              {driveBackups.length === 0 ? (
                <p className="text-xs text-slate-500 dark:text-slate-400 rounded-xl bg-slate-50 dark:bg-[#0C0F17] p-3">
                  No Drive backups found. Create your first portable backup above.
                </p>
              ) : (
                <div className="space-y-2">
                  {driveBackups.map((backup) => (
                    <div
                      key={backup.id}
                      className="rounded-xl border border-slate-200 dark:border-slate-800 p-3 space-y-3"
                    >
                      <div className="min-w-0">
                        <div className="text-sm font-semibold text-slate-900 dark:text-white break-all">
                          {backup.name}
                        </div>

                        <div className="text-[11px] text-slate-500 dark:text-slate-400">
                          {backup.modifiedTime
                            ? new Date(
                                backup.modifiedTime
                              ).toLocaleString()
                            : 'Date unavailable'}
                        </div>
                      </div>

                      <div className="grid grid-cols-2 gap-2">
                        <button
                          type="button"
                          disabled={driveBusy}
                          onClick={() =>
                            handleDownloadDriveBackup(backup)
                          }
                          className="min-h-[40px] rounded-lg border border-slate-200 dark:border-slate-700 text-xs font-semibold text-slate-700 dark:text-slate-200 flex items-center justify-center gap-1.5"
                        >
                          <CloudDownload className="w-3.5 h-3.5" />
                          Download
                        </button>

                        <button
                          type="button"
                          disabled={driveBusy}
                          onClick={() =>
                            handleDeleteDriveBackup(backup)
                          }
                          className="min-h-[40px] rounded-lg border border-rose-500/30 text-xs font-semibold text-rose-600 dark:text-rose-400 flex items-center justify-center gap-1.5"
                        >
                          <Trash2 className="w-3.5 h-3.5" />
                          Delete
                        </button>
                      </div>
                    </div>
                  ))}
                </div>
              )}

              {driveBackups.length > 0 && (
                <div className="space-y-2 border-t border-slate-100 dark:border-slate-800 pt-3">
                  <label
                    htmlFor="trendit-drive-restore-password"
                    className="block text-sm font-semibold text-slate-900 dark:text-slate-100"
                  >
                    Restore password
                  </label>

                  <input
                    id="trendit-drive-restore-password"
                    type="password"
                    autoComplete="current-password"
                    value={restorePassword}
                    onChange={(event) =>
                      setRestorePassword(event.target.value)
                    }
                    placeholder="Password used when backup was created"
                    className="w-full min-h-[44px] rounded-xl border border-slate-200 dark:border-slate-800 bg-slate-50 dark:bg-[#171C29] px-3 text-sm text-slate-900 dark:text-slate-100"
                  />

                  {driveBackups.map((backup) => (
                    <button
                      key={`restore-${backup.id}`}
                      type="button"
                      disabled={
                        driveBusy || restorePassword.length < 10
                      }
                      onClick={() =>
                        handleRestoreDriveBackup(backup)
                      }
                      className="w-full min-h-[42px] rounded-xl border border-violet-500/30 text-xs font-semibold text-violet-700 dark:text-violet-300 flex items-center justify-center gap-2 disabled:opacity-40"
                    >
                      <RefreshCw className="w-3.5 h-3.5" />
                      Restore {backup.name}
                    </button>
                  ))}
                </div>
              )}
            </>
          )}

          <p className="text-[11px] leading-relaxed text-slate-500 dark:text-slate-400">
            Drive backups are separate portable archives. Your password is
            required for restoration. Keep a copy of it somewhere safe.
            Backups currently contain only data included in the local backup
            source; they are not yet a complete export of every Trendit post,
            profile, or media file.
          </p>
        </section>
      )}

      {/* Notifications & Audited Push Delivery */}
      <section className="rounded-3xl bg-white dark:bg-[#11141D] border border-slate-200/85 dark:border-slate-800/85 p-5 shadow-xs space-y-4">
        <div className="flex items-start justify-between gap-3 flex-wrap">
          <div>
            <h2 className="text-base font-bold text-slate-900 dark:text-white flex items-center gap-2">
              <Bell className="w-4 h-4 text-violet-500" />
              <span>Notifications & Push Delivery</span>
            </h2>

            <p className="text-xs text-slate-500 dark:text-slate-400 mt-0.5">
              {pushDiag?.statusSummary ||
                'In-app notifications sync live via Firestore.'}
            </p>
          </div>

          {pushDiag?.hasStoredToken ? (
            <button
              type="button"
              disabled={pushBusy}
              onClick={handleDisablePush}
              className="min-h-[40px] px-3.5 py-2 rounded-xl border border-slate-200 dark:border-slate-800 text-xs font-semibold text-slate-700 dark:text-slate-300 hover:border-rose-500 hover:text-rose-500 transition-colors whitespace-nowrap shrink-0"
            >
              {pushBusy ? 'Updating...' : 'Disconnect Device Push'}
            </button>
          ) : (
            <button
              type="button"
              disabled={pushBusy}
              onClick={handleEnablePush}
              className="min-h-[40px] px-4 py-2 rounded-xl bg-gradient-to-r from-violet-600 to-fuchsia-600 text-white text-xs font-semibold inline-flex items-center gap-1.5 hover:opacity-95 disabled:opacity-50 whitespace-nowrap shrink-0"
            >
              {pushBusy && (
                <Loader2 className="w-3.5 h-3.5 animate-spin" />
              )}

              <span>Enable Device Push</span>
            </button>
          )}
        </div>

        {pushDiag && pushDiag.missingComponents.length > 0 && (
          <div className="rounded-2xl bg-slate-50 dark:bg-[#0C0F17] border border-slate-200/80 dark:border-slate-800 p-3.5 text-xs text-slate-600 dark:text-slate-300 space-y-1.5">
            <div className="font-semibold text-slate-900 dark:text-slate-100 flex items-center gap-1.5">
              <Info className="w-4 h-4 text-violet-500 shrink-0" />
              <span>Background Push Requirements</span>
            </div>

            <ul className="list-disc list-inside space-y-1 text-slate-500 dark:text-slate-400 leading-relaxed">
              {pushDiag.missingComponents.map((note, idx) => (
                <li key={idx}>{note}</li>
              ))}
            </ul>
          </div>
        )}

        <div className="divide-y divide-slate-100 dark:divide-slate-800/70 pt-1">
          {(
            [
              {
                key: 'notifyLikes',
                title: 'Likes on your posts',
                desc: 'Notify when someone likes a post you shared',
              },
              {
                key: 'notifyReplies',
                title: 'Replies & mentions',
                desc: 'Notify when someone replies to your thread',
              },
              {
                key: 'notifyFollows',
                title: 'New followers',
                desc: 'Notify when someone follows your profile',
              },
              {
                key: 'notifyMessages',
                title: 'Direct messages & calls',
                desc: 'Notify on incoming DMs and Agora voice/video calls',
              },
            ] as const
          ).map((item) => {
            const enabled = Boolean(prefs[item.key]);

            return (
              <div
                key={item.key}
                className="py-3 flex items-center justify-between gap-4"
              >
                <div>
                  <div className="text-sm font-semibold text-slate-900 dark:text-slate-100">
                    {item.title}
                  </div>

                  <div className="text-xs text-slate-500 dark:text-slate-400">
                    {item.desc}
                  </div>
                </div>

                <button
                  type="button"
                  role="switch"
                  aria-checked={enabled}
                  disabled={savingPrefKey === item.key}
                  onClick={() =>
                    handleTogglePreference(item.key)
                  }
                  className={`relative w-12 h-7 rounded-full transition-colors shrink-0 ${
                    enabled
                      ? 'bg-violet-600'
                      : 'bg-slate-300 dark:bg-slate-700'
                  }`}
                >
                  <span
                    className={`absolute top-1 left-1 w-5 h-5 rounded-full bg-white shadow transition-transform ${
                      enabled ? 'translate-x-5' : 'translate-x-0'
                    }`}
                  />
                </button>
              </div>
            );
          })}
        </div>
      </section>

      {/* Audio & Video Calling Readiness */}
      <section className="rounded-3xl bg-white dark:bg-[#11141D] border border-slate-200/85 dark:border-slate-800/85 p-5 shadow-xs flex items-center justify-between gap-4 flex-wrap">
        <div>
          <h2 className="text-base font-bold text-slate-900 dark:text-white flex items-center gap-2">
            <Camera className="w-4 h-4 text-electric-500" />
            <span>Voice & Video Calling</span>
          </h2>

          <p className="text-xs text-slate-500 dark:text-slate-400 mt-0.5">
            Verify camera and microphone access for 1-to-1 Agora calls
          </p>
        </div>

        <button
          type="button"
          disabled={mediaBusy}
          onClick={handleVerifyMediaDevices}
          className="min-h-[42px] px-4 py-2 rounded-2xl border border-slate-200 dark:border-slate-800 bg-slate-50 dark:bg-[#171C29] hover:border-violet-500 text-xs font-semibold text-slate-800 dark:text-slate-200 inline-flex items-center gap-2 transition-colors whitespace-nowrap shrink-0"
        >
          {mediaBusy ? (
            <Loader2 className="w-4 h-4 animate-spin" />
          ) : mediaVerified ? (
            <CheckCircle2 className="w-4 h-4 text-emerald-500" />
          ) : (
            <UserCheck className="w-4 h-4 text-violet-500" />
          )}

          <span>
            {mediaVerified
              ? 'Permissions Ready'
              : 'Check Camera & Mic'}
          </span>
        </button>
      </section>

      {/* App Install, Live Support & Sign Out */}
      <section className="rounded-3xl bg-white dark:bg-[#11141D] border border-slate-200/85 dark:border-slate-800/85 p-5 shadow-xs space-y-3">
        <h2 className="text-base font-bold text-slate-900 dark:text-white mb-2">
          App & Support
        </h2>

        <PWAInstallButton />

        <button
          type="button"
          onClick={() => navigate('/support')}
          className="w-full min-h-[44px] px-4 py-2.5 rounded-xl border border-slate-200 dark:border-slate-800 bg-slate-50 dark:bg-[#141824] hover:bg-slate-100 dark:hover:bg-slate-800/80 text-sm font-semibold text-slate-800 dark:text-slate-100 flex items-center justify-center gap-2 transition-colors"
        >
          <Headphones className="w-4 h-4 text-fuchsia-500" />
          <span>Trendit Help Center &amp; Support</span>
        </button>

        <button
          type="button"
          onClick={handleSignOut}
          className="w-full min-h-[44px] px-4 py-2.5 rounded-xl border border-rose-500/30 bg-rose-500/8 hover:bg-rose-500/15 text-sm font-semibold text-rose-600 dark:text-rose-400 flex items-center justify-center gap-2 transition-colors"
        >
          <LogOut className="w-4 h-4" />
          <span>Sign Out</span>
        </button>
      </section>

      {qrScannerOpen && <QrLoginScanner onClose={() => setQrScannerOpen(false)} onApproved={() => { setQrScannerOpen(false); showToast('Browser sign-in approved.', 'success'); }} />}
      <EditProfileModal
        open={editOpen}
        onClose={() => setEditOpen(false)}
      />
    </div>
  );
};