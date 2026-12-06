const { cert, getApp, getApps, initializeApp } = require('firebase-admin/app');
const { getAuth } = require('firebase-admin/auth');
const { FieldValue, getFirestore } = require('firebase-admin/firestore');

const PROJECT_ID = process.env.FIREBASE_PROJECT_ID || 'trend-it-c7ea4';
const MAX_TEXT_LENGTH = 8000;
const MAX_SUBJECT_LENGTH = 160;
const TICKET_STATUSES = ['open', 'in_progress', 'waiting_for_customer', 'escalated', 'resolved', 'closed'];
const PRIORITIES = ['low', 'normal', 'high', 'urgent'];
const CATEGORIES = ['account', 'login', 'billing', 'bug', 'feature', 'safety', 'report', 'other'];

let firebaseApp;

function getFirebaseApp() {
  if (firebaseApp) return firebaseApp;
  const raw = process.env.FIREBASE_SERVICE_ACCOUNT_JSON;
  if (!raw) throw new Error('Missing FIREBASE_SERVICE_ACCOUNT_JSON.');
  let serviceAccount;
  try {
    serviceAccount = JSON.parse(raw);
  } catch (_) {
    throw new Error('FIREBASE_SERVICE_ACCOUNT_JSON is not valid JSON.');
  }
  firebaseApp = getApps().length
    ? getApp()
    : initializeApp({ credential: cert(serviceAccount), projectId: PROJECT_ID });
  return firebaseApp;
}

function response(statusCode, body) {
  return {
    statusCode,
    headers: {
      'Content-Type': 'application/json',
      'Cache-Control': 'no-store',
      'Access-Control-Allow-Origin': '*',
      'Access-Control-Allow-Headers': 'Content-Type, Authorization',
      'Access-Control-Allow-Methods': 'GET, POST, OPTIONS',
    },
    body: JSON.stringify(body),
  };
}

function cleanText(value, maxLength) {
  return typeof value === 'string' ? value.trim().slice(0, maxLength) : '';
}

async function authenticate(event, app) {
  const headers = event.headers || {};
  const authHeader = headers.authorization || headers.Authorization || '';
  const match = authHeader.match(/^Bearer\s+(.+)$/i);
  if (!match) {
    const error = new Error('Sign-in required.');
    error.statusCode = 401;
    throw error;
  }
  return getAuth(app).verifyIdToken(match[1]);
}

async function getStaff(db, uid) {
  const snap = await db.collection('supportStaff').doc(uid).get();
  if (!snap.exists) return null;
  const staff = snap.data() || {};
  if (staff.active !== true || !['agent', 'admin'].includes(staff.role)) return null;
  return { uid, ...staff };
}

async function enforceTicketCreationLimit(db, uid) {
  const ref = db.collection('supportRateLimits').doc(uid);
  const now = Date.now();
  await db.runTransaction(async (tx) => {
    const snap = await tx.get(ref);
    const data = snap.exists ? snap.data() || {} : {};
    const windowStart = Number(data.windowStartMs || 0);
    const currentCount = now - windowStart >= 60 * 60 * 1000
      ? 0
      : Number(data.ticketCount || 0);
    if (currentCount >= 5) {
      const error = new Error('Ticket limit reached. Please try again later.');
      error.statusCode = 429;
      throw error;
    }
    tx.set(ref, {
      windowStartMs: currentCount === 0 ? now : windowStart,
      ticketCount: currentCount + 1,
      updatedAt: FieldValue.serverTimestamp(),
    });
  });
}

async function requireTicketAccess(db, ticketId, uid, staff) {
  if (!ticketId || ticketId.length > 160) {
    const error = new Error('A valid ticketId is required.');
    error.statusCode = 400;
    throw error;
  }
  const ref = db.collection('supportTickets').doc(ticketId);
  const snap = await ref.get();
  if (!snap.exists) {
    const error = new Error('Ticket not found.');
    error.statusCode = 404;
    throw error;
  }
  const ticket = snap.data() || {};
  if (ticket.requesterUid !== uid && !staff) {
    const error = new Error('You do not have access to this ticket.');
    error.statusCode = 403;
    throw error;
  }
  return { ref, ticket };
}

