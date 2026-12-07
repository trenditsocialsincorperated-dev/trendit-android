import React, { useCallback, useEffect, useMemo, useState } from 'react';
import { Bot, CheckCircle2, Clock3, Inbox, Loader2, MessageSquare, PauseCircle, PlayCircle, RefreshCw, Send, ShieldCheck, UserRound, UserCheck, Sparkles } from 'lucide-react';
import { useAuth } from '@/contexts/AuthContext';
import { useToast } from '@/contexts/ToastContext';

type Ticket = {
  id: string;
  requesterName?: string;
  requesterEmail?: string;
  requesterUid?: string;
  category?: string;
  priority?: string;
  status?: string;
  channel?: string;
  lastMessagePreview?: string;
  lastMessageAt?: string;
  createdAt?: string;
  assignedTo?: string | null;
  aiPaused?: boolean;
  humanTakeover?: boolean;
  [key: string]: any;
};

type TicketMessage = {
  id: string;
  text?: string;
  senderRole?: string;
  senderUid?: string;
  visibility?: string;
  createdAt?: string;
  aiGenerated?: boolean;
};

async function supportApi(user: NonNullable<ReturnType<typeof useAuth>['firebaseUser']>, path: string, method = 'GET', body?: unknown) {
  const token = await user.getIdToken();
  const response = await fetch(path, {
    method,
    headers: {
      Authorization: `Bearer ${token}`,
      ...(body ? { 'Content-Type': 'application/json' } : {}),
    },
    ...(body ? { body: JSON.stringify(body) } : {}),
  });
  const data = await response.json().catch(() => ({}));
  if (!response.ok) throw new Error(data?.error || `Support request failed (${response.status}).`);
  return data;
}

function formatDate(value?: string) {
  if (!value) return 'Recently';
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? 'Recently' : date.toLocaleString();
}

