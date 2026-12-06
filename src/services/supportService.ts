import { auth } from '@/services/firebase';

const SUPPORT_API = '/.netlify/functions/support';

export type SupportStatus =
  | 'open'
  | 'in_progress'
  | 'waiting_for_customer'
  | 'escalated'
  | 'resolved'
  | 'closed';

export type SupportPriority = 'low' | 'normal' | 'high' | 'urgent';

export interface SupportTicket {
  id: string;
  ticketNumber: string;
  requesterUid: string;
  requesterName?: string;
  subject: string;
  category: string;
  priority: SupportPriority;
  status: SupportStatus;
  channel: string;
  assignedTo?: string | null;
  lastMessagePreview?: string;
  createdAt?: unknown;
  updatedAt?: unknown;
}

export interface SupportMessage {
  id: string;
  senderUid: string;
  senderName?: string;
  senderRole: string;
  visibility: 'public' | 'internal';
  text: string;
  createdAt?: unknown;
}

async function requestSupport<T>(
  method: 'GET' | 'POST',
  params: Record<string, string> = {},
  body?: Record<string, unknown>
): Promise<T> {
  const user = auth.currentUser;
  if (!user) throw new Error('Please sign in to contact Trendit Support.');

  const token = await user.getIdToken();
  const url = new URL(SUPPORT_API, window.location.origin);

  Object.entries(params).forEach(([key, value]) => {
    url.searchParams.set(key, value);
  });

  const response = await fetch(url.toString(), {
    method,
    headers: {
      Authorization: `Bearer ${token}`,
      ...(method === 'POST' ? { 'Content-Type': 'application/json' } : {}),
    },
    ...(method === 'POST' ? { body: JSON.stringify(body || {}) } : {}),
  });

  const result = await response.json().catch(() => ({}));
  if (!response.ok) {
    throw new Error(result.error || 'The support request could not be completed.');
  }
  return result as T;
}

export async function getMySupportTickets(): Promise<SupportTicket[]> {
  const result = await requestSupport<{ tickets: SupportTicket[] }>('GET', { action: 'mine' });
  return result.tickets || [];
}

export async function createSupportTicket(input: {
  subject: string;
  category: string;
  priority: SupportPriority;
  message: string;
}): Promise<{ ticketId: string; ticketNumber: string }> {
  return requestSupport('POST', {}, { action: 'create', ...input });
}

export async function getSupportMessages(ticketId: string): Promise<SupportMessage[]> {
  const result = await requestSupport<{ messages: SupportMessage[] }>('GET', {
    action: 'messages',
    ticketId,
  });
  return result.messages || [];
}

export async function sendSupportReply(
  ticketId: string,
  message: string
): Promise<{ messageId: string }> {
  return requestSupport('POST', {}, { action: 'reply', ticketId, message });
}


export async function getSupportQueue(): Promise<SupportTicket[]> {
  const result = await requestSupport<{ tickets: SupportTicket[] }>('GET', { action: 'staff-queue' });
  return result.tickets || [];
}

export async function addInternalSupportNote(
  ticketId: string,
  message: string
): Promise<{ messageId: string }> {
  return requestSupport('POST', {}, { action: 'internal_note', ticketId, message });
}

export async function updateSupportTicket(
  ticketId: string,
  updates: { status?: SupportStatus; priority?: SupportPriority; assignedTo?: string | null }
): Promise<{ updated: boolean }> {
  return requestSupport('POST', {}, { action: 'update', ticketId, ...updates });
}