exports.handler = async (event) => {
  if (event.httpMethod === 'OPTIONS') return response(204, {});
  if (!['GET', 'POST'].includes(event.httpMethod)) {
    return response(405, { error: 'Use GET or POST.' });
  }

  let body = {};
  if (event.httpMethod === 'POST') {
    try {
      body = JSON.parse(event.body || '{}');
    } catch (_) {
      return response(400, { error: 'Invalid JSON body.' });
    }
  }

  try {
    const app = getFirebaseApp();
    const decoded = await authenticate(event, app);
    const db = getFirestore(app);
    const staff = await getStaff(db, decoded.uid);
    const action = event.httpMethod === 'GET'
      ? cleanText(event.queryStringParameters?.action, 40)
      : cleanText(body.action, 40);

    if (event.httpMethod === 'GET' && action === 'mine') {
      const snap = await db.collection('supportTickets')
        .where('requesterUid', '==', decoded.uid)
        .limit(50)
        .get();
      const tickets = snap.docs.map((doc) => ({ id: doc.id, ...doc.data() }));
      tickets.sort((a, b) => {
        const aTime = typeof a.updatedAt?.toMillis === 'function' ? a.updatedAt.toMillis() : 0;
        const bTime = typeof b.updatedAt?.toMillis === 'function' ? b.updatedAt.toMillis() : 0;
        return bTime - aTime;
      });
      return response(200, { tickets });
    }

    if (event.httpMethod === 'GET' && action === 'staff-queue') {
      if (!staff) return response(403, { error: 'Support staff access required.' });
      // Keep the initial queue query on a single-field index.
      // The staff UI can filter the returned queue locally.
      const snap = await db.collection('supportTickets')
        .orderBy('updatedAt', 'desc')
        .limit(75)
        .get();
      return response(200, { tickets: snap.docs.map((doc) => ({ id: doc.id, ...doc.data() })) });
    }

    if (event.httpMethod === 'GET' && action === 'messages') {
      const ticketId = cleanText(event.queryStringParameters?.ticketId, 160);
      const access = await requireTicketAccess(db, ticketId, decoded.uid, staff);
      const snap = await access.ref.collection('messages')
        .orderBy('createdAt', 'asc')
        .limit(200)
        .get();
      const messages = snap.docs
        .map((doc) => ({ id: doc.id, ...doc.data() }))
        .filter((message) => staff || message.visibility !== 'internal');
      return response(200, { messages });
    }

    if (event.httpMethod !== 'POST') return response(400, { error: 'Unknown action.' });

    if (action === 'create') {
      const subject = cleanText(body.subject, MAX_SUBJECT_LENGTH);
      const messageText = cleanText(body.message, MAX_TEXT_LENGTH);
      const category = CATEGORIES.includes(body.category) ? body.category : 'other';
      const priority = body.priority === 'high' || body.priority === 'urgent' ? body.priority : 'normal';
      if (subject.length < 4 || messageText.length < 2) {
        return response(400, { error: 'A subject and message are required.' });
      }
      await enforceTicketCreationLimit(db, decoded.uid);

      const userSnap = await db.collection('users').doc(decoded.uid).get();
      const user = userSnap.exists ? userSnap.data() || {} : {};
      const ticketRef = db.collection('supportTickets').doc();
      const messageRef = ticketRef.collection('messages').doc();
      const counterRef = db.collection('supportCounters').doc('tickets');

      const ticketNumber = await db.runTransaction(async (tx) => {
        const counterSnap = await tx.get(counterRef);
        const nextNumber = Number(counterSnap.data()?.nextNumber || 1);
        tx.set(counterRef, { nextNumber: nextNumber + 1, updatedAt: FieldValue.serverTimestamp() }, { merge: true });
        tx.create(ticketRef, {
          ticketNumber: 'TRD-' + String(nextNumber).padStart(6, '0'),
          requesterUid: decoded.uid,
          requesterName: cleanText(user.displayName || user.handle || 'Trendit Member', 100),
          requesterEmail: cleanText(decoded.email || user.email || '', 254),
          subject,
          category,
          priority,
          status: 'open',
          channel: 'in_app',
          assignedTo: null,
          teamId: null,
          createdAt: FieldValue.serverTimestamp(),
          updatedAt: FieldValue.serverTimestamp(),
          lastMessageAt: FieldValue.serverTimestamp(),
          lastMessagePreview: messageText.slice(0, 180),
        });
        tx.create(messageRef, {
          senderUid: decoded.uid,
          senderRole: 'customer',
          visibility: 'public',
          text: messageText,
          attachments: [],
          createdAt: FieldValue.serverTimestamp(),
        });
        return 'TRD-' + String(nextNumber).padStart(6, '0');
      });

      return response(201, { ticketId: ticketRef.id, ticketNumber });
    }

    if (action === 'reply' || action === 'internal_note') {
      const ticketId = cleanText(body.ticketId, 160);
      const messageText = cleanText(body.message, MAX_TEXT_LENGTH);
      if (messageText.length < 1) return response(400, { error: 'Message cannot be empty.' });
      if (action === 'internal_note' && !staff) {
        return response(403, { error: 'Only support staff can add internal notes.' });
      }

      const access = await requireTicketAccess(db, ticketId, decoded.uid, staff);
      if (!staff && access.ticket.status === 'closed') {
        return response(409, { error: 'This ticket is closed. Create a new ticket to continue.' });
      }

      const messageRef = access.ref.collection('messages').doc();
      const isInternal = action === 'internal_note';
      const senderName = staff
        ? cleanText(staff.displayName || decoded.name || 'Trendit Support', 100)
        : cleanText(access.ticket.requesterName || decoded.name || 'Trendit Member', 100);

      await db.runTransaction(async (tx) => {
        tx.create(messageRef, {
          senderUid: decoded.uid,
          senderName,
          senderRole: staff ? staff.role : 'customer',
          visibility: isInternal ? 'internal' : 'public',
          text: messageText,
          attachments: [],
          createdAt: FieldValue.serverTimestamp(),
        });
        tx.update(access.ref, {
          updatedAt: FieldValue.serverTimestamp(),
          lastMessageAt: FieldValue.serverTimestamp(),
          lastMessagePreview: isInternal ? 'Internal note' : messageText.slice(0, 180),
          ...(staff && !isInternal ? { status: 'waiting_for_customer' } : {}),
          ...(!staff ? { status: 'in_progress' } : {}),
        });
      });

      return response(201, { messageId: messageRef.id });
    }

    if (action === 'update') {
      if (!staff) return response(403, { error: 'Support staff access required.' });
      const ticketId = cleanText(body.ticketId, 160);
      const access = await requireTicketAccess(db, ticketId, decoded.uid, staff);
      const updates = {};
      if (TICKET_STATUSES.includes(body.status)) updates.status = body.status;
      if (PRIORITIES.includes(body.priority)) updates.priority = body.priority;
      if (typeof body.assignedTo === 'string' || body.assignedTo === null) {
        if (body.assignedTo === null) {
          updates.assignedTo = null;
        } else {
          const assignee = await getStaff(db, body.assignedTo);
          if (!assignee) return response(400, { error: 'Assignee must be an active support agent.' });
          updates.assignedTo = body.assignedTo;
          updates.teamId = cleanText(assignee.teamId || '', 80) || null;
        }
      }
      if (Object.keys(updates).length === 0) return response(400, { error: 'No valid ticket updates supplied.' });
      updates.updatedAt = FieldValue.serverTimestamp();
      updates.updatedBy = decoded.uid;
      await access.ref.update(updates);
      await db.collection('supportAuditLogs').add({
        ticketId,
        actorUid: decoded.uid,
        actorRole: staff.role,
        action: 'ticket_updated',
        changes: Object.keys(updates).filter((key) => key !== 'updatedAt'),
        createdAt: FieldValue.serverTimestamp(),
      });
      return response(200, { updated: true });
    }

    return response(400, { error: 'Unknown support action.' });
  } catch (error) {
    const statusCode = Number(error?.statusCode) || (
      error?.code === 'auth/id-token-expired' ||
      error?.code === 'auth/argument-error' ||
      error?.code === 'auth/invalid-id-token' ? 401 : 500
    );
    if (statusCode >= 500) {
      console.error('Support function error:', error?.message || error);
      return response(500, { error: 'Could not process the support request.' });
    }
    return response(statusCode, { error: error.message || 'Request failed.' });
  }
};
