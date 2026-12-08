import React, { useCallback, useEffect, useMemo, useState } from 'react';
import { Bot, Headphones, Loader2, MessageCircle, Plus, Send, ShieldCheck } from 'lucide-react';
import { useAuth } from '@/contexts/AuthContext';
import { useToast } from '@/contexts/ToastContext';

type Ticket = {
  id: string;
  category?: string;
  status?: string;
  priority?: string;
  lastMessagePreview?: string;
  lastMessageAt?: string;
  createdAt?: string;
  aiPaused?: boolean;
  [key: string]: any;
};
type Message = {
  id: string;
  text?: string;
  senderRole?: string;
  createdAt?: string;
  aiGenerated?: boolean;
};

const SUPPORT_API_BASE = (import.meta.env.VITE_SUPPORT_API_BASE_URL || 'https://trendit-android.trenditsocialsincorperated.workers.dev').replace(/\\/$/, '');

async function customerSupportApi(user: NonNullable<ReturnType<typeof useAuth>['firebaseUser']>, path: string, method = 'GET', body?: unknown) {
  const token = await user.getIdToken();
  const response = await fetch(`${SUPPORT_API_BASE}${path}`, {
    method,
    headers: {
      Authorization: `Bearer ${token}`,
      ...(body ? { 'Content-Type': 'application/json' } : {}),
    },
    ...(body ? { body: JSON.stringify(body) } : {}),
  });
  const data = await response.json().catch(() => ({}));
  if (!response.ok) throw new Error(data?.error || 'Support request failed.');
  return data;
}

function timeLabel(value?: string) {
  if (!value) return 'Just now';
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? 'Just now' : date.toLocaleString();
}

