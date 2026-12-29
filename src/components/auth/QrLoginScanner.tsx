import React, { useEffect, useRef, useState } from 'react';
import { BrowserQRCodeReader } from '@zxing/browser';
import { Camera, CheckCircle2, Loader2, ShieldCheck, X } from 'lucide-react';
import { approveQrLoginChallenge } from '@/services/qrLoginService';

interface Props { onClose: () => void; onApproved: () => void; }
export const QrLoginScanner: React.FC<Props> = ({ onClose, onApproved }) => {
  const videoRef = useRef<HTMLVideoElement>(null);
  const controlsRef = useRef<{ stop: () => void } | null>(null);
  const [challengeId, setChallengeId] = useState('');
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState('Point your camera at the QR code on the Trendit website.');

  useEffect(() => {
    if (challengeId) return;
    const reader = new BrowserQRCodeReader();
    let active = true;
    reader.decodeFromVideoDevice(undefined, videoRef.current!, (result, _error, controls) => {
      controlsRef.current = controls;
      if (!active || !result || challengeId) return;
      const value = result.getText();
      try {
        const parsed = new URL(value);
        if (parsed.protocol !== 'trendit:' || parsed.hostname !== 'qr-login') throw new Error('Not a Trendit QR code.');
        const id = parsed.searchParams.get('challenge') || '';
        if (!/^[A-Za-z0-9_-]{20,80}$/.test(id)) throw new Error('Invalid Trendit login code.');
        controls.stop();
        setChallengeId(id);
        setMessage('Review the sign-in request below before approving it.');
      } catch {
        setMessage('That QR code is not a valid Trendit login request.');
      }
    }).catch((error: any) => setMessage(error?.message || 'Camera access is unavailable.'));
    return () => { active = false; controlsRef.current?.stop(); };
  }, [challengeId]);

  const approve = async () => {
    if (!challengeId || busy) return;
    setBusy(true);
    setMessage('Approving browser sign-in…');
    try {
      await approveQrLoginChallenge(challengeId);
      setMessage('Browser approved. You can return to the website.');
      onApproved();
    } catch (error: any) {
      setBusy(false);
      setMessage(error?.message || 'Could not approve this login request.');
    }
  };

  return <div className="fixed inset-0 z-[110] bg-slate-950/90 flex items-center justify-center p-4">
    <div className="w-full max-w-lg rounded-3xl bg-[#11141D] border border-slate-700 p-5 text-white">
      <div className="flex items-center justify-between mb-4"><div className="flex items-center gap-2 font-bold"><Camera className="w-5 h-5 text-violet-400"/> Scan to sign in</div><button onClick={onClose} className="p-2 rounded-xl hover:bg-slate-800" aria-label="Close scanner"><X className="w-5 h-5"/></button></div>
      {!challengeId ? <div className="overflow-hidden rounded-2xl bg-black aspect-square"><video ref={videoRef} className="w-full h-full object-cover" muted playsInline/></div> :
        <div className="rounded-2xl border border-violet-500/30 bg-violet-500/10 p-5 text-center"><ShieldCheck className="mx-auto w-10 h-10 text-violet-300"/><h3 className="mt-3 text-lg font-bold">Approve browser sign-in?</h3><p className="mt-2 text-sm text-slate-300">A browser is requesting access to your Trendit account. Only approve if you just opened the QR sign-in screen yourself.</p><div className="mt-5 flex gap-2"><button disabled={busy} onClick={onClose} className="flex-1 rounded-xl border border-slate-600 px-3 py-3 text-sm font-semibold">Cancel</button><button disabled={busy} onClick={() => void approve()} className="flex-1 rounded-xl bg-violet-600 px-3 py-3 text-sm font-semibold disabled:opacity-50">{busy ? <Loader2 className="mx-auto w-4 h-4 animate-spin"/> : 'Approve sign-in'}</button></div></div>}
      <p className="mt-4 text-sm text-slate-300"><CheckCircle2 className="inline w-4 h-4 mr-2 text-violet-400"/>{message}</p>
      <p className="mt-2 text-xs text-slate-500">Your phone must already be signed in to Trendit. Scanning never signs in automatically.</p>
    </div>
  </div>;
};
