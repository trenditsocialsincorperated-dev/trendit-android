import React, { useEffect, useMemo, useState } from 'react';
import { addDoc, collection, doc, onSnapshot, orderBy, query, serverTimestamp, updateDoc } from 'firebase/firestore';
import { ArrowLeft, Bot, CheckCircle2, Clock3, Inbox, Loader2, MessageSquare, Send, ShieldCheck, UserRound } from 'lucide-react';
import { db } from '@/services/firebase';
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
  createdAt?: any;
  assignedTo?: string | null;
  [key: string]: any;
};
type TicketMessage = {
  id: string;
  text?: string;
  senderRole?: string;
  senderUid?: string;
  visibility?: string;
  createdAt?: any;
};

function formatDate(value: any) {
  const date = value?.toDate?.() || (value instanceof Date ? value : null);
  return date ? date.toLocaleString() : 'Recently';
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
  const selected = useMemo(() => tickets.find((ticket) => ticket.id === selectedId) || null, [tickets, selectedId]);

  useEffect(() => {
    if (!isSupportAdmin) return;
    const q = query(collection(db, 'supportTickets'), orderBy('createdAt', 'desc'));
    return onSnapshot(q, (snapshot) => {
      const rows = snapshot.docs.map((item) => ({ id: item.id, ...item.data() })) as Ticket[];
      setTickets(rows);
      setLoading(false);
      setSelectedId((current) => current || rows[0]?.id || '');
    }, (error) => {
      console.error('Support ticket inbox error:', error);
      setLoading(false);
      showToast('Could not load support tickets. Check Firestore rules.', 'error');
    });
  }, [isSupportAdmin, showToast]);

  useEffect(() => {
    if (!selectedId || !isSupportAdmin) { setMessages([]); return; }
    const q = query(collection(db, 'supportTickets', selectedId, 'messages'), orderBy('createdAt', 'asc'));
    return onSnapshot(q, (snapshot) => {
      setMessages(snapshot.docs.map((item) => ({ id: item.id, ...item.data() })) as TicketMessage[]);
    }, (error) => {
      console.error('Support messages error:', error);
      showToast('Could not load this conversation.', 'error');
    });
  }, [selectedId, isSupportAdmin, showToast]);

  const sendReply = async () => {
    const text = draft.trim();
    if (!text || !selected || !firebaseUser || sending) return;
    setSending(true);
    try {
      await addDoc(collection(db, 'supportTickets', selected.id, 'messages'), {
        text,
        senderRole: 'admin',
        senderUid: firebaseUser.uid,
        visibility: 'public',
        attachments: [],
        createdAt: serverTimestamp(),
      });
      await updateDoc(doc(db, 'supportTickets', selected.id), {
        lastMessageAt: serverTimestamp(),
        lastMessagePreview: text.slice(0, 180),
        assignedTo: firebaseUser.uid,
        status: 'open',
      });
      setDraft('');
    } catch (error) {
      console.error('Support reply failed:', error);
      showToast('Reply could not be sent. Firestore rules may need the admin message permission.', 'error');
    } finally {
      setSending(false);
    }
  };

  if (!isSupportAdmin) return null;

  return (
    <div className="space-y-5">
      <header className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <div className="flex items-center gap-2 text-violet-600 dark:text-violet-400 text-xs font-bold uppercase tracking-widest"><ShieldCheck className="w-4 h-4" /> Trendit Administration</div>
          <h1 className="mt-1 text-2xl sm:text-3xl font-extrabold tracking-tight">Admin Center</h1>
          <p className="mt-1 text-sm text-slate-500 dark:text-slate-400">Manage customer support conversations.</p>
        </div>
        <div className="flex items-center gap-2 rounded-xl border border-slate-200 dark:border-slate-800 px-3 py-2 text-sm"><Inbox className="w-4 h-4 text-violet-500" /> {tickets.length} tickets</div>
      </header>

      <div className="grid grid-cols-1 lg:grid-cols-[minmax(260px,0.85fr)_minmax(0,1.5fr)] gap-4 min-h-[65vh]">
        <section className="rounded-2xl border border-slate-200 dark:border-slate-800 bg-white dark:bg-[#11141D] overflow-hidden">
          <div className="p-4 border-b border-slate-200 dark:border-slate-800 font-bold flex items-center gap-2"><Inbox className="w-4 h-4" /> Support inbox</div>
          {loading ? <div className="p-8 flex justify-center"><Loader2 className="w-5 h-5 animate-spin" /></div> : tickets.length === 0 ? <div className="p-8 text-center text-sm text-slate-500">No support tickets found.</div> : (
            <div className="max-h-[65vh] overflow-y-auto divide-y divide-slate-100 dark:divide-slate-800">
              {tickets.map((ticket) => (
                <button key={ticket.id} onClick={() => setSelectedId(ticket.id)} className={`w-full text-left p-4 hover:bg-slate-50 dark:hover:bg-white/[0.03] transition-colors ${selectedId === ticket.id ? 'bg-violet-500/10 border-l-2 border-violet-500' : ''}`}>
                  <div className="flex items-center justify-between gap-2"><span className="font-semibold text-sm truncate">{ticket.requesterName || ticket.requesterEmail || 'Trendit user'}</span><span className="text-[10px] uppercase text-slate-500">{ticket.priority || 'normal'}</span></div>
                  <p className="mt-1 text-xs text-slate-500 line-clamp-2">{ticket.lastMessagePreview || ticket.category || 'Support request'}</p>
                  <span className="mt-2 block text-[10px] text-slate-400">{formatDate(ticket.lastMessageAt || ticket.createdAt)}</span>
                </button>
              ))}
            </div>
          )}
        </section>

        <section className="rounded-2xl border border-slate-200 dark:border-slate-800 bg-white dark:bg-[#11141D] overflow-hidden flex flex-col min-h-[55vh]">
          {selected ? <>
            <div className="p-4 border-b border-slate-200 dark:border-slate-800 flex flex-wrap items-center justify-between gap-2">
              <div><h2 className="font-bold">{selected.requesterName || 'Customer support'}</h2><p className="text-xs text-slate-500">{selected.requesterEmail || selected.requesterUid || selected.id} · {selected.category || 'general'}</p></div>
              <span className="text-xs rounded-full px-2.5 py-1 bg-amber-500/10 text-amber-600">{selected.status || 'open'}</span>
            </div>
            <div className="flex-1 min-h-[320px] max-h-[55vh] overflow-y-auto p-4 space-y-3">
              {messages.length === 0 ? <p className="text-sm text-slate-500 text-center py-10">No messages in this ticket yet.</p> : messages.map((message) => (
                <div key={message.id} className={`max-w-[88%] rounded-2xl p-3 ${message.senderRole === 'admin' ? 'ml-auto bg-violet-600 text-white' : 'mr-auto bg-slate-100 dark:bg-slate-800'}`}>
                  <div className="text-[10px] font-bold uppercase opacity-70 mb-1">{message.senderRole || 'customer'}{message.visibility === 'internal' ? ' · internal' : ''}</div>
                  <p className="text-sm whitespace-pre-wrap break-words">{message.text || ''}</p>
                  <div className="text-[10px] opacity-60 mt-2">{formatDate(message.createdAt)}</div>
                </div>
              ))}
            </div>
            <form className="p-3 border-t border-slate-200 dark:border-slate-800 flex gap-2" onSubmit={(event) => { event.preventDefault(); void sendReply(); }}>
              <input value={draft} onChange={(event) => setDraft(event.target.value)} placeholder="Write a public reply..." className="min-w-0 flex-1 rounded-xl border border-slate-200 dark:border-slate-700 bg-transparent px-3 py-3 text-sm outline-none focus:border-violet-500" />
              <button disabled={!draft.trim() || sending} className="rounded-xl bg-violet-600 text-white px-4 disabled:opacity-50 flex items-center gap-2"><Send className="w-4 h-4" /><span className="hidden sm:inline">Send</span></button>
            </form>
          </> : <div className="flex-1 flex flex-col items-center justify-center text-center p-8 text-slate-500"><MessageSquare className="w-8 h-8 mb-3 opacity-50" /><p className="font-semibold">Select a support ticket</p><p className="text-xs mt-1">Choose a conversation from the inbox.</p></div>}
        </section>
      </div>
      <p className="text-xs text-slate-500 flex items-center gap-2"><CheckCircle2 className="w-3.5 h-3.5" /> Staff access is checked against supportStaff/{'{uid}'} (active admin). AI automation will be connected in the next backend stage.</p>
    </div>
  );
};
