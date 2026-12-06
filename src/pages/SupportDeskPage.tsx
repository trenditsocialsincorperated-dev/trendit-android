import React, { FormEvent, useCallback, useEffect, useState } from 'react';
import { ArrowLeft, Check, RefreshCw, Send, ShieldAlert, StickyNote } from 'lucide-react';
import { useNavigate } from 'react-router-dom';
import {
  addInternalSupportNote,
  getSupportMessages,
  getSupportQueue,
  sendSupportReply,
  updateSupportTicket,
  type SupportMessage,
  type SupportPriority,
  type SupportStatus,
  type SupportTicket,
} from '@/services/supportService';

const statuses: SupportStatus[] = ['open', 'in_progress', 'waiting_for_customer', 'escalated', 'resolved', 'closed'];
const statusLabel = (value: string) => value.replaceAll('_', ' ').replace(/\b\w/g, (char) => char.toUpperCase());

export const SupportDeskPage: React.FC = () => {
  const navigate = useNavigate();
  const [tickets, setTickets] = useState<SupportTicket[]>([]);
  const [selected, setSelected] = useState<SupportTicket | null>(null);
  const [messages, setMessages] = useState<SupportMessage[]>([]);
  const [filter, setFilter] = useState('all');
  const [composer, setComposer] = useState('');
  const [internal, setInternal] = useState(false);
  const [busy, setBusy] = useState(false);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');

  const refreshQueue = useCallback(async () => {
    const next = await getSupportQueue();
    setTickets(next);
    setSelected((current) => current ? next.find((ticket) => ticket.id === current.id) || current : null);
    return next;
  }, []);

  const refreshMessages = useCallback(async (ticketId: string) => {
    setMessages(await getSupportMessages(ticketId));
  }, []);

  useEffect(() => {
    let active = true;
    getSupportQueue()
      .then((next) => {
        if (!active) return;
        setTickets(next);
        if (next.length) setSelected(next[0]);
      })
      .catch((err) => setError(err.message || 'You do not have support staff access.'))
      .finally(() => { if (active) setLoading(false); });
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
      .catch((err) => { if (active) setError(err.message || 'Could not load this ticket.'); });
    load();
    const timer = window.setInterval(load, 10000);
    return () => { active = false; window.clearInterval(timer); };
  }, [selected?.id]);

  const visibleTickets = tickets.filter((ticket) => filter === 'all' || ticket.status === filter);

  const handleSend = async (event: FormEvent) => {
    event.preventDefault();
    if (!selected || !composer.trim() || busy) return;
    setBusy(true);
    setError('');
    try {
      if (internal) await addInternalSupportNote(selected.id, composer.trim());
      else await sendSupportReply(selected.id, composer.trim());
      setComposer('');
      await Promise.all([refreshMessages(selected.id), refreshQueue()]);
    } catch (err: any) {
      setError(err.message || 'Could not send this message.');
    } finally {
      setBusy(false);
    }
  };

  const handleUpdate = async (updates: { status?: SupportStatus; priority?: SupportPriority }) => {
    if (!selected || busy) return;
    setBusy(true);
    setError('');
    try {
      await updateSupportTicket(selected.id, updates);
      const next = await refreshQueue();
      setSelected(next.find((ticket) => ticket.id === selected.id) || selected);
    } catch (err: any) {
      setError(err.message || 'Could not update this ticket.');
    } finally {
      setBusy(false);
    }
  };

  if (loading) {
    return <div className="mx-auto max-w-5xl p-8 text-center text-sm text-slate-500">Loading support workspace…</div>;
  }

  if (error && tickets.length === 0) {
    return (
      <div className="mx-auto max-w-xl rounded-3xl border border-amber-300 bg-amber-50 p-6 text-center dark:border-amber-900 dark:bg-amber-950/20">
        <ShieldAlert className="mx-auto h-9 w-9 text-amber-600" />
        <h1 className="mt-3 text-lg font-extrabold">Support staff access required</h1>
        <p className="mt-2 text-sm text-slate-600 dark:text-slate-300">{error}</p>
        <p className="mt-2 text-xs text-slate-500">Ask a Trendit administrator to activate your staff account.</p>
        <button onClick={() => navigate('/support')} className="mt-4 rounded-xl bg-violet-600 px-4 py-2.5 text-sm font-semibold text-white">Back to Support Centre</button>
      </div>
    );
  }

  return (
    <div className="mx-auto w-full max-w-7xl space-y-4 pb-10">
      <header className="flex flex-wrap items-center gap-3">
        <button onClick={() => navigate('/support')} className="rounded-xl border border-slate-200 p-2.5 dark:border-slate-800" aria-label="Back to customer support"><ArrowLeft className="h-5 w-5" /></button>
        <div className="min-w-0 flex-1"><h1 className="text-xl font-extrabold">Support Desk</h1><p className="text-xs text-slate-500">Agent workspace · {tickets.length} recent tickets</p></div>
        <button onClick={() => refreshQueue().catch((err) => setError(err.message))} className="rounded-xl border border-slate-200 p-2.5 dark:border-slate-800" aria-label="Refresh queue"><RefreshCw className="h-4 w-4" /></button>
        <select value={filter} onChange={(event) => setFilter(event.target.value)} className="rounded-xl border border-slate-200 bg-white px-3 py-2.5 text-sm dark:border-slate-800 dark:bg-[#11141D]">
          <option value="all">All statuses</option>{statuses.map((status) => <option key={status} value={status}>{statusLabel(status)}</option>)}
        </select>
      </header>

      {error && <div className="rounded-xl border border-rose-300 bg-rose-50 p-3 text-sm text-rose-700 dark:border-rose-900 dark:bg-rose-950/30 dark:text-rose-300">{error}</div>}

      <div className="grid gap-4 lg:grid-cols-[340px_minmax(0,1fr)]">
        <section className="overflow-hidden rounded-2xl border border-slate-200 bg-white dark:border-slate-800 dark:bg-[#11141D]">
          <div className="border-b border-slate-200 p-4 dark:border-slate-800"><h2 className="font-bold">Ticket queue</h2><p className="mt-1 text-xs text-slate-500">Newest activity first</p></div>
          <div className="max-h-[720px] divide-y divide-slate-100 overflow-y-auto dark:divide-slate-800">
            {visibleTickets.length === 0 ? <p className="p-5 text-sm text-slate-500">No tickets in this queue.</p> : visibleTickets.map((ticket) => (
              <button key={ticket.id} onClick={() => setSelected(ticket)} className={`w-full p-4 text-left hover:bg-slate-50 dark:hover:bg-white/5 ${selected?.id === ticket.id ? 'bg-violet-50 dark:bg-violet-500/10' : ''}`}>
                <div className="flex items-center justify-between gap-2"><span className="text-[11px] font-bold text-violet-600">{ticket.ticketNumber}</span><span className="text-[10px] text-slate-500">{statusLabel(ticket.status)}</span></div>
                <p className="mt-1 truncate text-sm font-semibold">{ticket.subject}</p>
                <p className="mt-1 truncate text-xs text-slate-500">{ticket.requesterName || ticket.requesterUid}</p>
                <p className="mt-2 text-[10px] text-slate-400">{ticket.priority.toUpperCase()} · {ticket.category}</p>
              </button>
            ))}
          </div>
        </section>

        <section className="flex min-h-[600px] flex-col overflow-hidden rounded-2xl border border-slate-200 bg-white dark:border-slate-800 dark:bg-[#11141D]">
          {selected ? <>
            <div className="space-y-3 border-b border-slate-200 p-4 dark:border-slate-800">
              <div><p className="text-[11px] font-bold text-violet-600">{selected.ticketNumber} · {selected.requesterName || 'Customer'}</p><h2 className="mt-1 font-bold">{selected.subject}</h2></div>
              <div className="flex flex-wrap gap-2">
                <select value={selected.status} disabled={busy} onChange={(event) => handleUpdate({ status: event.target.value as SupportStatus })} className="rounded-lg border border-slate-200 bg-slate-50 px-2.5 py-2 text-xs dark:border-slate-700 dark:bg-slate-900">{statuses.map((status) => <option key={status} value={status}>{statusLabel(status)}</option>)}</select>
                <select value={selected.priority} disabled={busy} onChange={(event) => handleUpdate({ priority: event.target.value as SupportPriority })} className="rounded-lg border border-slate-200 bg-slate-50 px-2.5 py-2 text-xs dark:border-slate-700 dark:bg-slate-900"><option value="low">Low priority</option><option value="normal">Normal priority</option><option value="high">High priority</option><option value="urgent">Urgent priority</option></select>
              </div>
            </div>
            <div className="flex-1 space-y-4 overflow-y-auto p-4">
              {messages.map((message) => <div key={message.id} className={`flex ${message.visibility === 'internal' ? 'justify-center' : message.senderRole === 'customer' ? 'justify-start' : 'justify-end'}`}>
                <div className={`max-w-[90%] rounded-2xl px-4 py-3 ${message.visibility === 'internal' ? 'w-full border border-amber-300 bg-amber-50 text-amber-950 dark:border-amber-900 dark:bg-amber-950/30 dark:text-amber-100' : message.senderRole === 'customer' ? 'bg-slate-100 text-slate-800 dark:bg-slate-800 dark:text-slate-100' : 'bg-violet-600 text-white'}`}>
                  <p className="mb-1 flex items-center gap-1 text-[10px] font-bold opacity-70">{message.visibility === 'internal' ? <><StickyNote className="h-3 w-3" /> INTERNAL NOTE</> : message.senderName || (message.senderRole === 'customer' ? 'Customer' : 'Support Agent')}</p>
                  <p className="whitespace-pre-wrap break-words text-sm">{message.text}</p>
                </div>
              </div>)}
              {messages.length === 0 && <p className="py-12 text-center text-sm text-slate-500">No messages yet.</p>}
            </div>
            {selected.status !== 'closed' && <form onSubmit={handleSend} className="space-y-2 border-t border-slate-200 p-3 dark:border-slate-800">
              <div className="flex items-center justify-between"><label className="flex items-center gap-2 text-xs font-semibold"><input type="checkbox" checked={internal} onChange={(event) => setInternal(event.target.checked)} /> Add private internal note</label><span className="text-[10px] text-slate-400">{internal ? 'Only staff can see this' : 'Visible to the customer'}</span></div>
              <div className="flex items-end gap-2"><textarea value={composer} onChange={(event) => setComposer(event.target.value)} rows={2} maxLength={8000} placeholder={internal ? 'Write an internal note…' : 'Reply to the customer…'} className="min-h-12 flex-1 resize-y rounded-xl border border-slate-200 bg-slate-50 px-3 py-2.5 text-sm outline-none focus:border-violet-500 dark:border-slate-700 dark:bg-slate-900" /><button disabled={busy || !composer.trim()} className="rounded-xl bg-violet-600 p-3 text-white disabled:opacity-50" aria-label="Send"><Send className="h-4 w-4" /></button></div>
            </form>}
          </> : <div className="flex flex-1 flex-col items-center justify-center p-8 text-center"><Check className="h-10 w-10 text-slate-400" /><p className="mt-3 font-semibold">Select a ticket</p><p className="mt-1 text-sm text-slate-500">Choose a conversation from the queue.</p></div>}
        </section>
      </div>
    </div>
  );
};

export default SupportDeskPage;
