# Whop Publishing & Authenticated Buyer Delivery

## API Version & Credentials

- **REST API:** Whop API v1 (`WHOP_API_BASE_URL=https://api.whop.com/api/v1`, `WHOP_API_VERSION_DATE=2026-11-20`). For sandbox testing, point `WHOP_API_BASE_URL=https://sandbox-api.whop.com/api/v1` and `WHOP_OAUTH_BASE_URL=https://sandbox-api.whop.com/oauth` with sandbox credentials.
- **Seller API Key Permissions:** The connected Whop API key must have permissions for **products** (`POST /products`, `PATCH /products/{id}`), **plans** (`POST /plans`), **files** (`POST /files`, `GET /files/{id}`), **user access checks** (`GET /users/{id}/access/{resource_id}`), and **webhooks** (`POST /webhooks`, `DELETE /webhooks/{id}`).
- **Standalone Buyer OAuth 2.1 (PKCE):** Configure a Whop OAuth App in the Whop Developer Dashboard with redirect URI `<RELAY_PUBLIC_API_URL>/api/public/deliveries/oauth/callback` and set:
  - `WHOP_OAUTH_CLIENT_ID`
  - `WHOP_OAUTH_CLIENT_SECRET` (if required by your Whop app type)
  - `WHOP_OAUTH_REDIRECT_URI` (optional; defaults to `<RELAY_PUBLIC_API_URL>/api/public/deliveries/oauth/callback`)
  - `WHOP_OAUTH_SCOPES=openid profile email`

## Pre-Publish Drafts, Preview & Affiliates

- Opening or revisiting the Publish page loads the persisted pre-publish draft (`GET /api/whop/products/{id}/draft`) and **never** triggers an AI request automatically.
- Clicking **Suggest copy with AI** explicitly calls `POST /api/products/{id}/listing-draft`. If the user has saved or unsaved edits, Relay presents the suggestion for deliberate confirmation rather than overwriting user edits.
- Pre-publish edits persist via `PUT /api/whop/products/{id}/draft`. Post-publish editing is intentionally not enabled once a product is live.
- On publish, Relay requires Whop buyer OAuth (`WHOP_OAUTH_CLIENT_ID` + callback URI) to be configured before creating any Whop listing so buyers are never sent to a `503` delivery page.
- On publish, Relay verifies that the selected cover image is readable (never silently dropping a missing cover), uploads the cover and a bounded partial sample-page PNG via Whop's Files API (`POST /files` → presigned `PUT` → readiness poll) into `gallery_images`, and validates that `description` plus `"What's inside:"` sections fit within Whop's 1,500-character limit without silent truncation.
- Affiliate commission defaults to **0%** and explicitly sends `global_affiliate_status: "disabled"` and `member_affiliate_status: "disabled"`. Positive rates (1–100) enable `global_affiliate_status: "enabled"` with `global_affiliate_percentage` while keeping `member_affiliate_status: "disabled"`. Relay marks the affiliate setting as confirmed only when Whop's API response echoes matching status/rate.
- Retrying after an incomplete external setup (e.g., Whop product created, plan creation failed or crashed before local save) holds a per-product publish lock against overlapping requests, updates the existing `external_product_id`, and checks `GET /plans?product_id=...` to adopt an existing matching one-time plan instead of creating duplicates. Connecting a different Whop account blocks publishing for an already-started product until an explicit account migration decision is made.
- Already-live Whop listings are not retroactively modified by Relay (no post-publish editing). Any legacy live listing with outdated copy, media, or affiliate settings must be updated directly in Whop or via a separately authorized rollout.

## Buyer Delivery Migration & Existing-Buyer Recovery

- File downloads are no longer authorized by the URL token alone. Every download request (`GET /api/public/deliveries/{token}/files/{fileId}`) requires:
  1. A verified Whop buyer identity via OAuth 2.1 + PKCE stored in an `HttpOnly`, `SameSite=Lax`, HMAC-signed session cookie (`relay_whop_buyer`).
  2. A live server-side entitlement check via `GET /api/v1/users/{whopUserId}/access/{externalProductId}` returning `has_access: true`.
- **Legacy links:** Existing `/api/public/deliveries/{token}` links continue to locate the product, but route buyers to the Whop sign-in / recovery page. Existing buyers can sign in with the Whop account used at checkout and regain access without purchasing again.
- **Fail-closed behavior:** If Whop OAuth is not configured on the server, or if Whop's access-check endpoint is unreachable, Relay returns `503 Service Unavailable` with support guidance and never falls back to unauthenticated bearer downloads. Refunds/revoked access return `403 Forbidden`.
- **Mandatory pre-deployment prerequisite:** Do **not** deploy this release to a production environment with existing Whop buyers until `WHOP_OAUTH_CLIENT_ID`, `WHOP_OAUTH_CLIENT_SECRET`, and the Whop Developer Dashboard redirect URI (`<RELAY_PUBLIC_API_URL>/api/public/deliveries/oauth/callback`) are configured and live buyer sign-in + `checkUserAccess` recovery have been verified. Deploying without working OAuth will block existing buyers with `503`.
- **Migration note:** Existing shared delivery links remain a known exposure until this release and Whop OAuth credentials are deployed to production. Any rollout updating external Whop redirects or legacy records requires separate authorization.

## Known Limitations & Unverified Live Behavior

- Validation in this release used **mocked HTTP tests only**; no live Whop sandbox or production requests, purchases, or account changes were executed.
- Real Whop storefront rendering (gallery order, description formatting, affiliate UI readback), live OAuth PKCE callback, live `checkUserAccess` behavior across refunds, and existing-buyer recovery remain **unverified** until a separately authorized sandbox/live end-to-end test is performed.
- Partner revenue-share payouts remain deferred; Relay does not claim creators are paid a partner share.
- Separately confirm authorization before deleting any existing checkout (e.g., the \$17 Pivot Protocol checkout) or modifying the `relay914` account.

## Client Demonstration Checklist (Later Authorized E2E Run)

1. **Pre-flight:** Verify `RELAY_PUBLIC_API_URL`, `WHOP_OAUTH_CLIENT_ID`, `WHOP_OAUTH_CLIENT_SECRET`, and the registered Whop OAuth callback URI are configured on the target environment (sandbox or authorized production).
2. **Publish flow:** Open a finished product's Publish page → confirm **zero** AI requests fire on load → edit title/headline/description/price, confirm affiliate defaults to `0%`, click **Save draft**, reload the page, and confirm edits persist.
3. **Optional AI suggestion:** Click **Suggest copy with AI**, confirm existing edits are not silently overwritten, then approve and click **Approve & Publish to Whop**.
4. **Verify on Whop:** Open the live Whop product page and confirm cover + sample page appear in the gallery, description + included sections match within 1,500 chars, price matches the one-time checkout plan, and affiliate is disabled (0%).
5. **Purchase & authenticated download:** Complete a test purchase on Whop → land on `/api/public/deliveries/{token}` → verify unauthenticated `/files/{id}` returns `401` → click **Sign in with Whop** → verify `has_access: true` unlocks downloads and a file downloads cleanly.
6. **Unauthorized / recovery check:** Sign in with a non-purchasing Whop account → confirm `403` access denied; revisit an earlier delivery URL with the purchasing Whop account → confirm recovery works without a new purchase.
7. **Sales webhook:** Confirm Whop delivers a signed `payment.succeeded` webhook to `/api/webhooks/whop/{token}` and the sale + revenue appear on the product overview in Relay.
