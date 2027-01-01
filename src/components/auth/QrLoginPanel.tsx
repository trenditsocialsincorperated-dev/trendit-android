import React, { useEffect, useRef, useState } from 'react';
import { QRCodeSVG } from 'qrcode.react';
import { Loader2, RefreshCw, Smartphone, ShieldCheck, X } from 'lucide-react';
import { exchangeQrLoginChallenge, createQrLoginChallenge, getQrLoginStatus } from '@/services/qrLoginService';

interface Props { onClose: () => void; }

export const QrLoginPanel: React.FC<Props> = ({ onClose }) => {
  const [challenge, setChallenge] = useState<Awaited<ReturnType<typeof createQrLoginChallenge>> | null>(null);
  const [error, setError] = useState('');
  const [state, setState] = useState<'loading'|'waiting'|'approved'|'expired'|'done'>('loading');
  const [remaining, setRemaining] = useState(60);
  const starting = useRef(false);

  const start = async () => {
    if (starting.current) return;
    starting.current = true;
    setState('loading');
    setError('');
    setChallenge(null);
    setRemaining(60);
    try {
      const nextChallenge = await createQrLoginChallenge();
      setChallenge(nextChallenge);
      setState('waiting');
    } catch (e: any) {
      setError(e?.message || 'Could not create a QR login request.');
      setState('expired');
    } finally {
      starting.current = false;
    }
  };

  useEffect(() => { void start(); }, []);

  useEffect(() => {
    if (!challenge || state !== 'waiting') return;
    let active = true;
    let polling = false;
    let exchanging = false;
    const poll = async () => {
      if (polling || !active) return;
      polling = true;
      try {
        const result = await getQrLoginStatus(challenge.challengeId, challenge.browserSecret);
        if (!active) return;
        if (result.status === 'approved' && !exchanging) {
          exchanging = true;
          setState('approved');
          try {
            await exchangeQrLoginChallenge(challenge.challengeId, challenge.browserSecret);
            if (active) setState('done');
          } catch (e: any) {
            if (active) {
              setError(e?.message || 'Could not finish sign-in.');
              setState('expired');
            }
          }
        } else if (result.status !== 'pending') {
          setError('This QR request is no longer active.');
          setState('expired');
        }
      } catch (e: any) {
        if (active && /expired/i.test(e?.message || '')) {
          setError(e.message);
          setState('expired');
        }
      } finally {
        polling = false;
      }
    };
    const timer = window.setInterval(() => { void poll(); }, 1800);
    void poll();
    const countdown = window.setInterval(() => {
      const seconds = Math.max(0, Math.ceil((challenge.expiresAt - Date.now()) / 1000));
      setRemaining(seconds);
      if (seconds <= 0) {
        setError('QR code expired. Generate a new one.');
        setState('expired');
      }
    }, 500);
    return () => {
      active = false;
      window.clearInterval(timer);
      window.clearInterval(countdown);
    };
  }, [challenge, state]);

  return <div className="fixed inset-0 z-[100] bg-slate-950/70 backdrop-blur-sm flex items-center justify-center p-4" role="dialog" aria-modal="true" aria-label="Sign in with QR code">
    <div className="relative w-full max-w-md rounded-3xl bg-white dark:bg-[#11141D] border border-slate-200 dark:border-slate-700 p-6 sm:p-8 shadow-2xl text-center">
      <button onClick={onClose} className="absolute right-4 top-4 p-2 rounded-xl text-slate-500 hover:bg-slate-100 dark:hover:bg-slate-800" aria-label="Close QR sign in"><X className="w-5 h-5"/></button>
      <div className="mx-auto mb-3 w-12 h-12 rounded-2xl bg-violet-100 dark:bg-violet-500/15 text-violet-600 flex items-center justify-center"><Smartphone className="w-6 h-6"/></div>
      <h3 className="text-xl font-bold text-slate-900 dark:text-white">Sign in with Trendit</h3>
      <p className="mt-2 text-sm text-slate-500 dark:text-slate-400">Open Trendit on your phone, go to Settings, then scan this code and approve the browser.</p>
      {state === 'loading' ? <div className="h-56 flex flex-col items-center justify-center gap-3"><Loader2 className="w-7 h-7 animate-spin text-violet-500"/><p className="text-xs text-slate-500">Connecting to secure QR sign-in…</p></div> :
       state === 'waiting' ? <div className="mt-5">
         <div className="mx-auto w-fit p-3 bg-white rounded-2xl border border-slate-200"><QRCodeSVG value={challenge?.qrText || ''} size={208} level="M" includeMargin/></div>
         <p className="mt-4 text-sm font-semibold text-slate-800 dark:text-slate-200">Waiting for approval…</p>
         <p className="mt-1 text-xs text-slate-500">{remaining}s remaining · Scanning alone won't sign you in</p>
       </div> :
       state === 'approved' ? <div className="py-12"><Loader2 className="mx-auto w-8 h-8 animate-spin text-violet-500"/><p className="mt-3 text-sm">Completing secure sign-in…</p></div> :
       state === 'done' ? <div className="py-12"><ShieldCheck className="mx-auto w-10 h-10 text-emerald-500"/><p className="mt-3 font-semibold">You're signed in!</p></div> :
       <div className="py-8"><p className="text-sm text-rose-500">{error || 'QR sign-in expired.'}</p><button onClick={() => void start()} disabled={starting.current} className="mt-4 inline-flex items-center gap-2 px-4 py-2.5 rounded-xl bg-violet-600 text-white text-sm font-semibold disabled:opacity-60"><RefreshCw className="w-4 h-4"/> Try again</button></div>}
      {state === 'waiting' && <div className="mt-4 flex items-center justify-center gap-2 text-xs text-slate-400"><ShieldCheck className="w-4 h-4"/> End-to-end approval via your signed-in mobile account</div>}
    </div>
  </div>;
};
