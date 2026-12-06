# Trendit Cloudflare Worker backend

This branch serves the Vite website from Cloudflare Workers Static Assets and routes the legacy Netlify Function URLs through `workers/index.js`.

## Runtime routes

- `GET /api/backend-status` and `GET /.netlify/functions/backend-status`
- `POST /api/agora-token` and `POST /.netlify/functions/agora-token`
- `POST /api/social-push` and `POST /.netlify/functions/social-push`

The legacy `/.netlify/functions/*` paths are intentionally retained so the existing browser client can migrate without changing its request URLs. The Android app's native absolute Netlify URL is not changed by this website-only branch.

## Cloudflare secrets

In **Workers & Pages → trendit-android → Settings → Variables and Secrets**, add these as **Secret** values (not plaintext variables):

1. `AGORA_APP_CERTIFICATE` — the Agora App Certificate for the App ID already configured in `wrangler.jsonc`.
2. `FIREBASE_SERVICE_ACCOUNT_JSON` — the complete JSON for a Firebase service account belonging to project `trend-it-c7ea4`.

Use a newly rotated Firebase service-account key. Do not commit credentials or paste them into chat. The service account needs permission to read/update user documents in Firestore and send Firebase Cloud Messaging messages. Enable the Firebase Cloud Messaging API for the project if it is not already enabled.

The project ID and public Agora App ID are non-secret Wrangler variables in `wrangler.jsonc`. No database migration is performed; Firestore, Firebase Auth, Storage and FCM remain on Firebase.

## Deployment and verification

The Worker can deploy before the two secrets are configured, but the backend endpoints will report their missing configuration and return a configuration error rather than silently issuing insecure tokens or pretending pushes were sent.

After adding the secrets, deploy a new Worker version. Then open `/api/backend-status` on the deployed website. Expected values:

- `fcmAdminConfigured: true`
- `agoraCertificateConfigured: true`

Then test a real signed-in browser call and a push notification between two test accounts. Never test by exposing service-account JSON in a client-side `VITE_*` variable.

## Scope

This migration implements the backend endpoints present in this branch's Netlify functions: Agora token generation and authenticated social FCM push. The current branch's support integration is the Tawk.to browser widget; a separate Trendit ticketing/AI support API is not present in this branch and has not been represented as migrated.
