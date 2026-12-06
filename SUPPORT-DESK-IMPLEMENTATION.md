# Trendit Native Support Desk

## Current implementation

The first implementation slice adds a customer-facing, in-app ticket centre and an authenticated Netlify Functions API.

- Customer page: `/support`
- Agent workspace: `/support/desk` (the API enforces staff access; ordinary customers receive 403)
- API: `/.netlify/functions/support` (also reachable through `/api/support` via `netlify.toml`)
- Firebase project: `trend-it-c7ea4`
- Data store: Cloud Firestore
- Existing `social-push` and `agora-token` functions are unchanged.

## API actions

Authenticated requests must include the Firebase ID token:

`Authorization: Bearer <Firebase ID token>`

GET actions:
- `?action=mine` — list the signed-in customer's tickets.
- `?action=messages&ticketId=<id>` — read a ticket conversation. Internal notes are filtered out for customers.
- `?action=staff-queue` — list recent tickets; requires an active support staff record.

POST actions:
- `create` — create a ticket and its first public message.
- `reply` — add a public reply as the customer or a staff member.
- `internal_note` — add a private staff note.
- `update` — staff-only status, priority, and assignment updates.

## Staff provisioning

Staff authorization is based on server-only documents in `supportStaff/{firebaseUid}`. A user profile field such as `isAdmin` or `supportRole` is never trusted.

Create staff records only from the Firebase Console or another trusted Firebase Admin environment. Example agent document:

```json
{
  "active": true,
  "role": "agent",
  "displayName": "Support Agent",
  "teamId": "general"
}
```

For an administrator, set `role` to `admin`. The document ID must be the staff member's Firebase Authentication UID. Firestore client rules deny all access to this collection.

## Firestore rules

The repository now contains `firestore.rules`, based on the currently deployed rules supplied during implementation. It adds:
- Customer-only ticket reads.
- Public-message-only customer reads.
- No direct client writes to support tickets or messages.
- Server-only staff, counters, audit logs, channel events, and settings.
- Protection against adding common staff/admin role fields to a user's own profile.

Review the file, then publish it in Firebase Console > Firestore Database > Rules. Do not deploy it until you have reviewed the diff against the live rules.

## Netlify environment

The support function uses the existing server-side Firebase Admin configuration:
- `FIREBASE_SERVICE_ACCOUNT_JSON`
- `FIREBASE_PROJECT_ID` (optional; defaults to `trend-it-c7ea4`)

Never expose the service-account JSON in frontend variables or commit it to the repository.

## Not included in this first slice

The following are planned follow-up work, not yet implemented:
- Agent/admin workspace UI.
- Agent management and team administration UI (staff are provisioned manually in Firebase for this initial slice).
- FCM notifications for new tickets, replies, assignments, and escalations.
- Attachment uploads and secure download authorization.
- Email channel adapters and inbound email processing.
- Facebook, Instagram, WhatsApp, and X integrations using their official APIs.
- Knowledge-base management and customer-facing articles.
- Dedicated moderation/report case workflows and audit review UI.
- Real-time conversation listeners; the initial customer page refreshes messages periodically.

## Deployment order

1. Configure and verify the Netlify Firebase Admin environment variables.
2. Review and publish `firestore.rules` in Firebase Console.
3. Create the initial admin's `supportStaff/{uid}` document from a trusted console.
4. Deploy the branch to a Netlify preview and test with a non-staff customer account.
5. Continue with the staff workspace, notifications, attachments, and external channels.
