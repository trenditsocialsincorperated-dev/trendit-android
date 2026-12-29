import React, { useEffect, useRef, useState } from 'react';
import { BrowserQRCodeReader } from '@zxing/browser';
import { Camera, CheckCircle2, Loader2, X } from 'lucide-react';
import { approveQrLoginChallenge } from '@/services/qrLoginService';

interface Props { onClose: () => void; onApproved: () => void; }
export const QrLoginScanner: React.FC<Props> = ({ onClose, onApproved }) => {
  const videoRef = useRef<HTMLVideoElement>(null);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState('Point your camera at the QR code on the Trendit website.');
  useEffect(() => {
    const reader = new BrowserQRCodeReader();
    let controls: { stop: () => void } | undefined;
    let active = true;
    reader.decodeFromVideoDevice(undefined, videoRef.current!, (result, _error, ctl) => {
      controls = ctl;
      if (!active || !result || busy) return;
      const value = result.getText();
      let challengeId = '';
      try {
        const parsed = new URL(value);
        if (parsed.protocol !== 'trendit:' || parsed.hostname !== 'qr-login') throw new Error('Not a Trendit QR code.');
        challengeId = parsed.searchParams.get('challenge') || '';
      } catch { setMessage('That QR code is not a valid Trendit login request.'); return; }
      if (!/^[A-Za-z0-9_-]{20,80}$/.test(challengeId)) { setMessage('Invalid Trendit login code.'); return; }
      setBusy(true); setMessage('Confirming this browser sign-in…'); ctl.stop();
      void approveQrLoginChallenge(challengeId).then(() => {
        if (!active) return;
        setMessage('Browser approved. You can return to the website.');
        onApproved();
      }).catch((e: any) => {
        if (!active) return;
        setBusy(false); setMessage(e?.message || 'Could not approve this login request. Scan again.');
      });
    }).catch((e: any) => setMessage(e?.message || 'Camera access is unavailable.'));
    return () => { active = false; controls?.stop(); };
  }, [onApproved]);
  return <div className="fixed inset-0 z-[110] bg-slate-950/90 flex items-center justify-center p-4">
    <div className="w-full max-w-lg rounded-3xl bg-[#11141D] border border-slate-700 p-5 text-white">
      <div className="flex items-center justify-between mb-4"><div className="flex items-center gap-2 font-bold"><Camera className="w-5 h-5 text-violet-400"/> Scan to sign in</div><button onClick={onClose} className="p-2 rounded-xl hover:bg-slate-800" aria-label="Close scanner"><X className="w-5 h-5"/></button></div>
      <div className="overflow-hidden rounded-2xl bg-black aspect-square"><video ref={videoRef} className="w-full h-full object-cover" muted playsInline/></div>
      <p className="mt-4 text-sm text-slate-300">{busy ? <Loader2 className="inline w-4 h-4 mr-2 animate-spin"/> : <CheckCircle2 className="inline w-4 h-4 mr-2 text-violet-400"/>}{message}</p>
      <p className="mt-2 text-xs text-slate-500">Only approve a sign-in you started yourself. Your phone must already be signed in to Trendit.</p>
    </div>
  </div>;
};