export const AdminCenterPage: React.FC = () => {
  const { firebaseUser, isSupportAdmin } = useAuth();
  const { showToast } = useToast();
  const [tickets, setTickets] = useState<Ticket[]>([]);
  const [selectedId, setSelectedId] = useState('');
  const [messages, setMessages] = useState<TicketMessage[]>([]);
  const [draft, setDraft] = useState('');
  const [loading, setLoading] = useState(true);
  const [sending, setSending] = useState(false);
  const [aiBusy, setAiBusy] = useState(false);
  const [controlBusy, setControlBusy] = useState(false);
  const [aiEnabled, setAiEnabled] = useState(true);
  const [settingsBusy, setSettingsBusy] = useState(false);
  const selected = useMemo(() => tickets.find((ticket) => ticket.id === selectedId) || null, [tickets, selectedId]);

  const loadTickets = useCallback(async (quiet = false) => {
    if (!firebaseUser || !isSupportAdmin) return;
    if (!quiet) setLoading(true);
    try {
      const data = await supportApi(firebaseUser, '/api/support/tickets');
      const rows = Array.isArray(data.tickets) ? data.tickets as Ticket[] : [];
      setTickets(rows);
      setSelectedId((current) => current && rows.some((ticket) => ticket.id === current) ? current : (rows[0]?.id || ''));
    } catch (error) {
      if (!quiet) showToast(error instanceof Error ? error.message : 'Could not load support tickets.', 'error');
    } finally {
      setLoading(false);
    }
  }, [firebaseUser, isSupportAdmin, showToast]);

  const loadMessages = useCallback(async (ticketId: string, quiet = false) => {
    if (!firebaseUser || !isSupportAdmin || !ticketId) { setMessages([]); return; }
    try {
      const data = await supportApi(firebaseUser, `/api/support/tickets/${encodeURIComponent(ticketId)}/messages`);
      setMessages(Array.isArray(data.messages) ? data.messages as TicketMessage[] : []);
    } catch (error) {
      if (!quiet) showToast(error instanceof Error ? error.message : 'Could not load this conversation.', 'error');
    }
  }, [firebaseUser, isSupportAdmin, showToast]);

  useEffect(() => {
    if (!firebaseUser || !isSupportAdmin) return;
    void loadTickets();
    void supportApi(firebaseUser, '/api/support/settings')
      .then((data) => setAiEnabled(data.settings?.aiEnabled !== false))
      .catch((error) => showToast(error instanceof Error ? error.message : 'Could not load AI settings.', 'error'));
    const timer = window.setInterval(() => { void loadTickets(true); }, 12000);
    return () => window.clearInterval(timer);
  }, [firebaseUser, isSupportAdmin, loadTickets, showToast]);

  useEffect(() => {
    if (!selectedId) { setMessages([]); return; }
    void loadMessages(selectedId);
    const timer = window.setInterval(() => { void loadMessages(selectedId, true); }, 5000);
    return () => window.clearInterval(timer);
  }, [selectedId, loadMessages]);

  const sendReply = async () => {
    const text = draft.trim();
    if (!text || !selected || !firebaseUser || sending) return;
    setSending(true);
    try {
      await supportApi(firebaseUser, `/api/support/tickets/${encodeURIComponent(selected.id)}/reply`, 'POST', { text });
      setDraft('');
      await Promise.all([loadMessages(selected.id, true), loadTickets(true)]);
      showToast('Your reply was sent. AI is paused while you handle this ticket.', 'success');
    } catch (error) {
      showToast(error instanceof Error ? error.message : 'Reply could not be sent.', 'error');
    } finally {
      setSending(false);
    }
  };

  const generateAiReply = async () => {
    if (!selected || !firebaseUser || aiBusy) return;
    setAiBusy(true);
    try {
      await supportApi(firebaseUser, `/api/support/tickets/${encodeURIComponent(selected.id)}/ai-reply`, 'POST', {});
      await Promise.all([loadMessages(selected.id, true), loadTickets(true)]);
      showToast('Trendit AI has replied to the customer.', 'success');
    } catch (error) {
      showToast(error instanceof Error ? error.message : 'AI could not reply.', 'error');
    } finally {
      setAiBusy(false);
    }
  };

  const setTicketAiPaused = async (paused: boolean) => {
    if (!selected || !firebaseUser || controlBusy) return;
    setControlBusy(true);
    try {
      await supportApi(firebaseUser, `/api/support/tickets/${encodeURIComponent(selected.id)}/control`, 'PATCH', { aiPaused: paused });
      await loadTickets(true);
      showToast(paused ? 'Human takeover enabled. AI is paused for this ticket.' : 'AI has been resumed for this ticket.', 'success');
    } catch (error) {
      showToast(error instanceof Error ? error.message : 'Could not update ticket controls.', 'error');
    } finally {
      setControlBusy(false);
    }
  };

  const toggleGlobalAi = async () => {
    if (!firebaseUser || settingsBusy) return;
    const next = !aiEnabled;
    setSettingsBusy(true);
    try {
      await supportApi(firebaseUser, '/api/support/settings', 'PATCH', { aiEnabled: next });
      setAiEnabled(next);
      showToast(next ? 'Trendit AI support is enabled.' : 'Trendit AI support is disabled globally.', 'success');
    } catch (error) {
      showToast(error instanceof Error ? error.message : 'Could not update AI settings.', 'error');
    } finally {
      setSettingsBusy(false);
    }
  };

  if (!isSupportAdmin) return null;

  return (
    <div className="space-y-5">
      <header className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <div className="flex items-center gap-2 text-violet-600 dark:text-violet-400 text-xs font-bold uppercase tracking-widest"><ShieldCheck className="w-4 h-4" /> Trendit Administration</div>
          <h1 className="mt-1 text-2xl sm:text-3xl font-extrabold tracking-tight">Admin Center</h1>
          <p className="mt-1 text-sm text-slate-500 dark:text-slate-400">Manage customer support conversations and AI assistance.</p>
        </div>
        <button onClick={() => void loadTickets()} className="flex items-center gap-2 rounded-xl border border-slate-200 dark:border-slate-800 px-3 py-2 text-sm hover:bg-slate-50 dark:hover:bg-slate-800"><RefreshCw className="w-4 h-4" /> Refresh</button>
      </header>

      <section className="rounded-2xl border border-slate-200 dark:border-slate-800 bg-white dark:bg-[#11141D] p-4 flex flex-wrap items-center justify-between gap-4">
        <div className="flex items-center gap-3">
          <div className="w-10 h-10 rounded-xl bg-violet-500/10 flex items-center justify-center"><Bot className="w-5 h-5 text-violet-500" /></div>
          <div><h2 className="font-bold text-sm">Trendit AI Support</h2><p className="text-xs text-slate-500">{aiEnabled ? 'AI replies are globally enabled.' : 'AI replies are globally disabled.'}</p></div>
        </div>
        <button disabled={settingsBusy} onClick={() => void toggleGlobalAi()} className={`rounded-xl px-4 py-2 text-sm font-semibold disabled:opacity-50 ${aiEnabled ? 'bg-emerald-500/10 text-emerald-600' : 'bg-slate-200 dark:bg-slate-700'}`}>
          {settingsBusy ? 'Updating...' : aiEnabled ? 'Disable AI globally' : 'Enable AI globally'}
        </button>
      </section>

      <div className="grid grid-cols-1 lg:grid-cols-[minmax(260px,0.85fr)_minmax(0,1.5fr)] gap-4 min-h-[65vh]">
        <section className="rounded-2xl border border-slate-200 dark:border-slate-800 bg-white dark:bg-[#11141D] overflow-hidden">
          <div className="p-4 border-b border-slate-200 dark:border-slate-800 font-bold flex items-center justify-between"><span className="flex items-center gap-2"><Inbox className="w-4 h-4" /> Support inbox</span><span className="text-xs text-slate-500">{tickets.length}</span></div>
          {loading ? <div className="p-8 flex justify-center"><Loader2 className="w-5 h-5 animate-spin" /></div> : tickets.length === 0 ? <div className="p-8 text-center text-sm text-slate-500">No support tickets found.</div> : (
            <div className="max-h-[65vh] overflow-y-auto divide-y divide-slate-100 dark:divide-slate-800">
              {tickets.map((ticket) => (
                <button key={ticket.id} onClick={() => setSelectedId(ticket.id)} className={`w-full text-left p-4 hover:bg-slate-50 dark:hover:bg-white/[0.03] transition-colors ${selectedId === ticket.id ? 'bg-violet-500/10 border-l-2 border-violet-500' : ''}`}>
                  <div className="flex items-center justify-between gap-2"><span className="font-semibold text-sm truncate">{ticket.requesterName || ticket.requesterEmail || 'Trendit user'}</span><span className="text-[10px] uppercase text-slate-500">{ticket.priority || 'normal'}</span></div>
                  <p className="mt-1 text-xs text-slate-500 line-clamp-2">{ticket.lastMessagePreview || ticket.category || 'Support request'}</p>
                  <div className="mt-2 flex items-center justify-between gap-2"><span className="text-[10px] text-slate-400">{formatDate(ticket.lastMessageAt || ticket.createdAt)}</span>{ticket.aiPaused || ticket.humanTakeover ? <span className="text-[10px] text-amber-600">Human takeover</span> : <span className="text-[10px] text-violet-500">AI available</span>}</div>
                </button>
              ))}
            </div>
          )}
        </section>

        <section className="rounded-2xl border border-slate-200 dark:border-slate-800 bg-white dark:bg-[#11141D] overflow-hidden flex flex-col min-h-[55vh]">
          {selected ? <>
            <div className="p-4 border-b border-slate-200 dark:border-slate-800 space-y-3">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div><h2 className="font-bold">{selected.requesterName || 'Customer support'}</h2><p className="text-xs text-slate-500">{selected.requesterEmail || selected.requesterUid || selected.id} · {selected.category || 'general'}</p></div>
                <span className="text-xs rounded-full px-2.5 py-1 bg-amber-500/10 text-amber-600">{selected.status || 'open'}</span>
              </div>
              <div className="flex flex-wrap gap-2">
                <button disabled={aiBusy || !aiEnabled || selected.aiPaused || selected.humanTakeover} onClick={() => void generateAiReply()} className="rounded-lg px-3 py-2 text-xs font-semibold bg-violet-600 text-white disabled:opacity-40 flex items-center gap-2"><Sparkles className="w-3.5 h-3.5" />{aiBusy ? 'Generating...' : 'Generate AI reply'}</button>
                {selected.aiPaused || selected.humanTakeover ? (
                  <button disabled={controlBusy} onClick={() => void setTicketAiPaused(false)} className="rounded-lg px-3 py-2 text-xs font-semibold bg-emerald-500/10 text-emerald-600 disabled:opacity-50 flex items-center gap-2"><PlayCircle className="w-3.5 h-3.5" /> Resume AI</button>
                ) : (
                  <button disabled={controlBusy} onClick={() => void setTicketAiPaused(true)} className="rounded-lg px-3 py-2 text-xs font-semibold bg-amber-500/10 text-amber-600 disabled:opacity-50 flex items-center gap-2"><PauseCircle className="w-3.5 h-3.5" /> Take over / Pause AI</button>
                )}
                <span className="text-[11px] text-slate-500 flex items-center gap-1"><UserCheck className="w-3.5 h-3.5" /> {selected.aiPaused || selected.humanTakeover ? 'Human-managed' : 'AI available'}</span>
              </div>
            </div>
            <div className="flex-1 min-h-[320px] max-h-[55vh] overflow-y-auto p-4 space-y-3">
              {messages.length === 0 ? <p className="text-sm text-slate-500 text-center py-10">No messages in this ticket yet.</p> : messages.map((message) => (
                <div key={message.id} className={`max-w-[88%] rounded-2xl p-3 ${message.senderRole === 'admin' ? 'ml-auto bg-violet-600 text-white' : message.senderRole === 'assistant' ? 'mr-auto border border-violet-500/30 bg-violet-500/5' : 'mr-auto bg-slate-100 dark:bg-slate-800'}`}>
                  <div className="text-[10px] font-bold uppercase opacity-70 mb-1 flex items-center gap-1">{message.senderRole === 'assistant' ? <Bot className="w-3 h-3" /> : message.senderRole === 'admin' ? <UserRound className="w-3 h-3" /> : null}{message.senderRole || 'customer'}{message.aiGenerated ? ' · AI generated' : ''}{message.visibility === 'internal' ? ' · internal' : ''}</div>
                  <p className="text-sm whitespace-pre-wrap break-words">{message.text || ''}</p>
                  <div className="text-[10px] opacity-60 mt-2">{formatDate(message.createdAt)}</div>
                </div>
              ))}
            </div>
            <form className="p-3 border-t border-slate-200 dark:border-slate-800 flex gap-2" onSubmit={(event) => { event.preventDefault(); void sendReply(); }}>
              <input value={draft} onChange={(event) => setDraft(event.target.value)} placeholder="Write a public reply..." className="min-w-0 flex-1 rounded-xl border border-slate-200 dark:border-slate-700 bg-transparent px-3 py-3 text-sm outline-none focus:border-violet-500" />
              <button disabled={!draft.trim() || sending} className="rounded-xl bg-violet-600 text-white px-4 disabled:opacity-50 flex items-center gap-2"><Send className="w-4 h-4" /><span className="hidden sm:inline">{sending ? 'Sending' : 'Send'}</span></button>
            </form>
          </> : <div className="flex-1 flex flex-col items-center justify-center text-center p-8 text-slate-500"><MessageSquare className="w-8 h-8 mb-3 opacity-50" /><p className="font-semibold">Select a support ticket</p><p className="text-xs mt-1">Choose a conversation from the inbox.</p></div>}
        </section>
      </div>
      <p className="text-xs text-slate-500 flex items-center gap-2"><CheckCircle2 className="w-3.5 h-3.5" /> All ticket operations are authorized by the Cloudflare Worker against supportStaff/{'{uid}'}. Messages and administrator actions are recorded in Firestore.</p>
    </div>
  );
};
