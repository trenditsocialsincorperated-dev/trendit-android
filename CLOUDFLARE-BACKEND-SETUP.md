# Trendit Cloudflare Worker backend

This branch serves the Vite website from Cloudflare Workers Static Assets and routes the legacy Netlify Function URLs through `workers/index.js`.

## Runtime routes

- `GET /api/backend-status` and `GET /.netlify/functions/backend-status`
- `POST /api/agora-token` and `POST /.netlify/functions/agora-token`
- `POST /api/social-push` and `POST /.netlify/functions/social-push`
- `GET /api/support/admin-check`, `GET /api/support/tickets`, and `GET /api/support/tickets/:id/messages` (active support admins only)
- `POST /api/support/tickets/:id/reply`, `POST /api/support/tickets/:id/ai-reply`, and `PATCH /api/support/tickets/:id/control` (active support admins only)
- `GET/PATCH /api/support/settings` (active support admins only)
- `GET/POST /api/support/customer/tickets` and `GET/POST /api/support/customer/tickets/:id/messages` (authenticated ticket owners only)

The legacy `/.netlify/functions/*` paths are intentionally retained so the existing browser client can migrate without changing its request URLs. The Android app's native absolute Netlify URL is not changed by this website-only branch.

## Cloudflare secrets

In **Workers & Pages → trendit-android → Settings → Variables and Secrets**, add these as **Secret** values (not plaintext variables):

1. `AGORA_APP_CERTIFICATE` — the Agora App Certificate for the App ID already configured in `wrangler.jsonc`.
2. `FIREBASE_SERVICE_ACCOUNT_JSON` — the complete JSON for a Firebase service account belonging to project `trend-it-c7ea4`.
3. `GEMINI_API_KEY` — a Gemini API key used only by the Worker for Trendit AI support replies.

Use a newly rotated Firebase service-account key. Do not commit credentials or paste them into chat. The service account needs permission to read/update user documents and support ticket documents in Firestore and send Firebase Cloud Messaging messages. Do not expose any of these secrets through `VITE_*` variables or commit them to Git. Enable the Firebase Cloud Messaging API for the project if it is not already enabled.

The project ID and public Agora App ID are non-secret Wrangler variables in `wrangler.jsonc`. No database migration is performed; Firestore, Firebase Auth, Storage and FCM remain on Firebase.

## Trendit Support Center

The website now uses the existing `supportStaff/{uid}` records as the administrator allowlist. The Worker independently verifies each Firebase ID token and checks that the matching staff document has `active: true` and `role: "admin"` before allowing admin operations. Customer ticket endpoints only return or modify tickets whose `requesterUid` matches the signed-in user.

The native support center stores tickets in `supportTickets`, messages in each ticket's `messages` subcollection, and administrator/AI activity in `auditEvents` subcollections (global AI changes are recorded in `supportAudit`). Gemini replies use `gemini-3.5-flash-lite` with a low thinking level for responsive support conversations. Global AI enablement is stored in `supportSettings/global`; ticket-level human takeover is stored using `aiPaused` and `humanTakeover` fields.

After adding `GEMINI_API_KEY`, deploy a new Worker version. The customer Help Center is available from Settings → Trendit Help Center & Support. Admins can open the website-only Admin Center from the left sidebar. The current admin interface supports manual AI reply generation, human takeover, and resume controls; new customer messages trigger an automatic AI response when global AI is enabled and the ticket is not paused.

## Deployment and verification

The Worker can deploy before its secrets are configured, but the backend endpoints will report missing configuration and return an error rather than silently issuing insecure tokens or pretending pushes were sent.

After adding the secrets, deploy a new Worker version. Then open `/api/backend-status` on the deployed website. Expected values:

- `fcmAdminConfigured: true`
- `agoraCertificateConfigured: true`
- `geminiSupportConfigured: true`

Then test a real signed-in browser call and a push notification between two test accounts. Never test by exposing service-account JSON in a client-side `VITE_*` variable.

## Scope

The Worker serves the website API and static assets. Existing Agora and social push routes are preserved. Trendit support is now implemented using the existing Firestore ticket collections; the old Tawk.to website integration has been removed.
