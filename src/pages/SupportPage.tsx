import React, { FormEvent, useCallback, useEffect, useState } from 'react';
import { ArrowLeft, Headphones, MessageCircle, Plus, Send, ShieldCheck, Ticket, X } from 'lucide-react';
import { useNavigate } from 'react-router-dom';
import {
  createSupportTicket,
  getMySupportTickets,
  getSupportMessages,
  sendSupportReply,
  type SupportMessage,
  type SupportPriority,
  type SupportTicket,
} from '@/services/supportService';

const statusLabels: Record<string, string> = {
  open: 'Open',
  in_progress: 'In progress',
  waiting_for_customer: 'Waiting for you',
  escalated: 'Escalated',
  resolved: 'Resolved',
  closed: 'Closed',
};

function formatDate(value: any): string {
  if (!value) return 'Just now';
  let date: Date;
  if (value instanceof Date) date = value;
  else if (typeof value?.toDate === 'function') date = value.toDate();
  else if (typeof value?._seconds === 'number') date = new Date(value._seconds * 1000);
  else if (typeof value === 'number') date = new Date(value);
  else return 'Recently';
  return date.toLocaleString();
}

export const SupportPage: React.FC = () => {
  const navigate = useNavigate();
  const [tickets, setTickets] = useState<SupportTicket[]>([]);
  const [selected, setSelected] = useState<SupportTicket | null>(null);
  const [messages, setMessages] = useState<SupportMessage[]>([]);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [showComposer, setShowComposer] = useState(false);
  const [subject, setSubject] = useState('');
  const [category, setCategory] = useState('account');
  const [priority, setPriority] = useState<SupportPriority>('normal');
  const [newMessage, setNewMessage] = useState('');
  const [reply, setReply] = useState('');

  const refreshTickets = useCallback(async () => {
    const next = await getMySupportTickets();
    setTickets(next);
    setSelected((current) => current ? next.find((ticket) => ticket.id === current.id) || current : null);
    return next;
  }, []);

  const refreshMessages = useCallback(async (ticketId: string) => {
    const next = await getSupportMessages(ticketId);
    setMessages(next);
  }, []);

  useEffect(() => {
    let active = true;
    getMySupportTickets()
      .then((next) => {
        if (!active) return;
        setTickets(next);
        if (next.length) setSelected(next[0]);
      })
      .catch((err) => setError(err.message || 'Could not load your support tickets.'))
      .finally(() => {
        if (active) setLoading(false);
      });
    return () => { active = false; };
  }, []);

  useEffect(() => {
    if (!selected) {
      setMessages([]);
      return;
    }
    let active = true;
    const load = () => getSupportMessages(selected.id)
      .then((next) => { if (active) setMessages(next); })
      .catch((err) => { if (active) setError(err.message || 'Could not load this conversation.'); });
    load();
    const timer = window.setInterval(load, 10000);
    return () => {
      active = false;
      window.clearInterval(timer);
    };
  }, [selected?.id]);

  const handleCreate = async (event: FormEvent) => {
    event.preventDefault();
    if (busy) return;
    setBusy(true);
    setError('');
    try {
      const result = await createSupportTicket({ subject, category, priority, message: newMessage });
      const next = await refreshTickets();
      const created = next.find((ticket) => ticket.id === result.ticketId) || {
        id: result.ticketId,
        ticketNumber: result.ticketNumber,
        requesterUid: '',
        subject,
        category,
        priority,
        status: 'open' as const,
        channel: 'in_app',
      };
      setSelected(created);
      await refreshMessages(result.ticketId);
      setSubject('');
      setNewMessage('');
      setPriority('normal');
      setShowComposer(false);
    } catch (err: any) {
      setError(err.message || 'Could not create your ticket.');
    } finally {
      setBusy(false);
    }
  };

  const handleReply = async (event: FormEvent) => {
    event.preventDefault();
    if (!selected || !reply.trim() || busy) return;
    setBusy(true);
    setError('');
    try {
      await sendSupportReply(selected.id, reply.trim());
      setReply('');
      await Promise.all([refreshMessages(selected.id), refreshTickets()]);
    } catch (err: any) {
      setError(err.message || 'Could not send your reply.');
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="mx-auto w-full max-w-6xl space-y-5 pb-10">
      <div className="flex items-center gap-3">
        <button onClick={() => navigate(-1)} className="rounded-xl border border-slate-200 dark:border-slate-800 p-2.5" aria-label="Go back">
          <ArrowLeft className="h-5 w-5" />
        </button>
        <div className="min-w-0 flex-1">
          <div className="flex items-center gap-2">
            <Headphones className="h-5 w-5 text-violet-500" />
            <h1 className="text-xl font-extrabold">Trendit Support</h1>
          </div>
          <p className="text-xs text-slate-500 dark:text-slate-400">Real help from the Trendit support team</p>
        </div>
        <button onClick={() => setShowComposer(true)} className="inline-flex items-center gap-2 rounded-xl bg-violet-600 px-3.5 py-2.5 text-sm font-semibold text-white hover:bg-violet-700">
          <Plus className="h-4 w-4" /> New ticket
        </button>
      </div>

      <div className="grid gap-4 lg:grid-cols-[320px_minmax(0,1fr)]">
        <section className="overflow-hidden rounded-2xl border border-slate-200 bg-white dark:border-slate-800 dark:bg-[#11141D]">
          <div className="border-b border-slate-200 p-4 dark:border-slate-800">
            <h2 className="font-bold">Your requests</h2>
            <p className="mt-1 text-xs text-slate-500">Track your conversations with Trendit</p>
          </div>
          {loading ? (
            <p className="p-5 text-sm text-slate-500">Loading your tickets…</p>
          ) : tickets.length === 0 ? (
            <div className="p-6 text-center">
              <Ticket className="mx-auto h-8 w-8 text-slate-400" />
              <p className="mt-3 text-sm font-semibold">No support tickets yet</p>
              <p className="mt-1 text-xs text-slate-500">Create a ticket and our team will get back to you.</p>
            </div>
          ) : (
            <div className="max-h-[620px] divide-y divide-slate-100 overflow-y-auto dark:divide-slate-800">
              {tickets.map((ticket) => (
                <button key={ticket.id} onClick={() => setSelected(ticket)} className={`w-full p-4 text-left transition-colors hover:bg-slate-50 dark:hover:bg-white/5 ${selected?.id === ticket.id ? 'bg-violet-50 dark:bg-violet-500/10' : ''}`}>
                  <div className="flex items-center justify-between gap-2">
                    <span className="text-[11px] font-bold text-violet-600">{ticket.ticketNumber}</span>
                    <span className="text-[10px] text-slate-500">{statusLabels[ticket.status] || ticket.status}</span>
                  </div>
                  <p className="mt-1 truncate text-sm font-semibold">{ticket.subject}</p>
                  <p className="mt-1 line-clamp-2 text-xs text-slate-500">{ticket.lastMessagePreview || 'Open conversation'}</p>
                  <p className="mt-2 text-[10px] text-slate-400">{formatDate(ticket.updatedAt)}</p>
                </button>
              ))}
            </div>
          )}
        </section>

        <section className="flex min-h-[520px] flex-col overflow-hidden rounded-2xl border border-slate-200 bg-white dark:border-slate-800 dark:bg-[#11141D]">
          {selected ? (
            <>
              <div className="border-b border-slate-200 p-4 dark:border-slate-800">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <div>
                    <p className="text-[11px] font-bold text-violet-600">{selected.ticketNumber}</p>
                    <h2 className="mt-1 font-bold">{selected.subject}</h2>
                  </div>
                  <span className="rounded-full bg-slate-100 px-3 py-1 text-xs font-semibold text-slate-600 dark:bg-slate-800 dark:text-slate-300">{statusLabels[selected.status] || selected.status}</span>
                </div>
              </div>
              <div className="flex-1 space-y-4 overflow-y-auto p-4">
                {messages.length === 0 ? (
                  <p className="py-10 text-center text-sm text-slate-500">Your conversation will appear here.</p>
                ) : messages.map((message) => (
                  <div key={message.id} className={`flex ${message.senderRole === 'customer' ? 'justify-end' : 'justify-start'}`}>
                    <div className={`max-w-[88%] rounded-2xl px-4 py-3 ${message.senderRole === 'customer' ? 'bg-violet-600 text-white' : 'bg-slate-100 text-slate-800 dark:bg-slate-800 dark:text-slate-100'}`}>
                      <p className="mb-1 text-[10px] font-bold opacity-70">{message.senderRole === 'customer' ? 'You' : message.senderName || 'Trendit Support'}</p>
                      <p className="whitespace-pre-wrap break-words text-sm">{message.text}</p>
                      <p className="mt-2 text-right text-[10px] opacity-60">{formatDate(message.createdAt)}</p>
                    </div>
                  </div>
                ))}
              </div>
              {selected.status !== 'closed' && (
                <form onSubmit={handleReply} className="border-t border-slate-200 p-3 dark:border-slate-800">
                  <div className="flex items-end gap-2">
                    <textarea value={reply} onChange={(event) => setReply(event.target.value)} rows={2} maxLength={8000} placeholder="Write a reply…" className="min-h-12 flex-1 resize-y rounded-xl border border-slate-200 bg-slate-50 px-3 py-2.5 text-sm outline-none focus:border-violet-500 dark:border-slate-700 dark:bg-slate-900" />
                    <button disabled={busy || !reply.trim()} className="rounded-xl bg-violet-600 p-3 text-white disabled:opacity-50" aria-label="Send reply">
                      <Send className="h-4 w-4" />
                    </button>
                  </div>
                </form>
              )}
            </>
          ) : (
            <div className="flex flex-1 flex-col items-center justify-center p-8 text-center">
              <MessageCircle className="h-10 w-10 text-slate-400" />
              <h2 className="mt-3 font-bold">How can we help?</h2>
              <p className="mt-1 max-w-sm text-sm text-slate-500">Start a support request and keep the entire conversation in one place.</p>
              <button onClick={() => setShowComposer(true)} className="mt-4 rounded-xl bg-violet-600 px-4 py-2.5 text-sm font-semibold text-white">Create a ticket</button>
            </div>
          )}
        </section>
      </div>

      {error && (
        <div className="flex items-start gap-2 rounded-xl border border-rose-300 bg-rose-50 p-3 text-sm text-rose-700 dark:border-rose-900 dark:bg-rose-950/30 dark:text-rose-300">
          <ShieldCheck className="mt-0.5 h-4 w-4 shrink-0" /> {error}
          <button onClick={() => setError('')} className="ml-auto"><X className="h-4 w-4" /></button>
        </div>
      )}

      {showComposer && (
        <div className="fixed inset-0 z-[100] flex items-center justify-center overflow-y-auto bg-black/60 p-4">
          <form onSubmit={handleCreate} className="my-auto w-full max-w-lg space-y-4 rounded-3xl border border-slate-200 bg-white p-5 shadow-2xl dark:border-slate-800 dark:bg-[#11141D]">
            <div className="flex items-center justify-between">
              <div><h2 className="text-lg font-extrabold">Create a support ticket</h2><p className="text-xs text-slate-500">Tell us what happened and we’ll take it from there.</p></div>
              <button type="button" onClick={() => setShowComposer(false)} className="rounded-lg p-2 text-slate-500"><X className="h-5 w-5" /></button>
            </div>
            <label className="block space-y-1.5 text-sm font-semibold">Subject
              <input required minLength={4} maxLength={160} value={subject} onChange={(event) => setSubject(event.target.value)} placeholder="What do you need help with?" className="w-full rounded-xl border border-slate-200 bg-slate-50 px-3 py-3 font-normal outline-none focus:border-violet-500 dark:border-slate-700 dark:bg-slate-900" />
            </label>
            <div className="grid gap-3 sm:grid-cols-2">
              <label className="block space-y-1.5 text-sm font-semibold">Category
                <select value={category} onChange={(event) => setCategory(event.target.value)} className="w-full rounded-xl border border-slate-200 bg-slate-50 px-3 py-3 font-normal dark:border-slate-700 dark:bg-slate-900">
                  <option value="account">Account</option><option value="login">Login</option><option value="billing">Billing</option><option value="bug">Bug or technical issue</option><option value="feature">Feature request</option><option value="safety">Safety</option><option value="report">Report abuse</option><option value="other">Other</option>
                </select>
              </label>
              <label className="block space-y-1.5 text-sm font-semibold">Priority
                <select value={priority} onChange={(event) => setPriority(event.target.value as SupportPriority)} className="w-full rounded-xl border border-slate-200 bg-slate-50 px-3 py-3 font-normal dark:border-slate-700 dark:bg-slate-900">
                  <option value="low">Low</option><option value="normal">Normal</option><option value="high">High</option><option value="urgent">Urgent</option>
                </select>
              </label>
            </div>
            <label className="block space-y-1.5 text-sm font-semibold">Describe the issue
              <textarea required minLength={2} maxLength={8000} rows={5} value={newMessage} onChange={(event) => setNewMessage(event.target.value)} placeholder="Include what you were trying to do and what happened…" className="w-full resize-y rounded-xl border border-slate-200 bg-slate-50 px-3 py-3 font-normal outline-none focus:border-violet-500 dark:border-slate-700 dark:bg-slate-900" />
            </label>
            <div className="flex justify-end gap-2">
              <button type="button" onClick={() => setShowComposer(false)} className="rounded-xl border border-slate-200 px-4 py-2.5 text-sm font-semibold dark:border-slate-700">Cancel</button>
              <button disabled={busy} className="rounded-xl bg-violet-600 px-4 py-2.5 text-sm font-semibold text-white disabled:opacity-50">{busy ? 'Sending…' : 'Submit ticket'}</button>
            </div>
          </form>
        </div>
      )}
    </div>
  );
};

export default SupportPage;