export const SupportPage: React.FC = () => {
  const { firebaseUser } = useAuth();
  const { showToast } = useToast();
  const [tickets, setTickets] = useState<Ticket[]>([]);
  const [selectedId, setSelectedId] = useState('');
  const [messages, setMessages] = useState<Message[]>([]);
  const [draft, setDraft] = useState('');
  const [category, setCategory] = useState('general');
  const [creating, setCreating] = useState(false);
  const [sending, setSending] = useState(false);
  const [loading, setLoading] = useState(true);
  const [showNewTicket, setShowNewTicket] = useState(false);
  const selected = useMemo(() => tickets.find((ticket) => ticket.id === selectedId) || null, [tickets, selectedId]);

  const loadTickets = useCallback(async () => {
    if (!firebaseUser) return;
    try {
      const data = await customerSupportApi(firebaseUser, '/api/support/customer/tickets');
      const rows = Array.isArray(data.tickets) ? data.tickets as Ticket[] : [];
      setTickets(rows);
      setSelectedId((current) => current && rows.some((ticket) => ticket.id === current) ? current : (rows[0]?.id || ''));
    } catch (error) {
      showToast(error instanceof Error ? error.message : 'Could not load your support tickets.', 'error');
    } finally {
      setLoading(false);
    }
  }, [firebaseUser, showToast]);

  const loadMessages = useCallback(async (ticketId: string) => {
    if (!firebaseUser || !ticketId) { setMessages([]); return; }
    try {
      const data = await customerSupportApi(firebaseUser, `/api/support/customer/tickets/${encodeURIComponent(ticketId)}/messages`);
      setMessages(Array.isArray(data.messages) ? data.messages as Message[] : []);
    } catch (error) {
      showToast(error instanceof Error ? error.message : 'Could not load this conversation.', 'error');
    }
  }, [firebaseUser, showToast]);

  useEffect(() => { void loadTickets(); }, [loadTickets]);
  useEffect(() => {
    if (!selectedId) { setMessages([]); return; }
    void loadMessages(selectedId);
    const timer = window.setInterval(() => { void loadMessages(selectedId); }, 4500);
    return () => window.clearInterval(timer);
  }, [selectedId, loadMessages]);

  const createTicket = async () => {
    const text = draft.trim();
    if (!firebaseUser || !text || creating) return;
    setCreating(true);
    try {
      const data = await customerSupportApi(firebaseUser, '/api/support/customer/tickets', 'POST', { text, category });
      setDraft('');
      setShowNewTicket(false);
      await loadTickets();
      if (data.ticket?.id) setSelectedId(data.ticket.id);
      showToast(data.aiReplied ? 'Your ticket is open. Trendit AI has replied.' : 'Your support ticket has been created.', 'success');
    } catch (error) {
      showToast(error instanceof Error ? error.message : 'Could not create your support ticket.', 'error');
    } finally {
      setCreating(false);
    }
  };

  const sendMessage = async () => {
    const text = draft.trim();
    if (!firebaseUser || !selected || !text || sending) return;
    setSending(true);
    try {
      const data = await customerSupportApi(firebaseUser, `/api/support/customer/tickets/${encodeURIComponent(selected.id)}/messages`, 'POST', { text });
      setDraft('');
      await Promise.all([loadMessages(selected.id), loadTickets()]);
      if (!data.aiReplied && data.aiReason === 'ai-paused') {
        showToast('Your message was sent. A support administrator will continue this conversation.', 'info');
      }
    } catch (error) {
      showToast(error instanceof Error ? error.message : 'Could not send your message.', 'error');
    } finally {
      setSending(false);
    }
  };

  if (!firebaseUser) return null;

  return (
    <div className="max-w-6xl mx-auto space-y-5">
      <header className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <div className="flex items-center gap-2 text-violet-600 dark:text-violet-400 text-xs font-bold uppercase tracking-widest"><Headphones className="w-4 h-4" /> Trendit Help Center</div>
          <h1 className="mt-1 text-2xl sm:text-3xl font-extrabold tracking-tight">How can we help?</h1>
          <p className="mt-1 text-sm text-slate-500">Chat with Trendit AI or get help from our support team.</p>
        </div>
        <button onClick={() => { setDraft(''); setShowNewTicket(true); }} className="rounded-xl bg-violet-600 text-white px-4 py-2.5 text-sm font-semibold flex items-center gap-2"><Plus className="w-4 h-4" /> New support ticket</button>
      </header>

      {showNewTicket ? (
        <section className="rounded-2xl border border-slate-200 dark:border-slate-800 bg-white dark:bg-[#11141D] p-4 space-y-3">
          <h2 className="font-bold">Start a support conversation</h2>
          <select value={category} onChange={(event) => setCategory(event.target.value)} className="w-full sm:w-64 rounded-xl border border-slate-200 dark:border-slate-700 bg-transparent px-3 py-2.5 text-sm">
            <option value="general">General question</option><option value="account">Account access</option><option value="billing">Billing</option><option value="technical">Technical issue</option><option value="bug">Report a bug</option><option value="safety">Safety concern</option>
          </select>
          <textarea value={draft} onChange={(event) => setDraft(event.target.value)} rows={4} placeholder="Tell us what happened and how we can help..." className="w-full rounded-xl border border-slate-200 dark:border-slate-700 bg-transparent px-3 py-3 text-sm outline-none focus:border-violet-500" />
          <div className="flex justify-end gap-2"><button onClick={() => setShowNewTicket(false)} className="rounded-xl px-4 py-2 text-sm border border-slate-200 dark:border-slate-700">Cancel</button><button disabled={!draft.trim() || creating} onClick={() => void createTicket()} className="rounded-xl bg-violet-600 text-white px-4 py-2 text-sm disabled:opacity-50">{creating ? 'Creating...' : 'Create ticket'}</button></div>
        </section>
      ) : null}

      <div className="grid grid-cols-1 md:grid-cols-[minmax(240px,0.75fr)_minmax(0,1.5fr)] gap-4 min-h-[60vh]">
        <section className="rounded-2xl border border-slate-200 dark:border-slate-800 bg-white dark:bg-[#11141D] overflow-hidden">
          <div className="p-4 border-b border-slate-200 dark:border-slate-800 font-bold flex items-center gap-2"><MessageCircle className="w-4 h-4" /> Your tickets</div>
          {loading ? <div className="p-8 flex justify-center"><Loader2 className="w-5 h-5 animate-spin" /></div> : tickets.length === 0 ? <div className="p-7 text-center text-sm text-slate-500">No support conversations yet.</div> : <div className="divide-y divide-slate-100 dark:divide-slate-800 max-h-[60vh] overflow-y-auto">{tickets.map((ticket) => <button key={ticket.id} onClick={() => setSelectedId(ticket.id)} className={`w-full text-left p-4 hover:bg-slate-50 dark:hover:bg-white/[0.03] ${selectedId === ticket.id ? 'bg-violet-500/10 border-l-2 border-violet-500' : ''}`}><div className="flex justify-between gap-2"><span className="font-semibold text-sm capitalize">{ticket.category || 'Support'}</span><span className="text-[10px] text-slate-500">{ticket.status || 'open'}</span></div><p className="mt-1 text-xs text-slate-500 line-clamp-2">{ticket.lastMessagePreview || 'Support conversation'}</p><span className="mt-2 block text-[10px] text-slate-400">{timeLabel(ticket.lastMessageAt || ticket.createdAt)}</span></button>)}</div>}
        </section>

        <section className="rounded-2xl border border-slate-200 dark:border-slate-800 bg-white dark:bg-[#11141D] flex flex-col overflow-hidden min-h-[55vh]">
          {selected ? <>
            <div className="p-4 border-b border-slate-200 dark:border-slate-800 flex items-center justify-between gap-2"><div><h2 className="font-bold capitalize">{selected.category || 'Support'} support</h2><p className="text-xs text-slate-500">Ticket · {selected.id}</p></div><span className="text-xs rounded-full px-2.5 py-1 bg-violet-500/10 text-violet-500">{selected.status || 'open'}</span></div>
            <div className="flex-1 min-h-[300px] max-h-[55vh] overflow-y-auto p-4 space-y-3">
              {messages.map((message) => <div key={message.id} className={`max-w-[88%] rounded-2xl p-3 ${message.senderRole === 'customer' ? 'ml-auto bg-violet-600 text-white' : message.senderRole === 'assistant' ? 'mr-auto border border-violet-500/30 bg-violet-500/5' : 'mr-auto bg-slate-100 dark:bg-slate-800'}`}><div className="text-[10px] font-bold uppercase opacity-70 mb-1 flex items-center gap-1">{message.senderRole === 'assistant' ? <Bot className="w-3 h-3" /> : null}{message.senderRole === 'assistant' ? 'Trendit AI' : message.senderRole === 'admin' ? 'Support team' : 'You'}</div><p className="text-sm whitespace-pre-wrap break-words">{message.text || ''}</p><div className="text-[10px] opacity-60 mt-2">{timeLabel(message.createdAt)}</div></div>)}
              {messages.length === 0 ? <p className="text-sm text-slate-500 text-center py-10">Loading conversation...</p> : null}
            </div>
            <form className="p-3 border-t border-slate-200 dark:border-slate-800 flex gap-2" onSubmit={(event) => { event.preventDefault(); void sendMessage(); }}>
              <input value={draft} onChange={(event) => setDraft(event.target.value)} placeholder="Write a message..." className="min-w-0 flex-1 rounded-xl border border-slate-200 dark:border-slate-700 bg-transparent px-3 py-3 text-sm outline-none focus:border-violet-500" />
              <button disabled={!draft.trim() || sending || ['closed', 'resolved'].includes(String(selected.status || '').toLowerCase())} className="rounded-xl bg-violet-600 text-white px-4 disabled:opacity-50 flex items-center gap-2"><Send className="w-4 h-4" /><span className="hidden sm:inline">{sending ? 'Sending' : 'Send'}</span></button>
            </form>
          </> : <div className="flex-1 flex flex-col items-center justify-center text-center p-8 text-slate-500"><Bot className="w-9 h-9 mb-3 text-violet-500" /><p className="font-semibold">Trendit AI Support</p><p className="text-sm mt-1">Start a ticket and our assistant will help you.</p></div>}
        </section>
      </div>
      <p className="text-xs text-slate-500">For account security, never share your password, verification codes, or recovery codes in a support conversation.</p>
    </div>
  );
};
